package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.asmr.AsmrCatalogItem
import com.nanahoshi.audioplayer.asmr.AsmrPage
import com.nanahoshi.audioplayer.asmr.CatalogLookup
import com.nanahoshi.audioplayer.dlsite.DlsiteHit
import com.nanahoshi.audioplayer.dlsite.DlsitePage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OnlineSearchMergeTest {
    private fun asmrItem(sourceId: String, title: String = "ASMR:$sourceId") = AsmrCatalogItem(
        id = sourceId.filter { it.isDigit() }.toLongOrNull() ?: 1L,
        sourceId = sourceId,
        title = title,
        circle = "circle",
        vas = listOf("va"),
        tags = listOf("tag"),
        release = "2025-01-01",
        coverUrl = "https://asmr.example/$sourceId.jpg",
    )

    private fun dlsiteItem(workno: String, title: String = "DL:$workno") = DlsiteHit(
        workno = workno,
        title = title,
        circle = "circle",
        coverUrl = "https://dl.example/$workno.jpg",
    )

    @Test
    fun mergeSearchHitsPreservesBaselineAndAsmrPrecedence() {
        val baseline = listOf(
            OnlineHit("RJ000100", "Base100", "c", emptyList(), emptyList(), "", null, fromAsmr = true),
            OnlineHit("RJ000200", "BaseDL200", "c", emptyList(), emptyList(), "", null, fromAsmr = false),
        )
        val merged = mergeSearchHits(
            baseline = baseline,
            asmrHits = listOf(
                asmrItem("RJ200", "ASMR200"),
                asmrItem("RJ300", "ASMR300"),
            ),
            dlsiteHits = listOf(
                dlsiteItem("RJ000100", "DL100"),
                dlsiteItem("RJ000300", "DL300"),
                dlsiteItem("RJ000400", "DL400"),
            ),
        )
        assertEquals(listOf("Base100", "ASMR200", "ASMR300", "DL400"), merged.map { it.title })
        assertEquals(listOf(true, true, true, false), merged.map { it.fromAsmr })
    }

    @Test
    fun provisionalDlsiteThenFinalAsmrMergeDeduplicatesWithoutAdvancingPagingEarly() = runBlocking {
        val asmrGate = CompletableDeferred<AsmrPage>()
        val asmrPaging = SourcePaging()
        val dlsitePaging = SourcePaging()
        val baseline = listOf(
            OnlineHit("RJ000100", "Prev100", "c", emptyList(), emptyList(), "", null, fromAsmr = true),
        )
        val provisionalSnapshots = mutableListOf<List<OnlineHit>>()
        val pagingDuringProvisional = mutableListOf<Pair<Int, Int>>()

        val task = async {
            runSearchPage(
                baseline = baseline,
                asmrPaging = asmrPaging,
                dlsitePaging = dlsitePaging,
                reset = false,
                skipDlsite = false,
                fetchAsmr = { asmrGate.await() },
                fetchDlsite = {
                    DlsitePage(
                        works = listOf(dlsiteItem("RJ000200", "DL200"), dlsiteItem("RJ000300", "DL300")),
                        total = 40,
                        fetched = 20,
                    )
                },
                lookupCatalog = { CatalogLookup.Missing },
                onProvisional = { provisional ->
                    provisionalSnapshots += provisional
                    pagingDuringProvisional += (asmrPaging.lastPage to dlsitePaging.lastPage)
                },
            )
        }
        repeat(4) { yield() }

        assertEquals(1, provisionalSnapshots.size)
        assertEquals(listOf("Prev100", "DL200", "DL300"), provisionalSnapshots.single().map { it.title })
        assertEquals(listOf(0 to 0), pagingDuringProvisional)

        asmrGate.complete(
            AsmrPage(
                works = listOf(asmrItem("RJ200", "ASMR200"), asmrItem("RJ400", "ASMR400")),
                page = 1,
                total = 40,
            ),
        )
        val outcome = task.await()
        assertEquals(listOf("Prev100", "ASMR200", "ASMR400", "DL300"), outcome.works.map { it.title })
        assertEquals(listOf("RJ000100", "RJ200", "RJ400", "RJ000300").map(::dedupeKey), outcome.works.map { dedupeKey(it.sourceId) })
        assertTrue(outcome.works.first { dedupeKey(it.sourceId) == "RJ200" }.fromAsmr)
        assertTrue(outcome.works.first { dedupeKey(it.sourceId) == "RJ300" }.asmrMissing)
        assertEquals(1, asmrPaging.lastPage)
        assertEquals(1, dlsitePaging.lastPage)
    }

    @Test
    fun pagingOnlyAdvancesForSucceededSourceAndMarkListedSkipsOnAsmrFailure() = runBlocking {
        val asmrPaging = SourcePaging()
        val dlsitePaging = SourcePaging()
        val lookups = mutableListOf<String>()

        val outcome = runSearchPage(
            baseline = emptyList(),
            asmrPaging = asmrPaging,
            dlsitePaging = dlsitePaging,
            reset = true,
            skipDlsite = false,
            fetchAsmr = { throw IOException("asmr down") },
            fetchDlsite = {
                DlsitePage(
                    works = listOf(dlsiteItem("RJ000500", "DL500")),
                    total = 40,
                    fetched = 20,
                )
            },
            lookupCatalog = { id ->
                lookups += id
                CatalogLookup.Missing
            },
            onProvisional = {},
        )

        assertTrue(outcome.asmrResult?.isFailure == true)
        assertTrue(outcome.dlsiteResult?.isSuccess == true)
        assertTrue(lookups.isEmpty())
        assertEquals(0, asmrPaging.lastPage)
        assertTrue(asmrPaging.hasMore)
        assertEquals(1, dlsitePaging.lastPage)
        assertFalse(outcome.works.single().asmrMissing)
    }

    @Test
    fun markListedOnlyChecksNewlyAddedUnresolvedDlsiteRows() = runBlocking {
        val baseline = listOf(
            OnlineHit("RJ000100", "OldUnresolvedDL", "c", emptyList(), emptyList(), "", null, fromAsmr = false, asmrMissing = false),
            OnlineHit("RJ000101", "OldMissingDL", "c", emptyList(), emptyList(), "", null, fromAsmr = false, asmrMissing = true),
            OnlineHit("RJ000102", "OldAsmr", "c", emptyList(), emptyList(), "", null, fromAsmr = true),
        )
        val lookups = mutableListOf<String>()
        val asmrPaging = SourcePaging().apply { succeed(1, true) }
        val dlsitePaging = SourcePaging().apply { succeed(1, true) }

        val outcome = runSearchPage(
            baseline = baseline,
            asmrPaging = asmrPaging,
            dlsitePaging = dlsitePaging,
            reset = false,
            skipDlsite = false,
            fetchAsmr = { AsmrPage(works = listOf(asmrItem("RJ200", "ASMR200")), page = 2, total = 40) },
            fetchDlsite = {
                DlsitePage(
                    works = listOf(
                        dlsiteItem("RJ000100", "OldUnresolvedDL"),
                        dlsiteItem("RJ000200", "DL200"),
                        dlsiteItem("RJ000201", "DL201"),
                    ),
                    total = 40,
                    fetched = 20,
                )
            },
            lookupCatalog = { id ->
                lookups += id
                CatalogLookup.Missing
            },
            onProvisional = {},
        )

        assertEquals(listOf("RJ000201"), lookups)
        assertTrue(outcome.works.first { it.sourceId == "RJ000201" }.asmrMissing)
        assertFalse(outcome.works.first { it.sourceId == "RJ000100" }.asmrMissing)
    }

    @Test
    fun skipAsmrSkipsBothFetchAsmrAndCatalogLookupWithoutMarkingMissing() = runBlocking {
        val asmrPaging = SourcePaging()
        val dlsitePaging = SourcePaging()
        var asmrCalls = 0
        val lookups = mutableListOf<String>()

        val outcome = runSearchPage(
            baseline = emptyList(),
            asmrPaging = asmrPaging,
            dlsitePaging = dlsitePaging,
            reset = true,
            skipDlsite = false,
            skipAsmr = true,
            fetchAsmr = {
                asmrCalls++
                AsmrPage(works = emptyList(), page = 1, total = 0)
            },
            fetchDlsite = {
                DlsitePage(
                    works = listOf(dlsiteItem("RJ000600", "GirlsOnly600")),
                    total = 40,
                    fetched = 20,
                )
            },
            lookupCatalog = { id ->
                lookups += id
                CatalogLookup.Missing
            },
            onProvisional = {},
        )

        assertEquals(0, asmrCalls)
        assertTrue(lookups.isEmpty())
        assertEquals(0, asmrPaging.lastPage)
        assertEquals(1, dlsitePaging.lastPage)
        assertTrue(dlsitePaging.hasMore)
        assertEquals(1, outcome.works.size)
        assertFalse(outcome.works.single().fromAsmr)
        assertFalse(outcome.works.single().asmrMissing)
    }
}
