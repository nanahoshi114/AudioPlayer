package com.nanahoshi.audioplayer.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class AbLoopState(
    val mediaId: String? = null,
    val pointAMs: Long? = null,
    val pointBMs: Long? = null,
) {
    val hasA: Boolean get() = mediaId != null && pointAMs != null
    val isActive: Boolean get() = mediaId != null && pointAMs != null && pointBMs != null && pointBMs > pointAMs
}

internal const val MIN_AB_LOOP_MS = 500L

private const val SEEK_COOLDOWN_MS = 200L

internal class AbLoopSignals {
    val state = MutableStateFlow(AbLoopState())
}

internal interface AbLoopOutput {
    val mediaId: String?
    val positionMs: Long
    val durationMs: Long
    val playing: Boolean
    val playWhenReady: Boolean
    fun durationMsOf(index: Int): Long = durationMs
    fun seekTo(positionMs: Long)
    fun seekToItem(index: Int, positionMs: Long)
    fun play()
}

/** Service player thread only. A range belongs to one queue occurrence, not a track. */
internal class AbLoopCoordinator(
    private val scope: CoroutineScope,
    private val output: AbLoopOutput,
    private val signals: AbLoopSignals,
    private val elapsedMs: () -> Long,
    private val onTooShort: () -> Unit = {},
) {
    private val state get() = signals.state.value
    private var suppressNextTransition = false
    private var monitor: Job? = null
    private var lastSeekElapsedMs: Long? = null
    private var capturedDurationMs: Long = -1L

    fun markPoint() {
        val id = output.mediaId ?: return
        when {
            state.isActive && state.mediaId == id -> clear()
            !state.hasA || state.mediaId != id -> {
                clear()
                output.durationMs.takeIf { it > 0L }?.let { capturedDurationMs = it }
                signals.state.value = AbLoopState(id, output.positionMs.coerceAtLeast(0))
            }
            else -> setPointB()
        }
    }

    private fun clamp(position: Long) = position.coerceIn(0, output.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)

    fun setPointA(positionMs: Long? = null) {
        val id = output.mediaId ?: return
        val a = clamp(positionMs ?: output.positionMs)
        val b = state.pointBMs?.let(::clamp)?.takeIf { state.mediaId == id && it - a >= MIN_AB_LOOP_MS }
        if (b != null) setRange(a, b) else {
            clear()
            output.durationMs.takeIf { it > 0L }?.let { capturedDurationMs = it }
            signals.state.value = AbLoopState(id, a)
        }
    }

    fun setPointB(positionMs: Long? = null): Boolean {
        val a = state.pointAMs?.takeIf { state.mediaId == output.mediaId } ?: return false
        output.durationMs.takeIf { it > 0L }?.let { capturedDurationMs = it }
        val b = clamp(positionMs ?: output.positionMs)
        return setRange(minOf(a, b), maxOf(a, b))
    }

    fun setRange(startMs: Long, endMs: Long): Boolean {
        val id = output.mediaId ?: return false
        if (startMs < 0 || endMs < startMs) return false
        val start = clamp(startMs)
        val end = clamp(endMs)
        if (end - start < MIN_AB_LOOP_MS) {
            onTooShort()
            return false
        }
        output.durationMs.takeIf { it > 0L }?.let { capturedDurationMs = it }
        lastSeekElapsedMs = null
        signals.state.value = AbLoopState(id, start, end)
        if (output.positionMs !in start until end) jump(start)
        onIsPlayingChanged(output.playing)
        return true
    }

    private fun jump(start: Long) {
        lastSeekElapsedMs = elapsedMs()
        output.seekTo(start)
    }

    fun clearIfOutside(positionMs: Long) {
        if (state.isActive && positionMs !in state.pointAMs!! until state.pointBMs!!) clear()
    }

    fun clear() {
        suppressNextTransition = false
        onIsPlayingChanged(false)
        lastSeekElapsedMs = null
        capturedDurationMs = -1L
        signals.state.value = AbLoopState()
    }

    fun onIsPlayingChanged(playing: Boolean) {
        if (!playing || !state.isActive) {
            monitor?.cancel()
            monitor = null
        } else if (monitor?.isActive != true) {
            monitor = scope.launch {
                while (state.isActive && output.playing) {
                    delay(50)
                    val loop = state
                    if (!output.playing || !loop.isActive || output.mediaId != loop.mediaId) break
                    val last = lastSeekElapsedMs
                    if (output.positionMs >= loop.pointBMs!! && (last == null || elapsedMs() - last >= SEEK_COOLDOWN_MS)) {
                        jump(loop.pointAMs!!)
                    }
                }
            }
        }
    }

    private fun validStart(durationMs: Long = output.durationMs): Long? {
        val start = state.pointAMs ?: return null
        if (durationMs > 0 && start >= durationMs) {
            clear()
            return null
        }
        return start
    }

    fun handleAutoTransition(oldMediaId: String?, oldIndex: Int, newMediaId: String?): Boolean {
        if (!state.isActive || oldMediaId != state.mediaId || oldIndex < 0) return false
        val sameItem = newMediaId == oldMediaId
        val duration = if (sameItem) {
            output.durationMs.takeIf { it > 0L } ?: capturedDurationMs
        } else {
            output.durationMsOf(oldIndex).takeIf { it > 0L } ?: capturedDurationMs
        }
        val start = validStart(duration) ?: return false
        val last = lastSeekElapsedMs
        if (sameItem && last != null && elapsedMs() - last < SEEK_COOLDOWN_MS) {
            clear()
            return false
        }
        // Media3 still delivers the outgoing automatic transition after the corrective seek.
        if (!sameItem) suppressNextTransition = true
        lastSeekElapsedMs = elapsedMs()
        if (sameItem) output.seekTo(start) else output.seekToItem(oldIndex, start)
        onIsPlayingChanged(output.playing)
        return true
    }

    fun handleEnded(): Boolean {
        if (!state.isActive || output.mediaId != state.mediaId) return false
        val start = validStart() ?: return false
        val last = lastSeekElapsedMs
        if (last != null && elapsedMs() - last < SEEK_COOLDOWN_MS) {
            clear()
            return false
        }
        jump(start)
        if (output.playWhenReady) output.play()
        onIsPlayingChanged(output.playing)
        return true
    }

    fun transition(mediaId: String?) {
        if (mediaId == state.mediaId || suppressNextTransition) {
            suppressNextTransition = false
        } else if (state.mediaId != null) {
            clear()
        }
    }
}
