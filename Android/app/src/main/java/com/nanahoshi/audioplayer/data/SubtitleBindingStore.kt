package com.nanahoshi.audioplayer.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import com.nanahoshi.audioplayer.playback.SubtitleOffsetKey
import com.nanahoshi.audioplayer.playback.parseSubtitleDocument
import com.nanahoshi.audioplayer.playback.GeneratedState
import com.nanahoshi.audioplayer.playback.generatedState
import com.nanahoshi.audioplayer.playback.boundCues
import com.nanahoshi.audioplayer.playback.manualSourceKey
import com.nanahoshi.audioplayer.playback.subtitleQueueRow
import com.nanahoshi.audioplayer.data.db.SubtitleOffsetPrefEntity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleBindingEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleKind
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.japaneseasmr.jaIdentity
import com.nanahoshi.audioplayer.playback.SubtitleSource
import com.nanahoshi.audioplayer.playback.WorkSubtitleCandidate
import com.nanahoshi.audioplayer.playback.WorkSubtitleMatcher
import com.nanahoshi.audioplayer.playback.nearestSubtitleWorkRoot
import com.nanahoshi.audioplayer.playback.writeTextAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface BindExternalResult {
    data object Bound : BindExternalResult
    data object NeedsAppCopy : BindExternalResult
}

data class BatchExternalPair(val trackId: Long, val uri: Uri, val displayName: String)

class SubtitleBindingStore(
    private val context: Context,
    private val db: AppDatabase,
    private val subtitles: SubtitleSource,
) {
    val customSubtitleLock = Mutex()
    private val directory = File(context.filesDir, "custom-subtitles")
    private val grantJournal = File(context.filesDir, "subtitle-grants.journal")
    internal val activeStagingNames = ConcurrentHashMap.newKeySet<String>()
    private val dao get() = db.trackSubtitles()
    private val resolver get() = context.contentResolver

    suspend fun bindLibraryFile(trackId: Long, fileId: Long, displayName: String? = null) =
        replace(binding(trackId, TrackSubtitleKind.LIBRARY_FILE, fileId = fileId, displayName = displayName))

    suspend fun bindExternalUri(
        trackId: Long, uri: Uri, displayName: String, treeUri: Uri? = null,
    ): BindExternalResult = bindExternal(listOf(BatchExternalPair(trackId, uri, displayName)), treeUri, treeUri ?: uri)

    suspend fun batchBindExternalTree(pairs: List<BatchExternalPair>, treeUri: Uri): BindExternalResult =
        bindExternal(pairs, treeUri, treeUri)

    private suspend fun bindExternal(
        pairs: List<BatchExternalPair>, treeUri: Uri?, grant: Uri,
    ): BindExternalResult = withContext(Dispatchers.IO) {
        if (pairs.isEmpty()) return@withContext BindExternalResult.Bound
        val rows = pairs.map { pair ->
            val document = if (treeUri != null) documentInTree(treeUri, pair.uri) else pair.uri
            if (document?.scheme != "content") return@withContext BindExternalResult.NeedsAppCopy
            binding(
                pair.trackId, TrackSubtitleKind.EXTERNAL_URI, uri = document.toString(),
                treeUri = treeUri?.toString(), displayName = pair.displayName,
            )
        }
        customSubtitleLock.withLock {
            val grantKey = grant.toString()
            val wasPersisted = hasGrant(grant)
            if (!wasPersisted) {
                recordGrant(grantKey)
                try {
                    resolver.takePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    forgetGrant(grantKey)
                    return@withLock BindExternalResult.NeedsAppCopy
                } catch (_: IllegalArgumentException) {
                    forgetGrant(grantKey)
                    return@withLock BindExternalResult.NeedsAppCopy
                }
            }
            if (!hasGrant(grant)) {
                if (!wasPersisted) forgetGrant(grantKey)
                return@withLock BindExternalResult.NeedsAppCopy
            }
            withContext(NonCancellable) {
                try {
                    commit(rows)
                    recordGrant(grantKey)
                } catch (error: Exception) {
                    if (!wasPersisted) releaseIfUnused(grantKey)
                    throw error
                }
            }
            BindExternalResult.Bound
        }
    }

    suspend fun importAndBindCopy(trackId: Long, uri: Uri, displayName: String): Boolean = withContext(Dispatchers.IO) {
        if (!isSubtitleFile(displayName)) return@withContext false
        val staging = File(directory, ".staging")
        val filename = "${UUID.randomUUID()}.${fileExtension(displayName)}"
        val partial = File(staging, filename)
        val target = File(directory, filename)
        activeStagingNames.add(filename)
        try {
            if (!staging.mkdirs() && !staging.isDirectory) return@withContext false
            val input = resolver.openInputStream(uri) ?: return@withContext false
            input.use { source ->
                partial.outputStream().use { output -> copyExternalBytes(source, output, null) { _, _ -> } }
            }
            currentCoroutineContext().ensureActive()
            // 空文件无法作为字幕读取，按单个失败处理，不中断批量复制。
            if (partial.length() == 0L) return@withContext false
            customSubtitleLock.withLock {
                withContext(NonCancellable) {
                    if (!partial.renameTo(target)) return@withContext false
                    try {
                        commit(listOf(binding(trackId, TrackSubtitleKind.APP_FILE, uri = target.absolutePath, displayName = displayName)))
                        true
                    } catch (error: Exception) {
                        if (dao.countByAppPath(target.absolutePath) == 0) target.delete()
                        throw error
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            partial.delete()
            activeStagingNames.remove(filename)
        }
    }

    suspend fun bindGenerated(trackId: Long) = replace(binding(trackId, TrackSubtitleKind.GENERATED))

    internal suspend fun bindGeneratedIfOlder(trackId: Long, notNewerThan: Long?): Boolean = mutate {
        val existing = dao.getForTrack(trackId) ?: return@mutate false
        if (existing.kind == TrackSubtitleKind.GENERATED ||
            (notNewerThan != null && existing.updatedAt > notNewerThan)
        ) return@mutate false
        commit(listOf(binding(trackId, TrackSubtitleKind.GENERATED)))
        true
    }

    suspend fun bindNone(trackId: Long) = replace(binding(trackId, TrackSubtitleKind.NONE))

    suspend fun clearBinding(trackId: Long) = mutate {
        val previous = db.withTransaction {
            dao.getForTrack(trackId)?.also { dao.deleteForTrack(trackId) }
        }
        if (previous != null) {
            subtitles.invalidate()
            cleanupReplaced(previous)
        }
    }

    internal fun observePartBadges(folderId: Long) = kotlinx.coroutines.flow.combine(
        db.tracks().observeIn(folderId), subtitles.revision,
        db.invalidationTracker.createFlow("track_subtitles", "whisper_jobs", "subtitle_publications", "library_files"),
    ) { tracks, _, _ ->
        verifiedBadgeIds(tracks.filter { it.source == TrackSource.BILIBILI })
    }

    internal suspend fun verifiedBadgeIds(parts: List<TrackEntity>): Set<Long> =
        withContext(Dispatchers.IO) {
            val bindings = parts.chunked(500).flatMap { group ->
                dao.getForTracks(group.map { it.id })
            }.associateBy { it.trackId }
            parts.filter { track ->
                val row = bindings[track.id]
                when (row?.kind) {
                    TrackSubtitleKind.NONE -> false
                    TrackSubtitleKind.APP_FILE, TrackSubtitleKind.EXTERNAL_URI -> subtitles.boundCues(row).cues.isNotEmpty()
                    TrackSubtitleKind.LIBRARY_FILE -> row.fileId?.let { db.files().get(it) }
                        ?.let { localBadge(it) == LibrarySubtitleBadge.VERIFIED } == true
                    else -> {
                        val generated = subtitles.generatedState(subtitles.subtitleQueueRow(track))
                        if (generated is GeneratedState.Ready) return@filter generated.document.displayCues.isNotEmpty()
                        if (generated == GeneratedState.Corrupt && row == null) return@filter false
                        (track.bvid != null && track.cid != null &&
                            readBiliSubtitle(context.filesDir, track.bvid, track.cid)?.let { parseSubtitleDocument(it).isNotEmpty() } == true)
                    }
                }
            }.mapTo(mutableSetOf()) { it.id }
        }

    internal enum class LibrarySubtitleBadge { VERIFIED, REMOTE_UNVERIFIED, UNAVAILABLE }

    internal fun localBadge(file: LibraryFileEntity): LibrarySubtitleBadge {
        val verified = try {
            file.localUri?.let { readLocalTextFull(context, it) }?.let { parseSubtitleDocument(it).isNotEmpty() } == true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        return when {
            verified -> LibrarySubtitleBadge.VERIFIED
            file.remoteUrl.isNotBlank() -> LibrarySubtitleBadge.REMOTE_UNVERIFIED
            else -> LibrarySubtitleBadge.UNAVAILABLE
        }
    }

    private suspend fun offsetKey(row: TrackSubtitleBindingEntity): SubtitleOffsetKey? {
        val item = db.tracks().getById(row.trackId)?.let { subtitles.subtitleQueueRow(it) } ?: return null
        val key = ContentIdentity.resolve(item)?.contentKey ?: return null
        val source = if (row.kind == TrackSubtitleKind.GENERATED) {
            subtitles.generatedFingerprint(item)?.let { "generated:$it" }
        } else subtitles.manualSourceKey(row)
        return source?.let { SubtitleOffsetKey(key, it, row.trackId, row.id, row.updatedAt) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observeBinding(
        trackId: Long, activeKeys: Flow<SubtitleOffsetKey?> = flowOf(null),
    ) = combine(
        db.invalidationTracker.createFlow("track_subtitles", "tracks", "folders", "whisper_jobs", "library_files"),
        activeKeys,
    ) { _, active ->
        val row = dao.getForTrack(trackId)
        val effective = active?.takeIf { key ->
            key.trackId == trackId && row != null && key.bindingId == row.id && key.bindingVersion == row.updatedAt &&
                db.tracks().getById(trackId)?.let { ContentIdentity.resolve(subtitles.subtitleQueueRow(it))?.contentKey } ==
                key.contentKey
        }
        row to (effective ?: row?.let { offsetKey(it) })
    }.flatMapLatest { (row, key) ->
        if (row == null || key == null) flowOf(row to null)
        else db.history().observeOffset(key.contentKey, key.subtitleSourceKey).map { offset ->
            val value = offset ?: row.offsetMs.takeUnless { key.automatic }
            row.copy(offsetMs = value?.takeUnless { it == 0L }) to key
        }
    }

    // Do not call load() here: the reader has already resolved the remote source.
    internal suspend fun persistOffset(
        key: SubtitleOffsetKey, offset: Long?, activeKey: () -> SubtitleOffsetKey? = { null },
    ): Boolean = db.withTransaction {
        key.trackId?.let { id ->
            val track = db.tracks().getById(id) ?: return@withTransaction false
            val item = subtitles.subtitleQueueRow(track)
            val row = dao.getForTrack(id)
            if (ContentIdentity.resolve(item)?.contentKey != key.contentKey ||
                row?.id != key.bindingId || row?.updatedAt != key.bindingVersion) return@withTransaction false
            when {
                row != null && row.kind != TrackSubtitleKind.GENERATED -> {
                    if (key.automatic || row.kind == TrackSubtitleKind.NONE ||
                        subtitles.manualSourceKey(row) != key.subtitleSourceKey) return@withTransaction false
                }
                else -> {
                    val ready = subtitles.generatedState(item) as? GeneratedState.Ready
                    if (key.automatic && ready != null) return@withTransaction false
                    if (!key.automatic && (ready == null || key.subtitleSourceKey != "generated:${ready.fingerprint}")) {
                        return@withTransaction false
                    }
                }
            }
        }
        val active = activeKey()
        if ((key.automatic || key.trackId == null || active?.trackId == key.trackId) && active != key) {
            return@withTransaction false
        }
        db.history().saveOffset(SubtitleOffsetPrefEntity(key.contentKey, key.subtitleSourceKey,
            offset ?: 0L, System.currentTimeMillis()))
        true
    }

    suspend fun setOffsetMs(trackId: Long, offsetMs: Long?) = mutate {
        val needsReload = db.withTransaction {
            val row = dao.getForTrack(trackId) ?: return@withTransaction false
            val now = System.currentTimeMillis()
            dao.upsert(row.copy(offsetMs = offsetMs, updatedAt = now))
            val key = offsetKey(row) ?: return@withTransaction true
            db.history().saveOffset(SubtitleOffsetPrefEntity(key.contentKey, key.subtitleSourceKey, offsetMs ?: 0L, now))
            false
        }
        if (needsReload) subtitles.invalidate()
    }

    suspend fun batchBindLibraryFiles(pairs: List<Pair<Long, Long>>) = mutate {
        commit(pairs.map { (trackId, fileId) -> binding(trackId, TrackSubtitleKind.LIBRARY_FILE, fileId = fileId) })
    }

    suspend fun cleanupOrphans() = mutate {
        val canonicalPaths = dao.allAppPaths().map(::canonicalPath).toSet()
        directory.listFiles().orEmpty().filter { it.isFile && canonicalPath(it.path) !in canonicalPaths }
            .forEach { it.delete() }
        File(directory, ".staging").listFiles().orEmpty().filter { it.isFile && it.name !in activeStagingNames }
            .forEach { it.delete() }
        reconcileGrantJournal()
    }

    internal suspend fun cleanupDetached(rows: List<TrackSubtitleBindingEntity>) = mutate {
        rows.distinctBy { row ->
            row.kind to if (row.kind == TrackSubtitleKind.APP_FILE) row.uri?.let(::canonicalPath) else row.treeUri ?: row.uri
        }.forEach { cleanupReplaced(it) }
        subtitles.invalidate()
    }

    suspend fun listWorkSubtitleCandidates(track: TrackEntity): List<WorkSubtitleCandidate> = withContext(Dispatchers.IO) {
        val catalog = loadWorkSubtitleCatalog(db, track.folderId) ?: return@withContext emptyList()
        catalog.match(track, crossSourceFallback = true).candidates
    }

    suspend fun resolveWorkSubtitleTrackIds(rootFolderId: Long, source: TrackSource?): Set<Long> = withContext(Dispatchers.IO) {
        val catalog = loadWorkSubtitleCatalog(db, rootFolderId) ?: return@withContext emptySet()
        val tracks = catalog.tracks.filter { source == null || it.source == source }
        val bindings = tracks.map { it.id }.chunked(900).flatMap { dao.getForTracks(it) }.associateBy { it.trackId }
        val manualFiles = bindings.values.mapNotNull { it.fileId }.distinct().chunked(900)
            .flatMap { db.files().getByIds(it) }.associateBy { it.id }
        // 与 SubtitleSource 一致：trackId 为空的历史任务按本地路径、远端地址或 JA 音轨身份归属。
        val generatedJobs = db.whisper().done().filter {
            it.fingerprint.isNotBlank() && subtitles.hasGeneratedFile(it.fingerprint)
        }
        val generatedTrackIds = generatedJobs.mapNotNull { it.trackId }.toSet()
        val unattached = generatedJobs.filter { it.trackId == null }
        val generatedPaths = unattached.mapNotNull { it.localPath?.takeIf { path -> path.isNotBlank() } }.toSet()
        val generatedUrls = unattached.mapNotNull { it.awaitRemoteUrl?.takeIf { url -> url.isNotBlank() } }.toSet()
        val jaIdentities = tracks.filter { it.source == TrackSource.JAPANESE_ASMR }
            .mapNotNull { track -> db.japaneseAsmr().mediaForTrack(track.id)?.let { track.id to jaIdentity(it.postId, it.mediaKey) } }
            .toMap()
        val grants = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
        tracks.filterTo(mutableListOf()) { track ->
            val row = bindings[track.id]
            when (row?.kind) {
                TrackSubtitleKind.NONE -> false
                TrackSubtitleKind.APP_FILE -> row.uri?.let { File(it).isFile } == true
                TrackSubtitleKind.EXTERNAL_URI -> (row.treeUri ?: row.uri) in grants
                TrackSubtitleKind.LIBRARY_FILE -> row.fileId?.let { manualFiles[it] }?.let { librarySubtitleReadable(it, catalog.jaFileIds) } == true
                else -> track.id in generatedTrackIds ||
                    (track.localUri?.let { it in generatedPaths } == true) ||
                    (track.remoteUrl?.let { it in generatedUrls } == true) ||
                    (jaIdentities[track.id]?.let { it in generatedUrls } == true) ||
                    WorkSubtitleMatcher.automaticCandidates(
                        catalog.match(track, subtitles.allowsCrossSourceFallback()), track, catalog.folders,
                    ).isNotEmpty()
            }
        }.mapTo(mutableSetOf()) { it.id }
    }

    /** 字幕文件必须仍能读取：本地文件存在，或至少有可下载的远端来源；不再把失效的本地关联算作可用。 */
    private fun librarySubtitleReadable(file: LibraryFileEntity, jaFileIds: Set<Long>): Boolean {
        val local = file.localUri
        if (!local.isNullOrBlank()) {
            val readable = when {
                local.startsWith("/") -> File(local).let { it.isFile && it.canRead() && it.length() > 0 }
                local.startsWith("file:") -> Uri.parse(local).path?.let { File(it) }?.let { it.isFile && it.canRead() && it.length() > 0 } == true
                local.startsWith("content:") -> runCatching {
                    resolver.openInputStream(Uri.parse(local))?.use { it.read() >= 0 } == true
                }.getOrDefault(false)
                else -> false
            }
            if (readable) return true
        }
        if (file.remoteUrl.isBlank()) return false
        return resolveLibraryFileSource(file, jaFileIds).let { it == TrackSource.ASMR || it == TrackSource.DLSITE }
    }

    private suspend fun replace(row: TrackSubtitleBindingEntity) = mutate { commit(listOf(row)) }

    private suspend fun <T> mutate(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        customSubtitleLock.withLock { withContext(NonCancellable) { block() } }
    }

    /** Caller holds customSubtitleLock. */
    internal suspend fun commit(rows: List<TrackSubtitleBindingEntity>) {
        if (rows.isEmpty()) return
        val previous = db.withTransaction {
            rows.distinctBy { it.trackId }.also { require(it.size == rows.size) }.mapNotNull { row ->
                val old = dao.getForTrack(row.trackId)
                dao.upsert(row.copy(
                    id = old?.id ?: 0L,
                    // 重新绑定同一字幕时保留用户微调的时间轴；换目标则照旧清零。
                    offsetMs = row.offsetMs ?: old?.takeIf { sameTarget(it, row) }?.offsetMs,
                ))
                old
            }
        }
        subtitles.invalidate()
        previous.forEach { cleanupReplaced(it) }
    }

    private fun sameTarget(old: TrackSubtitleBindingEntity, row: TrackSubtitleBindingEntity): Boolean =
        old.kind == row.kind && when (row.kind) {
            TrackSubtitleKind.LIBRARY_FILE -> old.fileId == row.fileId
            TrackSubtitleKind.EXTERNAL_URI -> old.uri == row.uri && old.treeUri == row.treeUri
            TrackSubtitleKind.GENERATED -> true
            else -> false
        }

    private suspend fun cleanupReplaced(row: TrackSubtitleBindingEntity) {
        when (row.kind) {
            TrackSubtitleKind.APP_FILE -> row.uri?.let { path ->
                val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return
                if (file.parentFile != directory.canonicalFile || dao.countByAppPath(path) != 0) return
                if (path != file.path && dao.countByAppPath(file.path) != 0) return
                if (dao.allAppPaths().none { canonicalPath(it) == file.path }) file.delete()
            }
            TrackSubtitleKind.EXTERNAL_URI -> (row.treeUri ?: row.uri)?.let { releaseIfUnused(it) }
        }
    }

    private suspend fun releaseIfUnused(uri: String) {
        if (dao.countByUri(uri) != 0 || db.tracks().usesLocalGrant(uri) || db.files().usesLocalGrant(uri)) return
        if (releasePersistedGrant(uri)) forgetGrant(uri)
    }

    private suspend fun reconcileGrantJournal() {
        val journal = readGrantJournal()
        if (journal.isEmpty()) return
        val persisted = resolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
        val remaining = linkedSetOf<String>()
        for (uri in journal) {
            if (dao.countByUri(uri) > 0 || db.tracks().usesLocalGrant(uri) || db.files().usesLocalGrant(uri)) {
                if (uri in persisted || dao.countByUri(uri) > 0) remaining += uri
            } else if (uri in persisted) {
                if (!releasePersistedGrant(uri)) remaining += uri
            }
        }
        if (remaining != journal) writeGrantJournal(remaining)
    }

    private fun releasePersistedGrant(uri: String): Boolean = try {
        resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (_: SecurityException) {
        // The provider can revoke a grant before the user clears the binding.
        true
    } catch (_: IllegalArgumentException) {
        // 非法或已失效的 URI 不应阻止解绑。
        true
    }

    private fun readGrantJournal(): LinkedHashSet<String> {
        if (!grantJournal.isFile) return linkedSetOf()
        return runCatching {
            grantJournal.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toCollection(linkedSetOf())
        }.getOrElse { linkedSetOf() }
    }

    private fun writeGrantJournal(uris: Set<String>) {
        if (uris.isEmpty()) {
            grantJournal.delete()
            return
        }
        runCatching { grantJournal.writeTextAtomically(uris.joinToString("\n")) }
    }

    private fun recordGrant(uri: String) {
        val current = readGrantJournal()
        if (current.add(uri)) writeGrantJournal(current)
    }

    private fun forgetGrant(uri: String) {
        val current = readGrantJournal()
        if (current.remove(uri)) writeGrantJournal(current)
    }

    private fun hasGrant(uri: Uri) =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun documentInTree(tree: Uri, document: Uri): Uri? {
        if (tree.authority != document.authority || !DocumentsContract.isTreeUri(tree)) return null
        return try {
            if (DocumentsContract.isTreeUri(document) &&
                DocumentsContract.getTreeDocumentId(document) != DocumentsContract.getTreeDocumentId(tree)
            ) return null
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(document))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun binding(
        trackId: Long, kind: String, fileId: Long? = null, uri: String? = null,
        treeUri: String? = null, displayName: String? = null,
    ) = TrackSubtitleBindingEntity(
        trackId = trackId, kind = kind, fileId = fileId, uri = uri,
        treeUri = treeUri, displayName = displayName, updatedAt = System.currentTimeMillis(),
    )
}

internal class WorkSubtitleCatalog(
    val folders: Map<Long, FolderEntity>,
    val tracks: List<TrackEntity>,
    val files: List<LibraryFileEntity>,
    val jaFileIds: Set<Long>,
    private val activeDlsiteFileIds: Set<Long>?,
) {
    private val tracksByFolder = tracks.groupBy { it.folderId }

    fun match(track: TrackEntity, crossSourceFallback: Boolean) = WorkSubtitleMatcher.match(
        track, folders, files, jaFileIds, activeDlsiteFileIds, crossSourceFallback,
        tracksByFolder[track.folderId].orEmpty(),
    )
}

internal suspend fun loadWorkSubtitleCatalog(db: AppDatabase, folderId: Long?): WorkSubtitleCatalog? {
    folderId ?: return null
    val folders = db.folders().all().associateBy { it.id }
    val root = nearestSubtitleWorkRoot(folderId, folders)
    val ids = if (root == null) listOf(folderId) else folders.keys.filter {
        nearestSubtitleWorkRoot(it, folders)?.id == root.id
    }
    val rj = root?.asmrSourceId?.takeIf { it.isNotBlank() }?.let(DlsiteClient::canonicalWorkno)
    val entries = rj?.let { db.dlsiteOriginals().entries(it) }.orEmpty()
    val activeEntries = entries.takeIf { it.isNotEmpty() }
    val activeDlsiteTrackIds = activeEntries?.mapNotNull { it.trackId }?.toSet()
    val activeDlsiteFileIds = activeEntries?.mapNotNull { it.fileId }?.toSet()
    val jaFileIds = rj?.let { db.jaDownloads().entries(it).mapNotNull { entry -> entry.fileId }.toSet() }.orEmpty()
    return WorkSubtitleCatalog(
        folders,
        ids.chunked(900).flatMap { db.tracks().inFolders(it) }.filter {
            it.source != TrackSource.DLSITE || activeDlsiteTrackIds?.contains(it.id) != false
        },
        ids.chunked(900).flatMap { db.files().inFolders(it) }.filter {
            isSubtitleFile(it.name) && (resolveLibraryFileSource(it, jaFileIds) != TrackSource.DLSITE ||
                activeDlsiteFileIds?.contains(it.id) != false)
        },
        jaFileIds,
        activeDlsiteFileIds,
    )
}
