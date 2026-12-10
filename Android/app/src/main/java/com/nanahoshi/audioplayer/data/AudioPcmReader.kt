package com.nanahoshi.audioplayer.data

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.split.WavLayout
import com.nanahoshi.audioplayer.data.split.readWav
import com.nanahoshi.audioplayer.text.TextRef
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 多声道样本混成单声道：交错存放时逐帧平均，单声道时原样返回。 */
internal fun toMono(samples: FloatArray, channels: Int): FloatArray {
    if (channels <= 1) return samples
    val frames = samples.size / channels
    val mono = FloatArray(frames)
    for (frame in 0 until frames) {
        var sum = 0f
        for (channel in 0 until channels) {
            sum += samples[frame * channels + channel]
        }
        mono[frame] = sum / channels
    }
    return mono
}

/**
 * 线性插值重采样。[carry] 是上一块结束时剩下的相位小数。块间插值需要上一块的最后一个
 * 样本做锚点：调用方把上一块最后一个样本拼在本块开头再传入。
 * 返回结果和本块结束时的新相位。采样率相同就直接返回原样。
 */
internal fun resampleLinear(
    samples: FloatArray,
    inRate: Int,
    outRate: Int,
    carry: Float = 0f,
): Pair<FloatArray, Float> {
    if (inRate == outRate || samples.isEmpty()) return samples to carry
    val step = inRate.toFloat() / outRate.toFloat()
    val out = FloatArray((samples.size / step).toInt() + 1)
    var position = carry
    var count = 0
    while (position < samples.size - 1) {
        val index = position.toInt()
        val frac = position - index
        out[count++] = samples[index] + (samples[index + 1] - samples[index]) * frac
        position += step
    }
    return out.copyOf(count) to (position - (samples.size - 1)).coerceAtLeast(0f)
}

internal fun resampleLinearInto(
    anchor: Float?,
    samples: FloatArray,
    sampleCount: Int,
    inRate: Int,
    outRate: Int,
    carry: FloatArray,
    carryIndex: Int,
    out: FloatArray,
): Int {
    if (sampleCount <= 0) return 0
    if (inRate == outRate) {
        System.arraycopy(samples, 0, out, 0, sampleCount)
        return sampleCount
    }
    val hasAnchor = anchor != null
    val totalCount = sampleCount + if (hasAnchor) 1 else 0
    val step = inRate.toFloat() / outRate.toFloat()
    var position = carry[carryIndex]
    var count = 0
    while (position < totalCount - 1) {
        val index = position.toInt()
        val frac = position - index
        val s0 = if (hasAnchor) (if (index == 0) anchor!! else samples[index - 1]) else samples[index]
        val next = index + 1
        val s1 = if (hasAnchor) samples[next - 1] else samples[next]
        out[count++] = s0 + (s1 - s0) * frac
        position += step
    }
    carry[carryIndex] = (position - (totalCount - 1)).coerceAtLeast(0f)
    return count
}

/** 按指定 PCM 编码把小端字节缓冲区解码为 [-1, 1] 交错 float 样本。 */
internal fun decodePcmSamples(buffer: ByteBuffer, byteCount: Int, encoding: Int): FloatArray {
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    return when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> {
            val count = byteCount / 2
            FloatArray(count) { buffer.short / 32768f }
        }
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val count = byteCount / 4
            FloatArray(count) { buffer.float }
        }
        else -> throw WhisperException(TextRef.Res(R.string.whisper_error_audio_decode))
    }
}

private fun finiteSample(value: Float): Float = if (value.isFinite()) value else 0f

private fun decodePcmSamplesInto(buffer: ByteBuffer, byteCount: Int, encoding: Int, out: FloatArray): Int {
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    return when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> {
            val count = byteCount / 2
            for (index in 0 until count) out[index] = buffer.short / 32768f
            count
        }
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val count = byteCount / 4
            for (index in 0 until count) out[index] = finiteSample(buffer.float)
            count
        }
        else -> throw WhisperException(TextRef.Res(R.string.whisper_error_audio_decode))
    }
}

/**
 * 纯 JVM 流式读取未压缩 WAV（16/24/32-bit PCM 与 32-bit IEEE float），绕过 MediaExtractor/MediaCodec IPC。
 */
internal class WavPcmSource private constructor(
    private val input: RandomAccessFile,
    val sampleRate: Int,
    val channels: Int,
    private val bitsPerSample: Int,
    private val floatingPoint: Boolean,
    private val blockAlign: Int,
    dataOffset: Long,
    dataSize: Long,
    val keepStereo: Boolean,
) : Closeable {
    val outputStereo: Boolean = keepStereo && channels == 2
    private val bytes = ByteArray(MAX_READ_FRAMES * blockAlign)
    private var remainingBytes = dataSize
    private var closed = false

    init {
        input.seek(dataOffset)
    }

    fun readFrames(left: FloatArray, right: FloatArray?): Int {
        if (closed || remainingBytes < blockAlign) return 0
        val availableFrames = (remainingBytes / blockAlign).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val limit = minOf(MAX_READ_FRAMES, left.size, right?.size ?: Int.MAX_VALUE, availableFrames)
        if (limit <= 0) return 0
        val readBytes = limit * blockAlign
        input.readFully(bytes, 0, readBytes)
        remainingBytes -= readBytes

        val bytesPerSample = bitsPerSample / 8
        if (outputStereo && right != null) {
            var pos = 0
            for (frame in 0 until limit) {
                left[frame] = decodeSample(bytes, pos)
                right[frame] = decodeSample(bytes, pos + bytesPerSample)
                pos += blockAlign
            }
        } else if (channels == 1) {
            var pos = 0
            for (frame in 0 until limit) {
                left[frame] = decodeSample(bytes, pos)
                pos += blockAlign
            }
        } else {
            var pos = 0
            for (frame in 0 until limit) {
                var sum = 0f
                for (ch in 0 until channels) {
                    sum += decodeSample(bytes, pos + ch * bytesPerSample)
                }
                left[frame] = sum / channels
                pos += blockAlign
            }
        }
        return limit
    }

    private fun decodeSample(buf: ByteArray, offset: Int): Float = when {
        floatingPoint -> {
            val bits = (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                (buf[offset + 3].toInt() shl 24)
            finiteSample(Float.fromBits(bits))
        }
        bitsPerSample == 16 -> {
            val raw = ((buf[offset].toInt() and 0xFF) or (buf[offset + 1].toInt() shl 8)).toShort()
            raw / 32768f
        }
        bitsPerSample == 24 -> {
            val raw = (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                (buf[offset + 2].toInt() shl 16)
            raw / 8388608f
        }
        bitsPerSample == 32 -> {
            val raw = (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                (buf[offset + 3].toInt() shl 24)
            (raw.toDouble() / 2147483648.0).toFloat()
        }
        else -> 0f
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { input.close() }
    }

    companion object {
        internal const val MAX_READ_FRAMES = 4096

        fun openOrNull(file: File, keepStereo: Boolean = false): WavPcmSource? {
            if (!file.isFile || file.length() < 44L) return null
            val raf = try {
                RandomAccessFile(file, "r")
            } catch (_: Exception) {
                return null
            }
            var source: WavPcmSource? = null
            return try {
                val layout: WavLayout = readWav(raf) {}
                val fields = ByteBuffer.wrap(layout.fmt).order(ByteOrder.LITTLE_ENDIAN)
                val bitsPerSample = fields.getShort(14).toInt() and 0xFFFF
                val supported = if (layout.floatingPoint) {
                    bitsPerSample == 32
                } else {
                    bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32
                }
                if (!supported) {
                    runCatching { raf.close() }
                    return null
                }
                val bytesPerSample = bitsPerSample / 8
                if (layout.blockAlign != layout.channels * bytesPerSample ||
                    layout.dataOffset + layout.dataSize > raf.length()
                ) {
                    runCatching { raf.close() }
                    return null
                }
                source = WavPcmSource(
                    input = raf,
                    sampleRate = layout.sampleRate,
                    channels = layout.channels,
                    bitsPerSample = bitsPerSample,
                    floatingPoint = layout.floatingPoint,
                    blockAlign = layout.blockAlign,
                    dataOffset = layout.dataOffset,
                    dataSize = layout.dataSize,
                    keepStereo = keepStereo,
                )
                source
            } catch (_: Exception) {
                if (source == null) runCatching { raf.close() }
                null
            }
        }
    }
}

/**
 * 把音频文件流式解码成 16kHz PCM float（[-1, 1]）。默认混成单声道，可保留恰好两个声道。
 */
class AudioPcmReader(file: File, private val keepStereo: Boolean = false) : Closeable {
    private val wavSource: WavPcmSource?
    private val extractor: MediaExtractor?
    private val codec: MediaCodec?
    internal val usedWavFastPath: Boolean get() = wavSource != null
    private var channels: Int
    private var sourceRate: Int
    private var pcmEncoding: Int
    private val outputStereo: Boolean
    val isStereo: Boolean get() = outputStereo
    private val resampleCarry = FloatArray(2)
    private val resampleAnchor = arrayOfNulls<Float>(2)
    private val bufferInfo = MediaCodec.BufferInfo()
    private var decodeScratch = FloatArray(0)
    private var channelScratch = Array(2) { FloatArray(0) }
    private var pendingScratch = Array(2) { FloatArray(0) }
    private var pendingLength = 0
    private var pendingOffset = 0
    private var inputDone = false
    private var outputDone = false
    private var released = false

    init {
        val wav = WavPcmSource.openOrNull(file, keepStereo)
        if (wav != null) {
            wavSource = wav
            extractor = null
            codec = null
            channels = wav.channels
            sourceRate = wav.sampleRate
            pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            outputStereo = wav.outputStereo
        } else {
            // 构造期任何一步失败都要释放已创建的原生句柄；全部成功后才赋给 val 字段。
            wavSource = null
            var mediaExtractor: MediaExtractor? = null
            var decoder: MediaCodec? = null
            try {
                mediaExtractor = MediaExtractor()
                mediaExtractor.setDataSource(file.absolutePath)
                var trackIndex = -1
                var format: MediaFormat? = null
                for (index in 0 until mediaExtractor.trackCount) {
                    val candidate = mediaExtractor.getTrackFormat(index)
                    if (candidate.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                        trackIndex = index
                        format = candidate
                        break
                    }
                }
                if (trackIndex < 0 || format == null) {
                    throw WhisperException(TextRef.Res(R.string.whisper_error_audio_decode))
                }
                mediaExtractor.selectTrack(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                outputStereo = keepStereo && channels == 2
                decoder = MediaCodec.createDecoderByType(mime)
                decoder.configure(format, null, null, 0)
                decoder.start()
                pcmEncoding = readPcmEncoding(decoder.outputFormat)
                extractor = mediaExtractor
                codec = decoder
            } catch (error: Exception) {
                runCatching { decoder?.stop() }
                runCatching { decoder?.release() }
                runCatching { mediaExtractor?.release() }
                throw if (error is WhisperException) error else WhisperException(TextRef.Res(R.string.whisper_error_audio_decode))
            }
        }
    }

    /** 读取下一块 16kHz 单声道样本；读完返回 null。 */
    fun readChunk(sampleCount: Int = CHUNK_SAMPLES): FloatArray? = readChannels(sampleCount)?.single()

    /** 各声道的采样位置和返回长度一致。 */
    internal fun readChannels(sampleCount: Int, checkActive: () -> Unit = {}): Array<FloatArray>? {
        require(sampleCount > 0)
        val out = Array(if (isStereo) 2 else 1) { FloatArray(sampleCount) }
        val filled = readChannelsInto(out, sampleCount, checkActive)
        if (filled == 0) return null
        return if (filled == sampleCount) out else Array(out.size) { out[it].copyOf(filled) }
    }

    internal fun readChannelsInto(
        out: Array<FloatArray>,
        sampleCount: Int,
        checkActive: () -> Unit = {},
    ): Int {
        require(sampleCount > 0)
        require(out.size == if (isStereo) 2 else 1)
        var filled = 0
        while (filled < sampleCount) {
            checkActive()
            filled += drainPending(out, filled, sampleCount)
            if (filled >= sampleCount) break
            if (outputDone && pendingOffset >= pendingLength) break
            if (wavSource != null) pumpWav() else pumpCodec(checkActive)
        }
        return filled
    }

    override fun close() {
        if (released) return
        released = true
        runCatching { wavSource?.close() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor?.release() }
    }

    private fun drainPending(out: Array<FloatArray>, offset: Int, targetCount: Int): Int {
        val available = pendingLength - pendingOffset
        if (available <= 0) return 0
        val take = minOf(available, targetCount - offset)
        for (channel in out.indices) {
            System.arraycopy(pendingScratch[channel], pendingOffset, out[channel], offset, take)
        }
        pendingOffset += take
        if (pendingOffset >= pendingLength) {
            pendingLength = 0
            pendingOffset = 0
        }
        return take
    }

    private fun pumpWav() {
        val source = wavSource ?: return
        if (channelScratch[0].size < WavPcmSource.MAX_READ_FRAMES) {
            channelScratch[0] = FloatArray(WavPcmSource.MAX_READ_FRAMES)
        }
        if (source.outputStereo && channelScratch[1].size < WavPcmSource.MAX_READ_FRAMES) {
            channelScratch[1] = FloatArray(WavPcmSource.MAX_READ_FRAMES)
        }
        while (true) {
            val frames = source.readFrames(channelScratch[0], if (source.outputStereo) channelScratch[1] else null)
            if (frames <= 0) {
                outputDone = true
                return
            }
            val outCount = if (source.outputStereo) {
                val c0 = resampleChannelInto(channelScratch[0], frames, 0)
                val c1 = resampleChannelInto(channelScratch[1], frames, 1)
                minOf(c0, c1)
            } else {
                resampleChannelInto(channelScratch[0], frames, 0)
            }
            if (outCount > 0) {
                pendingLength = outCount
                pendingOffset = 0
                return
            }
        }
    }

    private fun pumpCodec(checkActive: () -> Unit) {
        val activeCodec = codec ?: return
        var idleWaitUs = 0L
        while (true) {
            checkActive()
            val fed = feedInput()
            val index = activeCodec.dequeueOutputBuffer(bufferInfo, idleWaitUs)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (fed) {
                    idleWaitUs = 0L
                    continue
                }
                if (idleWaitUs == 0L) {
                    idleWaitUs = TIMEOUT_US
                    continue
                }
                return
            }
            idleWaitUs = 0L
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                applyOutputFormat(activeCodec.outputFormat)
                continue
            }
            if (index >= 0) {
                val endOfStream = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (bufferInfo.size > 0) {
                    val buffer = activeCodec.getOutputBuffer(index)!!
                    buffer.limit(bufferInfo.offset + bufferInfo.size)
                    buffer.position(bufferInfo.offset)
                    val sampleSize = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                    val needed = bufferInfo.size / sampleSize
                    if (decodeScratch.size < needed) decodeScratch = FloatArray(needed)
                    val decodedSamples = decodePcmSamplesInto(buffer, bufferInfo.size, pcmEncoding, decodeScratch)
                    activeCodec.releaseOutputBuffer(index, false)
                    val outCount = fillPendingFromInterleaved(decodedSamples)
                    if (endOfStream) outputDone = true
                    if (outCount > 0) {
                        pendingLength = outCount
                        pendingOffset = 0
                        return
                    }
                    if (endOfStream) return
                } else {
                    activeCodec.releaseOutputBuffer(index, false)
                    if (endOfStream) {
                        outputDone = true
                        return
                    }
                }
            }
        }
    }

    private fun fillPendingFromInterleaved(interleavedCount: Int): Int {
        val frames = interleavedCount / channels
        if (frames <= 0) return 0
        if (channelScratch[0].size < frames) channelScratch[0] = FloatArray(frames)
        if (outputStereo && channelScratch[1].size < frames) channelScratch[1] = FloatArray(frames)

        if (outputStereo) {
            if (channels == 2) {
                val left = channelScratch[0]
                val right = channelScratch[1]
                for (frame in 0 until frames) {
                    left[frame] = decodeScratch[frame * 2]
                    right[frame] = decodeScratch[frame * 2 + 1]
                }
                val c0 = resampleChannelInto(left, frames, 0)
                val c1 = resampleChannelInto(right, frames, 1)
                return minOf(c0, c1)
            } else {
                mixToMonoScratch(frames)
                val mono = channelScratch[0]
                val c0 = resampleChannelInto(mono, frames, 0)
                val c1 = resampleChannelInto(mono, frames, 1)
                return minOf(c0, c1)
            }
        } else {
            mixToMonoScratch(frames)
            return resampleChannelInto(channelScratch[0], frames, 0)
        }
    }

    private fun mixToMonoScratch(frames: Int) {
        val mono = channelScratch[0]
        if (channels <= 1) {
            System.arraycopy(decodeScratch, 0, mono, 0, frames)
            return
        }
        val chCount = channels
        for (frame in 0 until frames) {
            var sum = 0f
            val base = frame * chCount
            for (ch in 0 until chCount) {
                sum += decodeScratch[base + ch]
            }
            mono[frame] = sum / chCount
        }
    }

    private fun applyOutputFormat(outputFormat: MediaFormat) {
        if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        }
        if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            val nextRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
            if (nextRate != sourceRate) {
                sourceRate = nextRate
                resampleCarry.fill(0f)
                resampleAnchor.fill(null)
            }
        }
        pcmEncoding = readPcmEncoding(outputFormat)
    }

    private fun readPcmEncoding(format: MediaFormat): Int {
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
            throw WhisperException(TextRef.Res(R.string.whisper_error_audio_decode))
        }
        return encoding
    }

    private fun resampleChannelInto(samples: FloatArray, frameCount: Int, channel: Int): Int {
        if (frameCount <= 0) return 0
        val anchor = resampleAnchor[channel]
        if (sourceRate == TARGET_RATE) {
            if (pendingScratch[channel].size < frameCount) pendingScratch[channel] = FloatArray(frameCount)
            System.arraycopy(samples, 0, pendingScratch[channel], 0, frameCount)
            return frameCount
        }
        val step = sourceRate.toFloat() / TARGET_RATE.toFloat()
        val totalInput = frameCount + if (anchor != null) 1 else 0
        val maxOut = (totalInput / step).toInt() + 2
        if (pendingScratch[channel].size < maxOut) pendingScratch[channel] = FloatArray(maxOut)
        resampleAnchor[channel] = samples[frameCount - 1]
        return resampleLinearInto(
            anchor = anchor,
            samples = samples,
            sampleCount = frameCount,
            inRate = sourceRate,
            outRate = TARGET_RATE,
            carry = resampleCarry,
            carryIndex = channel,
            out = pendingScratch[channel],
        )
    }

    private fun feedInput(): Boolean {
        val activeCodec = codec ?: return false
        val activeExtractor = extractor ?: return false
        if (inputDone) return false
        var fed = false
        while (true) {
            val index = activeCodec.dequeueInputBuffer(0L)
            if (index < 0) return fed
            val buffer = activeCodec.getInputBuffer(index)!!
            val size = activeExtractor.readSampleData(buffer, 0)
            if (size < 0) {
                activeCodec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
                return true
            }
            activeCodec.queueInputBuffer(index, 0, size, activeExtractor.sampleTime, 0)
            activeExtractor.advance()
            fed = true
        }
    }

    private companion object {
        const val TARGET_RATE = 16000
        const val CHUNK_SAMPLES = 16000
        const val TIMEOUT_US = 1_000L
    }
}
