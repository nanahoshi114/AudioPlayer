package com.nanahoshi.audioplayer.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleLanguageLabelTest {
    @Test
    fun ignoresMissingAndUnknownLanguageTags() {
        assertNull(formatSubtitleLanguageLabel(null))
        assertNull(formatSubtitleLanguageLabel(""))
        assertNull(formatSubtitleLanguageLabel("und"))
        assertNull(formatSubtitleLanguageLabel("auto"))
        assertNull(formatSubtitleLanguageLabel("unknown"))
        assertNull(formatSubtitleLanguageLabel("xyz"))
    }

    @Test
    fun formatsKnownLanguageTagsInChinese() {
        assertEquals("日语", formatSubtitleLanguageLabel("ja"))
        assertEquals("英语", formatSubtitleLanguageLabel("en"))
        assertEquals("韩语", formatSubtitleLanguageLabel("ko"))
        assertEquals("日语", formatSubtitleLanguageLabel("ai-ja"))
    }
}
