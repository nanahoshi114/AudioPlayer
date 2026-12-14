package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.bilibili.BiliVideoHit
import com.nanahoshi.audioplayer.data.SearchHistoryAdmission
import com.nanahoshi.audioplayer.data.SearchOrigin
import com.nanahoshi.audioplayer.youtube.YouTubeVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class AggregatedSectionType { WORKS, BILIBILI, YOUTUBE }

sealed interface SectionState<out T> {
    data object Idle : SectionState<Nothing>
    data object Loading : SectionState<Nothing>
    data object Empty : SectionState<Nothing>
    data class Error(val message: String) : SectionState<Nothing>
    data class Success<T>(val items: List<T>, val hasMore: Boolean, val previewLimit: Int) : SectionState<T>
}

data class AggregatedSearchState(
    val query: String = "",
    val revision: Long = 0,
    val works: SectionState<OnlineHit> = SectionState.Idle,
    val bilibili: SectionState<BiliVideoHit> = SectionState.Idle,
    val youtube: SectionState<YouTubeVideo> = SectionState.Idle,
)

internal data class SearchPreview<T>(val items: List<T>, val hasMore: Boolean = false)

// Commands are serialized by viewModelScope's main dispatcher. Each job owns only its typed section.
internal class AggregatedSearchCoordinator(
    private val scope: CoroutineScope,
    private val works: suspend (String) -> SearchPreview<OnlineHit>,
    private val bilibili: suspend (String) -> SearchPreview<BiliVideoHit>,
    private val youtube: suspend (String) -> SearchPreview<YouTubeVideo>,
    private val failureMessage: String,
    private val historyEnabled: () -> Boolean,
    private val record: suspend (String, String, SearchOrigin) -> Unit,
) {
    private val mutable = MutableStateFlow(AggregatedSearchState())
    val state = mutable.asStateFlow()
    private val jobs = mutableMapOf<AggregatedSectionType, Job>()

    private val sectionEpochs = mutableMapOf<AggregatedSectionType, Long>()

    private fun invalidate(section: AggregatedSectionType): Long {
        val epoch = (sectionEpochs[section] ?: 0L) + 1
        sectionEpochs[section] = epoch
        jobs.remove(section)?.cancel()
        return epoch
    }

    fun clearSection(section: AggregatedSectionType) {
        invalidate(section)
        mutable.update {
            when (section) {
                AggregatedSectionType.WORKS -> it.copy(works = SectionState.Idle)
                AggregatedSectionType.BILIBILI -> it.copy(bilibili = SectionState.Idle)
                AggregatedSectionType.YOUTUBE -> it.copy(youtube = SectionState.Idle)
            }
        }
    }

    fun search(text: String, origin: SearchOrigin = SearchOrigin.MANUAL_SUBMIT) {
        val query = text.trim()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        mutable.value = AggregatedSearchState(query, state.value.revision + 1)
        if (query.isEmpty()) return
        AggregatedSectionType.entries.forEach(::retrySection)
        if (!historyEnabled()) return
        SearchHistoryAdmission.accept(text, origin)?.let { accepted ->
            scope.launch {
                try {
                    record("all", accepted, origin)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // History persistence is optional and cannot invalidate search results.
                }
            }
        }
    }

    fun retrySection(section: AggregatedSectionType) {
        val request = state.value
        if (request.query.isEmpty()) return
        val sectionEpoch = invalidate(section)
        jobs[section] = scope.launch {
            suspend fun <T> load(
                fetch: suspend (String) -> SearchPreview<T>,
                set: AggregatedSearchState.(SectionState<T>) -> AggregatedSearchState,
            ) {
                fun publish(result: SectionState<T>) {
                    mutable.update {
                        if (isActive && it.revision == request.revision && sectionEpochs[section] == sectionEpoch) {
                            it.set(result)
                        } else it
                    }
                }
                publish(SectionState.Loading)
                try {
                    val page = fetch(request.query)
                    val limit = 5
                    publish(
                        if (page.items.isEmpty()) SectionState.Empty
                        else SectionState.Success(page.items.take(limit), page.hasMore || page.items.size > limit, limit),
                    )
                } catch (cancelled: CancellationException) {
                    if (!isActive) throw cancelled
                    publish(SectionState.Error(failureMessage))
                } catch (_: Exception) {
                    publish(SectionState.Error(failureMessage))
                }
            }
            when (section) {
                AggregatedSectionType.WORKS -> load(works) { copy(works = it) }
                AggregatedSectionType.BILIBILI -> load(bilibili) { copy(bilibili = it) }
                AggregatedSectionType.YOUTUBE -> load(youtube) { copy(youtube = it) }
            }
        }
    }
}
