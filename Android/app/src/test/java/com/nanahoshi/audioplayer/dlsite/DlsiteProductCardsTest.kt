package com.nanahoshi.audioplayer.dlsite

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DlsiteProductCardsTest {
    private fun hit(workno: String, title: String = workno) = DlsiteHit(workno, title, "", null)

    @Test
    fun preservesInputOrderAndSpellingAndRejectsWrongIdentity() = runBlocking {
        val result = resolveProductCards(
            worknos = listOf("RJ000123", " RJ000124 ", "RJ000125", "RJ000126", "RJ000123", ""),
            fetchSingle = { id ->
                when (id) {
                    "RJ000123" -> { delay(10); hit("RJ123", "First") }
                    "RJ000124" -> hit("RJ00000124", "Second")
                    "RJ000125" -> hit("RJ000124", "Wrong")
                    else -> throw IOException("down")
                }
            },
            budgetMs = 5_000,
        )
        assertEquals(listOf("RJ000123", "RJ000124"), result.map { it.workno })
        assertEquals(listOf("First", "Second"), result.map { it.title })
    }

    @Test
    fun limitsLookupsToFourAtOnce() = runBlocking {
        val fourRequests = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var started = 0
        val result = async {
            resolveProductCards((1..12).map { "RJ$it" }, { id ->
                if (++started == 4) fourRequests.complete(Unit)
                release.await()
                hit(id)
            }, budgetMs = 5_000)
        }
        withTimeout(2_000) { fourRequests.await() }
        assertEquals(4, started)
        release.complete(Unit)
        assertEquals(12, result.await().size)
    }

    @Test
    fun budgetCutsOffSlowLookupAndKeepsCompletedDetails() = runBlocking {
        var cancelled = false
        val result = resolveProductCards(listOf("RJ1", "RJ2"), { id ->
            if (id == "RJ1") hit(id) else try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }, budgetMs = 200)
        assertEquals(listOf("RJ1"), result.map { it.workno })
        assertTrue(cancelled)
    }

    @Test
    fun productCardsReadLocalizedFieldsAndFallBackToProductId() {
        val json = """
            [{"product_id":"RJ01111111",
              "work_name":{"zh_CN":"中文标题","ja_JP":"日本語"},
              "maker_name":"社团",
              "creaters":{"voice_by":[{"name":{"zh_CN":"声优"}}]},
              "genres":[{"name":"标签"}],
              "regist_date":"2024-01-02 03:04:05",
              "work_type":"SOU",
              "image_main":{"url":"//img.dlsite.jp/a.jpg"}}]
        """.trimIndent()
        val card = DlsiteClient.parseProductCards(json).single()
        assertEquals("RJ01111111", card.workno)
        assertEquals("中文标题", card.title)
        assertEquals("社团", card.circle)
        assertEquals(listOf("声优"), card.vas)
        assertEquals(listOf("标签"), card.tags)
        assertEquals("2024-01-02", card.release)
        assertEquals("SOU", card.workType)
        assertEquals("https://img.dlsite.jp/a.jpg", card.coverUrl)
    }
}