package com.nanahoshi.audioplayer.data

import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.PlayerClient
import com.nanahoshi.audioplayer.playback.ResumePolicy
import com.nanahoshi.audioplayer.playback.QueuePlayable
import kotlinx.coroutines.flow.*

enum class SystemCollectionType { FAVORITE, WATCH_LATER }
enum class CollectionTargetKind { TRACK, WORK }

data class CollectionTarget(val identity: ContentIdentity, val kind: CollectionTargetKind, val title: String) {
    fun row(type: SystemCollectionType, now: Long) = SystemCollectionEntity(
        type.name, if (kind == CollectionTargetKind.TRACK) identity.contentKey else identity.workKey,
        kind.name, title, sourceKind = identity.source.name, addedAtMs = now,
    )
}

internal fun SystemCollectionEntity.trackIdentity(): ContentIdentity? {
    val source = TrackSource.entries.find { it.name == sourceKind } ?: return null
    val code = targetKey.substringAfter(':').substringBefore(':')
    val work = when (source) {
        TrackSource.YOUTUBE -> targetKey
        TrackSource.BILIBILI -> "bili:work:$code"
        TrackSource.ASMR -> "rj:$code"
        TrackSource.DLSITE -> "dlsite:${WorkIds.parts(code)?.prefix ?: return null}:$code"
        TrackSource.JAPANESE_ASMR -> if (targetKey.startsWith("ja_split:")) "ja:rj:$code" else "ja:post:$code"
        TrackSource.LOCAL -> targetKey.substringBeforeLast('/')
    }
    return ContentIdentity(targetKey, work, source)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun recentWhenEnabled(enabled: Flow<Boolean>, rows: Flow<List<RecentPlaybackEntity>>) =
    enabled.flatMapLatest { if (it) rows else flowOf(emptyList()) }

class SystemCollectionRepository(
    private val db: AppDatabase,
    private val privacy: PrivacyPreferences,
    private val resolver: ContentIdentityResolver,
    private val player: PlayerClient,
    bookmarksRepository: BookmarkRepository,
    private val library: LibraryRepository,
    private val hidden: HiddenWorkEntriesRepository,
) {
    private val dao = db.history()
    val favorites = dao.collections(SystemCollectionType.FAVORITE.name)
    val watchLater = dao.collections(SystemCollectionType.WATCH_LATER.name)
    val recentPlayback = recentWhenEnabled(privacy.recentHistoryEnabled, dao.observeRecent())
    val bookmarks = bookmarksRepository.bookmarks

    suspend fun clearRecentHistory() = dao.clearRecentHistory()
    suspend fun toggleFavorite(target: CollectionTarget) = change(SystemCollectionType.FAVORITE, target, null)
    suspend fun toggleWatchLater(target: CollectionTarget) = change(SystemCollectionType.WATCH_LATER, target, null)
    suspend fun setInCollection(type: SystemCollectionType, target: CollectionTarget, enabled: Boolean) =
        change(type, target, enabled)

    private suspend fun change(type: SystemCollectionType, target: CollectionTarget, enabled: Boolean?) =
        db.withTransaction {
            val row = target.row(type, System.currentTimeMillis())
            val removed = enabled != true && dao.removeMember(row.collectionType, row.targetKey, row.targetKind) > 0
            val add = enabled ?: !removed
            if (add) dao.saveCollection(row)
            add
        }

    suspend fun remove(row: SystemCollectionEntity) =
        dao.removeMember(row.collectionType, row.targetKey, row.targetKind)

    suspend fun openWork(key: String): WorkReturnTarget? = when {
        key.startsWith("yt:") -> resolver.savedTrack(ContentIdentity(key, key, TrackSource.YOUTUBE))
            ?.let { WorkReturnTarget.Folder(it.folderId) }
        key.startsWith("local:") -> {
            val tracks = db.tracks().observeAll().first().filter { it.source == TrackSource.LOCAL }
            val ids = resolver.resolveTracks(tracks)
            tracks.filter { ids[it.id]?.workKey == key }.map { WorkReturnTarget.Folder(it.folderId) }.distinct().singleOrNull()
        }
        key.startsWith("bili:work:") -> db.folders().findBiliVideo(key.substringAfterLast(':'))?.let { WorkReturnTarget.BiliVideo(it.id) }
        key.startsWith("ja:post:") -> library.jaPostTarget(key)
        key.startsWith("rj:") || key.startsWith("dlsite:") || key.startsWith("ja:rj:") ->
            library.folderBySource(key.substringAfterLast(':'))?.let { WorkReturnTarget.Work(it.id) }
        else -> null
    }

    suspend fun open(row: SystemCollectionEntity): WorkReturnTarget? {
        if (row.targetKind == CollectionTargetKind.WORK.name) return openWork(row.targetKey)
        val id = row.trackIdentity() ?: return null
        return openWork(id.workKey) ?: resolver.savedTrack(id)?.let { WorkReturnTarget.Folder(it.folderId) }
    }

    private suspend fun workIntent(
        key: String, recent: ContentIdentity? = null, source: TrackSource? = null,
    ): PlaybackIntent? {
        val root = when (val destination = openWork(key)) {
            is WorkReturnTarget.Work -> destination.folderId
            is WorkReturnTarget.BiliVideo -> destination.folderId
            is WorkReturnTarget.Folder -> destination.folderId
            else -> null
        }
        val resume = privacy.resumeProgressEnabled.value
        val progress = if (resume) dao.workListeningHint(key) else null
        if (root == null && !key.startsWith("local:")) {
            // No work tree to expand. A WORK row alone may not identify a playable file.
            val identity = recent ?: when {
                key.startsWith("yt:") -> ContentIdentity(key, key, TrackSource.YOUTUBE)
                progress != null -> ContentIdentity(progress.contentKey, key,
                    TrackSource.entries.find { it.name == progress.sourceKind } ?: return null)
                resume && source != null -> dao.workPref(key)?.lastContentKey?.let { ContentIdentity(it, key, source) }
                else -> null
            }
            if (identity != null) return discreteIntent(identity)
            if (!privacy.recentHistoryEnabled.value) return null
            val history = dao.recentForWork(key) ?: return null
            val kind = TrackSource.entries.find { it.name == history.sourceKind } ?: return null
            return discreteIntent(ContentIdentity(history.contentKey, key, kind))
        }
        val excluded = root?.let { hidden.snapshot(it) } ?: HiddenEntries()
        val hint = if (resume) recent?.contentKey ?: progress?.contentKey else null
        val tracks = when {
            key.startsWith("local:") -> db.queue().localCandidates().sortedForLibrary(LibrarySort.NAME)
            key.startsWith("yt:") -> listOfNotNull(resolver.savedTrack(ContentIdentity(key, key, TrackSource.YOUTUBE)))
            root != null -> library.orderedSelection(null, setOf(root), emptySet(), LibrarySort.NAME)
            else -> return null
        }
        val ids = resolver.resolveTracks(tracks)
        val ordered = if (key.startsWith("bili:")) tracks.sortedWith(compareBy({ it.page ?: Int.MAX_VALUE }, { it.id }))
            else tracks
        if (recent != null && ordered.none { ids[it.id]?.workKey == key }) {
            return discreteIntent(recent)
        }
        return workContext(ordered, ids, key, excluded, hint, hint?.let { resumePosition(it) }) { track, id ->
            resolver.resolveLibraryPlayable(track, id)
        }
    }

    private suspend fun discreteIntent(id: ContentIdentity): PlaybackIntent? {
        val item = resolver.playable(id) ?: return null
        val position = if (privacy.resumeProgressEnabled.value) resumePosition(id.contentKey) else null
        return if (position != null) PlaybackIntent.PlayAtPosition(item, position) else PlaybackIntent.PlaySingleNext(item)
    }

    private suspend fun resumePosition(key: String) = dao.progress(key)
        ?.takeIf { !it.completed && ResumePolicy.resumable(it.positionMs, it.durationMs) }?.positionMs

    suspend fun play(row: SystemCollectionEntity, unavailable: () -> Unit) = player.selectAsset(unavailable) {
        if (row.targetKind == CollectionTargetKind.WORK.name) {
            workIntent(row.targetKey, source = TrackSource.entries.find { it.name == row.sourceKind })
        } else row.trackIdentity()?.let { resolver.playable(it) }?.let { PlaybackIntent.PlaySingleNext(it) }
    }

    suspend fun play(row: RecentPlaybackEntity, unavailable: () -> Unit) =
        player.selectAsset(unavailable) { recentIntent(row) }

    internal suspend fun recentIntent(row: RecentPlaybackEntity): PlaybackIntent? {
        if (!privacy.recentHistoryEnabled.value) return null
        val source = TrackSource.entries.find { it.name == row.sourceKind } ?: return null
        val identity = ContentIdentity(row.contentKey, row.workKey, source)
        return if (source != TrackSource.LOCAL && source != TrackSource.YOUTUBE && row.workKey != row.contentKey) {
            workIntent(row.workKey, identity)
        } else discreteIntent(identity)
    }
}

internal suspend fun workContext(
    ordered: List<TrackEntity>, identities: Map<Long, ContentIdentity>, workKey: String,
    hidden: HiddenEntries, hint: String?, position: Long?,
    resolve: suspend (TrackEntity, ContentIdentity) -> QueuePlayable?,
): PlaybackIntent.ReplaceContext? {
    val candidates = ordered.mapNotNull { track ->
        if (track.id in hidden.tracks) return@mapNotNull null
        val id = identities[track.id]?.takeIf { it.workKey == workKey } ?: return@mapNotNull null
        resolve(track, id)?.let { id.contentKey to it }
    }
    if (candidates.isEmpty()) return null
    val index = candidates.indexOfFirst { it.first == hint }
    return PlaybackIntent.ReplaceContext(candidates.map { it.second }, index.coerceAtLeast(0),
        explicitPositionMs = position?.takeIf { index >= 0 })
}
