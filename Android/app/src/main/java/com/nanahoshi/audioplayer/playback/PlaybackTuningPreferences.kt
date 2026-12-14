package com.nanahoshi.audioplayer.playback

import android.content.Context
import com.nanahoshi.audioplayer.data.PreferenceFlow
import com.nanahoshi.audioplayer.data.appPreferences

data class PlaybackTuning(
    val loudnessBoostEnabled: Boolean = false,
    val loudnessBoostLevelMb: Int = 400,
    val pauseRewindEnabled: Boolean = false,
    val pauseRewindSeconds: Int = 5,
) {
    internal fun bounded() = copy(
        loudnessBoostLevelMb = loudnessBoostLevelMb.coerceIn(0, 1200),
        pauseRewindSeconds = pauseRewindSeconds.coerceIn(3, 10),
    )
}

class PlaybackTuningPreferences(context: Context) {
    private val prefs = appPreferences(context, "playback_tuning")
    private val current = PreferenceFlow(PlaybackTuning().run {
        PlaybackTuning(
            prefs.getBoolean("boost", loudnessBoostEnabled),
            prefs.getInt("gain_mb", loudnessBoostLevelMb),
            prefs.getBoolean("rewind", pauseRewindEnabled),
            prefs.getInt("seconds", pauseRewindSeconds),
        ).bounded()
    })
    val state = current.state

    @Synchronized
    private fun update(change: PlaybackTuning.() -> PlaybackTuning) {
        val next = current.value.change().bounded()
        prefs.edit().putBoolean("boost", next.loudnessBoostEnabled)
            .putInt("gain_mb", next.loudnessBoostLevelMb)
            .putBoolean("rewind", next.pauseRewindEnabled)
            .putInt("seconds", next.pauseRewindSeconds).apply()
        current.set(next)
    }

    fun setLoudnessBoostEnabled(enabled: Boolean) = update { copy(loudnessBoostEnabled = enabled) }
    fun setLoudnessBoostLevelMb(levelMb: Int) = update { copy(loudnessBoostLevelMb = levelMb) }
    fun setPauseRewindEnabled(enabled: Boolean) = update { copy(pauseRewindEnabled = enabled) }
    fun setPauseRewindSeconds(seconds: Int) = update { copy(pauseRewindSeconds = seconds) }
}
