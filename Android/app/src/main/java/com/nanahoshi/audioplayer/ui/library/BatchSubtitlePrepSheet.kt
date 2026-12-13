package com.nanahoshi.audioplayer.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.CloudUpload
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.ModalSheetHeader

internal fun canConfirmBatchSubtitlePrep(
    summary: BatchSubtitlePrepSummary,
    downloadConfirmed: Boolean,
    cloudUploadConfirmed: Boolean,
    dlsiteMode: DlsiteDownloadMode?,
): Boolean {
    if (summary.needsLocalNetworkPermission > 0) return false
    if (summary.needsCloudAuthorization > 0 && !cloudUploadConfirmed) return false
    val actionable = summary.ready + if (downloadConfirmed) summary.needsDownload else 0
    if (actionable <= 0) return false
    if (downloadConfirmed && summary.dlsiteModeRequired > 0) {
        if (dlsiteMode == null) return false
        if (!summary.partialSupported && dlsiteMode == DlsiteDownloadMode.PARTIAL) return false
    }
    return true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchSubtitlePrepSheet(
    summary: BatchSubtitlePrepSummary,
    onConfirm: (
        shown: BatchSubtitlePrepSummary,
        downloadConfirmed: Boolean,
        cloudUploadConfirmed: Boolean,
        dlsiteMode: DlsiteDownloadMode?,
    ) -> Unit,
    onDismiss: () -> Unit,
    onConfigureModel: () -> Unit,
    onRequestLocalNetworkPermission: () -> Unit,
) {
    val stateKey = "${summary.engineId}:${summary.total}:${summary.ready}:${summary.needsDownload}:${summary.unavailable}:${summary.needsLocalNetworkPermission}:${summary.needsCloudAuthorization}:${summary.dlsiteModeRequired}"
    var downloadConfirmed by rememberSaveable(stateKey) { mutableStateOf(summary.needsDownload > 0) }
    // 云端上传单次授权严格默认不勾选，禁止自动授权。
    var cloudUploadConfirmed by rememberSaveable(stateKey) { mutableStateOf(false) }
    var selectedDlsiteModeName by rememberSaveable(stateKey) { mutableStateOf(DlsiteDownloadMode.ARCHIVE.name) }

    val effectiveDlsiteMode = if (summary.dlsiteModeRequired > 0) {
        if (summary.partialSupported) {
            runCatching { DlsiteDownloadMode.valueOf(selectedDlsiteModeName) }.getOrDefault(DlsiteDownloadMode.ARCHIVE)
        } else {
            DlsiteDownloadMode.ARCHIVE
        }
    } else {
        null
    }

    val canConfirm = canConfirmBatchSubtitlePrep(
        summary = summary,
        downloadConfirmed = downloadConfirmed,
        cloudUploadConfirmed = cloudUploadConfirmed,
        dlsiteMode = effectiveDlsiteMode,
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(Modifier.fillMaxWidth()) {
            ModalSheetHeader(
                title = stringResource(R.string.batch_subtitle_prep_title),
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
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.batch_subtitle_prep_summary_line,
                                summary.total,
                                summary.ready,
                                summary.needsDownload,
                                summary.unavailable,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (summary.titles.isEmpty()) {
                            Text(
                                text = stringResource(R.string.batch_subtitle_prep_no_eligible),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            HorizontalDivider()
                            Text(
                                text = stringResource(R.string.batch_subtitle_prep_preview_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            summary.titles.take(5).forEach { title ->
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (summary.titles.size > 5) {
                                Text(
                                    text = stringResource(R.string.batch_subtitle_prep_preview_more, summary.titles.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (summary.needsLocalNetworkPermission > 0) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Wifi, contentDescription = null)
                                Text(
                                    text = stringResource(R.string.batch_subtitle_prep_lan_title, summary.needsLocalNetworkPermission),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Text(
                                text = stringResource(R.string.batch_subtitle_prep_lan_desc),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            AppTonalButton(
                                text = stringResource(R.string.batch_subtitle_prep_lan_action),
                                onClick = onRequestLocalNetworkPermission,
                            )
                        }
                    }
                }

                if (summary.needsDownload > 0) {
                    BatchConfirmCheckboxCard(
                        title = stringResource(R.string.batch_subtitle_prep_download_title, summary.needsDownload),
                        summary = stringResource(R.string.batch_subtitle_prep_download_desc),
                        checked = downloadConfirmed,
                        onCheckedChange = { downloadConfirmed = it },
                    )
                }

                if (downloadConfirmed && summary.dlsiteModeRequired > 0) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.batch_subtitle_prep_dlsite_title, summary.dlsiteModeRequired),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (!summary.partialSupported) {
                                Text(
                                    text = stringResource(R.string.batch_subtitle_prep_dlsite_archive_only),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BatchRadioRow(
                                label = stringResource(R.string.batch_subtitle_prep_dlsite_archive),
                                selected = effectiveDlsiteMode == DlsiteDownloadMode.ARCHIVE,
                                enabled = true,
                                onClick = { selectedDlsiteModeName = DlsiteDownloadMode.ARCHIVE.name },
                            )
                            if (summary.partialSupported) {
                                BatchRadioRow(
                                    label = stringResource(R.string.batch_subtitle_prep_dlsite_partial),
                                    selected = effectiveDlsiteMode == DlsiteDownloadMode.PARTIAL,
                                    enabled = true,
                                    onClick = { selectedDlsiteModeName = DlsiteDownloadMode.PARTIAL.name },
                                )
                            }
                        }
                    }
                }

                if (summary.needsCloudAuthorization > 0) {
                    BatchConfirmCheckboxCard(
                        title = stringResource(R.string.batch_subtitle_prep_cloud_title, summary.needsCloudAuthorization),
                        summary = stringResource(R.string.batch_subtitle_prep_cloud_desc),
                        checked = cloudUploadConfirmed,
                        onCheckedChange = { cloudUploadConfirmed = it },
                        leadingIcon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null) },
                    )
                }

                AppOutlinedButton(
                    text = stringResource(R.string.batch_subtitle_prep_configure_model),
                    onClick = onConfigureModel,
                    leadingIcon = Icons.Default.Tune,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppTextButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                )
                AppPrimaryButton(
                    text = stringResource(R.string.batch_subtitle_prep_confirm),
                    onClick = {
                        onConfirm(
                            summary,
                            downloadConfirmed,
                            cloudUploadConfirmed,
                            effectiveDlsiteMode,
                        )
                    },
                    enabled = canConfirm,
                )
            }
        }
    }
}

@Composable
private fun BatchConfirmCheckboxCard(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            leadingIcon?.invoke()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BatchRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
