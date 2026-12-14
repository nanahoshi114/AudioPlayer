package com.nanahoshi.audioplayer.playback

import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

internal interface SessionBoost {
    fun enable(gainMb: Int)
    fun release()
}

private class AndroidBoost(session: Int) : SessionBoost {
    private val effect = LoudnessEnhancer(session)
    override fun enable(gainMb: Int) {
        effect.setTargetGain(gainMb)
        check(effect.setEnabled(true) == 0)
    }
    override fun release() = effect.release()
}

internal class LoudnessBoostController(private val create: (Int) -> SessionBoost = ::AndroidBoost) {
    private var boundSession = 0
    private var effect: SessionBoost? = null

    @OptIn(UnstableApi::class)
    fun update(session: Int, tuning: PlaybackTuning) {
        if (!tuning.loudnessBoostEnabled || session <= 0 || session == C.AUDIO_SESSION_ID_UNSET) return release()
        if (session != boundSession) release()
        try {
            val active = effect ?: create(session).also {
                effect = it
                boundSession = session
            }
            active.enable(tuning.loudnessBoostLevelMb.coerceIn(0, 1200))
        } catch (_: RuntimeException) {
            release()
        }
    }

    fun release() {
        val old = effect
        effect = null
        boundSession = 0
        try {
            old?.release()
        } catch (_: RuntimeException) {
            // A disconnected audio server can also reject release.
        }
    }
}
