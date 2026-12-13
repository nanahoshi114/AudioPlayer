package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player

sealed interface PlaybackPhase {
    data object Idle : PlaybackPhase
    data object Preparing : PlaybackPhase
    data object Buffering : PlaybackPhase
    data object Playing : PlaybackPhase
    data object Paused : PlaybackPhase
    data object Ended : PlaybackPhase
    data object Suppressed : PlaybackPhase
    data object Recovering : PlaybackPhase
    data class Error(val message: String, val retryable: Boolean, val hasOfflineFallback: Boolean) : PlaybackPhase
}

fun reducePlaybackPhase(
    hasMedia: Boolean,
    playbackState: Int,
    playWhenReady: Boolean,
    isPlaying: Boolean,
    hasBeenReady: Boolean = false,
    suppressed: Boolean = false,
    recovering: Boolean = false,
    error: PlaybackPhase.Error? = null,
): PlaybackPhase = when {
    !hasMedia -> PlaybackPhase.Idle
    recovering && playWhenReady -> PlaybackPhase.Recovering
    recovering -> PlaybackPhase.Paused
    error != null -> error
    playbackState == Player.STATE_ENDED -> PlaybackPhase.Ended
    !playWhenReady -> PlaybackPhase.Paused
    suppressed -> PlaybackPhase.Suppressed
    isPlaying -> PlaybackPhase.Playing
    playbackState == Player.STATE_BUFFERING && hasBeenReady -> PlaybackPhase.Buffering
    else -> PlaybackPhase.Preparing
}

enum class PlaybackToggle { PLAY, PAUSE, REPLAY, RETRY }

fun playbackToggle(phase: PlaybackPhase, playWhenReady: Boolean) = when {
    phase == PlaybackPhase.Ended -> PlaybackToggle.REPLAY
    phase is PlaybackPhase.Error -> PlaybackToggle.RETRY
    playWhenReady -> PlaybackToggle.PAUSE
    else -> PlaybackToggle.PLAY
}
