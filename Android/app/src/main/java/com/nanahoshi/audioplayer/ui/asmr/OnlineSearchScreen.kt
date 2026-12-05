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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.dlsite.DlsiteGenre
import com.nanahoshi.audioplayer.dlsite.DlsiteGenres
import com.nanahoshi.audioplayer.dlsite.DlsiteSearchSite
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AppAssistChip
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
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
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WorkSearchScreen(
    onOpenWork: (String) -> Unit,
    topBarOwnerKey: String,
    pendingSearch: PendingOnlineSearch? = null,
    onConsumeSearch: (Long) -> Unit = {},
    viewModel: OnlineSearchViewModel = viewModel(),
) {
    val listState = rememberLazyListState()
    com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch(listState, viewModel.searchRevision)
    var composing by rememberSaveable { mutableStateOf(false) }
    val pendingWork = pendingSearch as? PendingOnlineSearch.WorkPiece
    LaunchedEffect(pendingWork?.id) {
        pendingWork?.let { request ->
            composing = false
            viewModel.applyQuery("", listOf(request.piece))
            onConsumeSearch(request.id)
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
                onTextChange = { viewModel.draftText = it },
                onPiecesChange = { viewModel.draftPieces = it },
                onBack = { composing = false },
                onSearch = { text, pieces ->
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
                    val hasQuery = viewModel.text.isNotBlank() || viewModel.pieces.isNotEmpty()
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        onClick = { composing = true },
                    ) {
                        Row(
                            Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                viewModel.summary().ifBlank { stringResource(R.string.online_search_works) },
                                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                color = if (viewModel.summary().isBlank()) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            if (hasQuery) {
                                IconButton(onClick = { viewModel.applyQuery("", emptyList()) }) {
                                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.a11y_clear_search))
                                }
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
    WORKS("works"),
    BILIBILI("bilibili"),
    YOUTUBE("youtube");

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
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize()) {
        val sources = OnlineSearchSource.entries
        val worksLabel = stringResource(R.string.online_source_works)
        val biliLabel = stringResource(R.string.library_badge_bilibili)
        SegmentedTabBar(
            options = sources,
            selected = source,
            label = { item ->
                when (item) {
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
                    OnlineSearchSource.BILIBILI -> com.nanahoshi.audioplayer.ui.bilibili.BiliBrowser(
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                        onOpenCollection = onOpenBiliCollection,
                        pendingUploaderSearch = pendingSearch as? PendingOnlineSearch.BiliUploader,
                        onConsumeSearch = onConsumeSearch,
                    )
                    OnlineSearchSource.YOUTUBE -> com.nanahoshi.audioplayer.ui.youtube.YouTubeBrowser(
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                    )
                    OnlineSearchSource.WORKS -> WorkSearchScreen(
                        onOpenWork = onOpenWork,
                        topBarOwnerKey = source.topBarOwnerKey(entryId),
                        pendingSearch = pendingSearch,
                        onConsumeSearch = onConsumeSearch,
                    )
                }
            }
        }
    }
}

@Composable
private fun OnlineResultCard(item: OnlineHit, onClick: () -> Unit) {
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
private fun SearchComposer(
    topBarOwnerKey: String,
    active: Boolean,
    text: String,
    pieces: List<SearchPiece>,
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
                Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pieces.forEach { piece ->
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(piece.caption(LocalContext.current), modifier = Modifier.padding(start = 10.dp))
                            IconButton(onClick = { onPiecesChange(pieces.filterNot { it == piece }) }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.a11y_delete_filter))
                            }
                        }
                    }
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
    }
    val kind = pendingKind
    if (kind == PieceKind.TAG) {
        TagPicker(
            taken = pieces.mapNotNull { it.genreId }.toSet(),
            onPick = { genre ->
                onPiecesChange(pieces + SearchPiece(PieceKind.TAG, genre.name, genre.id))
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
                        onPiecesChange(pieces + SearchPiece(kind, pendingName.trim()))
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
    onPick: (DlsiteGenre) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<String?>(null) }
    val matches = remember(query, taken) {
        val needle = query.trim()
        DlsiteGenres.all.filter { genre ->
            genre.id !in taken && (needle.isEmpty() || genre.name.contains(needle, ignoreCase = true))
        }
    }
    val selected = matches.firstOrNull { it.id == selectedId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.online_add_tag_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        selectedId = null
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.online_filter)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().height(320.dp).padding(top = 8.dp).selectableGroup()) {
                    items(matches, key = { it.id }) { genre ->
                        val checked = genre.id == selectedId
                        ListItem(
                            headlineContent = { Text(genre.name) },
                            leadingContent = { RadioButton(selected = checked, onClick = null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.selectable(checked, role = Role.RadioButton, onClick = { selectedId = genre.id }),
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
                text = stringResource(R.string.online_add_action),
                onClick = { selected?.let(onPick) },
                enabled = selected != null,
            )
        },
        dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
    )
}
