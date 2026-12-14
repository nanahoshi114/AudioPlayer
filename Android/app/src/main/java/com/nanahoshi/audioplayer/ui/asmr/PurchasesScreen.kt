package com.nanahoshi.audioplayer.ui.asmr

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.DlsitePurchase
import com.nanahoshi.audioplayer.dlsite.DlsitePurchaseSnapshot
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.text.resolveUserError
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.BadgeItem
import com.nanahoshi.audioplayer.ui.components.DropdownFilterButton
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.SelectionAction
import com.nanahoshi.audioplayer.ui.components.SelectionTopBar
import com.nanahoshi.audioplayer.ui.components.WorkCard
import com.nanahoshi.audioplayer.ui.rememberNotificationPermissionRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class PurchaseSort(@param:StringRes val labelRes: Int) {
    SALES_DATE_DESC(R.string.online_purchases_sort_sales_desc),
    RELEASE_DESC(R.string.online_purchases_sort_release_desc),
    UPGRADE_DESC(R.string.online_purchases_sort_upgrade_desc),
    TITLE_ASC(R.string.online_purchases_sort_title_asc),
}

internal fun filterAndSortPurchases(
    items: List<DlsitePurchase>,
    audioOnly: Boolean,
    query: String,
    sort: PurchaseSort,
): List<DlsitePurchase> {
    val needle = query.trim()
    val canonicalNeedle = needle.uppercase().takeIf(WorkIds::matches)?.let(DlsiteClient::canonicalWorkno)
    val filtered = items.filter { item ->
        if (audioOnly && !item.workType.equals("SOU", ignoreCase = true)) return@filter false
        if (needle.isEmpty()) return@filter true
        item.title.contains(needle, ignoreCase = true) ||
            item.workno.contains(needle, ignoreCase = true) ||
            (canonicalNeedle != null && DlsiteClient.canonicalWorkno(item.workno) == canonicalNeedle) ||
            item.circle.contains(needle, ignoreCase = true) ||
            item.vas.any { it.contains(needle, ignoreCase = true) }
    }
    val comparator = when (sort) {
        PurchaseSort.SALES_DATE_DESC -> descendingDateComparator { it.salesDate }
        PurchaseSort.RELEASE_DESC -> descendingDateComparator { it.release }
        PurchaseSort.UPGRADE_DESC -> descendingDateComparator { it.upgradeDate }
        PurchaseSort.TITLE_ASC -> compareBy<DlsitePurchase> { it.title.lowercase() }.thenBy { it.workno }
    }
    return filtered.sortedWith(comparator)
}

private fun descendingDateComparator(selector: (DlsitePurchase) -> String): Comparator<DlsitePurchase> =
    Comparator<DlsitePurchase> { a, b ->
        val left = selector(a).trim()
        val right = selector(b).trim()
        when {
            left.isEmpty() && right.isEmpty() -> 0
            left.isEmpty() -> 1
            right.isEmpty() -> -1
            else -> right.compareTo(left)
        }
    }.thenBy { it.workno }

internal class PurchasesState(
    private val scope: CoroutineScope,
    private val hasSession: () -> Boolean,
    private val readSnapshot: suspend () -> DlsitePurchaseSnapshot?,
    private val fetchPurchases: suspend (forceFull: Boolean) -> List<DlsitePurchase>,
    private val resolveError: (Throwable) -> String,
) {
    var allPurchases by mutableStateOf<List<DlsitePurchase>>(emptyList())
        private set
    var query by mutableStateOf("")
        private set
    var audioOnly by mutableStateOf(true)
        private set
    var sort by mutableStateOf(PurchaseSort.SALES_DATE_DESC)
        private set
    var loading by mutableStateOf(true)
        private set
    var syncing by mutableStateOf(false)
        private set
    var hasCache by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var syncJob: Job? = null
    private var syncRevision = 0L

    val visiblePurchases: List<DlsitePurchase>
        get() = filterAndSortPurchases(allPurchases, audioOnly, query, sort)

    fun start() {
        if (!hasSession()) {
            loading = false
            syncing = false
            return
        }
        val revision = ++syncRevision
        syncJob?.cancel()
        loading = true
        syncing = false
        error = null
        syncJob = scope.launch {
            val snapshot = try {
                readSnapshot()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (revision != syncRevision) return@launch
            if (snapshot != null) {
                allPurchases = snapshot.items
                hasCache = true
                loading = false
                syncing = true
            }
            runSync(revision = revision, forceFull = false)
        }
    }

    fun reload(forceFull: Boolean = false) {
        if (!hasSession()) {
            loading = false
            syncing = false
            return
        }
        val revision = ++syncRevision
        syncJob?.cancel()
        if (hasCache) {
            loading = false
            syncing = true
        } else {
            loading = true
            syncing = false
        }
        error = null
        syncJob = scope.launch {
            runSync(revision = revision, forceFull = forceFull)
        }
    }

    fun updateQuery(value: String) {
        query = value
    }

    fun changeAudioOnly(value: Boolean) {
        audioOnly = value
    }

    fun chooseSort(value: PurchaseSort) {
        sort = value
    }

    private suspend fun runSync(revision: Long, forceFull: Boolean) {
        try {
            val fresh = fetchPurchases(forceFull)
            if (revision != syncRevision) return
            allPurchases = fresh
            hasCache = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (revision == syncRevision) error = resolveError(failure)
        } finally {
            if (revision == syncRevision) {
                loading = false
                syncing = false
            }
        }
    }
}

class PurchasesViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    private val state = PurchasesState(
        scope = viewModelScope,
        hasSession = { graph.dlsite.hasSession() },
        readSnapshot = { graph.dlsite.cachedPurchasesSnapshot() },
        fetchPurchases = { forceFull -> graph.dlsite.purchases(forceFull) },
        resolveError = { getApplication<Application>().resolveUserError(it, R.string.online_purchases_read_failed) },
    )

    val local = PurchaseActions(graph, viewModelScope, { state.visiblePurchases }, { state.allPurchases })
    val batchProgress = local.batchProgress
    val batchRunning = local.batchRunning

    val allPurchases: List<DlsitePurchase> get() = state.allPurchases
    val visiblePurchases: List<DlsitePurchase> get() = state.visiblePurchases
    val query: String get() = state.query
    val audioOnly: Boolean get() = state.audioOnly
    val sort: PurchaseSort get() = state.sort
    val loading: Boolean get() = state.loading
    val syncing: Boolean get() = state.syncing
    val hasCache: Boolean get() = state.hasCache
    val error: String? get() = state.error

    val hasDlsiteSession: Boolean get() = graph.dlsite.hasSession()

    init {
        state.start()
    }

    fun reload(forceFull: Boolean = false) = state.reload(forceFull)

    fun updateQuery(value: String) = state.updateQuery(value)

    fun changeAudioOnly(value: Boolean) = state.changeAudioOnly(value)

    fun chooseSort(value: PurchaseSort) = state.chooseSort(value)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PurchasesScreen(
    onBack: () -> Unit,
    onOpenWork: (String) -> Unit,
    viewModel: PurchasesViewModel = viewModel(),
) {
    var overflowMenu by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val notificationPermission = rememberNotificationPermissionRequester()
    val rows by viewModel.local.rows.collectAsStateWithLifecycle(emptyList())
    val filter by viewModel.local.filter.collectAsStateWithLifecycle()
    val selected by viewModel.local.selected.collectAsStateWithLifecycle()
    val batchProgress by viewModel.batchProgress.collectAsStateWithLifecycle()
    val batchRunning by viewModel.batchRunning.collectAsStateWithLifecycle(false)
    val selecting = selected.isNotEmpty()

    BackHandler(enabled = selecting && !batchRunning) {
        viewModel.local.clear()
    }

    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            SelectionTopBar(
                count = selected.size,
                onClose = { if (!batchRunning) viewModel.local.clear() },
                actions = if (batchRunning) {
                    emptyList()
                } else {
                    listOf(
                        SelectionAction(
                            label = stringResource(R.string.online_purchases_batch_add),
                            icon = Icons.Default.LibraryAdd,
                            onClick = { viewModel.local.execute(PurchaseAction.ADD) },
                        ),
                        SelectionAction(
                            label = stringResource(R.string.online_purchases_batch_cache),
                            icon = Icons.Default.Download,
                            onClick = { notificationPermission.run { viewModel.local.execute(PurchaseAction.CACHE) } },
                        ),
                    )
                },
            )
        } else {
            AppTopBar(
                title = stringResource(R.string.mine_purchases_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { viewModel.reload() },
                        enabled = !viewModel.loading && !viewModel.syncing && viewModel.hasDlsiteSession,
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.a11y_refresh))
                    }
                    Box {
                        IconButton(
                            onClick = { overflowMenu = true },
                            enabled = viewModel.hasDlsiteSession,
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.a11y_more_actions))
                        }
                        DropdownMenu(expanded = overflowMenu, onDismissRequest = { overflowMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.online_purchases_full_sync)) },
                                enabled = viewModel.hasDlsiteSession,
                                onClick = {
                                    overflowMenu = false
                                    viewModel.reload(forceFull = true)
                                },
                            )
                        }
                    }
                },
            )
        }
        if (viewModel.hasCache && viewModel.syncing) {
            RoundedProgress(progress = null)
        }
        if (batchRunning) {
            val done = batchProgress.completed + batchProgress.failed + batchProgress.skipped
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.online_purchases_batch_progress,
                            batchProgress.completed,
                            batchProgress.total,
                            batchProgress.skipped,
                            batchProgress.failed,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RoundedProgress(
                        progress = if (batchProgress.total > 0) (done.toFloat() / batchProgress.total).coerceIn(0f, 1f) else null,
                    )
                }
            }
        }
        when {
            viewModel.loading && viewModel.allPurchases.isEmpty() -> LoadingState(
                stringResource(R.string.mine_purchases_loading),
                Modifier.weight(1f).fillMaxWidth(),
            )
            viewModel.error != null && viewModel.allPurchases.isEmpty() -> ErrorState(
                viewModel.error!!,
                onRetry = { viewModel.reload() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            viewModel.allPurchases.isEmpty() -> EmptyState(
                title = stringResource(R.string.online_empty_purchases_title),
                message = stringResource(
                    if (viewModel.hasDlsiteSession) R.string.online_empty_purchases_message
                    else R.string.online_purchases_login,
                ),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            else -> {
                val listState = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CollapsingTop(
                        resetKey = listOf(viewModel.query, viewModel.audioOnly, viewModel.sort, filter),
                        isEmpty = rows.isEmpty(),
                        canCollapse = listState::canCollapseHeader,
                        header = {
                            SearchField(
                                value = viewModel.query,
                                onValueChange = viewModel::updateQuery,
                                placeholder = stringResource(R.string.online_purchases_search_hint),
                                onSearch = {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                            FlowRow(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppFilterChip(
                                    selected = viewModel.audioOnly,
                                    onClick = { viewModel.changeAudioOnly(!viewModel.audioOnly) },
                                    label = stringResource(R.string.online_purchases_audio_only),
                                )
                                AppFilterChip(
                                    selected = filter == PurchaseFilter.ALL,
                                    onClick = { viewModel.local.filter.value = PurchaseFilter.ALL },
                                    label = stringResource(R.string.online_purchases_filter_all),
                                )
                                AppFilterChip(
                                    selected = filter == PurchaseFilter.NOT_IN_LIBRARY,
                                    onClick = { viewModel.local.filter.value = PurchaseFilter.NOT_IN_LIBRARY },
                                    label = stringResource(R.string.online_purchases_filter_not_in_library),
                                )
                                AppFilterChip(
                                    selected = filter == PurchaseFilter.NOT_DOWNLOADED,
                                    onClick = { viewModel.local.filter.value = PurchaseFilter.NOT_DOWNLOADED },
                                    label = stringResource(R.string.online_purchases_filter_not_downloaded),
                                )
                                DropdownFilterButton(
                                    options = PurchaseSort.entries,
                                    selected = viewModel.sort,
                                    optionLabel = { stringResource(it.labelRes) },
                                    onSelect = viewModel::chooseSort,
                                    active = viewModel.sort != PurchaseSort.SALES_DATE_DESC,
                                )
                                val totalCount = viewModel.allPurchases.size
                                val countText = if (rows.size == totalCount && viewModel.query.isBlank() && filter == PurchaseFilter.ALL) {
                                    stringResource(R.string.online_purchases_count, totalCount)
                                } else {
                                    stringResource(R.string.online_purchases_filtered_count, rows.size, totalCount)
                                }
                                Text(
                                    text = countText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        pinned = {
                            viewModel.error?.let { err ->
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Outlined.ErrorOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Text(
                                            text = err,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.weight(1f),
                                        )
                                        AppOutlinedButton(
                                            text = stringResource(R.string.common_retry),
                                            onClick = { viewModel.reload() },
                                            compact = true,
                                        )
                                    }
                                }
                            }
                        },
                    ) { topInset ->
                        if (rows.isEmpty()) {
                            Box(topInset.fillMaxSize(), contentAlignment = Alignment.Center) {
                                when {
                                    viewModel.query.isNotBlank() -> EmptyState(
                                        title = stringResource(R.string.online_purchases_empty_search_title),
                                        message = stringResource(R.string.online_purchases_empty_search_message),
                                        actionLabel = stringResource(R.string.online_purchases_clear_search),
                                        onAction = { viewModel.updateQuery("") },
                                    )
                                    filter != PurchaseFilter.ALL -> EmptyState(
                                        title = stringResource(R.string.online_purchases_empty_filter_title),
                                        message = stringResource(R.string.online_purchases_empty_filter_message),
                                        actionLabel = stringResource(R.string.online_purchases_reset_filter),
                                        onAction = { viewModel.local.filter.value = PurchaseFilter.ALL },
                                    )
                                    viewModel.audioOnly -> EmptyState(
                                        title = stringResource(R.string.online_purchases_empty_audio_title),
                                        message = stringResource(R.string.online_purchases_empty_audio_message),
                                        actionLabel = stringResource(R.string.online_purchases_show_all),
                                        onAction = { viewModel.changeAudioOnly(false) },
                                    )
                                    else -> EmptyState(
                                        title = stringResource(R.string.online_empty_purchases_title),
                                        message = stringResource(R.string.online_empty_purchases_message),
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = topInset.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 24.dp),
                            ) {
                                items(rows, key = { it.purchase.workno }) { row ->
                                    val item = row.purchase
                                    val purchaseDate = item.salesDate.trim().take(10)
                                    val typeCode = item.workType.trim().uppercase()
                                    val extraBadges = buildList {
                                        if (row.inLibrary) {
                                            add(BadgeItem(stringResource(R.string.online_purchases_badge_in_library), MaterialTheme.colorScheme.primary))
                                        }
                                        if (row.offlineReady) {
                                            add(BadgeItem(stringResource(R.string.online_purchases_badge_offline_ready), MaterialTheme.colorScheme.tertiary))
                                        }
                                        if (purchaseDate.isNotEmpty()) {
                                            add(BadgeItem(purchaseDate, MaterialTheme.colorScheme.secondary))
                                        }
                                        if (typeCode.isNotEmpty() && typeCode != "SOU") {
                                            add(BadgeItem(typeCode, MaterialTheme.colorScheme.onSurfaceVariant))
                                        }
                                    }
                                    WorkCard(
                                        facts = WorkFacts(
                                            title = item.title,
                                            circle = item.circle,
                                            vas = item.vas,
                                            tags = emptyList(),
                                            release = item.release,
                                            sourceId = item.workno,
                                        ),
                                        coverUrl = item.coverUrl,
                                        extraBadges = extraBadges,
                                        selected = item.workno in selected,
                                        selecting = selecting,
                                        onClick = {
                                            if (selecting) {
                                                if (!batchRunning) viewModel.local.toggle(item.workno)
                                            } else {
                                                onOpenWork(item.workno)
                                            }
                                        },
                                        onLongClick = {
                                            if (!batchRunning) viewModel.local.toggle(item.workno)
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
