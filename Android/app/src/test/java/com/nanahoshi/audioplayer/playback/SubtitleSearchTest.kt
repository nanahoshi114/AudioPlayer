package com.nanahoshi.audioplayer.playback

import org.junit.Assert.*
import org.junit.Test

class SubtitleSearchTest {
    @Test fun normalizedSearchKeepsOriginalIndices() {
        val cues = listOf(SubtitleCue(0, 1, "other"), SubtitleCue(1, 2, "Ａbc"), SubtitleCue(2, 3, "x", "aBC"))
        assertEquals(listOf(1, 2), searchSubtitleCues(cues, " AbC ").map { it.cueIndex })
        assertTrue(searchSubtitleCues(cues, "  ").isEmpty())
    }

    @Test fun matchesOnlyDisplayedLinesWithTranslatedFallback() {
        val cues = listOf(SubtitleCue(0, 100, "Original", "Ｔarget"), SubtitleCue(100, 200, "Original", " "))
        fun indices(query: String, mode: SubtitleDisplayMode) = searchSubtitleCues(cues, query, mode).map { it.cueIndex }
        assertEquals(emptyList<Int>(), indices("target", SubtitleDisplayMode.ORIGINAL))
        assertEquals(listOf(0), indices("target", SubtitleDisplayMode.TRANSLATED))
        assertEquals(listOf(1), indices("original", SubtitleDisplayMode.TRANSLATED))
        assertEquals(listOf(0, 1), indices("original", SubtitleDisplayMode.BILINGUAL))
        assertEquals(listOf(0), indices("target", SubtitleDisplayMode.BILINGUAL))
    }

    @Test fun lastLrcCueUsesDurationOrBecomesPointBookmark() {
        val last = parseSubtitleDocument("[00:01.00]first\n[00:03.00]last").last()
        assertEquals(Long.MAX_VALUE, last.endMs)
        assertEquals(5000L, resolveCueEndMs(last.endMs, last.startMs, 5000))
        assertNull(resolveCueEndMs(last.endMs, last.startMs, 0))
        assertNull(resolveCueEndMs(last.endMs, last.startMs, last.startMs))
        assertEquals(5000L, resolveCueEndMs(3000, 3000, 5000))
        assertNull(resolveCueEndMs(2000, 3000, 0))
        assertEquals(4000L, resolveCueEndMs(4000, 3000, 5000))
    }

    @Test fun mapsCompatibilityAndCombiningCharactersBackToUtf16() {
        assertEquals(listOf(1..1), findHighlightRanges("xﬃ", "fi"))
        assertEquals(listOf(2..3), findHighlightRanges("😀ｶﾞ", "ガ"))
        assertEquals(listOf(0..1, 2..2), findHighlightRanges("e\u0301É", "é"))
        assertEquals(listOf(1..1, 3..3), findHighlightRanges("ﬃXﬃｘ", "x"))
        assertEquals(listOf(0..1), findHighlightRanges("가", "가"))
        assertTrue(findHighlightRanges("", "x").isEmpty())
        assertTrue(findHighlightRanges("abc", "").isEmpty())
    }
}
