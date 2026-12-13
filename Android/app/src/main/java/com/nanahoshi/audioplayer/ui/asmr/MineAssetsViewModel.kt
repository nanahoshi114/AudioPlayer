package com.nanahoshi.audioplayer.ui.asmr

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*

enum class AccountHealth { UNCONFIGURED, EXPIRED, HEALTHY }

internal fun accountHealth(configured: Boolean, usable: Boolean, failed: Boolean = false) = when {
    !configured -> AccountHealth.UNCONFIGURED
    !usable || failed -> AccountHealth.EXPIRED
    else -> AccountHealth.HEALTHY
}

internal fun hasBiliSession(raw: String?): Boolean = !raw.isNullOrBlank() &&
    ('=' !in raw || raw.split(';').any {
        it.substringBefore('=').trim().equals("SESSDATA", true) && it.substringAfter('=', "").isNotBlank()
    })

data class MineAssetsState(
    val dlsite: AccountHealth,
    val purchaseCount: Int?,
    val bili: AccountHealth,
    val canRefresh: Boolean,
    val collectionCount: Int,
    val savedVideoCount: Int,
    val youtubePlaylistCount: Int,
    val youtubeTrackCount: Int,
    val storedCount: Int,
    val storedBytes: Long,
    val cacheBytes: Long,
) {
    val needsAccountSettings get() = dlsite != AccountHealth.HEALTHY || bili != AccountHealth.HEALTHY
}

// Separate from the legacy login form: never publish credential text to the assets screen.
class MineAssetsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    private val refreshes = MutableStateFlow(0L)
    fun refresh() { refreshes.value++ }

    private val accounts = combine(
        graph.dlsite.accountRevision, graph.dlsite.sessionExpired, graph.credentials.biliSession,
        graph.credentials.biliRefreshFailure, refreshes,
    ) { _, expired, _, failure, _ ->
        val store = graph.credentials
        val dl = accountHealth(store.dlsiteCookie() != null, graph.dlsite.hasSession(), expired)
        val bili = accountHealth(store.hasCookie(), hasBiliSession(store.cookie()), failure)
        Triple(dl, bili, if (dl == AccountHealth.HEALTHY) graph.dlsite.cachedPurchasesSnapshot()?.items?.size else null)
    }
    private val storage = combine(refreshes, graph.downloads.observe().map { jobs ->
        jobs.map { it.id to it.status }
    }.distinctUntilChanged()) { _, _ ->
        val items = graph.storedCatalog.list().distinctBy { it.path }
        Triple(items.size, items.sumOf { it.bytes }, graph.cache.usage())
    }
    val assets = combine(
        accounts, graph.db.collections().observeAll(), graph.library.observeTracks(),
        graph.db.playlists().youtubePlaylistCount(), storage,
    ) { (dl, bili, count), collections, tracks, lists, (files, bytes, cache) ->
        MineAssetsState(
            dl, count, bili, graph.credentials.hasBiliRefresh(), collections.size,
            tracks.filter { it.source == TrackSource.BILIBILI }.mapNotNull { it.bvid }.distinct().size,
            lists, tracks.count { it.source == TrackSource.YOUTUBE }, files, bytes, cache,
        )
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), null)
}
