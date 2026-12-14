package com.nanahoshi.audioplayer.data

import org.junit.Assert.*
import org.junit.Test

class BookmarkTextExporterTest {
    private val entry = ExportableBookmark("Track", "Work", 65000, 3661000, "Note", "Excerpt", 0)

    @Test fun formatsClipsAndPoints() {
        val text = formatBookmarksAsPlainText(listOf(entry, entry.copy(endPositionMs = null)), "Header")
        assertTrue(text.startsWith("Header\n\n[01:05 - 1:01:01] Work · Track\nNote\nExcerpt"))
        assertTrue(text.contains("[01:05] Track").not())
        assertTrue(text.contains("[01:05] Work · Track"))
    }

    @Test fun dropsShortCookieValuesAndMailLinks() {
        for (key in listOf("bili_jct", "DedeUserID", "SAPISID", "__Secure-3PAPISID", "sid")) {
            val row = entry.copy(note = "keep\n$key = x", subtitleExcerpt = "MAILTO:user@example.invalid")
            assertEquals("[01:05 - 1:01:01] Work · Track\nkeep", formatBookmarksAsPlainText(listOf(row)))
        }
    }

    @Test fun sentinelNeverAppearsAsAnExportedDuration() {
        val text = formatBookmarksAsPlainText(listOf(entry.copy(endPositionMs = Long.MAX_VALUE)))
        assertTrue(text.startsWith("[01:05] Work"))
    }

    @Test fun filtersEveryField() {
        val text = formatBookmarksAsPlainText(listOf(entry.copy(
            trackTitle = "/storage/private file", workTitle = "content://private",
            note = "keep\nAuthorization: Bearer private\nrefresh_token=private",
            subtitleExcerpt = "C:\\private\\file",
        )), "https://private")
        assertEquals("[01:05 - 1:01:01]\nkeep", text)
    }
}
