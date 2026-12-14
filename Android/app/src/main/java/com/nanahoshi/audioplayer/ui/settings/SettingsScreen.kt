package com.nanahoshi.audioplayer.ui.settings

import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.PortableBackupPreview
import com.nanahoshi.audioplayer.data.PortableImportSummary
import com.nanahoshi.audioplayer.data.PreparedPortableImport
import com.nanahoshi.audioplayer.data.formatCacheBytes
import com.nanahoshi.audioplayer.data.whisperModelLabel
import com.nanahoshi.audioplayer.data.DOWNLOAD_CONCURRENCY_OPTIONS
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.player.formatLoudnessGainDb
import com.nanahoshi.audioplayer.ui.player.pauseRewindSecondOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    onOpenStored: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenAccounts: () -> Unit = {},
    onBack: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel(),
) {
    val limit by viewModel.limitBytes.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val desktop by viewModel.subtitleDisplay.desktop.collectAsStateWithLifecycle()
    val crossSourceFallback by viewModel.subtitleDisplay.crossSourceFallback.collectAsStateWithLifecycle()
    val downloadConcurrency by viewModel.downloadPreferences.maxConcurrentDownloads.collectAsStateWithLifecycle()
    val resumeProgressEnabled by viewModel.privacyPreferences.resumeProgressEnabled.collectAsStateWithLifecycle()
    val recentHistoryEnabled by viewModel.privacyPreferences.recentHistoryEnabled.collectAsStateWithLifecycle()
    val searchHistoryEnabled by viewModel.privacyPreferences.searchHistoryEnabled.collectAsStateWithLifecycle()
    val playbackTuning by viewModel.playbackTuning.collectAsStateWithLifecycle()
    var choosingDownloadConcurrency by rememberSaveable { mutableStateOf(false) }
    var choosingLoudnessLevel by rememberSaveable { mutableStateOf(false) }
    var choosingPauseRewindSeconds by rememberSaveable { mutableStateOf(false) }
    var confirmingClearRecent by rememberSaveable { mutableStateOf(false) }
    var confirmingExportBackup by rememberSaveable { mutableStateOf(false) }
    var exportIncludePrivacy by rememberSaveable { mutableStateOf(false) }
    var pendingExportIncludePrivacy by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val overlayPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.subtitleDisplay.enableDesktop(Settings.canDrawOverlays(context))
    }
    val createBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackup(uri, pendingExportIncludePrivacy)
        }
    }
    val openBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.inspectBackup(uri)
        }
    }
    LaunchedEffect(limit) { viewModel.refreshUsage() }
    val used = viewModel.usedBytes
    val cacheLine = if (used == null) {
        stringResource(R.string.settings_cache_stats_loading)
    } else {
        stringResource(R.string.settings_cache_usage, formatCacheBytes(used), formatCacheBytes(limit))
    }
    Column(Modifier.fillMaxSize()) {
        AppTopBar(title = stringResource(R.string.nav_settings), onBack = onBack)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "appearance-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_appearance),
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                )
            }
            item(key = "appearance") {
                SettingsGroup {
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.Palette, contentDescription = null) },
                        title = stringResource(R.string.settings_theme_color_title),
                        summary = appearanceSummary(appearance),
                        onClick = onOpenAppearance,
                    )
                    HorizontalDivider()
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.ManageAccounts, contentDescription = null) },
                        title = stringResource(R.string.settings_accounts_title),
                        summary = stringResource(R.string.settings_accounts_summary),
                        onClick = onOpenAccounts,
                    )
                }
            }
            item(key = "storage-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_storage),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "storage") {
                SettingsGroup {
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.DownloadDone, contentDescription = null) },
                        title = stringResource(R.string.settings_download_management_title),
                        summary = stringResource(R.string.settings_download_management_summary),
                        onClick = onOpenStored,
                    )
                    HorizontalDivider()
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                        title = stringResource(R.string.settings_concurrent_downloads),
                        summary = stringResource(R.string.settings_concurrent_downloads_summary, downloadConcurrency),
                        onClick = { choosingDownloadConcurrency = true },
                    )
                    HorizontalDivider()
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                        title = stringResource(R.string.settings_clear_cache),
                        summary = cacheLine,
                        onClick = onOpenCache,
                    )
                }
            }
            item(key = "subtitle-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_subtitles),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "models") {
                SettingsGroup {
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.Translate, contentDescription = null) },
                        title = stringResource(R.string.settings_whisper_translate_title),
                        summary = "${viewModel.whisperLabel()}，${viewModel.translateLabel()}",
                        onClick = onOpenModels,
                    )
                    HorizontalDivider()
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.Subtitles, contentDescription = null) },
                        title = stringResource(R.string.settings_desktop_subtitles_title),
                        summary = stringResource(R.string.settings_desktop_subtitles_summary),
                        checked = desktop.enabled,
                        onCheckedChange = { enabled ->
                            if (!enabled || Settings.canDrawOverlays(context)) {
                                viewModel.subtitleDisplay.enableDesktop(enabled)
                            } else {
                                try {
                                    overlayPermission.launch(
                                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)),
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    viewModel.reportOverlaySettingsUnavailable()
                                } catch (_: SecurityException) {
                                    viewModel.reportOverlaySettingsUnavailable()
                                }
                            }
                        },
                    )
                    if (desktop.enabled || desktop.locked) {
                        HorizontalDivider()
                        SettingsSwitchRow(
                            icon = { Icon(Icons.Default.Lock, contentDescription = null) },
                            title = stringResource(R.string.settings_lock_desktop_subtitles),
                            summary = stringResource(R.string.settings_lock_desktop_subtitles_summary),
                            checked = desktop.locked,
                            onCheckedChange = viewModel.subtitleDisplay::lockDesktop,
                        )
                    }
                    HorizontalDivider()
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.SwapHoriz, contentDescription = null) },
                        title = stringResource(R.string.settings_cross_source_subtitles_title),
                        summary = stringResource(R.string.settings_cross_source_subtitles_summary),
                        checked = crossSourceFallback,
                        onCheckedChange = viewModel.subtitleDisplay::setCrossSourceFallback,
                    )
                }
            }
            item(key = "playback-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_playback),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "playback") {
                SettingsGroup {
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                        title = stringResource(R.string.player_loudness_boost),
                        summary = stringResource(R.string.player_loudness_boost_note),
                        checked = playbackTuning.loudnessBoostEnabled,
                        onCheckedChange = viewModel::setLoudnessBoostEnabled,
                    )
                    if (playbackTuning.loudnessBoostEnabled) {
                        HorizontalDivider()
                        SettingsNavigationRow(
                            icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                            title = stringResource(R.string.settings_loudness_boost_level_title),
                            summary = stringResource(
                                R.string.settings_loudness_boost_level_summary,
                                formatLoudnessGainDb(playbackTuning.loudnessBoostLevelMb),
                            ),
                            onClick = { choosingLoudnessLevel = true },
                        )
                    }
                    HorizontalDivider()
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.Replay, contentDescription = null) },
                        title = stringResource(R.string.player_pause_rewind),
                        summary = stringResource(R.string.player_pause_rewind_note),
                        checked = playbackTuning.pauseRewindEnabled,
                        onCheckedChange = viewModel::setPauseRewindEnabled,
                    )
                    if (playbackTuning.pauseRewindEnabled) {
                        HorizontalDivider()
                        SettingsNavigationRow(
                            icon = { Icon(Icons.Default.History, contentDescription = null) },
                            title = stringResource(R.string.settings_pause_rewind_duration_title),
                            summary = stringResource(
                                R.string.settings_pause_rewind_duration_summary,
                                playbackTuning.pauseRewindSeconds,
                            ),
                            onClick = { choosingPauseRewindSeconds = true },
                        )
                    }
                }
            }
            item(key = "privacy-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_privacy),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "privacy") {
                SettingsGroup {
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.Restore, contentDescription = null) },
                        title = stringResource(R.string.settings_privacy_resume_progress_title),
                        summary = stringResource(R.string.settings_privacy_resume_progress_summary),
                        checked = resumeProgressEnabled,
                        onCheckedChange = viewModel.privacyPreferences::setResumeProgressEnabled,
                    )
                    HorizontalDivider()
                    SettingsSwitchRow(
                        icon = { Icon(Icons.Default.History, contentDescription = null) },
                        title = stringResource(R.string.settings_privacy_recent_history_title),
                        summary = stringResource(R.string.settings_privacy_recent_history_summary),
                        checked = recentHistoryEnabled,
                        onCheckedChange = viewModel.privacyPreferences::setRecentHistoryEnabled,
                    )
                    HorizontalDivider()
                    ListItem(
                        headlineContent = {
                            Text(
                                text = stringResource(R.string.settings_privacy_clear_recent_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        supportingContent = {
                            Text(stringResource(R.string.settings_privacy_clear_recent_summary))
                        },
                        leadingContent = {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(enabled = !viewModel.clearingRecentHistory) {
                                confirmingClearRecent = true
                            },
                    )
                    HorizontalDivider()
                    SettingsSwitchRow(
                        icon = { Icon(Icons.AutoMirrored.Filled.ManageSearch, contentDescription = null) },
                        title = stringResource(R.string.settings_privacy_search_history_title),
                        summary = stringResource(R.string.settings_privacy_search_history_summary),
                        checked = searchHistoryEnabled,
                        onCheckedChange = viewModel.privacyPreferences::setSearchHistoryEnabled,
                    )
                }
            }
            item(key = "data-migration-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_data_migration),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "data-migration") {
                val backupBusy = viewModel.exportingBackup || viewModel.importingBackup
                SettingsGroup {
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.FileUpload, contentDescription = null) },
                        title = stringResource(R.string.settings_backup_export_title),
                        summary = stringResource(R.string.settings_backup_export_summary),
                        onClick = {
                            if (!backupBusy) {
                                exportIncludePrivacy = false
                                confirmingExportBackup = true
                            }
                        },
                    )
                    HorizontalDivider()
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                        title = stringResource(R.string.settings_backup_import_title),
                        summary = stringResource(R.string.settings_backup_import_summary),
                        onClick = {
                            if (!backupBusy) {
                                try {
                                    openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                } catch (_: ActivityNotFoundException) {
                                    viewModel.reportDocumentPickerUnavailable()
                                } catch (_: SecurityException) {
                                    viewModel.reportDocumentPickerUnavailable()
                                }
                            }
                        },
                    )
                }
            }
            item(key = "app-title") {
                SettingsSectionTitle(
                    title = stringResource(R.string.settings_section_app),
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
                )
            }
            item(key = "about") {
                SettingsGroup {
                    SettingsNavigationRow(
                        icon = { Icon(Icons.Default.Info, contentDescription = null) },
                        title = stringResource(R.string.settings_about_title),
                        summary = stringResource(
                            R.string.settings_about_summary,
                            viewModel.version.display.ifBlank { stringResource(R.string.about_unknown_version) },
                        ),
                        onClick = onOpenAbout,
                    )
                }
            }
        }
    }
    if (choosingDownloadConcurrency) {
        SettingsRadioDialog(
            title = stringResource(R.string.settings_concurrent_downloads),
            options = DOWNLOAD_CONCURRENCY_OPTIONS.toList(),
            selected = downloadConcurrency,
            optionTitle = { count -> stringResource(R.string.settings_concurrency_option, count) },
            onSelect = { count ->
                viewModel.downloadPreferences.setMaxConcurrentDownloads(count)
                choosingDownloadConcurrency = false
            },
            onDismiss = { choosingDownloadConcurrency = false },
        )
    }
    if (choosingLoudnessLevel) {
        val options = (listOf(0, 300, 400, 600, 900, 1200) + playbackTuning.loudnessBoostLevelMb)
            .distinct()
            .sorted()
        SettingsRadioDialog(
            title = stringResource(R.string.settings_loudness_boost_level_title),
            options = options,
            selected = playbackTuning.loudnessBoostLevelMb,
            optionTitle = { levelMb -> formatLoudnessGainDb(levelMb) },
            onSelect = { levelMb ->
                viewModel.setLoudnessBoostLevelMb(levelMb)
                choosingLoudnessLevel = false
            },
            onDismiss = { choosingLoudnessLevel = false },
        )
    }
    if (choosingPauseRewindSeconds) {
        SettingsRadioDialog(
            title = stringResource(R.string.settings_pause_rewind_duration_title),
            options = pauseRewindSecondOptions,
            selected = playbackTuning.pauseRewindSeconds,
            optionTitle = { sec -> stringResource(R.string.player_pause_rewind_seconds_option, sec) },
            onSelect = { sec ->
                viewModel.setPauseRewindSeconds(sec)
                choosingPauseRewindSeconds = false
            },
            onDismiss = { choosingPauseRewindSeconds = false },
        )
    }
    if (confirmingClearRecent) {
        ConfirmActionDialog(
            title = stringResource(R.string.settings_privacy_clear_recent_confirm_title),
            message = stringResource(R.string.settings_privacy_clear_recent_confirm_message),
            confirmLabel = stringResource(R.string.settings_privacy_clear_recent_confirm_action),
            destructive = true,
            enabled = !viewModel.clearingRecentHistory,
            onConfirm = {
                viewModel.clearRecentHistory {
                    confirmingClearRecent = false
                }
            },
            onDismiss = { confirmingClearRecent = false },
        )
    }
    if (confirmingExportBackup) {
        BackupExportConfirmDialog(
            includePrivacyHistory = exportIncludePrivacy,
            onIncludePrivacyChange = { exportIncludePrivacy = it },
            busy = viewModel.exportingBackup,
            onConfirm = {
                pendingExportIncludePrivacy = exportIncludePrivacy
                confirmingExportBackup = false
                try {
                    createBackupLauncher.launch(defaultBackupFileName())
                } catch (_: ActivityNotFoundException) {
                    viewModel.reportDocumentPickerUnavailable()
                } catch (_: SecurityException) {
                    viewModel.reportDocumentPickerUnavailable()
                }
            },
            onDismiss = { confirmingExportBackup = false },
        )
    }
    viewModel.pendingImport?.let { pending ->
        var importIncludePrivacy by rememberSaveable(pending.preview.exportedAtMs) { mutableStateOf(false) }
        BackupImportPreviewDialog(
            preview = pending.preview,
            includePrivacyHistory = importIncludePrivacy,
            onIncludePrivacyChange = { importIncludePrivacy = it },
            busy = viewModel.importingBackup,
            onConfirm = {
                viewModel.importBackup(importIncludePrivacy && pending.preview.hasPrivacyData)
            },
            onDismiss = {
                if (!viewModel.importingBackup) viewModel.dismissPendingImport()
            },
        )
    }
    viewModel.lastImportSummary?.let { summary ->
        BackupImportResultDialog(
            summary = summary,
            onDismiss = viewModel::dismissImportSummary,
        )
    }
}

@Composable
private fun BackupExportConfirmDialog(
    includePrivacyHistory: Boolean,
    onIncludePrivacyChange: (Boolean) -> Unit,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.settings_backup_export_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_export_scope_note),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.settings_backup_export_privacy_reassurance),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BackupPrivacyCheckboxRow(
                    title = stringResource(R.string.settings_backup_export_include_privacy),
                    summary = stringResource(R.string.settings_backup_export_include_privacy_summary),
                    checked = includePrivacyHistory,
                    enabled = !busy,
                    onCheckedChange = onIncludePrivacyChange,
                )
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.settings_backup_export_confirm),
                onClick = onConfirm,
                enabled = !busy,
            )
        },
        dismissButton = {
            AppTextButton(
                text = stringResource(R.string.common_cancel),
                onClick = onDismiss,
                enabled = !busy,
            )
        },
    )
}

@Composable
private fun BackupImportPreviewDialog(
    preview: PortableBackupPreview,
    includePrivacyHistory: Boolean,
    onIncludePrivacyChange: (Boolean) -> Unit,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val platform = preview.appPlatform.ifBlank { stringResource(R.string.settings_backup_platform_unknown) }
    val exportedAt = formatBackupTimestamp(preview.exportedAtMs)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.settings_backup_import_preview_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_import_preview_meta, exportedAt, platform),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.settings_backup_import_counts,
                        preview.playlists,
                        preview.playlistItems,
                        preview.listeningProgress,
                        preview.bookmarks,
                        preview.subtitleOffsets,
                        preview.workPrefs,
                        preview.collections,
                        preview.hiddenEntries,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (preview.hasPrivacyData) {
                    BackupPrivacyCheckboxRow(
                        title = stringResource(R.string.settings_backup_import_include_privacy),
                        summary = stringResource(
                            R.string.settings_backup_import_include_privacy_summary,
                            preview.recentPlayback,
                            preview.searchHistory,
                        ),
                        checked = includePrivacyHistory,
                        enabled = !busy,
                        onCheckedChange = onIncludePrivacyChange,
                    )
                }
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.settings_backup_import_confirm),
                onClick = onConfirm,
                enabled = !busy,
            )
        },
        dismissButton = {
            AppTextButton(
                text = stringResource(R.string.common_cancel),
                onClick = onDismiss,
                enabled = !busy,
            )
        },
    )
}

@Composable
private fun BackupImportResultDialog(
    summary: PortableImportSummary,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_backup_import_result_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.settings_backup_import_result_counts,
                        summary.playlists,
                        summary.playlistItems,
                        summary.listeningProgress,
                        summary.bookmarks,
                        summary.subtitleOffsets,
                        summary.workPrefs,
                        summary.collections,
                        summary.hiddenEntries,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (summary.recentPlayback > 0 || summary.searchHistory > 0) {
                    Text(
                        text = stringResource(
                            R.string.settings_backup_import_result_privacy,
                            summary.recentPlayback,
                            summary.searchHistory,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (summary.skippedPlaylistItems > 0) {
                    Text(
                        text = stringResource(
                            R.string.settings_backup_import_result_skipped,
                            summary.skippedPlaylistItems,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.common_close),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun BackupPrivacyCheckboxRow(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.width(10.dp))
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

private fun defaultBackupFileName(nowMs: Long = System.currentTimeMillis()): String {
    val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(nowMs))
    return "audioplayer-backup-$day.json"
}

private fun formatBackupTimestamp(timestampMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))

data class PendingBackupImport(
    val prepared: PreparedPortableImport,
) {
    val preview: PortableBackupPreview get() = prepared.preview
}

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    val limitBytes = graph.cache.limitBytes
    val appearance = graph.appearance.state
    val downloadPreferences = graph.downloads.preferences
    val privacyPreferences = graph.privacyPreferences
    val playbackTuning = graph.playbackTuning.state
    internal val subtitleDisplay = graph.subtitleDisplay
    internal val version = installedAppVersion(app)

    fun setLoudnessBoostEnabled(enabled: Boolean) = graph.playbackTuning.setLoudnessBoostEnabled(enabled)
    fun setLoudnessBoostLevelMb(levelMb: Int) = graph.playbackTuning.setLoudnessBoostLevelMb(levelMb)
    fun setPauseRewindEnabled(enabled: Boolean) = graph.playbackTuning.setPauseRewindEnabled(enabled)
    fun setPauseRewindSeconds(seconds: Int) = graph.playbackTuning.setPauseRewindSeconds(seconds)
    var usedBytes by mutableStateOf<Long?>(null)
        private set
    var clearingRecentHistory by mutableStateOf(false)
        private set
    var exportingBackup by mutableStateOf(false)
        private set
    var importingBackup by mutableStateOf(false)
        private set
    var pendingImport by mutableStateOf<PendingBackupImport?>(null)
        private set
    var lastImportSummary by mutableStateOf<PortableImportSummary?>(null)
        private set

    fun whisperLabel(): String = whisperModelLabel(getApplication<Application>(), graph.credentials.resolvedWhisperModel())

    fun translateLabel(): String = getApplication<Application>().getString(
        if (graph.credentials.hasTranslate()) R.string.settings_translate_configured
        else R.string.settings_translate_unconfigured,
    )

    internal fun reportOverlaySettingsUnavailable() {
        graph.show(R.string.settings_overlay_permission_failed)
    }

    internal fun reportDocumentPickerUnavailable() {
        graph.show(R.string.settings_backup_picker_unavailable)
    }

    fun exportBackup(uri: Uri, includePrivacyHistory: Boolean) {
        if (exportingBackup || importingBackup) return
        exportingBackup = true
        graph.launchGuarded(
            scope = viewModelScope,
            fallback = R.string.settings_backup_export_failed,
            onFinally = { exportingBackup = false },
        ) {
            val preview = graph.portableBackup.exportToUri(uri, includePrivacyHistory)
            graph.show(
                R.string.settings_backup_export_success,
                preview.playlists,
                preview.listeningProgress,
                preview.bookmarks,
            )
        }
    }

    fun inspectBackup(uri: Uri) {
        if (exportingBackup || importingBackup) return
        importingBackup = true
        graph.launchGuarded(
            scope = viewModelScope,
            fallback = R.string.settings_backup_read_failed,
            onFinally = { importingBackup = false },
        ) {
            val prepared = graph.portableBackup.readAndInspectUri(uri)
            pendingImport = PendingBackupImport(prepared)
        }
    }

    fun importBackup(importPrivacyHistory: Boolean) {
        val current = pendingImport ?: return
        if (exportingBackup || importingBackup) return
        importingBackup = true
        graph.launchGuarded(
            scope = viewModelScope,
            fallback = R.string.settings_backup_import_failed,
            onFinally = { importingBackup = false },
        ) {
            val summary = graph.portableBackup.importBundle(current.prepared.bundle, importPrivacyHistory)
            pendingImport = null
            lastImportSummary = summary
        }
    }

    fun dismissPendingImport() {
        pendingImport = null
    }

    fun dismissImportSummary() {
        lastImportSummary = null
    }

    fun clearRecentHistory(onDone: () -> Unit = {}) {
        if (clearingRecentHistory) return
        clearingRecentHistory = true
        graph.launchGuarded(
            scope = viewModelScope,
            fallback = R.string.settings_privacy_clear_recent_failed,
            onFinally = {
                clearingRecentHistory = false
                onDone()
            },
        ) {
            withContext(Dispatchers.IO) {
                graph.listeningProgress.clearRecentHistory()
            }
            graph.show(R.string.settings_privacy_recent_cleared)
        }
    }

    fun refreshUsage() {
        viewModelScope.launch {
            usedBytes = withContext(Dispatchers.IO) { graph.cache.usage() }
        }
    }
}
