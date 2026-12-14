package com.nanahoshi.audioplayer.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.SubtitleLibraryHit
import com.nanahoshi.audioplayer.playback.findHighlightRanges
import kotlinx.coroutines.delay

internal fun highlightSubtitleText(
    text: String,
    query: String,
    highlightStyle: SpanStyle,
): AnnotatedString {
    val ranges = findHighlightRanges(text, query)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (range in ranges) {
            val start = range.first.coerceIn(0, text.length)
            val end = (range.last + 1).coerceIn(start, text.length)
            if (end > start) addStyle(highlightStyle, start, end)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SubtitleSearchSheet(
    initialQuery: String = "",
    workFolderId: Long? = null,
    workTitle: String? = null,
    defaultToCurrentWork: Boolean = workFolderId != null,
    onSearch: suspend (query: String, workFolderId: Long?) -> List<SubtitleLibraryHit>,
    onJumpHit: (SubtitleLibraryHit) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var scopeCurrentWork by rememberSaveable(workFolderId, defaultToCurrentWork) {
        mutableStateOf(workFolderId != null && defaultToCurrentWork)
    }
    var submitCounter by remember { mutableIntStateOf(0) }
    var lastSubmitCounter by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<SubtitleLibraryHit>>(emptyList()) }
    var searchedQuery by remember { mutableStateOf("") }

    LaunchedEffect(query, scopeCurrentWork, workFolderId, submitCounter) {
        val trimmed = query.trim()
        val immediate = submitCounter != lastSubmitCounter
        lastSubmitCounter = submitCounter
        if (trimmed.isEmpty()) {
            loading = false
            results = emptyList()
            searchedQuery = ""
            return@LaunchedEffect
        }
        loading = true
        if (!immediate) delay(300)
        val scopeId = if (scopeCurrentWork) workFolderId else null
        results = onSearch(trimmed, scopeId)
        searchedQuery = trimmed
        loading = false
    }

    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.SemiBold,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        ModalSheetHeader(
            title = stringResource(R.string.subtitle_search_title),
            subtitle = workTitle?.takeIf { scopeCurrentWork && it.isNotBlank() },
            onDismiss = onDismiss,
            showDivider = false,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.subtitle_search_placeholder),
                onSearch = { submitCounter++ },
                showSubmitButton = true,
                submitEnabled = query.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
            if (workFolderId != null) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppFilterChip(
                        selected = scopeCurrentWork,
                        onClick = { scopeCurrentWork = true },
                        label = stringResource(R.string.subtitle_search_scope_work),
                    )
                    AppFilterChip(
                        selected = !scopeCurrentWork,
                        onClick = { scopeCurrentWork = false },
                        label = stringResource(R.string.subtitle_search_scope_all),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 460.dp),
            ) {
                when {
                    loading -> LoadingState(modifier = Modifier.fillMaxSize())
                    query.isBlank() -> EmptyState(
                        title = stringResource(R.string.subtitle_search_empty_query_title),
                        message = stringResource(R.string.subtitle_search_empty_query_message),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                    )
                    results.isEmpty() -> EmptyState(
                        title = stringResource(R.string.subtitle_search_no_results_title),
                        message = stringResource(R.string.subtitle_search_no_results_message),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                    )
                    else -> LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        itemsIndexed(
                            items = results,
                            key = { index, hit -> "${hit.trackId}-${hit.startMs}-$index" },
                        ) { index, hit ->
                            if (index > 0) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable {
                                        onJumpHit(hit)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    LabelBadge(
                                        text = formatDuration(hit.startMs),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = hit.trackTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                hit.workTitle?.takeIf { it.isNotBlank() && it != hit.trackTitle }?.let { work ->
                                    Text(
                                        text = work,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = highlightSubtitleText(hit.matchedText, searchedQuery, highlightStyle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                hit.secondaryText?.takeIf { it.isNotBlank() && it != hit.matchedText }?.let { secondary ->
                                    Text(
                                        text = secondary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
