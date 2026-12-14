package com.nanahoshi.audioplayer.ui.asmr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.formatCacheBytes
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.StatusBadge
import com.nanahoshi.audioplayer.ui.components.StatusTone
import com.nanahoshi.audioplayer.ui.settings.SettingsGroup
import com.nanahoshi.audioplayer.ui.settings.SettingsNavigationRow
import com.nanahoshi.audioplayer.ui.settings.SettingsSectionTitle
import com.nanahoshi.audioplayer.ui.theme.LocalSourceColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MineScreen(
    onOpenPurchases: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenYouTubeList: (String) -> Unit,
    onOpenAccounts: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenAppearance: () -> Unit = {},
    onOpenStored: () -> Unit = {},
    onOpenCache: () -> Unit = {},
    viewModel: MineAssetsViewModel = viewModel(),
) {
    val assets by viewModel.assets.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) { viewModel.refresh() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val state = assets
    if (state == null) {
        LoadingState(stringResource(R.string.mine_assets_loading), Modifier.fillMaxSize())
        return
    }

    val sourceColors = LocalSourceColors.current
    val hasExpired = state.dlsite == AccountHealth.EXPIRED || state.bili == AccountHealth.EXPIRED

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item(key = "account-health-title") {
            SettingsSectionTitle(
                title = stringResource(R.string.mine_section_account_health),
                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
            )
        }
        item(key = "account-health-card") {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccountHealthPill(
                            label = "DLsite",
                            health = state.dlsite,
                        )
                        AccountHealthPill(
                            label = stringResource(R.string.library_badge_bilibili),
                            health = state.bili,
                        )
                    }
                    Text(
                        text = when {
                            hasExpired -> stringResource(R.string.mine_health_expired_notice)
                            state.needsAccountSettings -> stringResource(R.string.mine_health_unconfigured_notice)
                            else -> stringResource(R.string.mine_health_all_good_notice)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasExpired) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (hasExpired) {
                        AppPrimaryButton(
                            text = stringResource(R.string.mine_action_fix_accounts),
                            onClick = onOpenAccounts,
                            leadingIcon = Icons.Default.ManageAccounts,
                            destructive = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        AppOutlinedButton(
                            text = stringResource(R.string.mine_action_manage_accounts),
                            onClick = onOpenAccounts,
                            leadingIcon = Icons.Default.ManageAccounts,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "assets-title") {
            SettingsSectionTitle(
                title = stringResource(R.string.mine_section_personal_assets),
                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
            )
        }
        item(key = "assets-group") {
            SettingsGroup {
                val dlsiteSummary = when {
                    state.dlsite != AccountHealth.HEALTHY -> stringResource(R.string.mine_asset_dlsite_unconfigured)
                    state.purchaseCount == null -> stringResource(R.string.mine_asset_dlsite_snapshot_missing)
                    else -> stringResource(R.string.mine_asset_dlsite_count, state.purchaseCount)
                }
                SettingsNavigationRow(
                    icon = {
                        Icon(
                            Icons.Default.ShoppingBag,
                            contentDescription = null,
                            tint = sourceColors.dlsite,
                        )
                    },
                    title = stringResource(R.string.mine_asset_dlsite_title),
                    summary = dlsiteSummary,
                    onClick = if (state.dlsite == AccountHealth.HEALTHY) onOpenPurchases else onOpenAccounts,
                )
                HorizontalDivider()
                SettingsNavigationRow(
                    icon = {
                        Icon(
                            Icons.Default.SmartDisplay,
                            contentDescription = null,
                            tint = sourceColors.bilibili,
                        )
                    },
                    title = stringResource(R.string.mine_asset_bili_title),
                    summary = stringResource(
                        R.string.mine_asset_bili_summary,
                        state.savedVideoCount,
                        state.collectionCount,
                    ),
                    onClick = if (state.bili == AccountHealth.HEALTHY) onOpenFavorites else onOpenAccounts,
                )
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(
                            Icons.Default.VideoLibrary,
                            contentDescription = null,
                            tint = sourceColors.youtube,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.mine_asset_youtube_title),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.mine_asset_youtube_summary,
                                    state.youtubePlaylistCount,
                                    state.youtubeTrackCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppOutlinedButton(
                            text = stringResource(R.string.mine_asset_youtube_liked),
                            onClick = { onOpenYouTubeList("LL") },
                            compact = true,
                        )
                        AppOutlinedButton(
                            text = stringResource(R.string.mine_asset_youtube_watch_later),
                            onClick = { onOpenYouTubeList("WL") },
                            compact = true,
                        )
                    }
                }
            }
        }

        item(key = "storage-cache-title") {
            SettingsSectionTitle(
                title = stringResource(R.string.mine_section_storage_cache),
                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
            )
        }
        item(key = "storage-cache-group") {
            SettingsGroup {
                SettingsNavigationRow(
                    icon = { Icon(Icons.Default.DownloadDone, contentDescription = null) },
                    title = stringResource(R.string.settings_download_management_title),
                    summary = stringResource(
                        R.string.mine_asset_stored_summary,
                        state.storedCount,
                        formatCacheBytes(state.storedBytes),
                    ),
                    onClick = onOpenStored,
                )
                HorizontalDivider()
                SettingsNavigationRow(
                    icon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                    title = stringResource(R.string.mine_asset_cache_title),
                    summary = stringResource(
                        R.string.mine_asset_cache_summary,
                        formatCacheBytes(state.cacheBytes),
                    ),
                    onClick = onOpenCache,
                )
            }
        }

        item(key = "app-settings-title") {
            SettingsSectionTitle(
                title = stringResource(R.string.mine_section_app_settings),
                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
            )
        }
        item(key = "app-settings-group") {
            SettingsGroup {
                SettingsNavigationRow(
                    icon = { Icon(Icons.Default.ManageAccounts, contentDescription = null) },
                    title = stringResource(R.string.settings_accounts_title),
                    summary = stringResource(R.string.settings_accounts_summary),
                    onClick = onOpenAccounts,
                )
                HorizontalDivider()
                SettingsNavigationRow(
                    icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                    title = stringResource(R.string.mine_all_settings),
                    summary = stringResource(R.string.mine_all_settings_summary),
                    onClick = onOpenSettings,
                )
                HorizontalDivider()
                SettingsNavigationRow(
                    icon = { Icon(Icons.Default.Palette, contentDescription = null) },
                    title = stringResource(R.string.settings_theme_color_title),
                    summary = stringResource(R.string.mine_appearance_summary),
                    onClick = onOpenAppearance,
                )
            }
        }
    }
}

@Composable
private fun AccountHealthPill(
    label: String,
    health: AccountHealth,
) {
    val (statusText, tone) = when (health) {
        AccountHealth.HEALTHY -> stringResource(R.string.mine_health_healthy) to StatusTone.Success
        AccountHealth.UNCONFIGURED -> stringResource(R.string.mine_health_unconfigured) to StatusTone.Neutral
        AccountHealth.EXPIRED -> stringResource(R.string.mine_health_expired) to StatusTone.Error
    }
    StatusBadge(
        text = "$label · $statusText",
        tone = tone,
    )
}
