package com.nanahoshi.audioplayer.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.JaDownloadEntryEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.split.AudioChapterSplitEngine
import com.nanahoshi.audioplayer.data.split.AudioContainerProbe
import com.nanahoshi.audioplayer.data.split.AudioContainerProber
import com.nanahoshi.audioplayer.data.split.ChapterSlice
import com.nanahoshi.audioplayer.data.split.SplitException
import com.nanahoshi.audioplayer.data.split.SplitFailureReason
import com.nanahoshi.audioplayer.data.split.SplitFormat
import com.nanahoshi.audioplayer.data.split.SplitOutput
import com.nanahoshi.audioplayer.data.split.SplitProgressListener
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import com.nanahoshi.audioplayer.japaneseasmr.JaChapterResolver
import com.nanahoshi.audioplayer.japaneseasmr.jaFileSha256
import com.nanahoshi.audioplayer.japaneseasmr.jaHash
import com.nanahoshi.audioplayer.japaneseasmr.jaSplitChapterIdentity
import com.nanahoshi.audioplayer.japaneseasmr.jaWorkPathKey
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.text.userTextOr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

enum class SplitTaskPhase { PREPARING, SPLITTING, COMMITTING }

data class SplitTaskState(
    val taskId: String,
    val rj: String,
    val sourceTrackId: Long,
    val sourceTitle: String,
    val phase: SplitTaskPhase,
    val completedChapters: Int,
    val totalChapters: Int,
    val bytesProcessed: Long,
    val totalBytes: Long,
)

data class SplitPreview(
    val sourceTrackId: Long,
    val rj: String,
    val sourcePath: String,
    val sourceTitle: String,
    val format: SplitFormat?,
    val sourceSizeBytes: Long,
    val estimatedOutputBytes: Long,
    val slices: List<ChapterSlice>,
    val excludedIntroMs: Long,
    val hasExistingSplits: Boolean,
    val unsupportedReason: TextRef?,
)

data class SplitCompletion(
    val taskId: String,
    val rj: String,
    val sourceTrackId: Long,
    val createdOrUpdatedCount: Int,
    val reusedCount: Int,
    val folderId: Long,
)

sealed interface SplitEvent {
    data class Completed(val completion: SplitCompletion) : SplitEvent
    data class Failed(val taskId: String, val reason: TextRef) : SplitEvent
    data class Cancelled(val taskId: String) : SplitEvent
}

interface JaChapterSplitStore {
    val state: StateFlow<SplitTaskState?>
    val events: SharedFlow<SplitEvent>
    suspend fun preview(track: TrackEntity): SplitPreview
    fun startSplit(track: TrackEntity): String
    fun cancel(taskId: String)
    suspend fun restore(rootFolder: FolderEntity, rj: String)
    suspend fun cleanup()
}

internal const val JA_SPLIT_PREFIX = "japaneseasmr://split?"
internal const val JA_FILE_PREFIX = "japaneseasmr://file?"

internal fun String?.isJaSplitIdentity(): Boolean = this?.startsWith(JA_SPLIT_PREFIX) == true

internal fun String?.isJaStoredFileIdentity(): Boolean = this?.startsWith(JA_FILE_PREFIX) == true || isJaSplitIdentity()

internal fun <T> orderBySplitChapters(
    items: List<T>,
    splitEntries: List<JaChapterSplitEntity>,
    trackOf: (T) -> TrackEntity?,
): List<T> {
    if (splitEntries.isEmpty() || items.size <= 1) return items
    val byTrackId = HashMap<Long, JaChapterSplitEntity>(splitEntries.size)
    val byIdentity = HashMap<String, JaChapterSplitEntity>(splitEntries.size)
    for (split in splitEntries) {
        split.trackId?.let { byTrackId[it] = split }
        byIdentity[jaSplitChapterIdentity(split.rj, split.sourceKey, split.contentVersion)] = split
    }
    fun match(item: T): JaChapterSplitEntity? {
        val track = trackOf(item) ?: return null
        return byTrackId[track.id] ?: track.remoteUrl?.let(byIdentity::get)
    }
    return items.withIndex().sortedWith(
        compareBy<IndexedValue<T>>(
            { (_, item) ->
                val split = match(item)
                when {
                    split == null -> 2
                    split.active -> 0
                    else -> 1
                }
            },
            { (_, item) -> match(item)?.chapterIndex ?: Int.MAX_VALUE },
            { (_, item) ->
                val split = match(item)
                if (split != null && !split.active) -split.updatedAt else 0L
            },
            { (index, _) -> index },
        ),
    ).map { it.value }
}

internal fun orderSplitTracks(
    tracks: List<TrackEntity>,
    splitEntries: List<JaChapterSplitEntity>,
): List<TrackEntity> = orderBySplitChapters(tracks, splitEntries) { it }

internal fun jaSplitRoot(filesDir: File) = File(filesDir, "japaneseasmr-splits")

internal fun canonicalLocalAudioPath(path: String): String? {
    val local = if (path.startsWith("file:")) Uri.parse(path).path else path
    return local?.takeIf { it.startsWith('/') }?.let(::canonicalPath)
}

/** Managed paths follow the published layout. Canonical aliases cannot expose staging or external files. */
internal fun jaPublishedSplitFile(filesDir: File, path: String?): File? {
    if (path?.startsWith('/') != true) return null
    return try {
        val root = jaSplitRoot(filesDir).absoluteFile
        val canonical = root.canonicalFile
        if (canonical != File(filesDir.canonicalFile, root.name)) return null
        val file = File(path).canonicalFile
        if (!file.startsWith(canonical)) return null
        val parts = file.relativeTo(canonical).invariantSeparatorsPath.split('/')
        file.takeIf {
            parts.size == 4 && isSplitRj(parts[0]) &&
                parts[1].length == 16 && parts[1].all { char -> char in '0'..'9' || char in 'a'..'f' } &&
                WorkGenerationCleaner.isGeneration(parts[2])
        }
    } catch (_: IOException) {
        null
    }
}

internal fun deleteRetiredSplitFiles(filesDir: File, paths: Set<String>, referencedPaths: Set<String>) {
    for (path in paths) {
        val file = jaPublishedSplitFile(filesDir, path) ?: continue
        if (file.path in referencedPaths) continue
        file.delete()
        file.parentFile?.delete()
        file.parentFile?.parentFile?.delete()
    }
}

internal suspend fun AppDatabase.jaSplitEntry(identity: String?): JaChapterSplitEntity? {
    if (!identity.isJaSplitIdentity()) return null
    val uri = Uri.parse(identity)
    val rj = uri.getQueryParameter("rj") ?: return null
    val source = uri.getQueryParameter("source") ?: return null
    val version = uri.getQueryParameter("version") ?: return null
    return jaChapterSplits().entry(rj, source, version)
}

internal suspend fun AppDatabase.jaSplitFile(filesDir: File, identity: String?): File? =
    jaPublishedSplitFile(filesDir, jaSplitEntry(identity)?.localPath)?.takeIf { it.isFile && it.length() > 0 }

private fun isSplitRj(value: String) = value.startsWith("RJ") && WorkIds.matches(value)

private data class SplitSourceKey(val rj: String, val path: String) {
    val sourceKey get() = jaWorkPathKey(path)
}

private fun TrackEntity.splitSourceKey(): SplitSourceKey? {
    if (source != TrackSource.JAPANESE_ASMR || id <= 0L || remoteUrl?.startsWith(JA_FILE_PREFIX) != true) return null
    val uri = Uri.parse(remoteUrl)
    val rj = uri.getQueryParameter("rj")?.takeIf(::isSplitRj) ?: return null
    val path = uri.getQueryParameter("path")?.takeIf { it.isNotBlank() } ?: return null
    return SplitSourceKey(rj, path)
}

internal fun SplitFailureReason.splitText(): TextRef.Res = TextRef.Res(when (this) {
    SplitFailureReason.UNSUPPORTED_FORMAT -> R.string.ja_split_unsupported_format
    SplitFailureReason.ALAC_UNSUPPORTED -> R.string.ja_split_alac_unsupported
    SplitFailureReason.OPUS_M4A_UNSUPPORTED -> R.string.ja_split_opus_unsupported
    SplitFailureReason.RF64_UNSUPPORTED -> R.string.ja_split_rf64_unsupported
    SplitFailureReason.ENCRYPTED_UNSUPPORTED -> R.string.ja_split_encrypted_unsupported
    SplitFailureReason.MULTIPLE_AUDIO_TRACKS -> R.string.ja_split_multiple_audio_tracks
    SplitFailureReason.COMPLEX_EDIT_LIST -> R.string.ja_split_complex_edit_list
    SplitFailureReason.MP3_RESERVOIR_UNSPLITTABLE -> R.string.ja_split_mp3_reservoir
    SplitFailureReason.MP3_STREAM_PARAMS_CHANGED -> R.string.ja_split_mp3_params_changed
    SplitFailureReason.INSUFFICIENT_SPACE -> R.string.ja_split_insufficient_space
    SplitFailureReason.OUTPUT_VERIFICATION_FAILED -> R.string.ja_split_output_failed
    SplitFailureReason.SOURCE_UNREADABLE -> R.string.ja_split_source_unreadable
    SplitFailureReason.TOO_FEW_CHAPTERS -> R.string.ja_split_too_few_chapters
    SplitFailureReason.WAV_SIZE_OVERFLOW -> R.string.ja_split_wav_size_overflow
})

private fun splitError(reason: SplitFailureReason): Nothing = throw UserFacingException(reason.splitText())

private fun Throwable.splitText(fallback: SplitFailureReason): TextRef {
    val causes = generateSequence(this) { it.cause }
    if (causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC ||
            it is IOException && it.message?.let { detail ->
                detail.contains("ENOSPC") || detail.contains("no space left", ignoreCase = true)
            } == true
        }) return SplitFailureReason.INSUFFICIENT_SPACE.splitText()
    return if (this is SplitException) reason.splitText() else userTextOr(fallback.splitText())
}

internal fun estimatedSplitBytes(sourceSize: Long, probe: AudioContainerProbe, chapters: Int): Long {
    // Include a new container header for every chapter and account for rebuilt MP4 sample tables.
    val sampleTables = if (probe.format == SplitFormat.M4A) {
        (probe.durationMs / 1_000 * probe.sampleRate / 1_024 + probe.sampleRate / 1_024 + 1) * 32
    } else 0
    return sourceSize + sampleTables + chapters * (64L * 1024L)
}

internal suspend fun SplitPreview.planFor(
    source: File,
    prober: AudioContainerProber,
    engine: AudioChapterSplitEngine,
    resolveChapters: suspend (Long) -> List<JaChapter>,
): SplitPreview {
    var preview = copy(sourceSizeBytes = source.length())
    return try {
        val probe = prober.probe(source)
        preview = preview.copy(format = probe.format)
        val plan = engine.plan(source, probe, resolveChapters(probe.durationMs))
        preview.copy(
            slices = plan.slices,
            excludedIntroMs = plan.excludedIntroMs,
            estimatedOutputBytes = estimatedSplitBytes(preview.sourceSizeBytes, probe, plan.slices.size),
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        preview.copy(unsupportedReason = error.splitText(SplitFailureReason.SOURCE_UNREADABLE))
    }
}

class JaChapterSplitCenter(
    context: Context,
    private val db: AppDatabase,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : JaChapterSplitStore {
    private val appContext = context.applicationContext
    private val filesDir = appContext.filesDir
    private val root = jaSplitRoot(filesDir)
    private val dao = db.jaChapterSplits()
    private val startupReady = CompletableDeferred<Unit>()
    private val startupRetryLock = Mutex()
    @Volatile private var startupCleaned = false
    private val maintenance = Mutex()
    private val sources = mutableMapOf<Pair<String, String>, Mutex>()
    private val running = mutableSetOf<CompletableDeferred<Unit>>()
    private val taskMonitor = Any()
    private val tasks = linkedMapOf<String, Task>()
    private val mutableState = MutableStateFlow<SplitTaskState?>(null)
    private val mutableEvents = MutableSharedFlow<SplitEvent>(extraBufferCapacity = 16)
    override val state = mutableState.asStateFlow()
    override val events = mutableEvents.asSharedFlow()
    private val resolver = JaChapterResolver(db, context = appContext)
    private val prober = AudioContainerProber()
    private val engine = AudioChapterSplitEngine(prober)

    private class Task(var state: SplitTaskState) {
        lateinit var job: Job
    }

    private data class Source(
        val track: TrackEntity,
        val rootFolderId: Long,
        val entry: JaDownloadEntryEntity,
        val file: File,
    )

    private data class Snapshot(
        val source: Source,
        val key: SplitSourceKey,
        val sourceSha256: String,
        val sourceSize: Long,
        val slices: List<ChapterSlice>,
        val folderBaseName: String,
    )

    override suspend fun preview(track: TrackEntity): SplitPreview = withContext(Dispatchers.IO) {
        val key = track.splitSourceKey()
        var preview = SplitPreview(track.id, key?.rj.orEmpty(), key?.path.orEmpty(), track.title,
            null, 0, 0, emptyList(), 0, false, null)
        try {
            if (key == null) splitError(SplitFailureReason.SOURCE_UNREADABLE)
            preview = preview.copy(hasExistingSplits = dao.activeEntriesForSource(key.rj, key.sourceKey).isNotEmpty())
            val source = resolveSource(track.id, key)
            ParcelFileDescriptor.open(source.file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                val pinned = File("/proc/self/fd/${descriptor.fd}")
                preview.copy(sourceTitle = source.track.title).planFor(pinned, prober, engine) { durationMs ->
                    resolver.resolve(source.track.copy(durationMs = durationMs))
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            preview.copy(unsupportedReason = error.splitText(SplitFailureReason.SOURCE_UNREADABLE))
        }
    }

    override fun startSplit(track: TrackEntity): String {
        val key = track.splitSourceKey() ?: splitError(SplitFailureReason.SOURCE_UNREADABLE)
        val id = UUID.randomUUID().toString()
        val task = Task(SplitTaskState(id, key.rj, track.id, track.title, SplitTaskPhase.PREPARING, 0, 0, 0, 0))
        var result: SplitEvent? = null
        task.job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                ensureStartupCleaned()
                result = SplitEvent.Completed(withSourceLock(key) { execute(task, key) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result = SplitEvent.Failed(id, error.splitText(SplitFailureReason.OUTPUT_VERIFICATION_FAILED))
            }
        }
        synchronized(taskMonitor) {
            tasks[id] = task
            mutableState.value = tasks.values.first().state
        }
        task.job.invokeOnCompletion {
            synchronized(taskMonitor) {
                tasks.remove(id)
                mutableState.value = tasks.values.firstOrNull()?.state
            }
            mutableEvents.tryEmit(result ?: SplitEvent.Cancelled(id))
        }
        task.job.start()
        return id
    }

    override fun cancel(taskId: String) {
        synchronized(taskMonitor) {
            val task = tasks[taskId] ?: return
            if (task.state.phase != SplitTaskPhase.COMMITTING) task.job.cancel()
        }
    }

    private fun update(task: Task, change: (SplitTaskState) -> SplitTaskState) = synchronized(taskMonitor) {
        task.state = change(task.state)
        mutableState.value = tasks.values.firstOrNull()?.state
    }

    private suspend fun <T> withSourceLock(key: SplitSourceKey, block: suspend () -> T): T {
        val id = key.rj to key.sourceKey
        val done = CompletableDeferred<Unit>()
        val lock = maintenance.withLock {
            synchronized(running) {
                val mutex = sources.getOrPut(id, ::Mutex)
                if (!mutex.tryLock()) throw UserFacingException(TextRef.Res(R.string.ja_split_task_busy))
                running += done
                mutex
            }
        }
        try {
            return block()
        } finally {
            synchronized(running) {
                lock.unlock()
                sources.remove(id)
                running.remove(done)
                done.complete(Unit)
            }
        }
    }

    private suspend fun resolveSource(trackId: Long, key: SplitSourceKey): Source {
        val unreadable = SplitFailureReason.SOURCE_UNREADABLE
        val track = db.tracks().getById(trackId)?.takeIf { it.splitSourceKey() == key } ?: splitError(unreadable)
        val entry = db.jaDownloads().entry(key.rj, key.path)
            ?.takeIf { it.kind == "AUDIO" && it.trackId == track.id } ?: splitError(unreadable)
        val rootId = db.jaDownloads().work(key.rj)?.rootFolderId
            ?.takeIf { it == track.asmrWorkId } ?: splitError(unreadable)
        if (db.folders().get(rootId)?.asmrSourceId != key.rj) splitError(unreadable)
        val downloadRoot = File(filesDir.canonicalFile, "japaneseasmr-downloads")
        val file = entry.localPath?.takeIf { it.startsWith('/') }?.let { File(it).canonicalFile }
            ?.takeIf { it != downloadRoot && it.startsWith(downloadRoot) && it.isFile && it.length() > 0 }
            ?: splitError(unreadable)
        return Source(track, rootId, entry, file)
    }

    private suspend fun requireNoDownload(rj: String) {
        if (db.downloads().reserveWorkTask(rj, 0) != null) {
            throw UserFacingException(TextRef.Res(R.string.ja_split_download_busy))
        }
    }

    private suspend fun execute(task: Task, key: SplitSourceKey): SplitCompletion {
        requireNoDownload(key.rj)
        val source = resolveSource(task.state.sourceTrackId, key)
        val descriptor = try {
            ParcelFileDescriptor.open(source.file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: IOException) {
            splitError(SplitFailureReason.SOURCE_UNREADABLE)
        }
        return descriptor.use {
            val pinned = File("/proc/self/fd/${it.fd}")
            val stat = Os.fstat(it.fileDescriptor)
            val size = stat.st_size
            val sha256 = sourceChecksum(pinned)
            if (source.entry.sha256?.equals(sha256, ignoreCase = true) == false || source.entry.size != size) sourceChanged()
            val probe = prober.probe(pinned)
            val chapters = resolver.resolve(source.track.copy(durationMs = probe.durationMs))
            val plan = engine.plan(pinned, probe, chapters)
            val estimate = estimatedSplitBytes(size, probe, plan.slices.size)
            if (StatFs(filesDir.absolutePath).availableBytes < estimate + 16L * 1024 * 1024) {
                splitError(SplitFailureReason.INSUFFICIENT_SPACE)
            }
            val snapshot = Snapshot(source, key, sha256, size, plan.slices,
                appContext.getString(R.string.ja_split_folder_name))
            val taskId = task.state.taskId
            val staging = File(root, "${key.rj}/staging/$taskId")
            val generation = File(root, "${key.rj}/${jaHash(key.sourceKey).take(16)}/$taskId")
            var moved = false
            var committed = false
            try {
                requireManagedDirectory(staging)
                requireManagedDirectory(generation.parentFile!!)
                update(task) { state ->
                    state.copy(phase = SplitTaskPhase.SPLITTING, sourceTitle = source.track.title,
                        totalChapters = plan.slices.size, totalBytes = size)
                }
                val outputs = engine.split(pinned, probe, snapshot.slices, staging, object : SplitProgressListener {
                    override fun onChapter(completed: Int, total: Int) {
                        update(task) { state -> state.copy(completedChapters = completed, totalChapters = total) }
                    }

                    override fun onBytes(processed: Long, total: Long) {
                        update(task) { state -> state.copy(bytesProcessed = processed, totalBytes = total) }
                    }
                })
                val context = currentCoroutineContext()
                for (out in outputs) {
                    context.ensureActive()
                    if (LocalAudio.probeAudio(out.file.path)?.hasAudio != true) {
                        splitError(SplitFailureReason.OUTPUT_VERIFICATION_FAILED)
                    }
                }
                if (sourceChecksum(pinned) != sha256) sourceChanged()
                context.ensureActive()
                if (!staging.renameTo(generation)) splitError(SplitFailureReason.OUTPUT_VERIFICATION_FAILED)
                moved = true
                update(task) {
                    context.ensureActive()
                    it.copy(phase = SplitTaskPhase.COMMITTING)
                }
                withContext(NonCancellable) {
                    val (completion, retiredPaths) = db.withTransaction {
                        requireNoDownload(key.rj)
                        val rootFolder = checkSource(snapshot, stat)
                        publish(taskId, snapshot, rootFolder, generation, outputs)
                    }
                    committed = true
                    try {
                        sweepRetiredPaths(retiredPaths)
                    } catch (_: Exception) {
                        // The startup sweep can retry after a successful publication.
                    }
                    completion
                }
            } finally {
                removeTree(staging)
                staging.parentFile?.delete()
                if (moved && !committed) removeTree(generation)
                generation.parentFile?.delete()
            }
        }
    }

    private suspend fun sourceChecksum(file: File): String = try {
        jaFileSha256(file)
    } catch (_: IOException) {
        splitError(SplitFailureReason.SOURCE_UNREADABLE)
    }

    private fun sourceChanged(): Nothing = throw UserFacingException(TextRef.Res(R.string.ja_split_source_changed))

    private suspend fun checkSource(snapshot: Snapshot, initial: StructStat): FolderEntity {
        val (source, key, _, size) = snapshot
        val folder = db.folders().get(source.rootFolderId)?.takeIf { it.asmrSourceId == key.rj } ?: sourceChanged()
        if (db.jaDownloads().work(key.rj)?.rootFolderId != folder.id) sourceChanged()
        val row = db.jaDownloads().entry(key.rj, key.path) ?: sourceChanged()
        if (row.kind != "AUDIO" || row.trackId != source.track.id || row.postId != source.entry.postId ||
            row.sha256 != source.entry.sha256 || row.size != size) sourceChanged()
        val track = db.tracks().getById(source.track.id) ?: sourceChanged()
        if (track.asmrWorkId != folder.id || track.splitSourceKey() != key) sourceChanged()
        val path = row.localPath ?: sourceChanged()
        val file = File(path).canonicalFile
        if (file != source.file) sourceChanged()
        val stat = try {
            Os.stat(file.path)
        } catch (_: ErrnoException) {
            sourceChanged()
        }
        if (stat.st_dev != initial.st_dev || stat.st_ino != initial.st_ino || stat.st_size != size ||
            stat.st_mtime != initial.st_mtime || stat.st_ctime != initial.st_ctime) sourceChanged()
        return folder
    }

    private suspend fun publish(
        taskId: String,
        snapshot: Snapshot,
        rootFolder: FolderEntity,
        generation: File,
        outputs: List<SplitOutput>,
    ): Pair<SplitCompletion, Set<String>> {
        val (source, key, sha256, _, _, folderBaseName) = snapshot
        val now = System.currentTimeMillis()
        val old = dao.entriesForSource(key.rj, key.sourceKey)
        val byVersion = old.associateBy { it.contentVersion }
        val folderId = folderFor(rootFolder, old, key.path, folderBaseName, source.track.coverUri, now)
        val paths = mutableSetOf<String>()
        var reused = 0
        val rows = outputs.map { out ->
            val version = jaHash("$sha256|${out.actualStartUs}|${out.actualEndUs}").take(16)
            val previous = byVersion[version]
            val row = JaChapterSplitEntity(
                key.rj, key.sourceKey, version, source.entry.postId, key.path, sha256,
                out.slice.webStartMs, out.slice.webEndMs, out.actualStartUs, out.actualEndUs, out.slice.index,
                out.slice.title, out.fileName, File(generation, out.fileName).canonicalPath, out.durationMs, out.bytes,
                folderId = folderId, updatedAt = now,
            )
            val linked = linkTrack(row, rootFolder, folderId, previous?.trackId, source.track.coverUri, source.track.artist)
            if (linked.second) reused++
            previous?.localPath?.let(paths::add)
            row.copy(trackId = linked.first)
        }
        val current = rows.mapTo(mutableSetOf()) { it.contentVersion }
        for (previous in old.filter { it.contentVersion !in current }) {
            val identity = jaSplitChapterIdentity(previous.rj, previous.sourceKey, previous.contentVersion)
            if (dao.hasReferences(previous.trackId, identity, previous.localPath)) {
                if (previous.active) dao.saveEntries(listOf(previous.copy(active = false, updatedAt = now)))
            } else {
                deleteSplitEntry(previous, identity)
                previous.localPath?.let(paths::add)
            }
        }
        dao.saveEntries(rows)
        return SplitCompletion(taskId, key.rj, source.track.id, rows.size, reused, folderId) to paths
    }

    private suspend fun folderFor(
        rootFolder: FolderEntity,
        rows: List<JaChapterSplitEntity>,
        sourcePath: String,
        base: String,
        cover: String?,
        now: Long,
    ): Long {
        val folders = db.folders()
        val children = folders.childrenOf(rootFolder.id)
        val known = rows.mapNotNullTo(mutableSetOf()) { it.folderId }
        if (known.isNotEmpty()) {
            val others = dao.entriesForWork(requireNotNull(rootFolder.asmrSourceId))
                .filter { it.sourceKey != jaWorkPathKey(sourcePath) }.mapNotNull { it.folderId }
            known.removeAll(others.toSet())
        }
        children.firstOrNull { it.id in known && it.asmrWorkId == rootFolder.id &&
            it.contentSource == TrackSource.JAPANESE_ASMR.name }?.let { return it.id }
        val names = children.mapTo(mutableSetOf()) { it.name }
        val stem = File(sourcePath).nameWithoutExtension
        val preferred = if (base in names) "$base ($stem)" else base
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) preferred else "$preferred ($it)" }
            .first { it !in names }
        return folders.insert(FolderEntity(parentId = rootFolder.id, name = name,
            position = folders.maxPosition(rootFolder.id) + 1, addedAt = now, asmrWorkId = rootFolder.id,
            coverUri = cover, contentSource = TrackSource.JAPANESE_ASMR.name))
    }

    private suspend fun linkTrack(
        row: JaChapterSplitEntity,
        rootFolder: FolderEntity,
        folderId: Long,
        previousTrackId: Long?,
        cover: String?,
        artist: String?,
    ): Pair<Long, Boolean> {
        val tracks = db.tracks()
        val identity = jaSplitChapterIdentity(row.rj, row.sourceKey, row.contentVersion)
        val existing = previousTrackId?.let { tracks.getById(it) }
            ?.takeIf { it.remoteUrl == identity && it.source == TrackSource.JAPANESE_ASMR }
        if (existing != null) {
            tracks.update(existing.copy(title = row.title, localUri = row.localPath, durationMs = row.durationMs,
                folderId = folderId, asmrWorkId = rootFolder.id))
            return existing.id to true
        }
        val id = tracks.insert(TrackEntity(
            source = TrackSource.JAPANESE_ASMR, title = row.title, artist = artist, durationMs = row.durationMs,
            coverUri = cover, localUri = row.localPath, bvid = null, cid = null, page = null,
            addedAt = row.updatedAt, folderId = folderId, remoteUrl = identity, asmrWorkId = rootFolder.id,
        ))
        return id to false
    }

    override suspend fun restore(rootFolder: FolderEntity, rj: String) {
        db.withTransaction {
            val root = db.folders().get(rootFolder.id)?.takeIf { it.asmrSourceId == rj } ?: return@withTransaction
            val sources = dao.entriesForWork(rj).groupBy { it.sourceKey }
            if (sources.values.none { rows -> rows.any { it.active && it.localPath != null } }) return@withTransaction
            val claimed = dao.trackPaths().groupBy { canonicalLocalAudioPath(it.localUri) }
            val now = System.currentTimeMillis()
            val restoredPaths = mutableSetOf<String>()
            for (sourceRows in sources.values) {
                val rows = sourceRows.mapNotNull { row ->
                    if (!row.active) return@mapNotNull null
                    val file = jaPublishedSplitFile(filesDir, row.localPath)?.takeIf { it.isFile && it.length() > 0 }
                        ?: return@mapNotNull null
                    val identity = jaSplitChapterIdentity(row.rj, row.sourceKey, row.contentVersion)
                    if (claimed[file.path].orEmpty().any { it.id != row.trackId || it.remoteUrl != identity } ||
                        !restoredPaths.add(file.path)) return@mapNotNull null
                    row to file.path
                }
                if (rows.isEmpty()) continue
                val first = rows.first().first
                val postCover = db.japaneseAsmr().post(first.postId)?.coverUri ?: root.coverUri
                val folderId = folderFor(root, sourceRows, first.sourcePath,
                    appContext.getString(R.string.ja_split_folder_name), postCover, now)
                val restored = rows.mapNotNull { (row, path) ->
                    val existing = row.trackId?.let { db.tracks().getById(it) }
                    if (existing?.folderId == folderId && existing.localUri == path && row.localPath == path &&
                        existing.asmrWorkId == root.id && row.folderId == folderId
                    ) return@mapNotNull null
                    val linked = row.copy(localPath = path, folderId = folderId, updatedAt = now)
                    val (id, _) = linkTrack(linked, root, folderId, row.trackId, postCover, null)
                    linked.copy(trackId = id)
                }
                if (restored.isNotEmpty()) dao.saveEntries(restored)
            }
        }
    }

    internal fun markStartupSkipped(cause: Throwable) {
        startupReady.completeExceptionally(cause)
    }

    private suspend fun ensureStartupCleaned() {
        if (startupCleaned) return
        try {
            startupReady.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!startupCleaned) {
                startupRetryLock.withLock {
                    if (!startupCleaned) cleanup()
                }
            }
        }
    }

    override suspend fun cleanup(): Unit = withContext(Dispatchers.IO) {
        try {
            maintenance.withLock {
                val active = synchronized(running) { running.toList() }
                active.forEach { it.await() }
                db.withTransaction {
                    for (row in dao.inactiveEntries()) {
                        val identity = jaSplitChapterIdentity(row.rj, row.sourceKey, row.contentVersion)
                        if (!dao.hasReferences(row.trackId, identity, row.localPath)) {
                            deleteSplitEntry(row, identity)
                        }
                    }
                    val protected = referencedPaths()
                    visitOwnedTree(root) { file ->
                        if (file.isDirectory || file.canonicalPath !in protected) file.delete()
                    }
                }
                startupCleaned = true
                startupReady.complete(Unit)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            startupReady.completeExceptionally(error)
            throw error
        }
    }

    private suspend fun deleteSplitEntry(row: JaChapterSplitEntity, identity: String) {
        row.trackId?.let { id ->
            if (db.tracks().getById(id)?.remoteUrl == identity) db.tracks().delete(id)
        }
        dao.deleteEntries(listOf(row))
    }

    private suspend fun sweepRetiredPaths(paths: Set<String>) {
        if (paths.isEmpty()) return
        db.withTransaction {
            deleteRetiredSplitFiles(filesDir, paths, referencedPaths())
        }
    }

    private suspend fun referencedPaths(): Set<String> {
        val queue = db.queue().snapshot()
        val paths = dao.paths() + dao.trackPaths().map { it.localUri } +
            queue.flatMap { listOfNotNull(it.localUri, it.remoteUrl) } +
            db.whisper().activeLocalPaths() +
            db.translations().active().mapNotNull { it.localUri }
        return paths.mapNotNullTo(mutableSetOf(), ::canonicalLocalAudioPath)
    }

    private fun requireManagedDirectory(directory: File) {
        if (!isOwnedPath(directory) || !directory.mkdirs() && !directory.isDirectory) {
            splitError(SplitFailureReason.OUTPUT_VERIFICATION_FAILED)
        }
    }

    private fun isOwnedPath(file: File): Boolean = try {
        val canonical = file.canonicalFile
        canonical == File(filesDir.canonicalFile, file.relativeTo(filesDir).path)
    } catch (_: IOException) {
        false
    }

    private fun visitOwnedTree(file: File, block: (File) -> Unit) {
        if (!isOwnedPath(file)) return
        if (file.isDirectory) file.listFiles().orEmpty().forEach { visitOwnedTree(it, block) }
        block(file)
    }

    private fun removeTree(file: File) = visitOwnedTree(file) { it.delete() }
}
