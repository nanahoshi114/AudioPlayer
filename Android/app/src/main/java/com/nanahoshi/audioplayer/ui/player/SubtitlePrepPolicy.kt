package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.data.ConfirmedSubtitlePlan
import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.data.SubtitlePrepReadiness
import com.nanahoshi.audioplayer.data.SubtitlePrepTarget
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.SubtitlePrepOperation
import com.nanahoshi.audioplayer.data.supportsDownloadMode

// Value-only boundary: a preview has no reference to importers or task queues.
internal data class SubtitlePrepFacts(
    val target: SubtitlePrepTarget,
    val readableAudio: Boolean,
    val saved: Boolean,
    val engineReady: Boolean,
    val modelReady: Boolean,
    val permissionRequired: Boolean,
    val translationReady: Boolean,
    val cloud: Boolean,
    val durationMs: Long,
    val missingJaFile: Boolean = false,
    val blockingReason: String? = null,
    val supportsTempMedia: Boolean = false,
)

internal fun inspectReadiness(facts: SubtitlePrepFacts): SubtitlePrepReadiness = with(facts) {
    val download = !readableAudio && !missingJaFile && blockingReason == null && target.source != TrackSource.LOCAL
    SubtitlePrepReadiness(
        target = target,
        audioReady = readableAudio,
        supportsTempMedia = supportsTempMedia && download && !saved,
        needsLibrarySave = download && !saved,
        needsDownload = download,
        asrEngineReady = engineReady,
        localModelReady = modelReady,
        needsLocalNetworkPermission = permissionRequired,
        translationReady = translationReady,
        isCloudEngine = cloud,
        estimatedDurationMs = durationMs.coerceAtLeast(0),
        dlsiteNeedsModeChoice = download && target.source == TrackSource.DLSITE,
        jaMissingSplitOrOriginal = missingJaFile,
        blockingReason = blockingReason,
        partialDownloadSupported = target.source != TrackSource.DLSITE ||
            supportsDownloadMode(DlsiteDownloadMode.PARTIAL, target.fileKey),
    )
}

internal val SubtitlePrepReadiness.operation: SubtitlePrepOperation
    get() = when {
        needsLibrarySave -> SubtitlePrepOperation.IMPORT_AND_DOWNLOAD
        needsDownload -> SubtitlePrepOperation.DOWNLOAD_ONLY
        else -> SubtitlePrepOperation.LOCAL_AUDIO
    }

// Data-class copy(saveToLibraryConfirmed = true) keeps the old defaults of the two new flags.
private val ConfirmedSubtitlePlan.legacyConsent: Boolean
    get() = approvedOperations.isEmpty() && saveToLibraryConfirmed && !librarySaveConfirmed && !downloadConfirmed

// Bind legacy one-checkbox confirmations to exactly what was displayed, not a later inspection.
internal fun ConfirmedSubtitlePlan.pinScope(shown: SubtitlePrepReadiness) = copy(
    tempMediaConfirmed = tempMediaConfirmed && shown.supportsTempMedia && shown.needsLibrarySave,
    approvedOperations = approvedOperations.toSet().ifEmpty {
        if (tempMediaConfirmed && shown.supportsTempMedia && shown.needsLibrarySave && !librarySaveConfirmed)
            setOf(SubtitlePrepOperation.TEMP_MEDIA_ONLY)
        else setOf(shown.operation)
    },
    librarySaveConfirmed = (librarySaveConfirmed || legacyConsent) && shown.needsLibrarySave,
    downloadConfirmed = (downloadConfirmed || legacyConsent) && shown.needsDownload,
)

internal fun <T> parkedTarget(frozen: T?, pending: ConfirmedSubtitlePlan?, key: (T) -> String?): T? =
    frozen?.takeIf { pending == null || key(it) == pending.target.contentKey }

internal enum class SubtitleDecision { RECHECK, WRONG_TARGET, LOCAL, DOWNLOAD, IMPORT_AND_DOWNLOAD, TEMP_MEDIA }

internal fun subtitleDecision(
    plan: ConfirmedSubtitlePlan,
    readiness: SubtitlePrepReadiness,
    currentKey: String?,
    model: String,
    endpoint: String?,
    originalConfirmed: Boolean = false,
): SubtitleDecision = with(readiness) {
    val temporary = plan.tempMediaConfirmed && !plan.librarySaveConfirmed && needsLibrarySave && supportsTempMedia
    val required = if (temporary) SubtitlePrepOperation.TEMP_MEDIA_ONLY else operation
    if (plan.target != target || plan.engineId != model || plan.endpoint != endpoint ||
        !asrEngineReady || !localModelReady || needsLocalNetworkPermission || jaMissingSplitOrOriginal ||
        blockingReason != null || (plan.wantTranslate && !translationReady) ||
        (isCloudEngine && !plan.cloudUploadConfirmed) ||
        (plan.approvedOperations.isNotEmpty() && required !in plan.approvedOperations)
    ) return SubtitleDecision.RECHECK
    if (temporary) {
        return if (currentKey != target.contentKey && !originalConfirmed) SubtitleDecision.WRONG_TARGET
        else SubtitleDecision.TEMP_MEDIA
    }
    if (
        (needsLibrarySave && !plan.librarySaveConfirmed && !plan.legacyConsent) ||
        (needsDownload && !plan.downloadConfirmed && !plan.legacyConsent) ||
        (dlsiteNeedsModeChoice && plan.dlsiteMode == DlsiteDownloadMode.PARTIAL.name &&
            (!partialDownloadSupported || !supportsDownloadMode(DlsiteDownloadMode.PARTIAL, target.fileKey))) ||
        (dlsiteNeedsModeChoice && DlsiteDownloadMode.entries.none { it.name == plan.dlsiteMode })
    ) return SubtitleDecision.RECHECK
    when {
        currentKey != target.contentKey && !originalConfirmed -> SubtitleDecision.WRONG_TARGET
        audioReady -> SubtitleDecision.LOCAL
        needsLibrarySave -> SubtitleDecision.IMPORT_AND_DOWNLOAD
        needsDownload -> SubtitleDecision.DOWNLOAD
        else -> SubtitleDecision.RECHECK
    }
}
