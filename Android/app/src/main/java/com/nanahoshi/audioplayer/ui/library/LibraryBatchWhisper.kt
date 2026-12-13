package com.nanahoshi.audioplayer.ui.library

import android.content.Context
import com.nanahoshi.audioplayer.AppGraph
import com.nanahoshi.audioplayer.data.*
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleKind
import com.nanahoshi.audioplayer.playback.subtitleQueueRow
import com.nanahoshi.audioplayer.ui.player.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BatchSubtitlePrepSummary(
    val total: Int,
    val ready: Int,
    val needsDownload: Int,
    val needsLibrarySave: Int,
    val unavailable: Int,
    val needsLocalNetworkPermission: Int,
    val needsCloudAuthorization: Int,
    val dlsiteModeRequired: Int,
    val partialSupported: Boolean,
    val engineId: String,
    val titles: List<String>,
)

internal val SubtitlePrepReadiness.blocked get() = !asrEngineReady || !localModelReady ||
    jaMissingSplitOrOriginal || blockingReason != null || (!audioReady && !needsDownload)

internal fun summarizeBatch(rows: List<SubtitlePrepReadiness>, total: Int, engine: String): BatchSubtitlePrepSummary {
    val usable = rows.filterNot { it.blocked }
    return BatchSubtitlePrepSummary(
        total, usable.count { it.audioReady }, usable.count { it.needsDownload },
        usable.count { it.needsLibrarySave }, total - usable.size,
        usable.count { it.needsLocalNetworkPermission }, usable.count { it.isCloudEngine },
        usable.count { it.dlsiteNeedsModeChoice }, usable.all { !it.dlsiteNeedsModeChoice || it.partialDownloadSupported },
        engine, usable.map { it.target.title },
    )
}

// A null track selection means the current directory, not the whole work tree.
internal suspend fun directBatchTracks(
    current: Long,
    source: TrackSource?,
    sort: LibrarySort,
    selectedTracks: Set<Long>?,
    selectedFolders: Set<Long>,
    tracksIn: suspend (Long) -> List<TrackEntity>,
): List<TrackEntity> {
    val direct = tracksIn(current).filter { selectedTracks == null || it.id in selectedTracks }
    val children = selectedFolders.filterNot { it == current }.flatMap { tracksIn(it) }
    return batchTracks(direct + children, emptySet(), source).sortedForLibrary(sort)
}

internal fun batchTracks(tracks: List<TrackEntity>, hidden: Set<Long>, source: TrackSource?) =
    tracks.filter { it.id > 0 && it.id !in hidden && (source == null || it.source == source) }.distinctBy { it.id }

internal suspend fun <T> inspectBatch(items: List<T>, inspect: suspend (T) -> SubtitlePrepReadiness?) =
    coroutineScope {
        items.chunked(4).flatMap { group -> group.map { async { inspect(it) } }.awaitAll() }
            .filterNotNull().distinctBy { it.target.contentKey }
    }

internal suspend fun submitBatch(
    rows: List<SubtitlePrepReadiness>,
    download: Boolean,
    cloud: Boolean,
    mode: DlsiteDownloadMode?,
    start: suspend (SubtitlePrepReadiness) -> WhisperStart,
): Int = rows.distinctBy { it.target.contentKey }.count {
    !it.blocked && !it.needsLocalNetworkPermission && !it.needsLibrarySave &&
        (!it.isCloudEngine || cloud) && (!it.needsDownload || download) &&
        (!it.dlsiteNeedsModeChoice || mode != null && (mode != DlsiteDownloadMode.PARTIAL || it.partialDownloadSupported)) &&
        start(it) == WhisperStart.Started
}

// Main-thread only. A dismissed inspection cannot publish or confirm a stale snapshot.
internal class BatchPreviewSlot<T : Any> {
    private var pending: Job? = null
    private var frozen: T? = null
    private val preview = MutableStateFlow<BatchSubtitlePrepSummary?>(null)
    val summary = preview.asStateFlow()

    fun dismiss() {
        pending?.cancel()
        pending = null
        frozen = null
        preview.value = null
    }

    fun begin(job: Job) {
        dismiss()
        pending = job
    }

    fun publish(job: Job, value: T, shown: BatchSubtitlePrepSummary) {
        if (pending !== job || !job.isActive) return
        pending = null
        frozen = value
        preview.value = shown
    }

    fun take(shown: BatchSubtitlePrepSummary): T? {
        if (shown !== preview.value) return null
        val result = frozen
        dismiss()
        return result
    }
}

internal class LibraryBatchWhisper(private val graph: AppGraph, context: Context) {
    private val inspector = SubtitleReadinessInspector(graph, context)
    private class Engine(val id: String, val base: String?, val effective: String?)
    private class Frozen(val root: Long, val engine: Engine, val rows: List<SubtitlePrepReadiness>)
    private val slot = BatchPreviewSlot<Frozen>()
    val summary = slot.summary

    private fun engine(): Engine {
        val model = graph.credentials.resolvedWhisperModel()
        val base = effectiveWhisperBase(model, graph.credentials.whisperBaseUrl(model))
        return Engine(model, base, if (model == WHISPER_MODEL_GEMINI)
            geminiWhisperEndpoint(graph.credentials.whisperModelNameInput(model)) else base)
    }

    fun dismiss() = slot.dismiss()

    private suspend fun inspect(
        track: TrackEntity,
        active: List<com.nanahoshi.audioplayer.data.db.WhisperJobEntity>,
    ): SubtitlePrepReadiness? {
        if (graph.db.trackSubtitles().getForTrack(track.id)?.kind == TrackSubtitleKind.NONE) return null
        val row = graph.subtitles.subtitleQueueRow(track)
        val targets = graph.whisper.resolveReadOnlyMatchTargets(row, null, null)
        if (active.any { matchesActiveWhisper(it, targets) }) return null
        return inspector.inspectReadiness(row)
    }

    suspend fun prepare(root: Long, source: TrackSource?, load: suspend () -> List<TrackEntity>) {
        val job = currentCoroutineContext().job
        slot.begin(job)
        val config = engine()
        val tracks = load()
        val rows = withContext(Dispatchers.IO) {
            val hidden = graph.hiddenEntries.snapshot(root).tracks
            val folders = graph.library.allFolders().associateBy { it.id }
            val active = graph.db.whisper().active()
            val eligible = batchTracks(tracks, hidden, source).filter { workRootOf(it.folderId, folders)?.id == root }
            if (eligible.map { it.source }.distinct().size > 1) emptyList()
            else inspectBatch(eligible) { track ->
                try { inspect(track, active) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
        }
        slot.publish(job, Frozen(root, config, rows), summarizeBatch(rows, tracks.size, config.id))
    }

    suspend fun confirm(shown: BatchSubtitlePrepSummary, download: Boolean, cloud: Boolean, mode: DlsiteDownloadMode?): Int? {
        val batch = slot.take(shown) ?: return null
        val config = batch.engine
        val now = System.currentTimeMillis()
        return withContext(Dispatchers.IO) {
            submitBatch(batch.rows, download, cloud, mode) { old ->
                try {
                    val id = old.target.trackId ?: return@submitBatch WhisperStart.Unavailable
                    val track = graph.library.track(id) ?: return@submitBatch WhisperStart.Unavailable
                    if (id in graph.hiddenEntries.snapshot(batch.root).tracks) return@submitBatch WhisperStart.Unavailable
                    val current = inspect(track, graph.db.whisper().active()) ?: return@submitBatch WhisperStart.Unavailable
                    val live = engine()
                    if (config.effective != live.effective) return@submitBatch WhisperStart.Unavailable
                    val plan = ConfirmedSubtitlePlan(old.target, now, false, false, config.id, config.base,
                        false, cloud, mode?.name, downloadConfirmed = download, approvedOperations = setOf(old.operation))
                    val auth = WhisperExecutionAuthorization(old.target.contentKey, config.id, config.effective,
                        if (config.id == WHISPER_MODEL_GEMINI) requireNotNull(config.effective).substringAfterLast('/') else config.id,
                        cloud)
                    val row = graph.subtitles.subtitleQueueRow(track)
                    when (subtitleDecision(plan, current, row.executionContentKey(), live.id, live.base)) {
                        SubtitleDecision.LOCAL -> graph.whisper.startIfLocal(row, false, config.id, false, now, auth)
                        SubtitleDecision.DOWNLOAD -> graph.whisper.startAfterDownload(row, false, config.id,
                            if (current.dlsiteNeedsModeChoice) requireNotNull(mode) else DlsiteDownloadMode.PARTIAL,
                            false, now, auth)
                        else -> WhisperStart.Unavailable
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { WhisperStart.Unavailable }
            }
        }
    }
}
