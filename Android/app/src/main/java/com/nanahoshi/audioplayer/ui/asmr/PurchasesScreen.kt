package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.text.resolveUserError
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.asmr.AsmrException
import com.nanahoshi.audioplayer.asmr.AsmrErrorKind
import com.nanahoshi.audioplayer.R
import androidx.annotation.StringRes
import com.nanahoshi.audioplayer.text.TextRef
import androidx.compose.ui.res.stringResource
import com.nanahoshi.audioplayer.japaneseasmr.JaArticle
import com.nanahoshi.audioplayer.japaneseasmr.JaMediaRef
import com.nanahoshi.audioplayer.japaneseasmr.JaPostRef
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrException
import com.nanahoshi.audioplayer.ui.components.JapaneseAsmrVerificationState
import com.nanahoshi.audioplayer.ui.components.openJapaneseAsmrInBrowser
import com.nanahoshi.audioplayer.data.storageKey
import com.nanahoshi.audioplayer.data.sanitizeEntryName
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.nanahoshi.audioplayer.bilibili.BilibiliException
import com.nanahoshi.audioplayer.bilibili.QrPoll
import com.nanahoshi.audioplayer.bilibili.qrBitmap
import com.nanahoshi.audioplayer.data.toHttps
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.DlsitePurchase
import com.nanahoshi.audioplayer.dlsite.DlsitePurchaseSnapshot
import com.nanahoshi.audioplayer.asmr.AsmrCatalogItem
import com.nanahoshi.audioplayer.asmr.AsmrNode
import com.nanahoshi.audioplayer.asmr.AsmrWork
import com.nanahoshi.audioplayer.asmr.CatalogLookup
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.FileKind
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.previewKind
import com.nanahoshi.audioplayer.data.rawFileKey
import com.nanahoshi.audioplayer.data.isAsmrAudio
import com.nanahoshi.audioplayer.data.isContainer
import com.nanahoshi.audioplayer.data.isSubtitleFile
import com.nanahoshi.audioplayer.data.sortedForLibrary
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.playback.pickSubtitleName
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.AccountCard
import com.nanahoshi.audioplayer.ui.components.BadgeItem
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DropdownFilterButton
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ImmersiveTopBar
import com.nanahoshi.audioplayer.ui.components.ImmersiveWorkScaffold
import com.nanahoshi.audioplayer.ui.components.InfoNoticeDialog
import com.nanahoshi.audioplayer.ui.components.LoadMoreOnScrollEnd
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.SecretTextField
import com.nanahoshi.audioplayer.ui.components.SectionHeader
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.WorkHeader
import com.nanahoshi.audioplayer.ui.components.WorkCard
import com.nanahoshi.audioplayer.ui.components.SkeletonWorkList
import com.nanahoshi.audioplayer.ui.components.toWorkFacts
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion
import com.nanahoshi.audioplayer.ui.theme.enterSpec
import com.nanahoshi.audioplayer.ui.theme.exitSpec
import com.nanahoshi.audioplayer.ui.library.LibraryEntry
import com.nanahoshi.audioplayer.ui.library.LibraryCrumb
import com.nanahoshi.audioplayer.ui.library.LoadedWorkFolder
import com.nanahoshi.audioplayer.ui.library.TrackMetaRow
import com.nanahoshi.audioplayer.ui.library.WorkFolderRequest
import com.nanahoshi.audioplayer.ui.library.observeFolderListing
import com.nanahoshi.audioplayer.ui.library.observeWorkPath
import com.nanahoshi.audioplayer.ui.library.observeWorkSubtitleTrackIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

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

@Composable
fun PurchasesScreen(
    onBack: () -> Unit,
    onOpenWork: (String) -> Unit,
    viewModel: PurchasesViewModel = viewModel(),
) {
    var overflowMenu by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    Column(Modifier.fillMaxSize()) {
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
        if (viewModel.hasCache && viewModel.syncing) {
            RoundedProgress(progress = null)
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
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = viewModel.audioOnly,
                        onClick = { viewModel.changeAudioOnly(!viewModel.audioOnly) },
                        label = {
                            Text(
                                stringResource(R.string.online_purchases_audio_only),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                    DropdownFilterButton(
                        options = PurchaseSort.entries,
                        selected = viewModel.sort,
                        optionLabel = { stringResource(it.labelRes) },
                        onSelect = viewModel::chooseSort,
                    )
                }
                viewModel.error?.let { ErrorState(it, onRetry = { viewModel.reload() }) }
                val visible = viewModel.visiblePurchases
                if (visible.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when {
                            viewModel.query.isNotBlank() -> EmptyState(
                                title = stringResource(R.string.online_purchases_empty_search_title),
                                message = stringResource(R.string.online_purchases_empty_search_message),
                                actionLabel = stringResource(R.string.online_purchases_clear_search),
                                onAction = { viewModel.updateQuery("") },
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
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(visible, key = { it.workno }) { item ->
                            val purchaseDate = item.salesDate.trim().take(10)
                            val typeCode = item.workType.trim().uppercase()
                            val extraBadges = buildList {
                                if (purchaseDate.isNotEmpty()) {
                                    add(BadgeItem(purchaseDate, MaterialTheme.colorScheme.secondary))
                                }
                                if (typeCode.isNotEmpty() && typeCode != "SOU") {
                                    add(BadgeItem(typeCode, MaterialTheme.colorScheme.tertiary))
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
                                onClick = { onOpenWork(item.workno) },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
