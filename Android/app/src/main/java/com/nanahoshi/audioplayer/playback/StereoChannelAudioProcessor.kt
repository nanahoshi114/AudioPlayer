package com.nanahoshi.audioplayer.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer

enum class ChannelMode { NORMAL, SWAP_LR, MONO_MIX }
enum class ChannelStatus { ACTIVE, BYPASSED }

@androidx.annotation.OptIn(UnstableApi::class)
class StereoChannelAudioProcessor : BaseAudioProcessor() {
    @Volatile var mode = ChannelMode.NORMAL
    private val current = MutableStateFlow(ChannelStatus.BYPASSED)
    val status = current.asStateFlow()
    private val frame = ByteArray(4)
    private var buffered = 0

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.channelCount == 2 && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        current.value = if (supported) ChannelStatus.ACTIVE else ChannelStatus.BYPASSED
        return if (supported) inputAudioFormat else AudioFormat.NOT_SET
    }

    internal fun bypass() {
        current.value = ChannelStatus.BYPASSED
        buffered = 0
    }

    override fun onFlush(streamMetadata: androidx.media3.common.audio.AudioProcessor.StreamMetadata) { buffered = 0 }
    override fun onReset() = bypass()
    override fun onQueueEndOfStream() { buffered = 0 }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (!isActive) {
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
            return
        }
        val selected = mode
        if (selected == ChannelMode.NORMAL && buffered == 0 && inputBuffer.remaining() % 4 == 0) {
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
            return
        }
        val output = replaceOutputBuffer((buffered + inputBuffer.remaining()) / 4 * 4)
        while (inputBuffer.hasRemaining()) {
            val count = minOf(4 - buffered, inputBuffer.remaining())
            inputBuffer.get(frame, buffered, count)
            buffered += count
            if (buffered < 4) break
            buffered = 0
            when (selected) {
                ChannelMode.NORMAL -> output.put(frame)
                ChannelMode.SWAP_LR -> output.put(frame, 2, 2).put(frame, 0, 2)
                ChannelMode.MONO_MIX -> {
                    val left = (frame[0].toInt() and 255) or (frame[1].toInt() shl 8)
                    val right = (frame[2].toInt() and 255) or (frame[3].toInt() shl 8)
                    val mono = ((left + right) / 2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    repeat(2) { output.put(mono.toByte()).put((mono shr 8).toByte()) }
                }
            }
        }
        output.flip()
    }
}
