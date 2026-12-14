package com.nanahoshi.audioplayer.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.db.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

class PortableBackupRepository(
    context: Context,
    private val db: AppDatabase,
    private val contentResolver: ContentIdentityResolver,
) {
    private val streams = context.applicationContext.contentResolver
    private val lists get() = db.playlists()
    private val history get() = db.history()

    private suspend fun identities(tracks: List<TrackEntity>): Map<Long, ContentIdentity> {
        val resolved = contentResolver.resolveTracks(tracks).toMutableMap()
        val ja = tracks.filter { it.source == TrackSource.JAPANESE_ASMR }.mapTo(hashSetOf()) { it.id }
        if (ja.isNotEmpty()) {
            for ((id, entries) in lists.portableJaIdentities().groupBy { it.trackId }) {
                if (id !in ja) continue
                resolved.remove(id)
                entries.singleOrNull()?.let {
                    resolved[id] = ContentIdentity(it.contentKey, it.workKey, TrackSource.JAPANESE_ASMR)
                }
            }
        }
        return resolved
    }

    suspend fun exportJson(includePrivacyHistory: Boolean = false): String = withContext(Dispatchers.IO) {
        val bundle = db.withTransaction {
            val editable = lists.editablePlaylists()
            val entries = editable.associateWith { lists.items(it.id) }
            val ids = entries.values.flatten().mapTo(hashSetOf()) { it.trackId }
            val tracks = lists.portableTracks().filter { it.id in ids }
            val identities = identities(tracks)
            val titles = tracks.associate { it.id to it.title }
            PortableBackupBundle(
                exportedAtMs = System.currentTimeMillis(),
                includesPrivacyHistory = includePrivacyHistory,
                playlists = entries.map { (list, items) ->
                    PortablePlaylist(list.name, list.createdAt, list.updatedAt, items.mapNotNull { item ->
                        identities[item.trackId]?.let {
                            PortablePlaylistItem(it.contentKey, it.workKey, it.source.name, titles.getValue(item.trackId))
                        }
                    })
                },
                listeningProgress = history.allProgress().map { it.portable() },
                workPrefs = history.allWorkPrefs().map { it.portable() },
                subtitleOffsets = history.allOffsets().map { it.portable() },
                bookmarks = history.allBookmarks().map { it.portable() },
                collections = history.allCollections().map { it.portable() },
                hiddenEntries = history.allHiddenEntries().map { it.portable() },
                recentPlayback = if (includePrivacyHistory) history.allRecent().map { it.portable() } else emptyList(),
                searchHistory = if (includePrivacyHistory) history.allSearchHistory().map { it.portable() } else emptyList(),
            )
        }
        encodePortableBackup(bundle)
    }

    fun inspectJson(rawJson: String) = decodePortableBackup(rawJson).preview()

    suspend fun exportToUri(uri: Uri, includePrivacyHistory: Boolean): PortableBackupPreview = withContext(Dispatchers.IO) {
        val json = exportJson(includePrivacyHistory)
        val preview = inspectJson(json)
        val stream = streams.openOutputStream(uri, "wt") ?: backupError(R.string.backup_error_invalid_format)
        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        preview
    }

    suspend fun readFromUri(uri: Uri): String = withContext(Dispatchers.IO) {
        streams.openInputStream(uri)?.use(::readPortableStream) ?: backupError(R.string.backup_error_invalid_format)
    }

    suspend fun importJson(rawJson: String, importPrivacyHistory: Boolean): PortableImportSummary =
        withContext(Dispatchers.IO) {
            val bundle = decodePortableBackup(rawJson)
            importBundle(bundle, importPrivacyHistory)
        }

    suspend fun readAndInspectUri(uri: Uri): PreparedPortableImport = withContext(Dispatchers.IO) {
        streams.openInputStream(uri)?.use(::preparePortableImport) ?: backupError(R.string.backup_error_invalid_format)
    }

    /** Import the validated snapshot returned by readAndInspectUri or decodePortableBackup. */
    suspend fun importBundle(bundle: PortableBackupBundle, importPrivacyHistory: Boolean): PortableImportSummary =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                // savedTrack uses SELECT * (including localUri); instead index the same identities
                // from redacted rows, accepting only an unambiguous match.
                val tracks = lists.portableTracks()
                val index = identities(tracks).entries.groupBy { it.value.contentKey }
                fun savedTrack(content: String, work: String, source: String): Long? {
                    val identity = ContentIdentity(content, work, TrackSource.valueOf(source))
                    index[content]?.let { rows -> return rows.singleOrNull { it.value == identity }?.key }
                    if (identity.source != TrackSource.DLSITE && identity.source != TrackSource.ASMR) return null
                    val code = work.substringAfterLast(':')
                    val legacy = content.replaceFirst(":$code:", ":${WorkIds.canonical(code)}:")
                    return index[legacy]?.singleOrNull { identity.acceptsLegacy(it.value) }?.key
                }
                val progress = bundle.listeningProgress.count { p ->
                    val old = history.progress(p.contentKey)
                    if (!p.beats(old?.portable())) return@count false
                    history.saveProgress(ListeningProgressEntity(
                        p.contentKey, p.workKey, savedTrack(p.contentKey, p.workKey, p.source) ?: old?.trackId,
                        p.positionMs, p.durationMs, p.completed, p.lastPlayedAtMs, p.titleSnapshot,
                        p.subtitleSnapshot, p.artworkUrlSnapshot, p.source,
                    ))
                    true
                }
                val prefs = bundle.workPrefs.count { p ->
                    val old = history.workPref(p.workKey)
                    if (!p.updatedAtMs.newerThan(old?.updatedAtMs)) return@count false
                    history.saveWorkPref(WorkListeningPrefEntity(
                        workKey = p.workKey, lastContentKey = p.lastContentKey,
                        lastFolderId = old?.lastFolderId?.takeIf { p.lastContentKey != null && p.lastContentKey == old.lastContentKey },
                        lastTrackId = old?.lastTrackId?.takeIf { p.lastContentKey != null && p.lastContentKey == old.lastContentKey },
                        defaultFolderId = old?.defaultFolderId?.takeIf {
                            p.defaultFolderKey != null && p.defaultFolderKey == old.defaultFolderKey
                        },
                        defaultFolderKey = p.defaultFolderKey, playbackSpeed = p.playbackSpeed, updatedAtMs = p.updatedAtMs,
                    ))
                    true
                }
                val offsets = bundle.subtitleOffsets.count { o ->
                    if (!o.updatedAtMs.newerThan(history.offset(o.contentKey, o.subtitleSourceKey)?.updatedAtMs)) return@count false
                    history.saveOffset(SubtitleOffsetPrefEntity(o.contentKey, o.subtitleSourceKey, o.offsetMs, o.updatedAtMs))
                    true
                }
                val seen = history.allBookmarks().mapTo(hashSetOf()) { it.portable().dedupKey() }
                val bookmarks = bundle.bookmarks.count { b ->
                    if (!seen.add(b.dedupKey())) return@count false
                    history.addBookmark(UserBookmarkEntity(
                        contentKey = b.contentKey, workKey = b.workKey, positionMs = b.positionMs,
                        endPositionMs = b.endPositionMs, note = b.note, subtitleExcerpt = b.subtitleExcerpt,
                        createdAtMs = b.createdAtMs,
                    ))
                    true
                }
                val members = history.allCollections().associateTo(hashMapOf()) {
                    Triple(it.collectionType, it.targetKey, it.targetKind) to it.addedAtMs
                }
                val collections = bundle.collections.count { c ->
                    val key = Triple(c.collectionType, c.targetKey, c.targetKind)
                    if (!c.addedAtMs.newerThan(members[key])) return@count false
                    history.saveCollection(SystemCollectionEntity(c.collectionType, c.targetKey, c.targetKind,
                        c.titleSnapshot, c.subtitleSnapshot, c.artworkUrlSnapshot, c.source, c.addedAtMs))
                    members[key] = c.addedAtMs
                    true
                }
                val hidden = history.allHiddenEntries().associateTo(hashMapOf()) {
                    Triple(it.workKey, it.targetKind, it.targetKey) to it.hiddenAtMs
                }
                val hiddenCount = bundle.hiddenEntries.count { h ->
                    val key = Triple(h.workKey, h.targetKind, h.targetKey)
                    if (!h.hiddenAtMs.newerThan(hidden[key])) return@count false
                    history.hide(HiddenWorkEntryEntity(h.workKey, h.targetKind, h.targetKey, h.hiddenAtMs))
                    hidden[key] = h.hiddenAtMs
                    true
                }
                var skipped = 0
                var added = 0
                val editable = lists.editablePlaylists().asReversed().associateBy { it.name }.toMutableMap()
                val playlists = bundle.playlists.count { p ->
                    val old = editable[p.name]
                    val resolved = p.items.map { savedTrack(it.contentKey, it.workKey, it.source) }
                    skipped += resolved.count { it == null }
                    val missing = missingPlaylistTracks(resolved, old?.let { lists.trackIds(it.id) }.orEmpty())
                    if (missing.isEmpty()) return@count false
                    val list = old ?: PlaylistEntity(name = p.name, createdAt = p.createdAt, updatedAt = p.updatedAt)
                    val id = old?.id ?: lists.insert(list)
                    var position = lists.maxPosition(id)
                    missing.forEach { lists.insertItem(PlaylistItemEntity(playlistId = id, trackId = it, position = ++position)) }
                    val updated = maxOf(p.updatedAt, list.updatedAt)
                    lists.touch(id, updated)
                    editable[p.name] = list.copy(id = id, updatedAt = updated)
                    added += missing.size
                    true
                }
                val privacy = importPrivacyHistory && bundle.includesPrivacyHistory
                val recent = if (!privacy) 0 else bundle.recentPlayback.count { r ->
                    if (!r.playedAtMs.newerThan(history.recentForWork(r.workKey)?.playedAtMs)) return@count false
                    history.saveRecent(RecentPlaybackEntity(r.workKey, r.contentKey, r.playedAtMs, r.titleSnapshot,
                        r.subtitleSnapshot, r.artworkUrlSnapshot, r.source))
                    true
                }
                val searches = if (!privacy) 0 else mergeSearches(bundle.searchHistory)
                PortableImportSummary(playlists, added, skipped, progress, bookmarks, offsets, prefs, collections,
                    hiddenCount, recent, searches)
            }
        }

    private suspend fun mergeSearches(rows: List<PortableSearchHistory>): Int {
        val times = history.allSearchHistory().associateTo(hashMapOf()) { (it.sourceScope to it.query) to it.searchedAtMs }
        return rows.count {
            val key = it.sourceScope to it.query
            if (!it.searchedAtMs.newerThan(times[key])) return@count false
            history.recordQuery(SearchHistoryEntity(sourceScope = it.sourceScope, query = it.query, searchedAtMs = it.searchedAtMs))
            times[key] = it.searchedAtMs
            true
        }
    }
}

internal fun preparePortableImport(input: InputStream): PreparedPortableImport {
    val bundle = decodePortableBackup(readPortableStream(input))
    return PreparedPortableImport(bundle, bundle.preview())
}

internal fun readPortableStream(input: InputStream): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer, 0, minOf(buffer.size, PORTABLE_BACKUP_MAX_BYTES + 1 - out.size()))
        if (n < 0) break
        if (out.size() + n > PORTABLE_BACKUP_MAX_BYTES) backupError(R.string.backup_error_file_too_large)
        out.write(buffer, 0, n)
    }
    return try {
        out.toByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        backupError(R.string.backup_error_invalid_format)
    }
}

private fun ListeningProgressEntity.portable() = PortableListeningProgress(
    contentKey,
    workKey,
    positionMs,
    durationMs,
    completed,
    lastPlayedAtMs,
    titleSnapshot,
    subtitleSnapshot,
    artworkUrlSnapshot,
    sourceKind,
)

private fun WorkListeningPrefEntity.portable() = PortableWorkPref(
    workKey,
    lastContentKey,
    defaultFolderKey,
    playbackSpeed,
    updatedAtMs,
)

private fun SubtitleOffsetPrefEntity.portable() = PortableSubtitleOffset(
    contentKey,
    subtitleSourceKey,
    offsetMs,
    updatedAtMs,
)

private fun UserBookmarkEntity.portable() = PortableBookmark(
    contentKey,
    workKey,
    positionMs,
    endPositionMs,
    note,
    subtitleExcerpt,
    createdAtMs,
)

private fun SystemCollectionEntity.portable() = PortableCollection(
    collectionType,
    targetKey,
    targetKind,
    titleSnapshot,
    subtitleSnapshot,
    artworkUrlSnapshot,
    sourceKind,
    addedAtMs,
)

private fun HiddenWorkEntryEntity.portable() = PortableHiddenEntry(
    workKey,
    targetKind,
    targetKey,
    hiddenAtMs,
)

private fun RecentPlaybackEntity.portable() = PortableRecentPlayback(
    workKey,
    contentKey,
    playedAtMs,
    titleSnapshot,
    subtitleSnapshot,
    artworkUrlSnapshot,
    sourceKind,
)

private fun SearchHistoryEntity.portable() = PortableSearchHistory(
    sourceScope,
    query,
    searchedAtMs,
)
