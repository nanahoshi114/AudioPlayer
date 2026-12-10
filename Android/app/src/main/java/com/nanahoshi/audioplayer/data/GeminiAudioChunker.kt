package com.nanahoshi.audioplayer.data

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

private const val LOG_TAG = "GeminiAudioChunker"
private const val GEMINI_CACHE = "gemini-whisper"
private const val SAMPLE_RATE = 16_000
private const val FRAME_SAMPLES = 512
private const val READ_SAMPLES = 16 * FRAME_SAMPLES
private const val DIRECT_UPLOAD_MAX_BYTES = 16L * 1024L * 1024L
private val DIRECT_UPLOAD_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "webm")

internal data class GeminiChunkCut(val cutFrame: Int, val leftOverlapFrames: Int, val rightOverlapFrames: Int)

internal fun chooseGeminiChunkCut(
    probabilities: FloatArray,
    frameSamples: Int = FRAME_SAMPLES,
    sampleRate: Int = SAMPLE_RATE,
): GeminiChunkCut {
    require(frameSamples > 0 && sampleRate > 0)
    fun frames(ms: Int) = (ms.toDouble() * sampleRate / (1000.0 * frameSamples)).roundToInt().coerceAtLeast(1)

    var quietStart = 0
    var quietLength = 0
    var longestStart = 0
    var longestLength = 0
    for ((index, probability) in probabilities.withIndex()) {
        if (probability < 0.35f) {
            if (quietLength == 0) quietStart = index
            quietLength++
            if (quietLength > longestLength || (quietLength == longestLength &&
                    abs(2 * quietStart + quietLength - probabilities.size) <
                    abs(2 * longestStart + longestLength - probabilities.size))
            ) {
                longestStart = quietStart
                longestLength = quietLength
            }
        } else {
            quietLength = 0
        }
    }
    val quietMs = longestLength * frameSamples * 1000L / sampleRate
    if (quietMs >= 200L) {
        val overlap = frames(if (quietMs >= 500L) 1500 else 2500)
        return GeminiChunkCut(longestStart + longestLength / 2, overlap, overlap)
    }

    val overlap = frames(5000)
    val width = minOf(frames(320), probabilities.size)
    var sum = 0.0
    var bestSum = Double.POSITIVE_INFINITY
    var bestCenter = probabilities.size / 2
    for ((index, probability) in probabilities.withIndex()) {
        sum += probability
        if (index >= width) sum -= probabilities[index - width]
        if (index + 1 < width) continue
        val center = index + 1 - width + width / 2
        if (sum < bestSum || (sum == bestSum &&
                abs(center - probabilities.size / 2) < abs(bestCenter - probabilities.size / 2))
        ) {
            bestSum = sum
            bestCenter = center
        }
    }
    return GeminiChunkCut(bestCenter, overlap, overlap)
}

private fun pcm16(sample: Float): Short = (sample.coerceIn(-1f, 1f) * 32768f)
    .roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

internal fun mixStereoBlockForGemini(
    left: FloatArray,
    right: FloatArray,
    offset: Int,
    count: Int,
    out: ShortArray,
    outOffset: Int,
) {
    var dot = 0.0
    var leftEnergy = 0.0
    var rightEnergy = 0.0
    for (index in offset until offset + count) {
        val l = left[index].toDouble()
        val r = right[index].toDouble()
        dot += l * r
        leftEnergy += l * l
        rightEnergy += r * r
    }
    for (index in 0 until count) {
        val l = left[offset + index]
        val r = right[offset + index]
        val sample = when {
            dot >= 0 -> (l + r) * 0.5f
            leftEnergy >= rightEnergy -> l
            else -> r
        }
        out[outOffset + index] = pcm16(sample)
    }
}

internal fun isDigitalSilence(peakAbs: Int): Boolean = peakAbs <= 8

internal fun writeWavHeader(
    out: RandomAccessFile,
    dataBytes: Long,
    sampleRate: Int = SAMPLE_RATE,
    channels: Int = 1,
    bitsPerSample: Int = 16,
) {
    require(dataBytes in 0..(0xFFFF_FFFFL - 36))
    val bytesPerFrame = channels * bitsPerSample / 8
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".encodeToByteArray()).putInt((dataBytes + 36).toInt())
    header.put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1)
    header.putShort(channels.toShort()).putInt(sampleRate).putInt(sampleRate * bytesPerFrame)
    header.putShort(bytesPerFrame.toShort()).putShort(bitsPerSample.toShort())
    header.put("data".encodeToByteArray()).putInt(dataBytes.toInt())
    out.seek(0)
    out.write(header.array())
}

internal data class GeminiAudioChunk(
    val index: Int,
    val file: File,
    val mimeType: String,
    val startMs: Long,
    val endMs: Long,
    val digitalSilence: Boolean,
    val bisected: Boolean = false,
    val owned: Boolean = true,
)

internal fun hasWebmDocType(header: ByteArray): Boolean {
    if (header.size < 11 ||
        header[0] != 0x1A.toByte() ||
        header[1] != 0x45.toByte() ||
        header[2] != 0xDF.toByte() ||
        header[3] != 0xA3.toByte()
    ) {
        return false
    }
    var i = 4
    while (i < header.size - 3) {
        if (header[i] == 0x18.toByte() &&
            header[i + 1] == 0x53.toByte() &&
            header[i + 2] == 0x80.toByte() &&
            header[i + 3] == 0x67.toByte()
        ) {
            break
        }
        if (header[i] == 0x42.toByte() && header[i + 1] == 0x82.toByte()) {
            val sizeByte = header[i + 2].toInt() and 0xFF
            if (sizeByte and 0x80 == 0) return false
            val len = sizeByte and 0x7F
            val start = i + 3
            if (len <= 0 || start + len > header.size) return false
            var end = start + len
            while (end > start && header[end - 1] == 0.toByte()) end--
            return header.decodeToString(start, end) == "webm"
        }
        i++
    }
    return false
}

internal fun resolveDirectUploadMime(
    file: File,
    header: ByteArray,
    durationMs: Long?,
    bilingual: Boolean,
): String? {
    val ext = sniffAudioExtension(header) ?: return null
    if (ext !in DIRECT_UPLOAD_EXTENSIONS) return null
    if (ext == "webm" && !hasWebmDocType(header)) return null
    val maxDurationMs = (if (bilingual) GeminiAudioChunker.TARGET_BILINGUAL_MS else GeminiAudioChunker.TARGET_MONO_MS) +
        GeminiAudioChunker.TAIL_MERGE_MS
    if (durationMs == null || durationMs !in 1L..maxDurationMs) return null
    val size = file.length()
    if (size !in 1L..DIRECT_UPLOAD_MAX_BYTES) return null
    return audioMimeTypeForExtension(ext)
}

internal fun estimateGeminiChunkCount(durationMs: Long?, bilingual: Boolean): Int? {
    if (durationMs == null || durationMs <= 0L) return null
    val targetMs = if (bilingual) GeminiAudioChunker.TARGET_BILINGUAL_MS else GeminiAudioChunker.TARGET_MONO_MS
    if (durationMs <= targetMs + GeminiAudioChunker.TAIL_MERGE_MS) return 1
    val remaining = durationMs - GeminiAudioChunker.TAIL_MERGE_MS
    return ((remaining + targetMs - 1L) / targetMs).toInt().coerceAtLeast(2)
}

internal fun cleanupOrphanGeminiCache(cacheDir: File) {
    File(cacheDir, GEMINI_CACHE).deleteRecursively()
}

internal class GeminiAudioChunker(private val context: Context) {
    private val vadLock = Mutex()

    fun newWorkDir(): File = File(context.cacheDir, "$GEMINI_CACHE/job-" + UUID.randomUUID())

    fun tryDirectChunk(file: File, bilingual: Boolean, durationMs: Long?): GeminiAudioChunk? {
        val startNs = System.nanoTime()
        val header = ByteArray(64)
        val read = try {
            FileInputStream(file).use { it.read(header) }
        } catch (_: Exception) {
            return null
        }
        if (read <= 0) return null
        val prefix = header.copyOf(read)
        val mime = resolveDirectUploadMime(file, prefix, durationMs, bilingual) ?: return null
        if ((mime == "audio/m4a" || mime == "audio/webm") && !hasDirectUploadableContainerTracks(file, mime)) {
            return null
        }
        val audioMs = durationMs ?: return null
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val speed = audioMs.toDouble() / elapsedMs.toDouble()
        Log.i(
            LOG_TAG,
            "mode=direct source=none audioMs=$audioMs elapsedMs=$elapsedMs speed=${"%.1f".format(Locale.US, speed)}x chunks=1 totalBytes=${file.length()}",
        )
        return GeminiAudioChunk(
            index = 0,
            file = file,
            mimeType = mime,
            startMs = 0L,
            endMs = audioMs,
            digitalSilence = false,
            bisected = false,
            owned = false,
        )
    }

    private fun hasDirectUploadableContainerTracks(file: File, containerMime: String): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasAudio = false
            for (index in 0 until extractor.trackCount) {
                val trackMime = extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)?.lowercase(Locale.US) ?: continue
                if (trackMime.startsWith("video/")) return false
                if (trackMime.startsWith("audio/")) {
                    if (containerMime == "audio/m4a" && trackMime == "audio/alac") return false
                    hasAudio = true
                }
            }
            hasAudio
        } catch (_: Exception) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    suspend fun chunk(
        file: File,
        workDir: File,
        bilingual: Boolean,
        onProgress: suspend (processedMs: Long) -> Unit = {},
    ): List<GeminiAudioChunk> {
        val chunks = mutableListOf<GeminiAudioChunk>()
        chunkStream(file, workDir, bilingual, onProgress) { chunks += it }
        return chunks
    }

    suspend fun chunkStream(
        file: File,
        workDir: File,
        bilingual: Boolean,
        onProgress: suspend (processedMs: Long) -> Unit = {},
        onChunk: suspend (GeminiAudioChunk) -> Unit,
    ): Int = encodeStream(
        file, workDir, if (bilingual) TARGET_BILINGUAL_MS else TARGET_MONO_MS,
        SEARCH_HALF_WINDOW_MS, TAIL_MERGE_MS, null, onProgress, onChunk,
    )

    suspend fun bisect(chunk: GeminiAudioChunk, workDir: File): List<GeminiAudioChunk> =
        bisect(chunk, workDir) {}

    internal suspend fun bisect(
        chunk: GeminiAudioChunk,
        workDir: File,
        onProgress: suspend (Long) -> Unit,
    ): List<GeminiAudioChunk> {
        val duration = chunk.endMs - chunk.startMs
        if (duration <= MIN_BISECT_DURATION_MS || chunk.bisected) return emptyList()
        val children = mutableListOf<GeminiAudioChunk>()
        encodeStream(chunk.file, workDir, duration / 2, BISECT_HALF_WINDOW_MS, 0, chunk, onProgress) { children += it }
        return children
    }

    private suspend fun encodeStream(
        file: File,
        workDir: File,
        targetMs: Long,
        halfWindowMs: Long,
        tailMs: Long,
        parent: GeminiAudioChunk?,
        onProgress: suspend (Long) -> Unit = {},
        onChunk: suspend (GeminiAudioChunk) -> Unit,
    ): Int {
        var emittedBeforeFailure = false
        return try {
            encodeStream(
                file, workDir, targetMs, halfWindowMs, tailMs, parent, onProgress,
                aac = true,
            ) { chunk ->
                emittedBeforeFailure = true
                onChunk(chunk)
            }
        } catch (error: AacInitializationException) {
            if (emittedBeforeFailure) throw error
            coroutineContext.ensureActive()
            encodeStream(file, workDir, targetMs, halfWindowMs, tailMs, parent, onProgress, aac = false, onChunk = onChunk)
        }
    }

    private suspend fun encodeStream(
        file: File,
        workDir: File,
        targetMs: Long,
        halfWindowMs: Long,
        tailMs: Long,
        parent: GeminiAudioChunk?,
        onProgress: suspend (Long) -> Unit,
        aac: Boolean,
        onChunk: suspend (GeminiAudioChunk) -> Unit,
    ): Int {
        val startNs = System.nanoTime()
        val unemittedFiles = mutableSetOf<File>()
        var writer: ChunkWriter? = null
        var vad: Vad? = null
        val jobContext = coroutineContext
        var emitted = 0
        var totalBytes = 0L
        var useAac = aac
        try {
            val audio = try {
                AudioPcmReader(file, keepStereo = true)
            } catch (_: WhisperException) {
                throw WhisperException(TextRef.Res(R.string.whisper_error_unsupported_audio_format))
            }
            audio.use { reader ->
                val halfWindow = samples(halfWindowMs).toInt()
                val left = ShortArray(2 * halfWindow)
                val right = if (reader.isStereo) ShortArray(left.size) else null
                val mono = ShortArray(READ_SAMPLES)
                val readBuffer = Array(if (reader.isStereo) 2 else 1) { FloatArray(READ_SAMPLES) }
                val tailBuffer = if (tailMs > 0L) ShortArray(samples(tailMs).toInt()) else null
                val mixL = FloatArray(FRAME_SAMPLES)
                val mixR = FloatArray(FRAME_SAMPLES)
                var processed = 0L
                var start = 0L
                var search = true

                fun newWriter(): ChunkWriter {
                    if (useAac) {
                        val output = File.createTempFile("chunk-", ".m4a", workDir)
                        unemittedFiles += output
                        try {
                            return ChunkWriter(output, AacChunkEncoder(output, jobContext::ensureActive))
                        } catch (error: AacInitializationException) {
                            unemittedFiles -= output
                            output.delete()
                            if (emitted == 0) throw error
                            useAac = false
                        }
                    }
                    val wavOutput = File.createTempFile("chunk-", ".wav", workDir)
                    unemittedFiles += wavOutput
                    return ChunkWriter(wavOutput, WavChunkEncoder(wavOutput))
                }

                suspend fun read(count: Int): Int {
                    coroutineContext.ensureActive()
                    val readCount = reader.readChannelsInto(readBuffer, count, jobContext::ensureActive)
                    if (readCount <= 0) return 0
                    processed += readCount
                    onProgress(milliseconds(processed))
                    return readCount
                }

                fun mixToShort(count: Int, out: ShortArray, outOffset: Int) {
                    for (offset in 0 until count step FRAME_SAMPLES) {
                        val frameCount = minOf(FRAME_SAMPLES, count - offset)
                        if (readBuffer.size == 2) {
                            mixStereoBlockForGemini(readBuffer[0], readBuffer[1], offset, frameCount, out, outOffset + offset)
                        } else {
                            for (index in 0 until frameCount) {
                                out[outOffset + offset + index] = pcm16(readBuffer[0][offset + index])
                            }
                        }
                    }
                }

                suspend fun finishAndEmit(end: Long) {
                    val active = requireNotNull(writer)
                    writer = null
                    if (end <= start) {
                        active.close()
                        unemittedFiles -= active.file
                        active.file.delete()
                        return
                    }
                    try {
                        active.encoder.finish()
                    } finally {
                        active.close()
                    }
                    val base = parent?.startMs ?: 0L
                    val from = base + milliseconds(start)
                    val to = (base + milliseconds(end).coerceAtLeast(milliseconds(start) + 1))
                        .coerceAtMost(parent?.endMs ?: Long.MAX_VALUE)
                    if (to > from) {
                        val chunk = GeminiAudioChunk(
                            index = parent?.index ?: emitted,
                            file = active.file,
                            mimeType = requireNotNull(audioMimeTypeForExtension(active.file.extension)),
                            startMs = from,
                            endMs = to,
                            digitalSilence = isDigitalSilence(active.peak),
                            bisected = parent != null,
                            owned = true,
                        )
                        totalBytes += active.file.length()
                        emitted++
                        unemittedFiles -= active.file
                        onChunk(chunk)
                    } else {
                        unemittedFiles -= active.file
                        active.file.delete()
                    }
                }

                writer = newWriter()
                while (true) {
                    val windowStart = if (search) start + samples(targetMs) - halfWindow else Long.MAX_VALUE
                    while (processed < windowStart) {
                        val count = read(minOf(READ_SAMPLES.toLong(), windowStart - processed).toInt())
                        if (count == 0) break
                        mixToShort(count, mono, 0)
                        requireNotNull(writer).write(mono, 0, count)
                    }
                    if (processed < windowStart) break

                    var filled = 0
                    while (filled < left.size) {
                        val count = read(minOf(READ_SAMPLES, left.size - filled))
                        if (count == 0) break
                        for (index in 0 until count) {
                            left[filled + index] = pcm16(readBuffer[0][index])
                            if (right != null) right[filled + index] = pcm16(readBuffer[1][index])
                        }
                        filled += count
                    }
                    if (filled < left.size) {
                        mixSearchWindow(left, right, filled, mixL, mixR)
                        requireNotNull(writer).write(left, 0, filled)
                        break
                    }

                    // 内存中暂存尾部试探音频，避免创建 tail-*.pcm 临时文件。
                    val tailSamples = if (tailBuffer != null) {
                        var tailFilled = 0
                        while (tailFilled < tailBuffer.size) {
                            val count = read(minOf(READ_SAMPLES, tailBuffer.size - tailFilled))
                            if (count == 0) break
                            mixToShort(count, tailBuffer, tailFilled)
                            tailFilled += count
                        }
                        tailFilled
                    } else {
                        0
                    }

                    val mergeTail = tailBuffer != null && tailSamples < tailBuffer.size
                    val cut = if (mergeTail) {
                        null
                    } else {
                        val probs = windowProbabilities(
                            vadProvider = {
                                vad ?: Vad(
                                    context.assets,
                                    VadModelConfig(
                                        sileroVadModelConfig = SileroVadModelConfig(
                                            model = "silero_vad.onnx",
                                            windowSize = FRAME_SAMPLES,
                                        ),
                                        sampleRate = SAMPLE_RATE,
                                    ),
                                ).also { vad = it }
                            },
                            left = left,
                            right = right,
                        )
                        chooseGeminiChunkCut(probs)
                    }
                    mixSearchWindow(left, right, filled, mixL, mixR)
                    if (cut == null) {
                        requireNotNull(writer).write(left, 0, filled)
                    } else {
                        val end = ((cut.cutFrame + cut.rightOverlapFrames) * FRAME_SAMPLES).coerceAtMost(filled)
                        val next = ((cut.cutFrame - cut.leftOverlapFrames) * FRAME_SAMPLES).coerceAtLeast(0)
                        requireNotNull(writer).write(left, 0, end)
                        finishAndEmit(windowStart + end)
                        writer = newWriter()
                        start = windowStart + next
                        requireNotNull(writer).write(left, next, filled - next)
                    }
                    if (tailBuffer != null && tailSamples > 0) {
                        requireNotNull(writer).write(tailBuffer, 0, tailSamples)
                    }
                    if (mergeTail) break
                    if (parent != null) search = false
                }
                finishAndEmit(processed)
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val audioMs = milliseconds(processed)
                val speed = if (audioMs > 0L) audioMs.toDouble() / elapsedMs.toDouble() else 0.0
                val mode = when {
                    parent != null -> "bisect-${if (useAac) "aac" else "wav"}"
                    useAac -> "aac"
                    else -> "wav"
                }
                Log.i(
                    LOG_TAG,
                    "mode=$mode source=${if (reader.usedWavFastPath) "wav" else "codec"} audioMs=$audioMs elapsedMs=$elapsedMs speed=${"%.1f".format(Locale.US, speed)}x chunks=$emitted totalBytes=$totalBytes",
                )
            }
            coroutineContext.ensureActive()
            return emitted
        } finally {
            writer?.close()
            unemittedFiles.forEach { it.delete() }
            val activeVad = vad
            if (activeVad != null) {
                withContext(NonCancellable) {
                    vadLock.withLock { runCatching { activeVad.release() } }
                }
            }
        }
    }

    private suspend fun mixSearchWindow(
        left: ShortArray,
        right: ShortArray?,
        size: Int,
        l: FloatArray,
        r: FloatArray,
    ) {
        if (right == null) return
        for (offset in 0 until size step FRAME_SAMPLES) {
            coroutineContext.ensureActive()
            val count = minOf(FRAME_SAMPLES, size - offset)
            for (index in 0 until count) {
                l[index] = left[offset + index] / 32768f
                r[index] = right[offset + index] / 32768f
            }
            mixStereoBlockForGemini(l, r, 0, count, left, offset)
        }
    }

    private suspend fun windowProbabilities(
        vadProvider: () -> Vad,
        left: ShortArray,
        right: ShortArray?,
    ): FloatArray {
        val probabilities = FloatArray((left.size + FRAME_SAMPLES - 1) / FRAME_SAMPLES)
        val frame = FloatArray(FRAME_SAMPLES)
        for (channel in listOfNotNull(left, right)) {
            vadLock.withLock {
                val vad = vadProvider()
                vad.reset()
                for (index in probabilities.indices) {
                    if (index % 32 == 0) coroutineContext.ensureActive()
                    val offset = index * FRAME_SAMPLES
                    for (i in frame.indices) frame[i] = channel.getOrElse(offset + i) { 0 } / 32768f
                    val probability = vad.compute(frame)
                    if (probability !in 0f..1f) throw WhisperException(TextRef.Res(R.string.whisper_error_voice_detection))
                    probabilities[index] = maxOf(probabilities[index], probability)
                }
            }
        }
        return probabilities
    }

    companion object {
        const val TARGET_MONO_MS = 600_000L
        const val TARGET_BILINGUAL_MS = 360_000L
        const val SEARCH_HALF_WINDOW_MS = 30_000L
        const val TAIL_MERGE_MS = 60_000L
        const val MIN_BISECT_DURATION_MS = 120_000L
        const val BISECT_HALF_WINDOW_MS = 15_000L

        private fun samples(ms: Long) = ms * SAMPLE_RATE / 1000
        private fun milliseconds(samples: Long) = samples * 1000 / SAMPLE_RATE
    }
}

private class ChunkWriter(val file: File, val encoder: ChunkEncoder) : Closeable {
    var peak = 0
        private set

    fun write(samples: ShortArray, offset: Int, count: Int) {
        for (index in offset until offset + count) peak = maxOf(peak, abs(samples[index].toInt()))
        encoder.write(samples, offset, count)
    }

    override fun close() = encoder.close()
}

private interface ChunkEncoder : Closeable {
    fun write(samples: ShortArray, offset: Int, count: Int)
    fun finish()
}

private class WavChunkEncoder(file: File) : ChunkEncoder {
    private val bytes = ByteBuffer.allocate(READ_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
    private val shorts = bytes.asShortBuffer()
    private val output = RandomAccessFile(file, "rw").also {
        try {
            writeWavHeader(it, 0)
        } catch (error: Exception) {
            runCatching { it.close() }
            throw error
        }
    }

    override fun write(samples: ShortArray, offset: Int, count: Int) {
        for (start in offset until offset + count step READ_SAMPLES) {
            val length = minOf(READ_SAMPLES, offset + count - start)
            shorts.clear()
            shorts.put(samples, start, length)
            output.write(bytes.array(), 0, length * 2)
        }
    }

    override fun finish() = writeWavHeader(output, output.length() - 44)

    override fun close() {
        runCatching { output.close() }
    }
}

private class AacInitializationException : IOException("Cannot initialize AAC encoding")

private class AacChunkEncoder(file: File, private val checkActive: () -> Unit) : ChunkEncoder {
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxing = false
    private var closed = false
    private var written = 0L

    init {
        var encoder: MediaCodec? = null
        var container: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            container = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            codec = encoder
            muxer = container
        } catch (_: Exception) {
            runCatching { encoder?.release() }
            runCatching { container?.release() }
            throw AacInitializationException()
        }
    }

    override fun write(samples: ShortArray, offset: Int, count: Int) {
        var position = offset
        while (position < offset + count) {
            val index = inputIndex()
            val input = requireNotNull(codec.getInputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
            input.clear()
            val length = minOf(input.remaining() / 2, offset + count - position)
            check(length > 0)
            input.asShortBuffer().put(samples, position, length)
            codec.queueInputBuffer(index, 0, length * 2, timestampUs(), 0)
            position += length
            written += length
            drain(0)
        }
    }

    override fun finish() {
        val index = inputIndex()
        codec.queueInputBuffer(index, 0, 0, timestampUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val deadline = System.nanoTime() + CODEC_STALL_NS
        while (!drain(1_000)) checkStall(deadline)
        if (!muxing) throw AacInitializationException()
        muxer.stop()
        muxing = false
    }

    private fun timestampUs() = written * 1_000_000L / SAMPLE_RATE

    private fun inputIndex(): Int {
        val deadline = System.nanoTime() + CODEC_STALL_NS
        while (true) {
            checkStall(deadline)
            drain(0)
            val index = codec.dequeueInputBuffer(0L)
            if (index >= 0) return index
            drain(1_000)
        }
    }

    private fun checkStall(deadline: Long) {
        checkActive()
        if (System.nanoTime() >= deadline) {
            if (!muxing) throw AacInitializationException()
            throw IOException("AAC encoding timed out")
        }
    }

    private fun drain(timeoutUs: Long): Boolean {
        while (true) {
            checkActive()
            when (val index = codec.dequeueOutputBuffer(info, timeoutUs)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    try {
                        // The encoder's output MediaFormat includes the AAC AudioSpecificConfig (csd-0).
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    } catch (_: Exception) {
                        throw AacInitializationException()
                    }
                }
                else -> if (index >= 0) {
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (!muxing) throw AacInitializationException()
                            muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(index)), info)
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (end) return true
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        if (muxing) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }

    private companion object {
        const val CODEC_STALL_NS = 10_000_000_000L
    }
}
