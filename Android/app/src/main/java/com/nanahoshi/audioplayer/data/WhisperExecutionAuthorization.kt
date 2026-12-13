package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.QueuedTrack

data class WhisperExecutionAuthorization(
    val targetContentKey: String,
    val engineId: String,
    val confirmedEndpoint: String?,
    val effectiveModel: String,
    val cloudUploadConfirmed: Boolean,
) {
    internal fun permits(key: String?, engine: String, endpoint: String?, model: String): Boolean {
        if (key.isNullOrBlank() || key != targetContentKey || engine != engineId ||
            endpoint != confirmedEndpoint || model != effectiveModel
        ) return false
        if (isOnDeviceWhisperModel(engine)) return endpoint == null
        if (endpoint.isNullOrBlank()) return false
        return cloudUploadConfirmed || (!isCloudWhisperModel(engine) && isLocalNetworkAddress(endpoint))
    }
}

internal fun QueuedTrack.executionContentKey(): String? = ContentIdentity.resolve(this)?.contentKey
    ?: if (remoteUrl.isJaStoredFileIdentity()) "queue:$queueItemId" else null

internal fun supportsDownloadMode(mode: DlsiteDownloadMode, fileKey: String?) =
    mode == DlsiteDownloadMode.ARCHIVE || rawFileKey(fileKey)?.let { it.isNotBlank() && !it.startsWith("original:") } == true
