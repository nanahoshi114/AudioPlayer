package com.nanahoshi.audioplayer.ui.download

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.OfflineHubTab
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.StoredKind
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.SelectionState
import com.nanahoshi.audioplayer.ui.settings.CacheSettingsBody
import com.nanahoshi.audioplayer.ui.settings.CacheViewModel

/**
 * 统一的「下载与离线中心」界面，聚合进行中任务（下载 / 字幕）、已下载文件与存储缓存三个一级页签。
 * 缓存页签仅调用 [CacheViewModel.clear] 清理 `cacheDir`，不遍历或清空 `filesDir`。
 */
@Composable
internal fun OfflineHubScreen(
    initialTab: OfflineHubTab,
    initialSubtitles: Boolean = false,
    requestToken: Long = 0L,
    onBack: () -> Unit,
    onVerifyJaDownload: (String) -> Unit = {},
    onOpenWork: (String) -> Unit = {},
    downloadViewModel: DownloadViewModel = viewModel(),
    storedViewModel: StoredFilesViewModel = viewModel(),
    cacheViewModel: CacheViewModel = viewModel(),
) {
    var activeTab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var subtitles by rememberSaveable(initialSubtitles) { mutableStateOf(initialSubtitles) }
    var handledRequestToken by rememberSaveable { mutableLongStateOf(requestToken) }
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    var showStoredAudio by rememberSaveable { mutableStateOf(true) }
    var storedSelecting by remember { mutableStateOf(false) }
    val storedSelection = remember { SelectionState<String>() }

    val clearableCount = if (activeTab == OfflineHubTab.TASKS) {
        rememberClearableTaskCount(downloadViewModel, subtitles)
    } else {
        0
    }
    val storedCategoryItems = remember(storedViewModel.items, showStoredAudio) {
        storedViewModel.items.filter { (it.kind == StoredKind.AUDIO) == showStoredAudio }
    }
    val storedChosen = remember(storedCategoryItems, storedSelection.ids) {
        storedCategoryItems.filter { it.path in storedSelection }
    }
    val clearStoredSelection = {
        storedSelecting = false
        storedSelection.clear()
    }
    LaunchedEffect(requestToken) {
        if (requestToken > handledRequestToken) {
            handledRequestToken = requestToken
            activeTab = initialTab
            subtitles = initialSubtitles
            if (storedSelecting) clearStoredSelection()
        }
    }
    LaunchedEffect(activeTab) {
        if (activeTab == OfflineHubTab.STORED) {
            storedViewModel.refresh()
        }
    }
    val selectingStoredNow = activeTab == OfflineHubTab.STORED && storedSelecting
    BackHandler(enabled = selectingStoredNow, onBack = clearStoredSelection)

    Column(Modifier.fillMaxSize()) {
        if (selectingStoredNow) {
            StoredFilesSelectionTopBar(
                chosen = storedChosen,
                viewModel = storedViewModel,
                onOpenWork = onOpenWork,
                onClearSelection = clearStoredSelection,
            )
        } else {
            AppTopBar(
                title = stringResource(R.string.offline_hub_title),
                onBack = onBack,
                actions = {
                    when (activeTab) {
                        OfflineHubTab.TASKS -> {
                            if (clearableCount > 0) {
                                AppOutlinedButton(
                                    stringResource(R.string.download_clear_completed),
                                    onClick = { confirmingClear = true },
                                    compact = true,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                            }
                        }
                        OfflineHubTab.STORED -> {
                            IconButton(
                                onClick = storedViewModel::refresh,
                                enabled = !storedViewModel.loading,
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.a11y_refresh),
                                )
                            }
                        }
                        OfflineHubTab.CACHE -> Unit
                    }
                },
            )
        }
        SegmentedTabBar(
            options = OfflineHubTab.entries,
            selected = activeTab,
            label = { tab ->
                stringResource(
                    when (tab) {
                        OfflineHubTab.TASKS -> R.string.offline_hub_tab_tasks
                        OfflineHubTab.STORED -> R.string.offline_hub_tab_stored
                        OfflineHubTab.CACHE -> R.string.offline_hub_tab_cache
                    },
                )
            },
            onSelect = { target ->
                if (target != OfflineHubTab.STORED && storedSelecting) {
                    clearStoredSelection()
                }
                activeTab = target
            },
            enabled = !selectingStoredNow,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        when (activeTab) {
            OfflineHubTab.TASKS -> DownloadTasksBody(
                subtitles = subtitles,
                onSubtitlesChange = { subtitles = it },
                viewModel = downloadViewModel,
                onVerifyJaDownload = onVerifyJaDownload,
                modifier = Modifier.weight(1f),
            )
            OfflineHubTab.STORED -> StoredFilesBody(
                viewModel = storedViewModel,
                showAudio = showStoredAudio,
                onShowAudioChange = { showStoredAudio = it },
                selecting = storedSelecting,
                onSelectingChange = { storedSelecting = it },
                selection = storedSelection,
                onClearSelection = clearStoredSelection,
                modifier = Modifier.weight(1f),
            )
            OfflineHubTab.CACHE -> CacheSettingsBody(
                viewModel = cacheViewModel,
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (confirmingClear) {
        ConfirmClearCompletedDialog(
            subtitles = subtitles,
            onConfirm = {
                confirmingClear = false
                if (subtitles) downloadViewModel.clearCompletedSubtitles()
                else downloadViewModel.clearCompletedDownloads()
            },
            onDismiss = { confirmingClear = false },
        )
    }
}
