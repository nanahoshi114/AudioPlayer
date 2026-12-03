package com.nanahoshi.audioplayer.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.sync.withLock
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TranslationJobEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.japaneseasmr.jaSplitChapterIdentity
import com.nanahoshi.audioplayer.playback.SubtitleLanguageDelete
import com.nanahoshi.audioplayer.playback.SubtitleLanguageDeleteResult
import com.nanahoshi.audioplayer.playback.SubtitleSource
import com.nanahoshi.audioplayer.playback.translationOverlayName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

enum class StoredKind {
    AUDIO,
    GENERATED,
    SUBTITLE,
}

data class StoredItem(
    val path: String,
    val name: String,
    val kind: StoredKind,
    val workTitle: String?,
    val workCode: String?,
    val sourceId: String?,
    val trackId: Long?,
    val remoteUrl: String?,
    val audioPath: String?,
    val queueItemId: Long? = null,
    val translationOverlay: Boolean = false,
    val bytes: Long = 0,
    val source: TrackSource? = null,
    val workKey: String? = null,
    val fileKey: String? = null,
)

class StoredCatalog(
    context: Context,
    private val db: AppDatabase,
    private val subtitles: SubtitleSource,
    private val bindings: SubtitleBindingStore? = null,
) {
    private val appContext = context.applicationContext
    private val filesDir = appContext.filesDir
    private val asmrRoot = File(filesDir, "asmr")
    private val dlsiteRoot = File(filesDir, "dlsite")
    private val biliRoot = File(filesDir, "bilibili")
    private val jaRoot = File(filesDir, "japaneseasmr")
    private val jaWorkRoot = File(filesDir, "japaneseasmr-downloads")
    private val jaSplitRoot = jaSplitRoot(filesDir)
    private val customSubtitleRoot = File(filesDir, "custom-subtitles")

    suspend fun list(): List<StoredItem> = withContext(Dispatchers.IO) {
        val asmr = asmrRoot.canonicalFile
        val dlsite = dlsiteRoot.canonicalFile
        val bili = biliRoot.canonicalFile
        val folders = db.folders().all()
        val byId = folders.associateBy { it.id }
        val bySource = HashMap<String, FolderEntity>()
        val byWorkId = HashMap<Long, FolderEntity>()
        for (folder in folders) {
            val source = folder.asmrSourceId?.trim()?.takeIf { it.isNotEmpty() }
            if (source != null) {
                bySource.putIfAbsent(source, folder)
                bySource.putIfAbsent(source.lowercase(), folder)
                val canonical = DlsiteClient.canonicalWorkno(source)
                bySource.putIfAbsent(canonical, folder)
                bySource.putIfAbsent(canonical.lowercase(), folder)
            }
            val workId = folder.asmrWorkId
            if (workId != null && (source != null || byWorkId[workId] == null)) {
                byWorkId[workId] = folder
            }
        }
        val audios = LinkedHashMap<String, AudioRef>()
        val jaAudios = LinkedHashMap<String, Pair<String, String>>()
        val looseSubtitles = mutableListOf<ListedSubtitle>()
        for (track in db.tracks().onlineWithLocal()) {
            val stored = track.localUri ?: continue
            val file = File(stored)
            if (!file.isFile || !inside(file, asmr, dlsite, bili) || under(file, jaSplitRoot.canonicalFile)) continue
            val ja = if (track.source == TrackSource.JAPANESE_ASMR) db.japaneseAsmr().mediaForTrack(track.id) else null
            if (ja != null) jaAudios[file.canonicalPath] = ja.postId to ja.mediaKey
            rememberFile(
                file,
                stored,
                track.id,
                ja?.let { com.nanahoshi.audioplayer.japaneseasmr.jaIdentity(it.postId, it.mediaKey) } ?: track.remoteUrl,
                null,
                workFolder(track.folderId, byId),
                file.name,
                null,
                audios,
                looseSubtitles,
                asmr,
                dlsite,
                bili,
                bySource,
                byWorkId,
            )
        }
        for (track in db.tracks().biliWithLocal()) {
            val stored = track.localUri ?: continue
            val file = File(stored)
            if (!file.isFile || !inside(file, asmr, dlsite, bili) || under(file, jaSplitRoot.canonicalFile)) continue
            rememberFile(
                file,
                stored,
                track.id,
                track.remoteUrl,
                track.bvid,
                null,
                track.title.ifBlank { file.name },
                track.artist,
                audios,
                looseSubtitles,
                asmr,
                dlsite,
                bili,
                bySource,
                byWorkId,
            )
        }
        for (row in db.downloads().finished()) {
            val stored = row.localPath ?: continue
            val file = File(stored)
            if (!file.isFile || !inside(file, asmr, dlsite, bili) || under(file, jaSplitRoot.canonicalFile)) continue
            val post = if (row.source == TrackSource.JAPANESE_ASMR.name) row.workKey?.let { db.japaneseAsmr().post(it) } else null
            val jaKey = row.fileKey.takeIf { post != null }
            if (jaKey != null && post != null) jaAudios[file.canonicalPath] = post.postId to jaKey
            val code = post?.rj ?: realCode(row.workKey)
            val biliFile = under(file, bili)
            rememberFile(
                file,
                stored,
                row.trackId.takeIf { it > 0L },
                if (post != null && jaKey != null) com.nanahoshi.audioplayer.japaneseasmr.jaIdentity(post.postId, jaKey) else row.remoteUrl,
                code,
                if (biliFile) null else code?.let { lookupSource(it, bySource) },
                if (biliFile) row.title.ifBlank { file.name } else file.name,
                null,
                audios,
                looseSubtitles,
                asmr,
                dlsite,
                bili,
                bySource,
                byWorkId,
            )
        }
        for (entry in db.dlsiteOriginals().allEntries()) {
            if (entry.kind != "AUDIO" && (entry.kind != "TEXT" || !isSubtitleFile(entry.relativePath))) continue
            val file = File(entry.localPath)
            if (!file.isFile || !inside(file, asmr, dlsite, bili) || under(file, jaSplitRoot.canonicalFile)) continue
            rememberFile(file, entry.localPath, entry.trackId?.takeIf { db.tracks().getById(it) != null },
                null, entry.workno, lookupSource(entry.workno, bySource), file.name, null,
                audios, looseSubtitles, asmr, dlsite, bili, bySource, byWorkId)
        }
        for (entry in db.jaDownloads().storedEntries()) {
            if (entry.kind != "AUDIO" && (entry.kind != "FILE" || !isSubtitleFile(entry.relativePath))) continue
            val path = entry.localPath ?: continue
            val file = File(path)
            if (!file.isFile || !under(file, jaWorkRoot.canonicalFile)) continue
            val trackId = entry.trackId?.takeIf { id -> db.tracks().getById(id)?.localUri == path }
            val remote = jaWorkFileIdentity(entry.rj, entry.relativePath)
            rememberFile(file, path, trackId, remote, entry.rj, lookupSource(entry.rj, bySource), file.name, null,
                audios, looseSubtitles, asmr, dlsite, bili, bySource, byWorkId)
            if (entry.kind == "AUDIO") jaAudios[file.canonicalPath] = entry.postId to entry.relativePath
        }
        for (entry in db.jaChapterSplits().storedEntries()) {
            val file = jaPublishedSplitFile(filesDir, entry.localPath)?.takeIf { it.isFile && it.length() > 0 } ?: continue
            val identity = jaSplitChapterIdentity(entry.rj, entry.sourceKey, entry.contentVersion)
            val track = entry.trackId?.let { db.tracks().getById(it) }
                ?.takeIf { it.remoteUrl == identity && filesTouch(it.localUri, file) }
            rememberFile(file, file.path, track?.id, identity, entry.rj,
                workFolder(track?.folderId, byId) ?: lookupSource(entry.rj, bySource), file.name, track?.artist,
                audios, looseSubtitles, asmr, dlsite, bili, bySource, byWorkId)
            jaAudios[file.path] = entry.postId to entry.sourceKey
        }
        val jobs = db.whisper().done().map {
            ListedJob(it.id, it.fingerprint, it.trackId, it.localPath, it.awaitRemoteUrl, it.title)
        }
        val scannedWorks = mutableSetOf<String>()
        val listedAudios = audios.values.map { audio ->
            if (under(audio.file, bili)) {
                ListedAudio(
                    file = audio.file,
                    storedPath = audio.storedPath,
                    trackId = audio.trackId,
                    remoteUrl = audio.remoteUrl,
                    workTitle = audio.artist?.takeIf { it.isNotBlank() },
                    workCode = realCode(audio.workKey) ?: biliFolderKey(audio.file, bili),
                    sourceId = null,
                    name = audio.displayName.ifBlank { audio.file.name },
                )
            } else {
                val work = describe(audio, asmr, dlsite, bili, bySource, byWorkId)
                ListedAudio(
                    file = audio.file,
                    storedPath = audio.storedPath,
                    trackId = audio.trackId,
                    remoteUrl = audio.remoteUrl,
                    workTitle = work.title,
                    workCode = work.code,
                    sourceId = work.sourceId,
                    name = audio.file.name,
                )
            }
        }
        val youtubeAudios = LinkedHashMap<String, ListedAudio>()
        val youtubeRoot = File(filesDir, "youtube").canonicalFile
        for (track in db.tracks().youtubeWithLocal()) {
            val file = track.localUri?.let(::File) ?: continue
            if (!file.isFile || !under(file, youtubeRoot)) continue
            youtubeAudios[file.canonicalPath] = ListedAudio(file, file.path, track.id, track.remoteUrl,
                track.artist, track.youtubeVideoId, null, sanitizeEntryName(track.title) + ".m4a")
        }
        for (job in db.downloads().finished().filter { it.source == TrackSource.YOUTUBE.name }) {
            val file = job.localPath?.let(::File) ?: continue
            if (!file.isFile || !under(file, youtubeRoot)) continue
            youtubeAudios.putIfAbsent(file.canonicalPath, ListedAudio(file, file.path, job.trackId.takeIf { it > 0L },
                job.remoteUrl, null, job.workKey, null, sanitizeEntryName(job.title) + ".m4a"))
        }
        val built = buildStoredItems(listedAudios + youtubeAudios.values, jobs, ::cueFile, looseSubtitles) { audio ->
            val folder = downloadWorkDirectory(audio.file, asmr, dlsite, bili, jaRoot, jaWorkRoot)
            if (under(audio.file, jaWorkRoot.canonicalFile) || under(audio.file, jaSplitRoot.canonicalFile)) {
                // 已发布字幕已从清单加入列表。
                emptyList()
            } else if (folder == null) {
                audio.file.parentFile?.listFiles().orEmpty().filter { it.isFile && isSubtitleFile(it.name) }
            } else {
                val key = runCatching { folder.canonicalPath }.getOrDefault(folder.absolutePath)
                if (scannedWorks.add(key)) {
                    val skipDir = if (under(folder, dlsite)) File(folder, "original").canonicalFile else null
                    subtitleFilesIn(folder, skipDir)
                } else emptyList()
            }
        }
        val seen = built.map { canonicalPath(it.path) }.toSet()
        val overlayFiles = cueFiles(File(filesDir, "subtitles"), overlay = true)
        // 没有覆盖文件时不读翻译任务表；有也只取可能写出覆盖的状态，失败历史不参与命名。
        val translationJobs = if (overlayFiles.isEmpty()) emptyList() else db.translations().overlayCandidates()
        val customBindings = appSubtitleBindingsByPath(db, filesDir)
        val trackIds = (jobs.mapNotNull { it.trackId } + translationJobs.mapNotNull { it.trackId } +
            customBindings.values.flatten().map { it.trackId }).filter { it > 0L }.distinct()
        val tracksById = trackIds.chunked(500).flatMap { db.tracks().getByIds(it) }.associateBy { it.id }
        fun subtitleItem(
            file: File,
            trackId: Long?,
            title: String?,
            remoteUrl: String?,
            audioPath: String? = null,
            queueItemId: Long? = null,
            translationOverlay: Boolean = false,
        ): StoredItem {
            val track = trackId?.let { tracksById[it] }
            val folder = track?.let { workFolder(it.folderId, byId) }
            val code = realCode(folder?.asmrSourceId)
            val audioName = when {
                track != null -> audioDisplayName(track)
                !title.isNullOrBlank() -> title
                else -> file.name
            }
            return StoredItem(
                path = file.absolutePath,
                name = generatedSubtitleName(audioName),
                kind = StoredKind.GENERATED,
                workTitle = folder?.name?.takeIf { it.isNotBlank() },
                workCode = code,
                sourceId = code,
                trackId = track?.id ?: trackId,
                remoteUrl = remoteUrl ?: track?.remoteUrl,
                audioPath = audioPath ?: track?.localUri,
                queueItemId = queueItemId,
                translationOverlay = translationOverlay,
                bytes = file.length(),
            )
        }
        val extra = remainingGeneratedItems(cueFiles(File(filesDir, "subtitles"), overlay = false), seen, jobs) { file, job ->
            subtitleItem(file, job?.trackId, job?.title, job?.remoteUrl, job?.localPath)
        }
        val overlays = remainingOverlayItems(
            overlayFiles,
            seen + extra.map { canonicalPath(it.path) },
            translationJobs,
        ) { file, job ->
            subtitleItem(file, job?.trackId, job?.title, job?.remoteUrl, queueItemId = job?.queueItemId, translationOverlay = true)
        }
        val identified = built.map { item ->
            val ja = jaAudios[canonicalPath(item.path)]
            if (ja == null || item.kind != StoredKind.AUDIO) item else item.copy(
                source = TrackSource.JAPANESE_ASMR, workKey = ja.first, fileKey = ja.second,
            )
        }
        val listedPaths = seen + extra.map { canonicalPath(it.path) } + overlays.map { canonicalPath(it.path) }
        val custom = customSubtitleRoot.listFiles().orEmpty().mapNotNull { candidate ->
            val file = customSubtitleFile(filesDir, candidate.absolutePath)?.takeIf { it.isFile && it.path !in listedPaths }
                ?: return@mapNotNull null
            val binding = customBindings[file.path]?.firstOrNull()
            val track = binding?.let { tracksById[it.trackId] }
            val folder = track?.let { workFolder(it.folderId, byId) }
            val code = realCode(folder?.asmrSourceId)
            StoredItem(
                path = file.absolutePath,
                name = binding?.displayName?.takeIf { it.isNotBlank() } ?: file.name,
                kind = StoredKind.SUBTITLE,
                workTitle = folder?.name?.takeIf { it.isNotBlank() },
                workCode = code,
                sourceId = code,
                trackId = track?.id,
                remoteUrl = null,
                audioPath = null,
                bytes = file.length(),
            )
        }.distinctBy { it.path }
        storedSort(identified + extra + overlays + custom)
    }

    /** 选中项里带有生成字幕的音频数量；删除前据此决定要不要询问是否一并删除字幕。 */
    suspend fun generatedSubtitleCount(items: List<StoredItem>): Int = withContext(Dispatchers.IO) {
        items.filter { it.kind == StoredKind.AUDIO }
            .count { subtitles.hasGenerated(it.trackId, it.path, it.remoteUrl) }
    }

    suspend fun delete(items: List<StoredItem>, deleteSubtitles: Boolean) = withContext(Dispatchers.IO) {
        val audios = items.filter { it.kind == StoredKind.AUDIO }
        val rest = items.filter { it.kind != StoredKind.AUDIO }
        for (item in rest) deleteOne(item, deleteSubtitles)
        for (item in audios) deleteOne(item, deleteSubtitles)
    }

    suspend fun deleteGeneratedLanguage(
        item: StoredItem,
        target: SubtitleLanguageDelete,
    ): SubtitleLanguageDeleteResult = withContext(Dispatchers.IO) {
        if (item.kind != StoredKind.GENERATED || item.translationOverlay) {
            return@withContext SubtitleLanguageDeleteResult.NOT_APPLICABLE
        }
        val file = File(item.path)
        if (!item.path.startsWith("/") || !owned(file)) {
            return@withContext SubtitleLanguageDeleteResult.NOT_APPLICABLE
        }
        val fingerprint = file.nameWithoutExtension
        if (fingerprint.isBlank() || !file.name.endsWith(".json")) {
            return@withContext SubtitleLanguageDeleteResult.NOT_APPLICABLE
        }
        subtitles.deleteGeneratedLanguage(fingerprint, target)
    }

    suspend fun deleteTranslationOverlay(item: StoredItem): SubtitleLanguageDeleteResult =
        withContext(Dispatchers.IO) {
            if (item.kind != StoredKind.GENERATED || !item.translationOverlay) {
                return@withContext SubtitleLanguageDeleteResult.NOT_APPLICABLE
            }
            val file = File(item.path)
            if (!item.path.startsWith("/") || !owned(file)) {
                return@withContext SubtitleLanguageDeleteResult.NOT_APPLICABLE
            }
            subtitles.deleteTranslationOverlayChecked(file)
        }

    private suspend fun deleteOne(item: StoredItem, deleteSubtitles: Boolean) {
        val file = File(item.path)
        if (!item.path.startsWith("/") || !owned(file)) return
        when (item.kind) {
            StoredKind.GENERATED -> {
                if (item.translationOverlay) {
                    subtitles.discardTranslationOverlay(file)
                } else {
                    subtitles.generatedWriteLock.withLock {
                        if (subtitles.discardGeneratedFileLocked(file)) subtitles.invalidate()
                    }
                }
            }
            StoredKind.SUBTITLE -> subtitles.generatedWriteLock.withLock {
                if (under(file, customSubtitleRoot.canonicalFile)) {
                    suspend fun removeCustom() = withContext(NonCancellable) {
                        if (db.withTransaction { deleteCustomSubtitleCopy(db, filesDir, item.path) }) subtitles.invalidate()
                    }
                    val lock = bindings?.customSubtitleLock
                    if (lock == null) removeCustom() else lock.withLock { removeCustom() }
                } else {
                    withContext(NonCancellable) {
                        val removed = db.withTransaction {
                            val target = runCatching { file.canonicalFile }.getOrNull() ?: return@withTransaction false
                            if (!allowsOriginalMutation(target)) return@withTransaction false
                            deleteStoredLibraryFileLocked(db, filesDir, item.path) == LibraryFileDeleteOutcome.REMOVED
                        }
                        if (removed) subtitles.invalidate()
                    }
                }
            }
            StoredKind.AUDIO -> deleteAudio(item, deleteSubtitles)
        }
    }

    private suspend fun deleteAudio(item: StoredItem, deleteSubtitles: Boolean) = subtitles.generatedWriteLock.withLock {
        withContext(NonCancellable) {
            val removed = db.withTransaction {
                val file = File(item.path).canonicalFile
                if (!owned(file)) return@withTransaction false
                val paths = setOf(item.path, file.path)
                val ja = paths.firstNotNullOfOrNull { db.jaDownloads().entryForPath(it) }
                if (under(file, jaWorkRoot.canonicalFile) && ja == null) return@withTransaction false
                val split = if (under(file, jaSplitRoot.canonicalFile) || item.remoteUrl.isJaSplitIdentity()) {
                    if (jaPublishedSplitFile(filesDir, item.path) != file) return@withTransaction false
                    val row = db.jaSplitEntry(item.remoteUrl)
                        ?: db.jaChapterSplits().storedEntries().firstOrNull { filesTouch(it.localPath, file) }
                    if (row == null || jaPublishedSplitFile(filesDir, row.localPath) != file) return@withTransaction false
                    row
                } else null
                val splitLinks = if (split != null) db.jaSplitPathLinks(filesDir, file) else null
                if (!allowsOriginalMutation(file)) return@withTransaction false
                val tracks = buildList {
                    item.trackId?.let { db.tracks().getById(it) }?.let(::add)
                    ja?.trackId?.let { db.tracks().getById(it) }?.let(::add)
                    split?.trackId?.let { db.tracks().getById(it) }?.let(::add)
                    paths.mapNotNullTo(this) { db.tracks().findByLocalUri(it) }
                }.distinctBy { it.id }.filter {
                    it.localUri?.startsWith("/") == true && filesTouch(it.localUri, file)
                }
                if (tracks.any { it.source == TrackSource.LOCAL }) return@withTransaction false
                // 删除失败就保留字幕与听写记录。
                if (file.exists() && (!file.isFile || !file.delete())) return@withTransaction false
                if (deleteSubtitles) {
                    val trackIds = tracks.map { it.id }.ifEmpty {
                        if (split == null) listOfNotNull(item.trackId?.takeIf { it > 0L }) else emptyList()
                    }
                    val excluded = tracks.map { it.id }.toSet()
                    val identityUrl = split?.let { jaSplitChapterIdentity(it.rj, it.sourceKey, it.contentVersion) }
                        ?: ja?.let { jaWorkFileIdentity(it.rj, it.relativePath) } ?: item.remoteUrl
                    if (trackIds.isEmpty()) subtitles.discardStoredLocked(null, item.path, identityUrl, excluded)
                    else for (id in trackIds) subtitles.discardStoredLocked(id, item.path, identityUrl, excluded)
                }
                if (splitLinks != null) {
                    db.clearJaSplitPaths(splitLinks)
                    return@withTransaction true
                }
                deleteBiliSubtitleBeside(filesDir, file)
                for (track in tracks) {
                    if (track.source == TrackSource.BILIBILI) deleteBiliSubtitle(filesDir, track.bvid, track.cid)
                    db.tracks().clearLocalUri(track.id)
                    if (ja == null) db.downloads().deleteFinishedForTrack(track.id)
                    else db.jaDownloads().clearTrackPath(track.id)
                }
                for (path in paths) {
                    if (ja == null) db.downloads().deleteFinishedForPath(path) else db.jaDownloads().clearPath(path)
                }
                true
            }
            if (removed) subtitles.invalidate()
        }
    }

    private fun describe(
        audio: AudioRef,
        asmr: File,
        dlsite: File,
        bili: File,
        bySource: Map<String, FolderEntity>,
        byWorkId: Map<Long, FolderEntity>,
    ): WorkLabel {
        val directory = rootKey(audio.file, asmr, dlsite, bili)
        val fromDirectory = directory?.toLongOrNull()?.let { byWorkId[it] }
        val fromKey = audio.workKey?.let { lookupSource(it, bySource) }
        val folder = audio.folder ?: fromKey ?: fromDirectory
        val code = realCode(folder?.asmrSourceId) ?: realCode(audio.workKey) ?: directory
        val sourceId = realCode(folder?.asmrSourceId) ?: realCode(audio.workKey)
        return WorkLabel(folder?.name?.takeIf { it.isNotBlank() }, code, sourceId)
    }

    private fun rememberFile(
        file: File,
        stored: String,
        trackId: Long?,
        remoteUrl: String?,
        workKey: String?,
        folder: FolderEntity?,
        displayName: String,
        artist: String?,
        audios: LinkedHashMap<String, AudioRef>,
        looseSubtitles: MutableList<ListedSubtitle>,
        asmr: File,
        dlsite: File,
        bili: File,
        bySource: Map<String, FolderEntity>,
        byWorkId: Map<Long, FolderEntity>,
    ) {
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (isSubtitleFile(file.name)) {
            val work = describe(
                AudioRef(file, stored, trackId, remoteUrl, workKey, folder, displayName, artist),
                asmr,
                dlsite,
                bili,
                bySource,
                byWorkId,
            )
            looseSubtitles += ListedSubtitle(file, work.title, work.code, work.sourceId)
            return
        }
        val existing = audios[key]
        if (existing != null) {
            audios[key] = existing.copy(
                remoteUrl = existing.remoteUrl ?: remoteUrl,
                workKey = existing.workKey ?: workKey,
                trackId = existing.trackId ?: trackId,
                folder = existing.folder ?: folder,
                displayName = existing.displayName.ifBlank { displayName },
                artist = existing.artist ?: artist,
            )
            return
        }
        audios[key] = AudioRef(file, stored, trackId, remoteUrl, workKey, folder, displayName, artist)
    }

    private fun cueFile(fingerprint: String): File? {
        val safe = cueKey(fingerprint)
        if (safe.isEmpty()) return null
        val file = File(File(filesDir, "subtitles"), "$safe.json")
        return file.takeIf { it.isFile }
    }

    private fun audioDisplayName(track: TrackEntity): String {
        if (track.source == TrackSource.YOUTUBE) return sanitizeEntryName(track.title) + ".m4a"
        val uri = track.localUri
        if (!uri.isNullOrBlank()) {
            when {
                uri.startsWith("/") -> {
                    val name = File(uri).name
                    if (name.isNotBlank()) return name
                }
                uri.startsWith("file:") -> {
                    val name = Uri.parse(uri).path?.let(::File)?.name.orEmpty()
                    if (name.isNotBlank()) return name
                }
                uri.startsWith("content:") -> {
                    val name = LocalAudio.displayName(appContext, Uri.parse(uri))
                    if (name.isNotBlank()) return name
                }
            }
        }
        return track.title.ifBlank { "音频" }
    }

    private fun lookupSource(code: String, bySource: Map<String, FolderEntity>): FolderEntity? {
        bySource[code]?.let { return it }
        bySource[code.lowercase()]?.let { return it }
        val canonical = DlsiteClient.canonicalWorkno(code)
        return bySource[canonical] ?: bySource[canonical.lowercase()]
    }

    private fun workFolder(start: Long?, byId: Map<Long, FolderEntity>): FolderEntity? {
        var id = start
        val seen = mutableSetOf<Long>()
        var fallback: FolderEntity? = null
        while (id != null && seen.add(id)) {
            val folder = byId[id] ?: return fallback
            if (!folder.asmrSourceId.isNullOrBlank()) return folder
            if (fallback == null && folder.asmrWorkId != null) fallback = folder
            id = folder.parentId
        }
        return fallback
    }

    private fun rootKey(file: File, asmr: File, dlsite: File, bili: File): String? {
        val path = file.canonicalFile
        val root = when {
            path.startsWith(asmr) -> asmr
            path.startsWith(dlsite) -> dlsite
            path.startsWith(bili) -> bili
            else -> return null
        }
        val parent = path.parentFile ?: return null
        val relative = parent.relativeTo(root).path
        if (relative.isBlank() || relative == ".") return null
        return realCode(relative.substringBefore('/'))
    }

    private fun inside(file: File, asmr: File, dlsite: File, bili: File): Boolean {
        val path = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return path.startsWith(asmr) || path.startsWith(dlsite) || path.startsWith(bili) ||
            path.startsWith(jaRoot.canonicalFile) || path.startsWith(jaWorkRoot.canonicalFile) ||
            jaPublishedSplitFile(filesDir, path.path) != null
    }

    private fun under(file: File, root: File): Boolean {
        val path = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return path.startsWith(root)
    }

    private fun biliFolderKey(file: File, bili: File): String? {
        val path = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!path.startsWith(bili)) return null
        val relative = path.parentFile?.relativeTo(bili)?.path ?: return null
        if (relative.isBlank() || relative == ".") return null
        return realCode(relative.substringBefore('/'))
    }

    private suspend fun allowsOriginalMutation(file: File): Boolean {
        if (!isUnderDlsiteOriginal(file, dlsiteRoot.canonicalFile)) return true
        return db.dlsiteOriginals().allEntries().any {
            it.kind != DlsiteOriginalKind.FOLDER && filesTouch(it.localPath, file)
        }
    }

    private fun isUnderDlsiteOriginal(file: File, dlsite: File): Boolean {
        val path = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (!path.startsWith(dlsite)) return false
        val relative = path.relativeTo(dlsite).invariantSeparatorsPath
        val segments = relative.split('/')
        return segments.size >= 3 && segments[1] == "original"
    }

    private fun owned(file: File): Boolean {
        val root = filesDir.canonicalFile
        val path = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return path == root || path.startsWith(root)
    }

    private data class AudioRef(
        val file: File,
        val storedPath: String,
        val trackId: Long?,
        val remoteUrl: String?,
        val workKey: String?,
        val folder: FolderEntity?,
        val displayName: String,
        val artist: String?,
    )

    private data class WorkLabel(val title: String?, val code: String?, val sourceId: String?)
}

internal data class ListedAudio(
    val file: File,
    val storedPath: String,
    val trackId: Long?,
    val remoteUrl: String?,
    val workTitle: String?,
    val workCode: String?,
    val sourceId: String?,
    val name: String = file.name,
)

internal data class ListedJob(
    val id: Long,
    val fingerprint: String,
    val trackId: Long?,
    val localPath: String?,
    val remoteUrl: String?,
    val title: String,
)

internal data class ListedSubtitle(
    val file: File,
    val workTitle: String?,
    val workCode: String?,
    val sourceId: String?,
)

internal fun formatByteSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb)
    return String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)
}

internal fun generatedSubtitleName(audioName: String): String {
    val dot = audioName.lastIndexOf('.')
    val stem = if (dot > 0) audioName.substring(0, dot) else audioName
    val base = stem.trim().ifBlank { audioName.trim().ifBlank { "字幕" } }
    return "$base.json"
}

internal fun cueKey(fingerprint: String): String =
    fingerprint.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }

internal fun canonicalPath(path: String): String =
    runCatching { File(path).canonicalPath }.getOrDefault(path)

internal fun filesTouch(path: String?, file: File): Boolean {
    if (path.isNullOrBlank()) return false
    if (path == file.path || path == file.absolutePath) return true
    val left = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
    val right = runCatching { file.canonicalFile }.getOrNull() ?: return false
    return left == right
}

/** 生成字幕与翻译覆盖共用同一筛选，仅按 extra- 前缀分区，避免两份过滤条件漂移。 */
internal fun cueFiles(dir: File, overlay: Boolean): List<File> =
    dir.listFiles().orEmpty().filter { file ->
        file.isFile &&
            file.extension.equals("json", ignoreCase = true) &&
            file.name.startsWith("extra-") == overlay
    }

internal fun subtitleFilesIn(root: File, skipDir: File? = null): List<File> {
    if (!root.isDirectory) return emptyList()
    val found = mutableListOf<File>()
    val pending = ArrayDeque<File>()
    val seen = mutableSetOf<String>()
    pending.add(root)
    while (pending.isNotEmpty()) {
        val dir = pending.removeFirst()
        val canonical = runCatching { dir.canonicalFile }.getOrNull()
        if (skipDir != null && canonical == skipDir) continue
        val key = canonical?.path ?: dir.absolutePath
        if (!seen.add(key)) continue
        for (child in dir.listFiles().orEmpty()) {
            when {
                child.isDirectory -> pending.add(child)
                child.isFile && isSubtitleFile(child.name) -> found.add(child)
            }
        }
    }
    return found
}

internal fun downloadWorkDirectory(
    file: File, asmrRoot: File, dlsiteRoot: File, biliRoot: File? = null, jaRoot: File? = null, jaWorkRoot: File? = null,
): File? {
    val path = runCatching { file.canonicalPath }.getOrNull() ?: return null
    val asmr = asmrRoot.canonicalPath
    val dlsite = dlsiteRoot.canonicalPath
    val bili = biliRoot?.canonicalPath
    val ja = jaRoot?.canonicalPath
    val jaWork = jaWorkRoot?.canonicalPath
    val root = when {
        isInsidePath(path, asmr) -> asmr
        isInsidePath(path, dlsite) -> dlsite
        bili != null && isInsidePath(path, bili) -> bili
        ja != null && isInsidePath(path, ja) -> ja
        jaWork != null && isInsidePath(path, jaWork) -> jaWork
        else -> return null
    }
    val parent = File(path).parent ?: return null
    if (parent == root) return null
    val relative = parent.removePrefix(root).trimStart('/', '\\')
    if (relative.isBlank() || relative == ".") return null
    val key = relative.substringBefore('/').substringBefore('\\')
    if (key.isBlank() || key == ".") return null
    return if (root == jaWork) File(root, "$key/files") else File(root, key)
}

private fun isInsidePath(path: String, root: String): Boolean {
    if (path == root) return true
    val prefix = if (root.endsWith("/") || root.endsWith("\\")) root else "$root/"
    return path.startsWith(prefix) || path.startsWith(prefix.replace("/", "\\"))
}

internal fun storedItemMatches(item: StoredItem, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    val kind = when (item.kind) {
        StoredKind.GENERATED -> "App 生成字幕"
        StoredKind.SUBTITLE -> "字幕文件"
        StoredKind.AUDIO -> ""
    }
    return item.name.contains(needle, ignoreCase = true) ||
        item.workTitle.orEmpty().contains(needle, ignoreCase = true) ||
        item.workCode.orEmpty().contains(needle, ignoreCase = true) ||
        kind.contains(needle, ignoreCase = true) ||
        File(item.path).name.contains(needle, ignoreCase = true)
}

internal fun storedSort(items: List<StoredItem>): List<StoredItem> =
    items.sortedWith(
        compareBy(
            { it.workCode.orEmpty().lowercase() },
            { storedGroup(it).lowercase() },
            { it.kind },
            { it.name.lowercase() },
        ),
    )

internal fun buildStoredItems(
    audios: List<ListedAudio>,
    jobs: List<ListedJob>,
    cueFile: (String) -> File?,
    looseSubtitles: List<ListedSubtitle>,
    subtitlesFor: (ListedAudio) -> List<File>,
): List<StoredItem> {
    val items = mutableListOf<StoredItem>()
    val seen = mutableSetOf<String>()
    for (audio in audios) {
        items += StoredItem(
            path = audio.storedPath,
            name = audio.name,
            kind = StoredKind.AUDIO,
            workTitle = audio.workTitle,
            workCode = audio.workCode,
            sourceId = audio.sourceId,
            trackId = audio.trackId,
            remoteUrl = audio.remoteUrl,
            audioPath = audio.storedPath,
            bytes = audio.file.length(),
        )
        for (job in jobs) {
            if (!jobLinksAudio(job, audio)) continue
            val json = cueFile(job.fingerprint) ?: continue
            if (!seen.add(canonicalPath(json.path))) continue
            items += StoredItem(
                path = json.absolutePath,
                name = generatedSubtitleName(audio.name),
                kind = StoredKind.GENERATED,
                workTitle = audio.workTitle,
                workCode = audio.workCode,
                sourceId = audio.sourceId,
                trackId = audio.trackId,
                remoteUrl = audio.remoteUrl,
                audioPath = audio.storedPath,
                bytes = json.length(),
            )
        }
        for (child in subtitlesFor(audio)) {
            if (!child.isFile || !isSubtitleFile(child.name)) continue
            if (!seen.add(canonicalPath(child.path))) continue
            items += StoredItem(
                path = child.absolutePath,
                name = child.name,
                kind = StoredKind.SUBTITLE,
                workTitle = audio.workTitle,
                workCode = audio.workCode,
                sourceId = audio.sourceId,
                trackId = null,
                remoteUrl = null,
                audioPath = null,
                bytes = child.length(),
            )
        }
    }
    for (loose in looseSubtitles) {
        if (!loose.file.isFile || !isSubtitleFile(loose.file.name)) continue
        if (!seen.add(canonicalPath(loose.file.path))) continue
        items += StoredItem(
            path = loose.file.absolutePath,
            name = loose.file.name,
            kind = StoredKind.SUBTITLE,
            workTitle = loose.workTitle,
            workCode = loose.workCode,
            sourceId = loose.sourceId,
            trackId = null,
            remoteUrl = null,
            audioPath = null,
            bytes = loose.file.length(),
        )
    }
    return items
}

internal fun remainingGeneratedItems(
    files: List<File>,
    already: Set<String>,
    jobs: List<ListedJob>,
    itemFor: (File, ListedJob?) -> StoredItem,
): List<StoredItem> {
    val seen = already.toMutableSet()
    val items = mutableListOf<StoredItem>()
    for (file in files) {
        if (!file.isFile) continue
        if (!seen.add(canonicalPath(file.path))) continue
        val key = cueKey(file.name.substringBeforeLast('.'))
        val job = if (key.isEmpty()) {
            null
        } else {
            jobs.filter { cueKey(it.fingerprint) == key }.maxByOrNull { it.id }
        }
        items += itemFor(file, job)
    }
    return items
}

internal fun remainingOverlayItems(
    files: List<File>,
    already: Set<String>,
    jobs: List<TranslationJobEntity>,
    itemFor: (File, TranslationJobEntity?) -> StoredItem,
): List<StoredItem> {
    val byName = HashMap<String, TranslationJobEntity>()
    for (job in jobs) {
        val name = translationOverlayName(job) ?: continue
        val current = byName[name]
        if (current == null || job.id > current.id) byName[name] = job
    }
    val seen = already.toMutableSet()
    val items = mutableListOf<StoredItem>()
    for (file in files) {
        if (!file.isFile) continue
        if (!seen.add(canonicalPath(file.path))) continue
        items += itemFor(file, byName[file.name])
    }
    return items
}

private fun jobLinksAudio(job: ListedJob, audio: ListedAudio): Boolean {
    if (audio.trackId != null && audio.trackId > 0L && job.trackId == audio.trackId) return true
    if (!audio.remoteUrl.isNullOrBlank() && job.remoteUrl == audio.remoteUrl) return true
    return filesTouch(job.localPath, audio.file)
}

private fun storedGroup(item: StoredItem): String = when (item.kind) {
    StoredKind.AUDIO -> File(item.path).name.substringBeforeLast('.')
    StoredKind.GENERATED -> item.name.substringBeforeLast('.')
    StoredKind.SUBTITLE -> item.name.substringBeforeLast('.')
}

private fun realCode(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.equals("work", ignoreCase = true) || value.equals("remote", ignoreCase = true)) return null
    return value
}
