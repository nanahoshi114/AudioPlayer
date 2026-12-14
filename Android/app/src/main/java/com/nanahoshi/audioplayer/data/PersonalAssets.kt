package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.nanahoshi.audioplayer.data.db.HistoryAndAssetsDao
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.SearchHistoryEntity
import com.nanahoshi.audioplayer.data.db.UserBookmarkEntity
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.PlayerClient
import com.nanahoshi.audioplayer.playback.QueuePlayable

enum class SearchOrigin { MANUAL_SUBMIT, CLIPBOARD, AUTOMATIC }

object SearchHistoryAdmission {
    private val sensitive = Regex(
        """(?i)(://|www\.|[\p{L}\d-]+\.[\p{L}\d-]+|[?&=#@%]|(?:file|content|intent|data|https?):|""" +
            """cookie|sessdata|bearer|token|authorization|api[ _-]?key|password|secret|sk-|[a-z0-9_+-]{24,})"""
    )

    fun accept(text: String, origin: SearchOrigin): String? = text.trim().takeIf {
        origin == SearchOrigin.MANUAL_SUBMIT && it.length in 1..200 &&
            !it.any(Char::isISOControl) && !sensitive.containsMatchIn(it) &&
            clipboardImportTarget(it) == null && clipboardBareWorkCandidate(it) == null &&
            !(it.length == 8 && it.all(Char::isDigit))
    }
}

class SearchHistoryRepository(private val dao: HistoryAndAssetsDao, private val privacy: PrivacyPreferences) {
    suspend fun record(scope: String, text: String, origin: SearchOrigin) {
        val query = privacy.admitSearch(text, origin) ?: return
        if (privacy.searchHistoryEnabled.value && scope.matches(Regex("[A-Za-z0-9_-]{1,32}"))) {
            dao.recordQuery(SearchHistoryEntity(sourceScope = scope, query = query, searchedAtMs = System.currentTimeMillis()))
        }
    }

    suspend fun recent(scope: String, limit: Int = 20) =
        if (privacy.searchHistoryEnabled.value) dao.searches(scope, limit.coerceAtLeast(0)) else emptyList()

    suspend fun clear() = dao.clearSearchHistory()
}

sealed interface WorkReturnTarget {
    data class Work(val folderId: Long) : WorkReturnTarget
    data class BiliVideo(val folderId: Long) : WorkReturnTarget
    data class Folder(val folderId: Long?) : WorkReturnTarget
}

internal suspend fun LibraryRepository.jaPostTarget(key: String): WorkReturnTarget.Work? =
    db.japaneseAsmr().post(key.substringAfterLast(':'))?.rootFolderId
        ?.let { db.folders().get(it) }?.let { WorkReturnTarget.Work(it.id) }

suspend fun LibraryRepository.workReturnTarget(row: QueuedTrack): WorkReturnTarget? {
    val identity = ContentIdentity.resolve(row)
    val track = row.trackId?.let { db.tracks().getById(it) }
        ?: identity?.let { ContentIdentityResolver(context, db).savedTrack(it) }
    val bvid = track?.bvid ?: row.bvid ?: row.workno.takeIf { row.source == TrackSource.BILIBILI }
    bvid?.let { db.folders().findBiliVideo(it) }?.let { return WorkReturnTarget.BiliVideo(it.id) }
    if (identity?.workKey?.startsWith("ja:post:") == true) {
        jaPostTarget(identity.workKey)?.let { return it }
    }
    if (track == null) {
        if (identity == null || identity.workKey.startsWith("ja:post:") ||
            identity.source !in setOf(TrackSource.DLSITE, TrackSource.ASMR, TrackSource.JAPANESE_ASMR)) return null
        return folderBySource(identity.workKey.substringAfterLast(':'))?.let { WorkReturnTarget.Work(it.id) }
    }
    val visited = mutableSetOf<Long>()
    var id = track.folderId
    while (id != null && visited.add(id)) {
        val folder = db.folders().get(id) ?: return null
        if (folder.asmrSourceId != null) return WorkReturnTarget.Work(folder.id)
        id = folder.parentId
    }
    return WorkReturnTarget.Folder(track.folderId)
}

internal fun UserBookmarkEntity.identity() = storedIdentity(contentKey, workKey)

internal fun storedIdentity(contentKey: String, workKey: String): ContentIdentity? {
    val source = when (contentKey.substringBefore(':')) {
        "local" -> TrackSource.LOCAL
        "bili" -> TrackSource.BILIBILI
        "yt" -> TrackSource.YOUTUBE
        "asmr" -> TrackSource.ASMR
        "dlsite" -> TrackSource.DLSITE
        "ja", "ja_split" -> TrackSource.JAPANESE_ASMR
        else -> return null
    }
    return ContentIdentity(contentKey, workKey, source)
}

internal fun UserBookmarkEntity.playIntent(target: QueuePlayable) =
    PlaybackIntent.PlayAtPosition(target, positionMs.coerceAtLeast(0))

class BookmarkRepository(
    private val dao: HistoryAndAssetsDao,
    private val resolver: ContentIdentityResolver,
    private val player: PlayerClient,
    private val db: AppDatabase? = null,
) {
    val bookmarks = dao.bookmarks()

    suspend fun add(
        item: QueuedTrack, positionMs: Long, note: String = "", excerpt: String? = null, endPositionMs: Long? = null,
    ): Long? {
        val id = ContentIdentity.resolve(item) ?: return null
        return dao.addBookmark(UserBookmarkEntity(
            contentKey = id.contentKey, workKey = id.workKey, positionMs = positionMs.coerceAtLeast(0),
            endPositionMs = endPositionMs?.takeIf { it != Long.MAX_VALUE && it > positionMs.coerceAtLeast(0) },
            note = note, subtitleExcerpt = excerpt, createdAtMs = System.currentTimeMillis(),
        ))
    }

    suspend fun exportPlainText(rows: List<UserBookmarkEntity>, headerTitle: String? = null): String =
        withContext(Dispatchers.IO) {
            val folders = db?.folders()?.all().orEmpty().associateBy { it.id }
            val tracks = db?.tracks()?.observeAll()?.first().orEmpty()
            val identities = resolver.resolveTracks(tracks)
            val byKey = tracks.associateBy { identities[it.id]?.contentKey }
            val titles = rows.distinctBy { it.contentKey }.associate { row ->
                val track = byKey[row.contentKey] ?: row.identity()?.let { resolver.savedTrack(it) }
                val snapshot = dao.progress(row.contentKey)
                val title = safeSnapshot(track?.title) ?: snapshot?.titleSnapshot
                val work = safeSnapshot(folders.lineage(track?.folderId).workTitle()) ?: snapshot?.subtitleSnapshot
                row.contentKey to (title to work)
            }
            formatBookmarksAsPlainText(rows.map { row ->
                val (track, work) = titles.getValue(row.contentKey)
                ExportableBookmark(track, work, row.positionMs, row.endPositionMs, row.note,
                    row.subtitleExcerpt, row.createdAtMs)
            }, headerTitle)
        }

    suspend fun edit(id: Long, note: String) = dao.editBookmark(id, note)
    suspend fun delete(id: Long) = dao.deleteBookmark(id)

    suspend fun jump(row: UserBookmarkEntity): Boolean {
        val identity = row.identity() ?: return false
        return player.selectAsset {
            resolver.playable(identity)?.let(row::playIntent)
        }
    }
}

internal suspend fun ContentIdentityResolver.playable(id: ContentIdentity): QueuePlayable? =
    when (val result = resolvePlayable(id)) {
        is PlayableResolution.Saved -> QueuePlayable.Saved(result.track)
        is PlayableResolution.Remote -> QueuePlayable.Remote(result.item)
        is PlayableResolution.Offline -> offlineTarget(id, result.uri)
        PlayableResolution.Unavailable -> null
    }
