package com.nanahoshi.audioplayer.data.split

import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSlicePlannerTest {
    private val planner = ChapterSlicePlanner()

    @Test
    fun mergesCloseBoundariesIntoContiguousIntervals() {
        val plan = planner.plan(
            listOf(
                JaChapter(2700, "Last"), JaChapter(900, "Second"), JaChapter(-1, "Invalid"),
                JaChapter(300, "First"), JaChapter(400, "Merge"), JaChapter(900, "Duplicate"),
                JaChapter(1399, "Merge"), JaChapter(1400, "At threshold"), JaChapter(4000, "Outside"),
            ),
            4000,
        )
        assertEquals(
            listOf(
                ChapterSlice(1, "First", 0, 900), ChapterSlice(2, "Second", 900, 1400),
                ChapterSlice(3, "At threshold", 1400, 2700), ChapterSlice(4, "Last", 2700, 4000),
            ),
            plan.slices,
        )
        assertEquals(0L, plan.excludedIntroMs)
    }

    @Test
    fun snapsShortIntroAndKeepsTwoSecondIntro() {
        assertEquals(0L, planner.plan(listOf(JaChapter(1999, "A"), JaChapter(2600, "B")), 3100).excludedIntroMs)
        val excluded = planner.plan(listOf(JaChapter(2000, "A"), JaChapter(2500, "B")), 3000)
        assertEquals(2000L, excluded.excludedIntroMs)
        assertEquals(2000L, excluded.slices.first().webStartMs)
        assertEquals(
            SplitFailureReason.TOO_FEW_CHAPTERS,
            assertThrows(SplitException::class.java) {
                planner.plan(listOf(JaChapter(0, "A"), JaChapter(499, "B")), 5000)
            }.reason,
        )
    }

    @Test
    fun merges499MsTerminalChapterIntoPreviousChapter() {
        val chapters = listOf(JaChapter(0, "A"), JaChapter(1000, "B"), JaChapter(2000, "C"))
        assertEquals(
            listOf(ChapterSlice(1, "A", 0, 1000), ChapterSlice(2, "B", 1000, 2499)),
            planner.plan(chapters, 2499).slices,
        )
        assertEquals(
            SplitFailureReason.TOO_FEW_CHAPTERS,
            assertThrows(SplitException::class.java) { planner.plan(chapters.take(2), 1499) }.reason,
        )
    }

    @Test
    fun preserves500MsTerminalChapter() {
        val plan = planner.plan(listOf(JaChapter(0, "A"), JaChapter(1000, "B")), 1500)
        assertEquals(ChapterSlice(2, "B", 1000, 1500), plan.slices.last())
    }

    @Test
    fun truncatesOnlyTitleAtUtf8BoundaryAndDeduplicates() {
        val long = "  😀漢字".repeat(100)
        val names = planner.buildChapterFileNames(
            listOf(
                ChapterSlice(1, long, 0, 500), ChapterSlice(1, long, 500, 1000),
                ChapterSlice(2, "\u0000 .<|. ", 1000, 1500), ChapterSlice(3, " A  B/:*?\" ", 1500, 2000),
            ), "m4a",
        )
        assertTrue(names.all { it.toByteArray(Charsets.UTF_8).size <= 200 })
        assertTrue(names.take(2).all { it.startsWith("01 - ") && it.endsWith(".m4a") })
        assertTrue(names[1].endsWith(" (2).m4a"))
        assertFalse(names[0] == names[1])
        assertTrue(names.none { name -> name.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) != name })
        assertEquals("02 - Chapter.m4a", names[2])
        assertEquals("03 - A B.m4a", names[3])
        val many = planner.buildChapterFileNames((1..100).map { ChapterSlice(it, "A", 0, 500) }, "wav")
        assertEquals("001 - A.wav", many.first())
        assertEquals("100 - A.wav", many.last())
    }
}
