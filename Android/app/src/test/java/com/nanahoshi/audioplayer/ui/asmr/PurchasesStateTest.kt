package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.dlsite.DlsitePurchase
import com.nanahoshi.audioplayer.dlsite.DlsitePurchaseSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchasesStateTest {
    @Test fun localFiltersAndBatchUseAliasesWithoutRewritingSelectedKeys() {
        val index = PurchaseIndex(setOf("RJ123"), setOf("VJ000123"))
        val items = listOf(purchase("RJ00000123"), purchase("VJ123"), purchase("BJ000123"),
            purchase("RJ456", workType = "MNG"))
        val rows = items.map(index::status)
        assertFalse(rows[0].matches(PurchaseFilter.NOT_IN_LIBRARY))
        assertFalse(rows[1].matches(PurchaseFilter.NOT_DOWNLOADED))
        assertTrue(rows.all { it.matches(PurchaseFilter.ALL) })
        val selected = items.map { it.workno }.toSet()
        assertEquals(listOf(items[1], items[2]), purchasePlan(rows, selected, PurchaseAction.ADD).map { it.purchase })
        assertEquals(listOf(items[0], items[2]), purchasePlan(rows + rows, selected, PurchaseAction.CACHE).map { it.purchase })
    }

    private fun purchase(
        workno: String,
        title: String = workno,
        circle: String = "Circle",
        vas: List<String> = emptyList(),
        release: String = "2025-01-01",
        workType: String = "SOU",
        salesDate: String = "2025-02-01 10:00:00",
        upgradeDate: String = "",
    ) = DlsitePurchase(
        workno = workno,
        title = title,
        circle = circle,
        vas = vas,
        coverUrl = null,
        release = release,
        workType = workType,
        salesDate = salesDate,
        upgradeDate = upgradeDate,
    )

    @Test
    fun audioOnlyStrictlyKeepsSouAndExcludesBlankOrOtherTypes() {
        val items = listOf(
            purchase("RJ1", workType = "SOU"),
            purchase("RJ2", workType = "sou"),
            purchase("RJ3", workType = ""),
            purchase("RJ4", workType = "MNG"),
            purchase("RJ5", workType = "MUS"),
        )

        val audioOnly = filterAndSortPurchases(items, audioOnly = true, query = "", sort = PurchaseSort.TITLE_ASC)
        assertEquals(listOf("RJ1", "RJ2"), audioOnly.map { it.workno })

        val all = filterAndSortPurchases(items, audioOnly = false, query = "", sort = PurchaseSort.TITLE_ASC)
        assertEquals(listOf("RJ1", "RJ2", "RJ3", "RJ4", "RJ5"), all.map { it.workno })
    }

    @Test
    fun queryMatchesTitleWorknoCircleAndVoiceActorsCaseInsensitively() {
        val items = listOf(
            purchase("RJ000123", title = "雨夜耳语", circle = "Alpha", vas = listOf("Hanako")),
            purchase("RJ000456", title = "森林漫步", circle = "BetaVoice", vas = listOf("Taro")),
        )

        assertEquals(listOf("RJ000123"), filterAndSortPurchases(items, true, "耳语", PurchaseSort.SALES_DATE_DESC).map { it.workno })
        assertEquals(listOf("RJ000123"), filterAndSortPurchases(items, true, "rj123", PurchaseSort.SALES_DATE_DESC).map { it.workno })
        assertEquals(listOf("RJ000456"), filterAndSortPurchases(items, true, "betavoice", PurchaseSort.SALES_DATE_DESC).map { it.workno })
        assertEquals(listOf("RJ000123"), filterAndSortPurchases(items, true, "hanako", PurchaseSort.SALES_DATE_DESC).map { it.workno })
    }

    @Test
    fun sortingPlacesBlankDatesLastAcrossAllDateSorts() {
        val items = listOf(
            purchase("RJ1", title = "Zeta", release = "2024-01-01", salesDate = "", upgradeDate = "2025-01-05"),
            purchase("RJ2", title = "Alpha", release = "", salesDate = "2025-03-01", upgradeDate = ""),
            purchase("RJ3", title = "Beta", release = "2025-02-01", salesDate = "2025-01-01", upgradeDate = "2025-03-10"),
        )

        assertEquals(
            listOf("RJ2", "RJ3", "RJ1"),
            filterAndSortPurchases(items, true, "", PurchaseSort.SALES_DATE_DESC).map { it.workno },
        )
        assertEquals(
            listOf("RJ3", "RJ1", "RJ2"),
            filterAndSortPurchases(items, true, "", PurchaseSort.RELEASE_DESC).map { it.workno },
        )
        assertEquals(
            listOf("RJ3", "RJ1", "RJ2"),
            filterAndSortPurchases(items, true, "", PurchaseSort.UPGRADE_DESC).map { it.workno },
        )
        assertEquals(
            listOf("RJ2", "RJ3", "RJ1"),
            filterAndSortPurchases(items, true, "", PurchaseSort.TITLE_ASC).map { it.workno },
        )
    }

    @Test
    fun startReadsCacheAsynchronouslyWithoutFlashingEmptyStateWhenMissing() = runBlocking {
        val snapshotGate = CompletableDeferred<DlsitePurchaseSnapshot?>()
        val syncGate = CompletableDeferred<List<DlsitePurchase>>()
        val state = PurchasesState(
            scope = this,
            hasSession = { true },
            readSnapshot = { snapshotGate.await() },
            fetchPurchases = { syncGate.await() },
            resolveError = { it.message ?: "err" },
        )

        state.start()
        yield()
        assertTrue(state.loading)
        assertFalse(state.syncing)
        assertFalse(state.hasCache)

        snapshotGate.complete(null)
        yield()
        assertTrue(state.loading)
        assertFalse(state.hasCache)

        syncGate.complete(listOf(purchase("RJ100")))
        yield()
        assertFalse(state.loading)
        assertFalse(state.syncing)
        assertTrue(state.hasCache)
        assertEquals(listOf("RJ100"), state.allPurchases.map { it.workno })
    }

    @Test
    fun startRendersCachedSnapshotImmediatelyAndFullReloadCancelsInFlightSync() = runBlocking {
        val cached = DlsitePurchaseSnapshot(
            accountHash = "h",
            lastSyncSec = 100L,
            items = listOf(purchase("RJ100", title = "Cached")),
            ownedWorknos = listOf("RJ100"),
        )
        val incrementalGate = CompletableDeferred<List<DlsitePurchase>>()
        val fullGate = CompletableDeferred<List<DlsitePurchase>>()
        val calls = mutableListOf<Boolean>()
        val state = PurchasesState(
            scope = this,
            hasSession = { true },
            readSnapshot = { cached },
            fetchPurchases = { forceFull ->
                calls += forceFull
                if (forceFull) fullGate.await() else incrementalGate.await()
            },
            resolveError = { it.message ?: "err" },
        )

        state.start()
        yield()
        assertFalse(state.loading)
        assertTrue(state.hasCache)
        assertTrue(state.syncing)
        assertEquals(listOf("RJ100"), state.allPurchases.map { it.workno })
        assertEquals(listOf(false), calls)

        state.reload(forceFull = true)
        yield()
        assertEquals(listOf(false, true), calls)
        assertTrue(state.syncing)

        fullGate.complete(listOf(purchase("RJ100"), purchase("RJ200")))
        yield()
        assertFalse(state.syncing)
        assertFalse(state.loading)
        assertNull(state.error)
        assertEquals(listOf("RJ100", "RJ200"), state.allPurchases.map { it.workno })
    }
}
