package com.nanahoshi.audioplayer.data

data class SubtitlePrepTarget(
    val contentKey: String,
    val workKey: String,
    val title: String,
    val source: TrackSource,
    val queueItemId: Long,
    val trackId: Long?,
    val remoteUrl: String?,
    val bvid: String?,
    val cid: Long?,
    val workno: String?,
    val fileKey: String?,
)

data class SubtitlePrepReadiness(
    val target: SubtitlePrepTarget,
    val audioReady: Boolean,
    val needsLibrarySave: Boolean,
    val needsDownload: Boolean,
    val asrEngineReady: Boolean,
    val localModelReady: Boolean,
    val needsLocalNetworkPermission: Boolean,
    val translationReady: Boolean,
    val isCloudEngine: Boolean,
    val estimatedDurationMs: Long,
    val dlsiteNeedsModeChoice: Boolean,
    val jaMissingSplitOrOriginal: Boolean,
    val blockingReason: String?,
    val partialDownloadSupported: Boolean = true,
    val supportsTempMedia: Boolean = false,
)

enum class SubtitlePrepOperation { LOCAL_AUDIO, DOWNLOAD_ONLY, IMPORT_AND_DOWNLOAD, TEMP_MEDIA_ONLY }

data class ConfirmedSubtitlePlan(
    val target: SubtitlePrepTarget,
    val requestedAtMs: Long,
    val wantTranslate: Boolean,
    val forceRegenerate: Boolean,
    val engineId: String,
    val endpoint: String?,
    val saveToLibraryConfirmed: Boolean,
    val cloudUploadConfirmed: Boolean,
    val dlsiteMode: String?,
    val downloadConfirmed: Boolean = saveToLibraryConfirmed,
    val librarySaveConfirmed: Boolean = saveToLibraryConfirmed,
    val approvedOperations: Set<SubtitlePrepOperation> = emptySet(),
    val tempMediaConfirmed: Boolean = false,
)
