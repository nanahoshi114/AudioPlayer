package com.nanahoshi.audioplayer.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.ConfirmedSubtitlePlan
import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.data.SubtitlePrepOperation
import com.nanahoshi.audioplayer.data.SubtitlePrepReadiness
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.ModalSheetHeader
import com.nanahoshi.audioplayer.ui.components.SourceBadge
import com.nanahoshi.audioplayer.ui.components.StatusBadge
import com.nanahoshi.audioplayer.ui.components.StatusTone
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.theme.LocalDarkTheme
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion

internal fun canConfirmSubtitlePrep(
    readiness: SubtitlePrepReadiness,
    wantTranslate: Boolean,
    librarySaveConfirmed: Boolean,
    downloadConfirmed: Boolean,
    cloudUploadConfirmed: Boolean,
    selectedDlsiteMode: String?,
    useTempMedia: Boolean = false,
): Boolean {
    if (!readiness.asrEngineReady || !readiness.localModelReady) return false
    if (readiness.needsLocalNetworkPermission) return false
    if (wantTranslate && !readiness.translationReady) return false
    if (readiness.jaMissingSplitOrOriginal) return false
    if (!readiness.blockingReason.isNullOrBlank()) return false
    if (readiness.isCloudEngine && !cloudUploadConfirmed) return false
    if (useTempMedia && readiness.needsLibrarySave && readiness.supportsTempMedia) return true
    if (readiness.needsLibrarySave && !librarySaveConfirmed) return false
    if (readiness.needsDownload && !downloadConfirmed) return false
    if (!readiness.audioReady && !readiness.needsLibrarySave && !readiness.needsDownload) return false
    if (readiness.dlsiteNeedsModeChoice) {
        if (selectedDlsiteMode.isNullOrBlank()) return false
        if (!readiness.partialDownloadSupported && selectedDlsiteMode == DlsiteDownloadMode.PARTIAL.name) return false
    }
    return true
}

internal fun buildConfirmedSubtitlePlan(
    readiness: SubtitlePrepReadiness,
    requestedAtMs: Long,
    wantTranslate: Boolean,
    forceRegenerate: Boolean,
    engineId: String,
    endpoint: String?,
    useTempMedia: Boolean,
    librarySaveConfirmed: Boolean,
    downloadConfirmed: Boolean,
    cloudUploadConfirmed: Boolean,
    dlsiteMode: String?,
): ConfirmedSubtitlePlan {
    val effectiveUseTempMedia = useTempMedia && readiness.needsLibrarySave && readiness.supportsTempMedia
    if (effectiveUseTempMedia) {
        return ConfirmedSubtitlePlan(
            target = readiness.target,
            requestedAtMs = requestedAtMs,
            wantTranslate = wantTranslate,
            forceRegenerate = forceRegenerate,
            engineId = engineId,
            endpoint = endpoint,
            saveToLibraryConfirmed = false,
            cloudUploadConfirmed = readiness.isCloudEngine && cloudUploadConfirmed,
            dlsiteMode = null,
            downloadConfirmed = false,
            librarySaveConfirmed = false,
            approvedOperations = setOf(SubtitlePrepOperation.TEMP_MEDIA_ONLY),
            tempMediaConfirmed = true,
        )
    }
    val confirmedLibrarySave = readiness.needsLibrarySave && librarySaveConfirmed
    val confirmedDownload = readiness.needsDownload && downloadConfirmed
    val approvedOperations = buildSet {
        if (readiness.audioReady && !readiness.needsLibrarySave && !readiness.needsDownload) {
            add(SubtitlePrepOperation.LOCAL_AUDIO)
        }
        if (confirmedLibrarySave) {
            add(SubtitlePrepOperation.IMPORT_AND_DOWNLOAD)
        } else if (confirmedDownload) {
            add(SubtitlePrepOperation.DOWNLOAD_ONLY)
        }
    }
    return ConfirmedSubtitlePlan(
        target = readiness.target,
        requestedAtMs = requestedAtMs,
        wantTranslate = wantTranslate,
        forceRegenerate = forceRegenerate,
        engineId = engineId,
        endpoint = endpoint,
        saveToLibraryConfirmed = confirmedLibrarySave,
        cloudUploadConfirmed = readiness.isCloudEngine && cloudUploadConfirmed,
        dlsiteMode = if (readiness.dlsiteNeedsModeChoice) dlsiteMode else null,
        downloadConfirmed = confirmedDownload,
        librarySaveConfirmed = confirmedLibrarySave,
        approvedOperations = approvedOperations,
        tempMediaConfirmed = false,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SubtitlePrepSheet(
    readiness: SubtitlePrepReadiness,
    wantTranslate: Boolean,
    forceRegenerate: Boolean,
    engineId: String,
    endpoint: String?,
    onConfirm: (ConfirmedSubtitlePlan) -> Unit,
    onDismiss: () -> Unit,
    onConfigureModel: () -> Unit,
    onConfigureTranslate: () -> Unit,
    onRequestLocalNetworkPermission: () -> Unit,
    busy: Boolean = false,
) {
    val stateKey = "${readiness.target.contentKey}#${readiness.target.queueItemId}#$engineId"
    val canOfferTempMedia = readiness.needsLibrarySave && readiness.supportsTempMedia
    var useTempMedia by rememberSaveable(stateKey) { mutableStateOf(true) }
    var librarySaveConfirmed by rememberSaveable(stateKey) { mutableStateOf(true) }
    var downloadConfirmed by rememberSaveable(stateKey) { mutableStateOf(true) }
    var cloudUploadConfirmed by rememberSaveable(stateKey) { mutableStateOf(false) }
    var selectedDlsiteMode by rememberSaveable(stateKey) { mutableStateOf(DlsiteDownloadMode.ARCHIVE.name) }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !busy },
    )
    val reduceMotion = LocalReduceMotion.current
    val darkTheme = LocalDarkTheme.current
    val enterAnim = if (reduceMotion) EnterTransition.None else fadeIn() + expandVertically()
    val exitAnim = if (reduceMotion) ExitTransition.None else fadeOut() + shrinkVertically()

    val effectiveUseTempMedia = canOfferTempMedia && useTempMedia
    val effectiveDlsiteMode = if (readiness.dlsiteNeedsModeChoice && !effectiveUseTempMedia) {
        if (readiness.partialDownloadSupported) selectedDlsiteMode else DlsiteDownloadMode.ARCHIVE.name
    } else {
        null
    }
    val canConfirm = !busy && canConfirmSubtitlePrep(
        readiness = readiness,
        wantTranslate = wantTranslate,
        librarySaveConfirmed = librarySaveConfirmed,
        downloadConfirmed = downloadConfirmed,
        cloudUploadConfirmed = cloudUploadConfirmed,
        selectedDlsiteMode = effectiveDlsiteMode,
        useTempMedia = effectiveUseTempMedia,
    )

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
    ) {
        Column(Modifier.fillMaxWidth()) {
            ModalSheetHeader(
                title = stringResource(
                    if (wantTranslate) R.string.subtitle_prep_title_with_translate
                    else R.string.subtitle_prep_title,
                ),
                subtitle = readiness.target.title,
                closeEnabled = !busy,
                onDismiss = onDismiss,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TargetIdentitySummary(readiness = readiness, forceRegenerate = forceRegenerate)

                // 核心检查清单
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        AudioReadinessRow(
                            readiness = readiness,
                            useTempMedia = effectiveUseTempMedia,
                        )
                        HorizontalDivider()
                        AsrReadinessRow(
                            readiness = readiness,
                            onConfigureModel = onConfigureModel,
                        )
                        if (readiness.needsLocalNetworkPermission) {
                            HorizontalDivider()
                            LocalNetworkReadinessRow(
                                onRequestPermission = onRequestLocalNetworkPermission,
                            )
                        }
                        if (wantTranslate) {
                            HorizontalDivider()
                            TranslationReadinessRow(
                                translationReady = readiness.translationReady,
                                onConfigureTranslate = onConfigureTranslate,
                            )
                        }
                        if (readiness.jaMissingSplitOrOriginal) {
                            HorizontalDivider()
                            SubtitlePrepChecklistRow(
                                title = stringResource(R.string.subtitle_prep_ja_missing_title),
                                detail = stringResource(R.string.subtitle_prep_ja_missing_message),
                                tone = StatusTone.Error,
                                badgeLabel = stringResource(R.string.subtitle_prep_status_blocked),
                            )
                        }
                    }
                }

                // 额外阻塞原因提示
                AnimatedVisibility(
                    visible = !readiness.blockingReason.isNullOrBlank(),
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    val reason = readiness.blockingReason.orEmpty()
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(top = 2.dp).size(20.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.subtitle_prep_blocking_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }

                // Decision 3B / C10: 未入库且支持临时缓存时，优先提供「仅临时缓存生成（不入库）」与「加入音频库并下载后生成」二选一
                AnimatedVisibility(
                    visible = canOfferTempMedia,
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    TempMediaModeChoiceCard(
                        useTempMedia = useTempMedia,
                        onSelectTempMedia = { useTempMedia = it },
                    )
                }

                // DLsite 下载方式选择
                AnimatedVisibility(
                    visible = readiness.dlsiteNeedsModeChoice && !effectiveUseTempMedia,
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    DlsiteModeChoiceCard(
                        selectedMode = effectiveDlsiteMode ?: DlsiteDownloadMode.ARCHIVE.name,
                        partialDownloadSupported = readiness.partialDownloadSupported,
                        onSelectMode = { selectedDlsiteMode = it },
                    )
                }

                // Decision 3B: 非静默入库显式确认（独立于仅下载确认，防止权限升级）
                AnimatedVisibility(
                    visible = readiness.needsLibrarySave && !effectiveUseTempMedia,
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    ConfirmationCheckboxCard(
                        title = stringResource(R.string.subtitle_prep_confirm_library_only_title),
                        summary = stringResource(R.string.subtitle_prep_confirm_library_summary),
                        checked = librarySaveConfirmed,
                        onCheckedChange = { librarySaveConfirmed = it },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }

                // 仅下载/缓存音频显式确认
                AnimatedVisibility(
                    visible = readiness.needsDownload && !effectiveUseTempMedia,
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    ConfirmationCheckboxCard(
                        title = stringResource(R.string.subtitle_prep_confirm_download_only_title),
                        summary = stringResource(
                            if (readiness.needsLibrarySave) R.string.subtitle_prep_confirm_library_summary
                            else R.string.subtitle_prep_confirm_download_summary,
                        ),
                        checked = downloadConfirmed,
                        onCheckedChange = { downloadConfirmed = it },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }

                // 云端引擎隐私与费用逐次确认
                AnimatedVisibility(
                    visible = readiness.isCloudEngine,
                    enter = enterAnim,
                    exit = exitAnim,
                ) {
                    val durationLine = if (readiness.estimatedDurationMs > 0L) {
                        stringResource(
                            R.string.subtitle_prep_confirm_cloud_duration,
                            formatDuration(readiness.estimatedDurationMs),
                        )
                    } else {
                        stringResource(R.string.subtitle_prep_confirm_cloud_duration_unknown)
                    }
                    val cloudContainer = MaterialTheme.colorScheme.secondaryContainer.copy(
                        alpha = if (darkTheme) 0.55f else 0.65f,
                    )
                    ConfirmationCheckboxCard(
                        title = stringResource(R.string.subtitle_prep_confirm_cloud_title),
                        summary = durationLine,
                        checked = cloudUploadConfirmed,
                        onCheckedChange = { cloudUploadConfirmed = it },
                        containerColor = cloudContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        leadingIcon = Icons.Outlined.CloudUpload,
                    )
                }
            }

            HorizontalDivider()

            SubtitlePrepActionBar(
                primaryLabel = stringResource(
                    when {
                        effectiveUseTempMedia -> R.string.subtitle_prep_primary_temp_start
                        readiness.needsLibrarySave -> R.string.subtitle_prep_primary_save_and_start
                        else -> R.string.subtitle_prep_primary_start
                    },
                ),
                primaryEnabled = canConfirm,
                cancelEnabled = !busy,
                onConfirm = {
                    onConfirm(
                        buildConfirmedSubtitlePlan(
                            readiness = readiness,
                            requestedAtMs = System.currentTimeMillis(),
                            wantTranslate = wantTranslate,
                            forceRegenerate = forceRegenerate,
                            engineId = engineId,
                            endpoint = endpoint,
                            useTempMedia = effectiveUseTempMedia,
                            librarySaveConfirmed = librarySaveConfirmed,
                            downloadConfirmed = downloadConfirmed,
                            cloudUploadConfirmed = cloudUploadConfirmed,
                            dlsiteMode = effectiveDlsiteMode,
                        ),
                    )
                },
                onDismiss = onDismiss,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TargetIdentitySummary(
    readiness: SubtitlePrepReadiness,
    forceRegenerate: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SourceBadge(source = readiness.target.source)
            if (readiness.estimatedDurationMs > 0L) {
                StatusBadge(
                    text = formatDuration(readiness.estimatedDurationMs),
                    tone = StatusTone.Neutral,
                )
            }
        }
        Text(
            text = readiness.target.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (forceRegenerate) {
            Text(
                text = stringResource(R.string.subtitle_prep_regenerate_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AudioReadinessRow(
    readiness: SubtitlePrepReadiness,
    useTempMedia: Boolean = false,
) {
    val (tone, badge, detail) = when {
        readiness.audioReady && !readiness.needsLibrarySave && !readiness.needsDownload -> Triple(
            StatusTone.Success,
            stringResource(R.string.subtitle_prep_status_ready),
            stringResource(R.string.subtitle_prep_audio_ready),
        )
        useTempMedia -> Triple(
            StatusTone.Active,
            stringResource(R.string.subtitle_prep_status_action_needed),
            stringResource(R.string.subtitle_prep_audio_temp_mode),
        )
        readiness.needsLibrarySave && readiness.needsDownload -> Triple(
            StatusTone.Active,
            stringResource(R.string.subtitle_prep_status_action_needed),
            stringResource(R.string.subtitle_prep_audio_needs_library_and_download),
        )
        readiness.needsLibrarySave -> Triple(
            StatusTone.Active,
            stringResource(R.string.subtitle_prep_status_action_needed),
            stringResource(R.string.subtitle_prep_audio_needs_library),
        )
        readiness.needsDownload -> Triple(
            StatusTone.Active,
            stringResource(R.string.subtitle_prep_status_action_needed),
            stringResource(R.string.subtitle_prep_audio_needs_download),
        )
        else -> Triple(
            StatusTone.Error,
            stringResource(R.string.subtitle_prep_status_blocked),
            stringResource(R.string.player_no_audio_for_subtitle),
        )
    }
    SubtitlePrepChecklistRow(
        title = stringResource(R.string.subtitle_prep_audio_title),
        detail = detail,
        tone = tone,
        badgeLabel = badge,
    )
}

@Composable
private fun AsrReadinessRow(
    readiness: SubtitlePrepReadiness,
    onConfigureModel: () -> Unit,
) {
    val ready = readiness.asrEngineReady && readiness.localModelReady
    val detail = when {
        ready -> stringResource(R.string.subtitle_prep_asr_ready)
        !readiness.asrEngineReady -> stringResource(R.string.subtitle_prep_asr_engine_missing)
        else -> stringResource(R.string.subtitle_prep_asr_model_missing)
    }
    SubtitlePrepChecklistRow(
        title = stringResource(R.string.subtitle_prep_asr_title),
        detail = detail,
        tone = if (ready) StatusTone.Success else StatusTone.Error,
        badgeLabel = stringResource(
            if (ready) R.string.subtitle_prep_status_ready else R.string.subtitle_prep_status_blocked,
        ),
        action = if (ready) {
            null
        } else {
            {
                AppOutlinedButton(
                    text = stringResource(R.string.subtitle_prep_action_configure_model),
                    onClick = onConfigureModel,
                    compact = true,
                    leadingIcon = Icons.Default.Tune,
                )
            }
        },
    )
}

@Composable
private fun LocalNetworkReadinessRow(onRequestPermission: () -> Unit) {
    SubtitlePrepChecklistRow(
        title = stringResource(R.string.subtitle_prep_lan_title),
        detail = stringResource(R.string.subtitle_prep_lan_needed),
        tone = StatusTone.Error,
        badgeLabel = stringResource(R.string.subtitle_prep_status_blocked),
        action = {
            AppOutlinedButton(
                text = stringResource(R.string.subtitle_prep_action_authorize_lan),
                onClick = onRequestPermission,
                compact = true,
                leadingIcon = Icons.Default.Wifi,
            )
        },
    )
}

@Composable
private fun TranslationReadinessRow(
    translationReady: Boolean,
    onConfigureTranslate: () -> Unit,
) {
    SubtitlePrepChecklistRow(
        title = stringResource(R.string.subtitle_prep_translate_title),
        detail = stringResource(
            if (translationReady) R.string.subtitle_prep_translate_ready
            else R.string.subtitle_prep_translate_missing,
        ),
        tone = if (translationReady) StatusTone.Success else StatusTone.Error,
        badgeLabel = stringResource(
            if (translationReady) R.string.subtitle_prep_status_ready else R.string.subtitle_prep_status_blocked,
        ),
        action = if (translationReady) {
            null
        } else {
            {
                AppOutlinedButton(
                    text = stringResource(R.string.subtitle_prep_action_configure_translate),
                    onClick = onConfigureTranslate,
                    compact = true,
                    leadingIcon = Icons.Default.Translate,
                )
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitlePrepChecklistRow(
    title: String,
    detail: String,
    tone: StatusTone,
    badgeLabel: String,
    action: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val (icon, tint) = when (tone) {
        StatusTone.Success -> Icons.Default.CheckCircle to scheme.tertiary
        StatusTone.Active -> Icons.Outlined.Info to scheme.primary
        StatusTone.Error -> Icons.Outlined.ErrorOutline to scheme.error
        StatusTone.Neutral -> Icons.Outlined.Info to scheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )
                StatusBadge(text = badgeLabel, tone = tone)
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
            if (action != null) {
                Spacer(Modifier.height(2.dp))
                action()
            }
        }
    }
}

@Composable
private fun TempMediaModeChoiceCard(
    useTempMedia: Boolean,
    onSelectTempMedia: (Boolean) -> Unit,
) {
    val options = listOf(
        Triple(
            true,
            stringResource(R.string.subtitle_prep_temp_mode_ephemeral_title),
            stringResource(R.string.subtitle_prep_temp_mode_ephemeral_summary),
        ),
        Triple(
            false,
            stringResource(R.string.subtitle_prep_temp_mode_library_title),
            stringResource(R.string.subtitle_prep_temp_mode_library_summary),
        ),
    )
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.subtitle_prep_temp_mode_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            options.forEach { (ephemeral, title, summary) ->
                val selected = useTempMedia == ephemeral
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onSelectTempMedia(ephemeral) },
                        )
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = null,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DlsiteModeChoiceCard(
    selectedMode: String,
    partialDownloadSupported: Boolean,
    onSelectMode: (String) -> Unit,
) {
    val options = listOf(
        Triple(DlsiteDownloadMode.ARCHIVE.name, stringResource(R.string.subtitle_prep_dlsite_mode_archive), true),
        Triple(
            DlsiteDownloadMode.PARTIAL.name,
            stringResource(R.string.subtitle_prep_dlsite_mode_partial),
            partialDownloadSupported,
        ),
    )
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.subtitle_prep_dlsite_mode_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.subtitle_prep_dlsite_mode_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            options.forEach { (mode, label, optionEnabled) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selectedMode == mode,
                            enabled = optionEnabled,
                            role = Role.RadioButton,
                            onClick = { if (optionEnabled) onSelectMode(mode) },
                        )
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selectedMode == mode, enabled = optionEnabled, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (optionEnabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                    )
                }
            }
            if (!partialDownloadSupported) {
                Text(
                    text = stringResource(R.string.subtitle_prep_dlsite_partial_unsupported),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ConfirmationCheckboxCard(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    containerColor: Color,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = checked,
                    role = Role.Checkbox,
                    onValueChange = onCheckedChange,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = contentColor,
                    )
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (contentColor == MaterialTheme.colorScheme.onSurface) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        contentColor.copy(alpha = 0.85f)
                    },
                )
            }
        }
    }
}

@Composable
private fun SubtitlePrepActionBar(
    primaryLabel: String,
    primaryEnabled: Boolean,
    cancelEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        val stackVertically = maxWidth < 340.dp || fontScale >= 1.5f
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppPrimaryButton(
                    text = primaryLabel,
                    onClick = onConfirm,
                    enabled = primaryEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                AppTextButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                    enabled = cancelEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppTextButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                    enabled = cancelEnabled,
                )
                AppPrimaryButton(
                    text = primaryLabel,
                    onClick = onConfirm,
                    enabled = primaryEnabled,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
