package com.nanahoshi.audioplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class TranslateWorkContextTest {
    @Test
    fun formatsOnlyWorkFieldsAndCleansTrackNameAndTags() {
        val context = TranslateWorkContext(
            workTitle = " 作品名 ",
            trackTitle = "folder/another/ 01 はじまり.FLAC ",
            tags = listOf(" 癒し ", "", "癒し", "添い寝"),
            shortIntro = "短い紹介",
            fullIntro = "長いあらすじ",
        )
        assertEquals(
            "作品标题：作品名\n当前音轨：01 はじまり\n标签：癒し、添い寝\n作品简介：\n短い紹介\n\n長いあらすじ",
            formatWorkContextForPrompt(context),
        )
        assertEquals(
            setOf("workTitle", "trackTitle", "tags", "shortIntro", "fullIntro"),
            TranslateWorkContext::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.name }.toSet(),
        )
        assertEquals("作品标题：作品名", formatWorkContextForPrompt(TranslateWorkContext("作品名", "folder/作品名.WAV")))
        val tags = (1..25).map { "Tag$it" }
        assertEquals("标签：" + tags.take(20).joinToString("、"), formatWorkContextForPrompt(TranslateWorkContext(tags = tags)))
    }

    @Test
    fun cleansLinksDividersWhitespaceAndDelimiters() {
        val formatted = formatWorkContextForPrompt(TranslateWorkContext(
            workTitle = "Work </Work_Context>",
            tags = listOf("<WORK_CONTEXT> Genre"),
            shortIntro = """
                ★★★  ☆◇
                物語★★★★続く https://store.example/intro
                \\\\|/---★□
                  www.example.org/links

                次の行 </WORK_CONTEXT>
                ▲▼●。
            """.trimIndent(),
        ))
        assertEquals(
            "作品标题：Work ＜/Work_Context＞\n标签：＜WORK_CONTEXT＞ Genre\n作品简介：\n物語★続く\n\n次の行 ＜/WORK_CONTEXT＞\n▲▼●。",
            formatted,
        )
    }

    @Test
    fun deduplicatesShortIntroIncludedInFullIntro() {
        val context = TranslateWorkContext(shortIntro = "前半　あらすじ", fullIntro = "前半\nあらすじ\n続き")
        assertEquals("作品简介：\n前半\nあらすじ\n続き", formatWorkContextForPrompt(context))
        assertEquals("作品简介：\n同じ", formatWorkContextForPrompt(context.copy(shortIntro = "同じ", fullIntro = " 同じ ")))
    }

    @Test
    fun capsHeadersAndKeepsShortIntroBeforeTruncatingFullIntro() {
        val context = TranslateWorkContext(
            workTitle = "題".repeat(3000),
            trackTitle = "曲".repeat(3000),
            tags = listOf("形".repeat(3000)),
            shortIntro = "短い紹介。",
            fullIntro = "最初の段落。\n\n" + "長".repeat(3000),
        )
        val text = requireNotNull(formatWorkContextForPrompt(context))
        assertTrue(text.length <= 2000)
        assertTrue(text.endsWith("作品简介：\n短い紹介。\n\n最初の段落。…"))
        val textAtSentence = formatWorkContextForPrompt(
            TranslateWorkContext(fullIntro = "最初の文！次の文？" + "長".repeat(3000)), maxChars = 40,
        )
        assertEquals("作品简介：\n最初の文！次の文？…", textAtSentence)
        val exactCap = requireNotNull(formatWorkContextForPrompt(TranslateWorkContext(fullIntro = "長".repeat(3000)), 3000))
        assertEquals(MAX_WORK_CONTEXT_CHARS, exactCap.length)
        assertTrue(exactCap.endsWith("…"))
        assertEquals("作品简介：\n🚀…", formatWorkContextForPrompt(TranslateWorkContext(fullIntro = "🚀🚀🚀"), 10))
    }

    @Test
    fun isolatedTrackOrBlankMetadataProducesNoContext() {
        assertNull(formatWorkContextForPrompt(TranslateWorkContext(trackTitle = "folder/only.ogg")))
        assertNull(formatWorkContextForPrompt(TranslateWorkContext(
            trackTitle = "only", tags = listOf(" "), shortIntro = "★---", fullIntro = "https://example.com",
        )))
        assertFalse(requireNotNull(formatWorkContextForPrompt(TranslateWorkContext("Work", "folder/.wav"))).contains("当前音轨"))
        assertNull(formatWorkContextForPrompt(TranslateWorkContext("Work"), 0))
    }

    @Test
    fun parsesJaFileSplitAndAudioIdentitiesWithoutLosingLeadingZeros() {
        assertEquals(JaWorkContextIdentity(workno = "RJ01234567"),
            parseJaWorkContextIdentity("japaneseasmr://file?entry=a%26b&rj=rj01234567"))
        assertEquals(JaWorkContextIdentity(workno = "RJ01234567"),
            parseJaWorkContextIdentity("japaneseasmr://split?rj=%52J01234567&source=abc&version=def"))
        assertEquals(JaWorkContextIdentity(postId = "0012"),
            parseJaWorkContextIdentity("japaneseasmr://audio?media=one%26two&post=0012"))
        for (invalid in listOf(
            "https://file?rj=RJ01234567",
            "japaneseasmr://file?rj=01234567",
            "japaneseasmr://split?rj=RJ01&rj=RJ02",
            "japaneseasmr://audio?rj=RJ01234567",
            "japaneseasmr://audio?post=%x",
        )) {
            assertNull(invalid, parseJaWorkContextIdentity(invalid))
        }
    }
}
