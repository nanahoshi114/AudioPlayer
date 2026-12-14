package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.db.SearchHistoryEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteGenre
import com.nanahoshi.audioplayer.dlsite.DlsiteGenres
import com.nanahoshi.audioplayer.dlsite.DlsiteSearchSite
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AppAssistChip
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.TopBarOverride
import com.nanahoshi.audioplayer.ui.components.BadgeItem
import com.nanahoshi.audioplayer.ui.components.DropdownFilterButton
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.LoadMoreOnScrollEnd
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.WorkCard
import com.nanahoshi.audioplayer.ui.components.SkeletonWorkList
import com.nanahoshi.audioplayer.ui.components.pressScale
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WorkSearchScreen(
    onOpenWork: (String) -> Unit,
    topBarOwnerKey: String,
    pendingSearch: PendingOnlineSearch? = null,
    onConsumeSearch: (Long) -> Unit = {},
    handoffQuery: SearchHandoffQuery? = null,
    onConsumeHandoff: (Long) -> Unit = {},
    viewModel: OnlineSearchViewModel = viewModel(),
) {
    val listState = rememberLazyListState()
    com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch(listState, viewModel.searchRevision)
    var composing by rememberSaveable { mutableStateOf(false) }
    val searchHistoryEnabled by viewModel.searchHistoryEnabled.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val visibleHistory = if (searchHistoryEnabled) searchHistory else emptyList()
    val pendingWork = pendingSearch as? PendingOnlineSearch.WorkPiece
    LaunchedEffect(pendingWork?.id) {
        pendingWork?.let { request ->
            composing = false
            viewModel.applyQuery("", listOf(request.piece))
            onConsumeSearch(request.id)
        }
    }
    LaunchedEffect(handoffQuery?.token) {
        handoffQuery?.let { request ->
            composing = false
            val cleaned = request.query.replace("$", "").trim()
            viewModel.applyQuery(cleaned, emptyList())
            onConsumeHandoff(request.token)
        }
    }
    val reduceMotion = LocalReduceMotion.current
    AnimatedContent(
        targetState = composing,
        transitionSpec = {
            if (reduceMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else if (targetState) {
                (expandVertically(expandFrom = Alignment.Top, animationSpec = tween(Motion.medium, easing = Motion.enter)) + fadeIn(tween(Motion.medium))) togetherWith
                    fadeOut(tween(Motion.short))
            } else {
                fadeIn(tween(Motion.medium)) togetherWith
                    (shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = tween(Motion.medium, easing = Motion.exit)) + fadeOut(tween(Motion.short)))
            }
        },
        label = "searchComposer",
    ) { open ->
        if (open) {
            SearchComposer(
                topBarOwnerKey = topBarOwnerKey,
                active = composing,
                text = viewModel.draftText,
                pieces = viewModel.draftPieces,
                searchHistory = visibleHistory,
                onClearSearchHistory = viewModel::clearSearchHistory,
                onTextChange = { viewModel.draftText = it },
                onPiecesChange = { viewModel.draftPieces = it },
                onBack = { composing = false },
                onSearch = { text, pieces ->
                    viewModel.recordExplicitSearch(OnlineSearchSource.WORKS, text)
                    viewModel.applyQuery(text, pieces)
                    composing = false
                },
            )
        } else {
            val works = viewModel.works
            LoadMoreOnScrollEnd(
                state = listState,
                itemCount = works.size,
                canLoadMore = viewModel.hasMore,
                loading = viewModel.loading,
                hasError = viewModel.error != null,
                onLoadMore = viewModel::loadMore,
            )
            CollapsingTop(
                resetKey = viewModel.searchRevision,
                isEmpty = works.isEmpty(),
                canCollapse = listState::canCollapseHeader,
                header = {
                    val submitDirectSearch: (String) -> Unit = { raw ->
                        val cleaned = raw.replace("$", "").trim()
                        viewModel.draftText = cleaned
                        viewModel.recordExplicitSearch(OnlineSearchSource.WORKS, cleaned)
                        viewModel.applyQuery(cleaned, viewModel.draftPieces)
                    }
                    SearchField(
                        value = viewModel.draftText,
                        onValueChange = { viewModel.draftText = it.replace("$", "") },
                        placeholder = stringResource(R.string.online_search_works),
                        onSearch = { submitDirectSearch(viewModel.draftText) },
                        showSubmitButton = true,
                        submitEnabled = !viewModel.loading,
                        trailing = {
                            IconButton(onClick = { composing = true }) {
                                Icon(
                                    Icons.Default.Tune,
                                    contentDescription = stringResource(R.string.a11y_online_advanced_filters),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    if (viewModel.pieces.isNotEmpty()) {
                        val context = LocalContext.current
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(viewModel.pieces, key = { "${it.kind.name}:${it.genreId ?: it.name}" }) { piece ->
                                SearchPieceChip(
                                    label = piece.caption(context),
                                    onRemove = {
                                        val remaining = viewModel.pieces.filterNot { it == piece }
                                        viewModel.draftPieces = remaining
                                        viewModel.applyQuery(viewModel.text, remaining)
                                    },
                                )
                            }
                        }
                    }
                    val skipAsmr = shouldSkipAsmrSearch(viewModel.dlsiteSite, viewModel.language, viewModel.excludeAi)
                    val languageOptions = remember { listOf<OnlineLanguageFilter?>(null) + OnlineLanguageFilter.entries }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SortMenu(
                            label = viewModel.sortLabel(),
                            showPopular = viewModel.canUsePopular(),
                            selected = viewModel.sort,
                            active = viewModel.sort != null,
                            onPopular = { viewModel.chooseSort(null) },
                            onSort = viewModel::chooseSort,
                        )
                        DropdownFilterButton(
                            options = DlsiteSearchSite.entries,
                            selected = viewModel.dlsiteSite,
                            optionLabel = { site ->
                                stringResource(
                                    when (site) {
                                        DlsiteSearchSite.MANIAX -> R.string.online_site_maniax
                                        DlsiteSearchSite.GIRLS -> R.string.online_site_girls
                                    },
                                )
                            },
                            onSelect = viewModel::changeDlsiteSite,
                            active = viewModel.dlsiteSite != DlsiteSearchSite.MANIAX,
                        )
                        DropdownFilterButton(
                            options = languageOptions,
                            selected = viewModel.language,
                            buttonLabel = viewModel.language?.let { stringResource(it.labelRes) }
                                ?: stringResource(R.string.online_lang_label),
                            optionLabel = { lang ->
                                if (lang == null) stringResource(R.string.online_lang_all)
                                else stringResource(lang.labelRes)
                            },
                            onSelect = viewModel::changeLanguage,
                            active = viewModel.language != null,
                        )
                        AppFilterChip(
                            selected = viewModel.subtitleOnly,
                            enabled = !skipAsmr,
                            onClick = { viewModel.changeSubtitle(!viewModel.subtitleOnly) },
                            label = stringResource(R.string.online_filter_subtitle),
                        )
                        AppFilterChip(
                            selected = viewModel.allAges,
                            onClick = { viewModel.changeAllAges(!viewModel.allAges) },
                            label = stringResource(R.string.online_filter_all_ages),
                        )
                        AppFilterChip(
                            selected = viewModel.excludeAi,
                            onClick = { viewModel.changeExcludeAi(!viewModel.excludeAi) },
                            label = stringResource(R.string.online_filter_exclude_ai),
                        )
                    }
                    if (skipAsmr) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.online_skip_asmr_banner),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                AppTonalButton(
                                    text = stringResource(R.string.online_skip_asmr_reset),
                                    onClick = viewModel::resetAsmrBlockingFilters,
                                )
                            }
                        }
                    }
                },
            ) { topInset ->
                when {
                    works.isEmpty() && viewModel.loading -> SkeletonWorkList(modifier = topInset)
                    works.isEmpty() -> Box(topInset.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val failure = viewModel.error
                        if (failure != null) {
                            ErrorState(failure, viewModel::loadMore)
                        } else {
                            EmptyState(
                                title = stringResource(R.string.online_empty_search_title),
                                message = stringResource(R.string.online_empty_search_message),
                                actionLabel = stringResource(R.string.online_empty_search_action),
                                onAction = { composing = true },
                            )
                        }
                    }
                    else -> LazyColumn(
                        state = listState,
                        modifier = topInset.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(works, key = { dedupeKey(it.sourceId) }) { item ->
                            OnlineResultCard(item) {
                                if (item.sourceId.isNotBlank()) onOpenWork(item.sourceId)
                            }
                        }
                        val failure = viewModel.error
                        if (failure != null && !viewModel.loading) {
                            item(key = "error") { ErrorState(failure, viewModel::loadMore) }
                        }
                        if (viewModel.loading) {
                            item(key = "loading") {
                                LoadingState()
                            }
                        }
                    }
                }
            }
        }
    }
}

internal enum class OnlineSearchSource(val saveableKey: String) {
    ALL("all"),
    WORKS("works"),
    BILIBILI("bilibili"),
    YOUTUBE("youtube");

    val sourceScope get() = saveableKey

    fun topBarOwnerKey(entryId: String) = "online:$entryId:$name"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OnlineSearchScreen(
    entryId: String,
    source: OnlineSearchSource,
    onSourceChange: (OnlineSearchSource) -> Unit,
    onOpenWork: (String) -> Unit,
    onOpenBiliCollection: (com.nanahoshi.audioplayer.bilibili.BiliCollection) -> Unit = {},
    pendingSearch: PendingOnlineSearch? = null,
    onConsumeSearch: (Long) -> Unit = {},
) {
    val history = viewModel<OnlineSearchViewModel>()
    LaunchedEffect(source) { history.selectSearchSource(source) }
    val searchHistoryEnabled by history.searchHistoryEnabled.collectAsStateWithLifecycle()
    val searchHistory by history.searchHistory.collectAsStateWithLifecycle()
    val visibleHistory = if (searchHistoryEnabled) searchHistory else emptyList()
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var handoffQuery by remember { mutableStateOf<SearchHandoffQuery?>(null) }
    var nextHandoffToken by remember { mutableLongStateOf(0L) }
    Column(Modifier.fillMaxSize()) {
        val sources = OnlineSearchSource.entries
        val allLabel = stringResource(R.string.online_source_all)
        val worksLabel = stringResource(R.string.online_source_works)
        val biliLabel = stringResource(R.string.library_badge_bilibili)
        SegmentedTabBar(
            options = sources,
            selected = source,
            label = { item ->
                when (item) {
                    OnlineSearchSource.ALL -> allLabel
                    OnlineSearchSource.WORKS -> worksLabel
                    OnlineSearchSource.BILIBILI -> biliLabel
                    OnlineSearchSource.YOUTUBE -> stringResource(R.string.clipboard_source_youtube)
                }
            },
            onSelect = onSourceChange,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Box(Modifier.weight(1f)) {
            holder.SaveableStateProvider(source.saveableKey) {
                when (source) {
                    OnlineSearchSource.ALL -> AggregatedSearchScreen(
                        onOpenWork = onOpenWork,
                        onHandoff = { handoff ->
                            handoffQuery = SearchHandoffQuery(++nextHandoffToken, handoff.source, handoff.query)
                            onSourceChange(handoff.source)
                        },
                        searchHistory = visibleHistory,
                        onClearSearchHistory = history::clearSearchHistory,
                    )
                    OnlineSearchSource.BILIBILI -> com.nanahoshi.audioplayer.ui.bilibili.BiliBrowser(
                        onExplicitSearch = { history.recordExplicitSearch(source, it) },
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                        onOpenCollection = onOpenBiliCollection,
                        pendingUploaderSearch = pendingSearch as? PendingOnlineSearch.BiliUploader,
                        onConsumeSearch = onConsumeSearch,
                        handoffQuery = handoffQuery?.takeIf { it.source == OnlineSearchSource.BILIBILI },
                        onConsumeHandoff = { token -> if (handoffQuery?.token == token) handoffQuery = null },
                        searchHistory = visibleHistory,
                        onClearSearchHistory = history::clearSearchHistory,
                    )
                    OnlineSearchSource.YOUTUBE -> com.nanahoshi.audioplayer.ui.youtube.YouTubeBrowser(
                        onExplicitSearch = { history.recordExplicitSearch(source, it) },
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                        handoffQuery = handoffQuery?.takeIf { it.source == OnlineSearchSource.YOUTUBE },
                        onConsumeHandoff = { token -> if (handoffQuery?.token == token) handoffQuery = null },
                        searchHistory = visibleHistory,
                        onClearSearchHistory = history::clearSearchHistory,
                    )
                    OnlineSearchSource.WORKS -> WorkSearchScreen(
                        onOpenWork = onOpenWork,
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                        pendingSearch = pendingSearch,
                        onConsumeSearch = onConsumeSearch,
                        handoffQuery = handoffQuery?.takeIf { it.source == OnlineSearchSource.WORKS },
                        onConsumeHandoff = { token -> if (handoffQuery?.token == token) handoffQuery = null },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OnlineResultCard(item: OnlineHit, onClick: () -> Unit) {
    WorkCard(
        facts = item.facts(),
        coverUrl = item.coverUrl,
        onClick = onClick,
        enabled = item.sourceId.isNotBlank(),
        extraBadges = if (item.asmrMissing) {
            listOf(BadgeItem(stringResource(R.string.online_not_listed), MaterialTheme.colorScheme.error))
        } else {
            emptyList()
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun SortMenu(
    label: String,
    showPopular: Boolean,
    selected: OnlineSort?,
    active: Boolean,
    onPopular: () -> Unit,
    onSort: (OnlineSort) -> Unit,
) {
    val options = remember(showPopular) {
        buildList<OnlineSort?> {
            if (showPopular) add(null)
            addAll(OnlineSort.entries)
        }
    }
    val current = if (showPopular) selected else selected ?: OnlineSort.SALES
    DropdownFilterButton(
        options = options,
        selected = current,
        active = active,
        buttonLabel = label,
        optionLabel = { item ->
            if (item == null) stringResource(R.string.online_popular) else stringResource(item.labelRes)
        },
        onSelect = { item ->
            if (item == null) onPopular() else onSort(item)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchHistoryBar(
    entries: List<SearchHistoryEntity>,
    onPick: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    wrapItems: Boolean = false,
) {
    if (entries.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.online_search_history_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AppOutlinedButton(
                text = stringResource(R.string.online_search_history_clear),
                onClick = onClear,
                destructive = true,
                compact = true,
            )
        }
        if (wrapItems) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                entries.forEach { entry ->
                    AppAssistChip(
                        label = entry.query,
                        leadingIcon = Icons.Default.History,
                        onClick = { onPick(entry.query) },
                    )
                }
            }
        } else {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                contentPadding = PaddingValues(horizontal = horizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    AppAssistChip(
                        label = entry.query,
                        leadingIcon = Icons.Default.History,
                        onClick = { onPick(entry.query) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchPieceChip(
    label: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val deleteLabel = stringResource(R.string.a11y_delete_filter)
    Surface(
        onClick = onRemove,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        interactionSource = interactionSource,
        modifier = modifier
            .pressScale(interactionSource)
            .semantics { onClick(label = deleteLabel, action = null) },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchComposer(
    topBarOwnerKey: String,
    active: Boolean,
    text: String,
    pieces: List<SearchPiece>,
    searchHistory: List<SearchHistoryEntity>,
    onClearSearchHistory: () -> Unit,
    onTextChange: (String) -> Unit,
    onPiecesChange: (List<SearchPiece>) -> Unit,
    onBack: () -> Unit,
    onSearch: (String, List<SearchPiece>) -> Unit,
) {
    var pendingKind by rememberSaveable { mutableStateOf<PieceKind?>(null) }
    var pendingName by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        focus.clearFocus()
        keyboard?.hide()
        onSearch(text.trim(), pieces)
    }
    fun close() {
        focus.clearFocus()
        keyboard?.hide()
        onBack()
    }
    BackHandler(enabled = active, onBack = ::close)
    if (active) {
        TopBarOverride(topBarOwnerKey) {
            AppTopBar(
                title = stringResource(R.string.online_search),
                onBack = ::close,
                actions = {
                    AppPrimaryButton(
                        text = stringResource(R.string.online_search),
                        onClick = ::submit,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                },
            )
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            onClick = {
                focusRequester.requestFocus()
                keyboard?.show()
            },
        ) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                pieces.forEach { piece ->
                    SearchPieceChip(
                        label = piece.caption(LocalContext.current),
                        onRemove = { onPiecesChange(pieces.filterNot { it == piece }) },
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { onTextChange(it.replace("$", "")) },
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .widthIn(min = 120.dp)
                        .padding(8.dp)
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { event ->
                            val deleting = event.type == KeyEventType.KeyDown && event.key == Key.Backspace
                            if (deleting && text.isEmpty() && pieces.isNotEmpty()) {
                                onPiecesChange(pieces.dropLast(1))
                                true
                            } else {
                                false
                            }
                        },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty() && pieces.isEmpty()) {
                                Text(stringResource(R.string.online_input_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            inner()
                        }
                    },
                )
            }
        }
        FlowRow(
            Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PieceKind.entries.forEach { kind ->
                AppAssistChip(
                    label = stringResource(kind.labelRes),
                    leadingIcon = Icons.Default.Add,
                    onClick = {
                        pendingKind = kind
                        pendingName = ""
                    },
                )
            }
        }
        if (searchHistory.isNotEmpty()) {
            SearchHistoryBar(
                entries = searchHistory,
                onPick = { picked ->
                    onTextChange(picked)
                    focus.clearFocus()
                    keyboard?.hide()
                    onSearch(picked, pieces)
                },
                onClear = onClearSearchHistory,
                horizontalPadding = 0.dp,
                wrapItems = true,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
    val kind = pendingKind
    if (kind == PieceKind.TAG) {
        TagPicker(
            taken = pieces.mapNotNull { it.genreId }.toSet(),
            onConfirm = { genres ->
                val existingIds = pieces.mapNotNull { it.genreId }.toSet()
                val added = genres.filter { it.id !in existingIds }
                    .map { SearchPiece(PieceKind.TAG, it.name, it.id) }
                if (added.isNotEmpty()) {
                    onPiecesChange(pieces + added)
                }
                pendingKind = null
            },
            onDismiss = { pendingKind = null },
        )
    } else if (kind != null) {
        AlertDialog(
            onDismissRequest = { pendingKind = null },
            title = { Text(stringResource(R.string.online_add_kind, stringResource(kind.labelRes))) },
            text = {
                OutlinedTextField(
                    value = pendingName,
                    onValueChange = { pendingName = it.replace("$", "") },
                    singleLine = true,
                    label = { Text(stringResource(kind.labelRes)) },
                )
            },
            confirmButton = {
                AppPrimaryButton(
                    text = stringResource(R.string.online_add_action),
                    onClick = {
                        val piece = SearchPiece(kind, pendingName.trim())
                        if (pieces.none { it.kind == piece.kind && (it.genreId ?: it.name) == (piece.genreId ?: piece.name) }) {
                            onPiecesChange(pieces + piece)
                        }
                        pendingKind = null
                    },
                    enabled = pendingName.isNotBlank(),
                )
            },
            dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = { pendingKind = null }) },
        )
    }
}

@Composable
private fun TagPicker(
    taken: Set<String>,
    onConfirm: (List<DlsiteGenre>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var draftSelectedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) {
        mutableStateOf(emptySet<String>())
    }
    val matches = remember(query, taken) {
        val needle = query.trim()
        DlsiteGenres.all.filter { genre ->
            genre.id !in taken && (needle.isEmpty() || genre.name.contains(needle, ignoreCase = true))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.online_add_tag_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.online_filter)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().height(320.dp).padding(top = 8.dp)) {
                    items(matches, key = { it.id }) { genre ->
                        val checked = genre.id in draftSelectedIds
                        ListItem(
                            headlineContent = { Text(genre.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { next ->
                                        draftSelectedIds = if (next) {
                                            draftSelectedIds + genre.id
                                        } else {
                                            draftSelectedIds - genre.id
                                        }
                                    },
                                ),
                        )
                    }
                    if (matches.isEmpty()) {
                        item { Text(stringResource(R.string.online_no_matching_tags), modifier = Modifier.padding(12.dp)) }
                    }
                }
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.online_tag_confirm_count, draftSelectedIds.size),
                onClick = {
                    onConfirm(DlsiteGenres.all.filter { it.id in draftSelectedIds })
                },
                enabled = draftSelectedIds.isNotEmpty(),
            )
        },
        dismissButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AppOutlinedButton(
                    text = stringResource(R.string.online_tag_clear),
                    onClick = { draftSelectedIds = emptySet() },
                    enabled = draftSelectedIds.isNotEmpty(),
                )
                AppTextButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                )
            }
        },
    )
}
