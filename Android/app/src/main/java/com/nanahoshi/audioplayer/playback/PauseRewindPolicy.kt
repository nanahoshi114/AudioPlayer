package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player

internal class PauseRewindPolicy(
    private val elapsedMs: () -> Long,
    initialPlayWhenReady: Boolean? = null,
) {
    constructor(elapsedMs: () -> Long) : this(elapsedMs, null)

    private var lastPlayWhenReady: Boolean? = initialPlayWhenReady
    private var pausedAt: Long? = null

    fun clear() { pausedAt = null }

    fun onDiscontinuity(reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) clear()
    }

    fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) clear()
    }

    fun onMediaItemTransition() = clear()

    fun onTuningChanged(tuning: PlaybackTuning) {
        if (!tuning.pauseRewindEnabled) clear()
    }

    // Only playWhenReady edges, never isPlaying changes caused by buffering.
    fun onPlayWhenReadyChanged(
        play: Boolean,
        ready: Boolean,
        trial: Boolean,
        durationMs: Long,
        positionMs: Long,
        tuning: PlaybackTuning,
        loop: AbLoopState,
    ): Long? {
        if (lastPlayWhenReady == false && !play) return null
        lastPlayWhenReady = play
        val anchor = pausedAt
        clear()
        if (!tuning.pauseRewindEnabled || !ready || trial || durationMs < 180_000L) return null
        if (!play) {
            pausedAt = elapsedMs()
            return null
        }
        if (anchor == null || elapsedMs() - anchor < 5_000L) return null
        val floor = if (loop.isActive) loop.pointAMs ?: 0L else 0L
        return (positionMs - tuning.pauseRewindSeconds.coerceIn(3, 10) * 1000L).coerceAtLeast(maxOf(0L, floor))
    }
}
