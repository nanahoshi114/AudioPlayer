package com.nanahoshi.audioplayer.ui.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.nanahoshi.audioplayer.AppGraph
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.*
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class SubtitleReadinessInspector(private val graph: AppGraph, private val app: Context) {
    suspend fun inspectReadiness(row: QueuedTrack): SubtitlePrepReadiness = withContext(Dispatchers.IO) {
        val identity = ContentIdentity.resolve(row) ?: run {
            // Legacy detached JA files may have only a work code. Never persist a synthetic identity.
            require(row.remoteUrl?.startsWith(JA_FILE_PREFIX) == true || row.remoteUrl.isJaSplitIdentity())
            ContentIdentity("queue:${row.queueItemId}", "queue:${row.queueItemId}", row.source)
        }
        val saved = subtitleTrack(row)
        val target = SubtitlePrepTarget(identity.contentKey, identity.workKey, row.title, row.source,
            row.queueItemId, row.trackId, row.remoteUrl, row.bvid, row.cid, row.workno,
            if (row.source == TrackSource.DLSITE && row.trackId != null) saved?.fileHash else row.fileKey)
        val split = row.remoteUrl.isJaSplitIdentity() || saved?.remoteUrl.isJaSplitIdentity()
        val original = listOf(row.remoteUrl, saved?.remoteUrl).any { it?.startsWith(JA_FILE_PREFIX) == true }
        // existingFile() can stage a content URI. Only probe known paths and permissions here.
        val paths = graph.whisper.resolveReadOnlyMatchTargets(row, null, null).localPaths
        val audio = if (split) {
            val path = graph.whisper.matcher.savedWorkAudioPath(row.copy(remoteUrl = saved?.remoteUrl ?: row.remoteUrl))
            LocalAudio.hasStoredCopy(app, path)
        } else {
            (paths + listOfNotNull(row.localUri, saved?.localUri)).any { LocalAudio.hasStoredCopy(app, it) } ||
                graph.tempMedia.existingReadyFile(identity.contentKey, touch = false) != null
        }
        val reason = when {
            audio -> null
            split -> R.string.ja_error_split_file_missing
            original -> R.string.ja_error_work_file_missing
            row.source == TrackSource.LOCAL -> R.string.player_no_audio_for_subtitle
            row.source == TrackSource.DLSITE && saved == null && row.fileKey.isNullOrBlank() -> R.string.player_no_audio_for_subtitle
            else -> null
        }
        val model = graph.credentials.resolvedWhisperModel()
        val device = isOnDeviceWhisperModel(model)
        val base = effectiveWhisperBase(model, graph.credentials.whisperBaseUrl(model))
        val lan = isLocalNetworkAddress(base)
        val engineReady = device || (graph.credentials.hasWhisper(model) &&
            (model != WHISPER_MODEL_GEMINI || geminiWhisperEndpoint(graph.credentials.whisperModelNameInput(model)) != null))
        val duration = row.durationMs.takeIf { it > 0 } ?: saved?.durationMs?.takeIf { it > 0 }
            ?: graph.player.state.value.takeIf { it.queueItemId == row.queueItemId }?.durationMs ?: 0L
        inspectReadiness(SubtitlePrepFacts(
            target, audio, saved != null, engineReady, !device || graph.whisper.missingOfflineModel(model) == null,
            lan && Build.VERSION.SDK_INT >= 37 &&
                app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED,
            graph.credentials.hasTranslate(), isCloudWhisperModel(model) || (!device && !lan && base != null),
            duration, !audio && (split || original), reason?.let { app.getString(it) },
            supportsTempMedia = !audio && saved == null && reason == null && when (row.source) {
                TrackSource.ASMR, TrackSource.BILIBILI, TrackSource.YOUTUBE -> true
                TrackSource.DLSITE -> !rawFileKey(row.fileKey).isNullOrBlank() &&
                    supportsDownloadMode(DlsiteDownloadMode.PARTIAL, row.fileKey)
                else -> false
            },
        )).let { info ->
            if (row.source == TrackSource.DLSITE && saved != null) {
                info.copy(partialDownloadSupported = info.partialDownloadSupported &&
                    com.nanahoshi.audioplayer.data.supportsDownloadMode(DlsiteDownloadMode.PARTIAL, saved.fileHash))
            } else info
        }
    }

    suspend fun subtitleTrack(row: QueuedTrack): TrackEntity? {
        val saved = graph.downloads.libraryTrack(row) ?: return null
        if (row.source == TrackSource.ASMR || row.source == TrackSource.DLSITE) {
            val expected = ContentIdentity.resolve(row) ?: return null
            val resolved = graph.contentResolver.resolveTracks(listOf(saved))[saved.id] ?: return null
            // Do not let an old numeric work lookup select a different RJ/VJ/BJ namespace.
            check(expected == resolved || expected.acceptsLegacy(resolved) || resolved.acceptsLegacy(expected))
        }
        return saved
    }
}
