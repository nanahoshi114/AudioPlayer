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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.formatCacheBytes
import com.nanahoshi.audioplayer.data.whisperModelLabel
import com.nanahoshi.audioplayer.data.DOWNLOAD_CONCURRENCY_OPTIONS
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    var choosingDownloadConcurrency by rememberSaveable { mutableStateOf(false) }
    var confirmingClearRecent by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val overlayPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.subtitleDisplay.enableDesktop(Settings.canDrawOverlays(context))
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
}

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    val limitBytes = graph.cache.limitBytes
    val appearance = graph.appearance.state
    val downloadPreferences = graph.downloads.preferences
    val privacyPreferences = graph.privacyPreferences
    internal val subtitleDisplay = graph.subtitleDisplay
    internal val version = installedAppVersion(app)
    var usedBytes by mutableStateOf<Long?>(null)
        private set
    var clearingRecentHistory by mutableStateOf(false)
        private set

    fun whisperLabel(): String = whisperModelLabel(getApplication<Application>(), graph.credentials.resolvedWhisperModel())

    fun translateLabel(): String = getApplication<Application>().getString(
        if (graph.credentials.hasTranslate()) R.string.settings_translate_configured
        else R.string.settings_translate_unconfigured,
    )

    internal fun reportOverlaySettingsUnavailable() {
        graph.show(R.string.settings_overlay_permission_failed)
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
