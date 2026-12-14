package com.nanahoshi.audioplayer.ui.asmr

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.data.SearchOrigin
import com.nanahoshi.audioplayer.graph
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

internal data class SearchHandoff(val query: String, val source: OnlineSearchSource)

sealed interface BiliPlaybackChoice {
    data object Superseded : BiliPlaybackChoice
    data object Unavailable : BiliPlaybackChoice
    data class Single(val part: BiliPart) : BiliPlaybackChoice
    data class PickPart(val parts: List<BiliPart>) : BiliPlaybackChoice
}

internal fun biliPlaybackChoice(parts: List<BiliPart>): BiliPlaybackChoice = when (parts.size) {
    0 -> BiliPlaybackChoice.Unavailable
    1 -> BiliPlaybackChoice.Single(parts.single())
    else -> BiliPlaybackChoice.PickPart(parts)
}

class AggregatedOnlineSearchViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    private val coordinator = AggregatedSearchCoordinator(
        viewModelScope,
        works = ::searchWorks,
        bilibili = { query -> graph.bilibili.searchVideos(query).let { SearchPreview(it.items, it.hasMore) } },
        youtube = { query -> graph.youtube.lookup(query).let { SearchPreview(it.videos, it.partial) } },
        failureMessage = app.getString(R.string.common_load_failed),
        historyEnabled = { graph.privacyPreferences.searchHistoryEnabled.value },
        record = graph.searchHistory::record,
    )
    val state = coordinator.state
    private val biliSessionEpoch = AtomicLong(0L)

    init {
        viewModelScope.launch {
            graph.credentials.youtubeSession.drop(1).collect {
                coordinator.clearSection(AggregatedSectionType.YOUTUBE)
            }
        }
        viewModelScope.launch {
            graph.credentials.biliSession.drop(1).collect { biliSessionEpoch.incrementAndGet() }
        }
    }

    fun search(query: String, origin: SearchOrigin = SearchOrigin.MANUAL_SUBMIT) = coordinator.search(query, origin)
    fun retrySection(section: AggregatedSectionType) = coordinator.retrySection(section)

    internal fun handoff(section: AggregatedSectionType) = SearchHandoff(
        state.value.query,
        when (section) {
            AggregatedSectionType.WORKS -> OnlineSearchSource.WORKS
            AggregatedSectionType.BILIBILI -> OnlineSearchSource.BILIBILI
            AggregatedSectionType.YOUTUBE -> OnlineSearchSource.YOUTUBE
        },
    )

    suspend fun inspectBilibili(bvid: String): BiliPlaybackChoice {
        val revision = state.value.revision
        val sessionEpoch = biliSessionEpoch.get()
        val parts = graph.bilibili.lookup(bvid)
        if (revision != state.value.revision || sessionEpoch != biliSessionEpoch.get()) {
            return BiliPlaybackChoice.Superseded
        }
        return biliPlaybackChoice(parts)
    }

    private suspend fun searchWorks(query: String): SearchPreview<OnlineHit> {
        val asmr = SourcePaging()
        val dlsite = SourcePaging()
        val sort = OnlineSort.SALES
        val plan = resolveDlsiteSearchPlan(query, emptyList(), false)
        val page = runSearchPage(
            baseline = emptyList(), asmrPaging = asmr, dlsitePaging = dlsite, reset = true,
            skipDlsite = plan.skip,
            fetchAsmr = { graph.asmr.search(query, sort.order, sort.direction, it, false) },
            fetchDlsite = { graph.dlsite.search(plan.keyword, "", emptyList(), false, dlsiteOrder(sort), it) },
            lookupCatalog = graph.asmr::lookupCatalog,
            onProvisional = {},
        )
        if (page.works.isEmpty()) {
            page.asmrResult?.getOrThrow()
            page.dlsiteResult?.getOrThrow()
        }
        return SearchPreview(page.works, asmr.hasMore || (!plan.skip && dlsite.hasMore))
    }
}
