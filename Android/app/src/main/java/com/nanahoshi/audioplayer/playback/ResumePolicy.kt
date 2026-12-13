package com.nanahoshi.audioplayer.playback

object ResumePolicy {
    data class Thresholds(val minResumeMs: Long?, val endToleranceMs: Long?)

    fun thresholds(durationMs: Long) = when {
        durationMs <= 0 -> Thresholds(10_000, null)
        durationMs < 30_000 -> Thresholds(null, 1_000)
        durationMs < 600_000 -> Thresholds(5_000, 5_000)
        else -> Thresholds(10_000, 15_000)
    }

    fun resumable(positionMs: Long, durationMs: Long): Boolean {
        val (min, tolerance) = thresholds(durationMs)
        return min != null && positionMs >= min && (tolerance == null || positionMs < durationMs - tolerance)
    }

    enum class Event { NATURAL_END, AUTO_TRANSITION, SEEK, RESUMED, HEARTBEAT }

    fun completed(
        previous: Boolean, event: Event, positionMs: Long, durationMs: Long,
        outgoingQueueItemId: Long? = null,
    ): Boolean = when (event) {
        Event.NATURAL_END, Event.AUTO_TRANSITION -> previous || (outgoingQueueItemId ?: 0) > 0
        Event.RESUMED -> previous && !resumable(positionMs, durationMs)
        Event.SEEK, Event.HEARTBEAT -> previous
    }

    fun startPositionMs(
        positionMs: Long = 0, durationMs: Long = 0, completed: Boolean = false,
        explicitMs: Long? = null, restart: Boolean = false, restoredMs: Long? = null,
    ): Long = when {
        explicitMs != null -> explicitMs.coerceAtLeast(0)
        restart -> 0
        restoredMs != null -> restoredMs.coerceAtLeast(0)
        !completed && resumable(positionMs, durationMs) -> positionMs
        else -> 0
    }
}
