package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.playback.ResumePolicy.Event
import org.junit.Assert.*
import org.junit.Test

class ResumePolicyTest {
    @Test fun exactBoundaries() = with(ResumePolicy) {
        assertEquals(1_000L, thresholds(29_999).endToleranceMs)
        assertFalse(resumable(12_000, 29_999))
        for (duration in listOf(30_000L, 599_999L)) {
            assertFalse(resumable(4_999, duration))
            assertTrue(resumable(5_000, duration))
            assertTrue(resumable(duration - 5_001, duration))
            assertFalse(resumable(duration - 5_000, duration))
        }
        assertFalse(resumable(9_999, 600_000))
        assertTrue(resumable(10_000, 600_000))
        assertTrue(resumable(584_999, 600_000))
        assertFalse(resumable(585_000, 600_000))
        assertFalse(resumable(9_999, 0))
        assertTrue(resumable(10_000, -1))
        assertTrue(resumable(Long.MAX_VALUE, 0))
    }

    @Test fun completionRequiresOutgoingEvent() = with(ResumePolicy) {
        assertFalse(completed(false, Event.SEEK, 30_000, 30_000, 7))
        assertFalse(completed(false, Event.NATURAL_END, 0, 0))
        assertFalse(completed(false, Event.NATURAL_END, 30_000, 30_000, -1))
        assertTrue(completed(false, Event.NATURAL_END, 100, -1, 7))
        assertTrue(completed(false, Event.AUTO_TRANSITION, 999, 1000, 7))
        assertTrue(completed(true, Event.SEEK, 10_000, 30_000))
        assertFalse(completed(true, Event.RESUMED, 10_000, 30_000))
        assertTrue(completed(true, Event.RESUMED, 29_000, 30_000))
    }

    @Test fun precedence() = with(ResumePolicy) {
        assertEquals(3L, startPositionMs(8000, 30000, true, 3, true, 4))
        assertEquals(0L, startPositionMs(8000, 30000, restart = true, restoredMs = 4))
        assertEquals(4L, startPositionMs(8000, 30000, restoredMs = 4))
        assertEquals(0L, startPositionMs(8000, 30000, restoredMs = 0))
        assertEquals(8000L, startPositionMs(8000, 30000))
        assertEquals(0L, startPositionMs(8000, 30000, completed = true))
    }
}
