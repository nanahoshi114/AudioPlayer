package com.nanahoshi.audioplayer.ui.player

import org.junit.Assert.*
import org.junit.Test

class NowPlayingSwipeDismissTest {
    @Test fun distanceOrDeliberateDownwardFling() {
        fun dismiss(drag: Float, velocity: Float) =
            shouldDismissNowPlayingSwipe(drag, velocity, 120f, 800f, 24f)
        assertTrue(dismiss(120f, 0f))
        assertTrue(dismiss(24f, 800f))
        assertFalse(dismiss(23f, 1000f))
        assertFalse(dismiss(90f, -900f))
        assertEquals(0f, dampenedSwipeOffset(-1f), 0f)
        assertTrue(dampenedSwipeOffset(100f) in 1f..99f)
    }
}
