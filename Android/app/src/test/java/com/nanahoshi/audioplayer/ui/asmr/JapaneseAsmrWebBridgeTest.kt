package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.japaneseasmr.JaArticle
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import com.nanahoshi.audioplayer.japaneseasmr.parseJaArticle
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JapaneseAsmrWebBridgeTest {
    @Test
    fun decodeJsStringUnescapesJsonLiteral() {
        assertEquals("a\"b\\c\nd", decodeJsString("\"a\\\"b\\\\c\\nd\""))
        assertNull(decodeJsString(null))
        assertNull(decodeJsString("null"))
        assertNull(decodeJsString(""))
        assertNull(decodeJsString("true"))
    }

    @Test
    fun decodeJsBooleanOnlyAcceptsTrue() {
        assertTrue(decodeJsBoolean("true"))
        assertFalse(decodeJsBoolean("false"))
        assertFalse(decodeJsBoolean(null))
        assertFalse(decodeJsBoolean("\"true\""))
    }

    @Test
    fun decodeBuzzProbeParsesNestedJson() {
        val inner = """{"direct":"https://buzzheavier.com/f/a?x=\"1\"","file":null,"next":""}"""
        val result = "\"" + inner.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val probe = decodeBuzzProbe(result)!!
        assertEquals("https://buzzheavier.com/f/a?x=\"1\"", probe.direct)
        assertNull(probe.file)
        assertNull(probe.next)
        assertNull(decodeBuzzProbe("null"))
        assertNull(decodeBuzzProbe("\"not json\""))
    }

    @Test
    fun decodeVisibleArticleParsesAndLimitsSize() {
        val inner = """{"pageUrl":"https://example.com/p","html":"<p>\"x\"</p>"}"""
        val result = "\"" + inner.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val article = decodeVisibleArticle(result)!!
        assertEquals("https://example.com/p", article.pageUrl)
        assertEquals("<p>\"x\"</p>", article.html)
        val big = """{"pageUrl":"u","html":"${"a".repeat(512_001)}"}"""
        assertNull(decodeVisibleArticle("\"" + big.replace("\"", "\\\"") + "\""))
        assertNull(decodeVisibleArticle(null))
    }

    @Test
    fun challengeAddressDetection() {
        assertTrue(isChallengeAddress("https://x.com/cdn-cgi/challenge"))
        assertTrue(isChallengeAddress("https://x.com/Challenge-Platform/h"))
        assertFalse(isChallengeAddress("https://x.com/file"))
    }

    @Test
    fun followUsesSavedFetch() {
        val script = JapaneseAsmrWebScripts.BUZZ_CAPTURE
        assertTrue(script.contains("originalFetch.call(window, url"))
        assertFalse(Regex("""(?<![.\w])fetch\(url""").containsMatchIn(script))
    }

    @Test
    fun readPublicPlayerCopiesEveryChapterTableWithRows() {
        val script = JapaneseAsmrWebScripts.READ_PUBLIC_PLAYER
        assertTrue(script.contains("for (const el of document.querySelectorAll('#plyr-chapter-playlist, #basic-chapter-playlist'))"))
        assertTrue(script.contains("if (el.querySelector('tr') !== null) root.appendChild(el.cloneNode(true))"))
    }

    @Test
    fun visibleArticleUsesBasicChaptersWhenEmptyPlyrIsOmitted() {
        val basic = chapterTable("basic-chapter-playlist")
        assertEquals(listOf(JaChapter(0, "Intro")), parseVisiblePlayerHtml(basic).workChapters?.chapters)
    }

    @Test
    fun visibleArticleWithDuplicatePopulatedTablesHasNoChapterSnapshot() {
        val plyr = chapterTable("plyr-chapter-playlist")
        val basic = chapterTable("basic-chapter-playlist")
        val ambiguous = parseVisiblePlayerHtml(plyr + plyr + basic)
        assertNull(ambiguous.media.single().chapters)
        assertNull(ambiguous.workChapters)
    }

    private fun chapterTable(id: String) = """
        <table id="$id">
          <tr><td class="chapter_list chapter_title"><a data-value="0">Intro</a></td></tr>
        </table>
    """.trimIndent()

    private fun parseVisiblePlayerHtml(tables: String): JaArticle {
        val payload = buildJsonObject {
            put("pageUrl", "https://japaneseasmr.com/135575/")
            put("html", """
                <h1 class="page-title">RJ01258546</h1>
                <div class="cleanPlayer"><audio src="https://files.example/a.mp3"></audio></div>
                $tables
            """.trimIndent())
        }
        val decoded = requireNotNull(decodeVisibleArticle(JsonPrimitive(payload.toString()).toString()))
        return parseJaArticle(decoded.html, "135575", decoded.pageUrl)
    }
}
