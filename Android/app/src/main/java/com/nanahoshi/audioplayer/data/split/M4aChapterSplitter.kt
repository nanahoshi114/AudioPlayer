package com.nanahoshi.audioplayer.data.split

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.MuxerException
import androidx.media3.muxer.SeekableMuxerOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
class M4aChapterSplitter : AudioChapterSplitter {
    override suspend fun split(
        source: File,
        slices: List<ChapterSlice>,
        outputDir: File,
        fileNames: List<String>,
        listener: SplitProgressListener?,
    ): List<SplitOutput> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val checkActive = { context.ensureActive() }
        val timing = readMp4Source { Mp4AudioTiming.read(source, checkActive) }
        val bytesTotal = source.length()
        writeChapters(outputDir, fileNames, slices.size, 0) { files ->
            var format: Format? = null
            var timeline: Mp4AudioTimeline? = null
            var muxer: AacChapterMuxer? = null
            var processed = 0L
            var sampleCount = 0L
            var prerollCount = 0L
            var previous = -1L
            var prevPts = 0L
            var prevBytes: ByteArray? = null
            var prevFlags = 0
            val written = mutableListOf<AacChapter>()
            try {
                scanMp4(
                    source,
                    checkActive,
                    onFormat = { audio ->
                        val time = timing.timeline(audio.sampleRate, audio.encoderDelay, audio.encoderPadding)
                        checkSlices(slices, time.durationMs)
                        format = audio
                        timeline = time
                    },
                    onSample = { timeUs, data, flags, size ->
                        val time = checkNotNull(timeline)
                        val packet = checkNotNull(data)
                        // The extractor reuses the backing array after this callback.
                        val packetBytes = ByteArray(size).also { packet.duplicate().get(it) }
                        if (timeUs <= previous || (sampleCount == 0L && timeUs != 0L)) {
                            splitFailure(SplitFailureReason.COMPLEX_EDIT_LIST, "Non-monotonic MP4 audio timeline")
                        }
                        previous = timeUs
                        sampleCount++
                        val pts = scaleRound(timeUs, time.sampleRate.toLong(), 1_000_000L)
                        val audibleUs = time.us((pts - time.start).coerceAtLeast(0))
                        val index = written.size
                        val endAtEof = index == slices.lastIndex && slices[index].webEndMs == time.durationMs
                        if (index < slices.size && !endAtEof && audibleUs >= slices[index].webEndMs * 1_000L) {
                            val active = muxer ?: emptyAacChapter()
                            written += active.finish(pts, pts)
                            muxer = null
                        }
                        val next = written.size
                        if (next < slices.size && (muxer != null || audibleUs >= slices[next].webStartMs * 1_000L)) {
                            val active = muxer ?: run {
                                val preroll = prevBytes?.takeIf { pts > time.start }
                                AacChapterMuxer(
                                    files[next], checkNotNull(format), if (preroll != null) prevPts else pts,
                                    maxOf(time.start, pts),
                                ).also {
                                    muxer = it
                                    if (preroll != null) {
                                        it.write(prevPts, ByteBuffer.wrap(preroll), prevFlags)
                                        prerollCount++
                                    }
                                }
                            }
                            active.write(pts, packet, flags)
                        }
                        prevPts = pts
                        prevBytes = packetBytes
                        prevFlags = flags
                        processed += size
                        listener?.onBytes(minOf(processed, bytesTotal), bytesTotal)
                    },
                )
                val time = checkNotNull(timeline)
                val active = muxer
                if (active != null) {
                    if (written.size != slices.lastIndex || slices.last().webEndMs != time.durationMs) emptyAacChapter()
                    written += active.finish(time.physicalEnd, time.end)
                    muxer = null
                }
                if (sampleCount != time.count || written.size != slices.size ||
                    written.zipWithNext().any { (a, b) -> a.end != b.start } ||
                    (slices.first().webStartMs == 0L && written.first().start != time.start) ||
                    (slices.last().webEndMs == time.durationMs && written.last().end != time.end) ||
                    (slices.first().webStartMs == 0L && slices.last().webEndMs == time.durationMs &&
                        written.sumOf { it.count } != sampleCount + prerollCount)
                ) splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Incomplete MP4 audio coverage")

                val audio = checkNotNull(format)
                val outputs = written.mapIndexed { index, chapter ->
                    val file = files[index]
                    verifyAacChapter(file, chapter, audio, checkActive)
                    val startUs = time.us(chapter.start - time.start)
                    val endUs = time.us(chapter.end - time.start)
                    listener?.onChapter(index + 1, slices.size)
                    SplitOutput(
                        slices[index], startUs, endUs, file, file.name,
                        time.us(chapter.end - chapter.start) / 1_000L, file.length(),
                    )
                }
                listener?.onBytes(bytesTotal, bytesTotal)
                outputs
            } catch (error: Throwable) {
                // Closing an incomplete file can also fail; preserve the original failure.
                try {
                    muxer?.close()
                } catch (closeError: Exception) {
                    error.addSuppressed(closeError)
                }
                throw error
            }
        }
    }
}

private fun emptyAacChapter(): Nothing =
    splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Chapter has no complete AAC access unit")

@OptIn(UnstableApi::class)
internal fun probeM4a(file: File, checkActive: () -> Unit): AudioContainerProbe = readMp4Source {
    val timing = Mp4AudioTiming.read(file, checkActive)
    val format = scanMp4(file, checkActive)
    val timeline = timing.timeline(format.sampleRate, format.encoderDelay, format.encoderPadding)
    AudioContainerProbe(SplitFormat.M4A, timeline.durationMs, format.sampleRate, format.channelCount, MimeTypes.AUDIO_AAC, "m4a")
}

private data class AacChapter(
    val start: Long,
    val end: Long,
    val physicalSamples: Long,
    val count: Long,
    val delay: Long,
    val padding: Long,
)

@OptIn(UnstableApi::class)
private class AacChapterMuxer(
    private val file: File,
    format: Format,
    private val firstPts: Long,
    private val start: Long,
) : Closeable {
    private val sampleRate = format.sampleRate
    private val stream = outputIo { FileOutputStream(file) }
    private val muxer = Mp4Muxer.Builder(SeekableMuxerOutput.of(stream))
        .setAttemptStreamableOutputEnabled(false)
        .setSampleCopyingEnabled(true)
        .build()
    private var closed = false
    private val track = try {
        outputIo { muxer.addTrack(format) }
    } catch (error: Exception) {
        try {
            close()
        } catch (closeError: Exception) {
            error.addSuppressed(closeError)
        }
        throw error
    }
    private var lastPts = -1L
    private var count = 0L

    fun write(pts: Long, data: ByteBuffer, flags: Int) {
        if (pts <= lastPts) {
            splitFailure(SplitFailureReason.COMPLEX_EDIT_LIST, "Non-monotonic AAC presentation times")
        }
        outputIo {
            muxer.writeSampleData(
                track, data, BufferInfo(samplesToUs(pts - firstPts, sampleRate), data.remaining(), flags and C.BUFFER_FLAG_KEY_FRAME),
            )
        }
        count++
        lastPts = pts
    }

    fun finish(physicalEnd: Long, audibleEnd: Long): AacChapter {
        if (count == 0L || audibleEnd <= start || physicalEnd <= lastPts) emptyAacChapter()
        val duration = audibleEnd - start
        val delay = start - firstPts
        val padding = physicalEnd - audibleEnd
        outputIo {
            val end = BufferInfo(samplesToUs(physicalEnd - firstPts, sampleRate), 0, C.BUFFER_FLAG_END_OF_STREAM)
            muxer.writeSampleData(track, ByteBuffer.allocate(0), end)
            close()
            if (delay != 0L || padding != 0L) writeMp4AudioEdit(file, delay, duration, sampleRate)
        }
        return AacChapter(start, audibleEnd, physicalEnd - firstPts, count, delay, padding)
    }

    override fun close() {
        if (closed) return
        closed = true
        muxer.close()
    }
}

@OptIn(UnstableApi::class)
private inline fun <T> outputIo(block: () -> T): T = try {
    block()
} catch (error: MuxerException) {
    throw outputWriteFailure(error)
} catch (error: IOException) {
    if (error is SplitException) throw error
    throw outputWriteFailure(error)
} catch (error: IllegalArgumentException) {
    throw outputWriteFailure(error)
} catch (error: IllegalStateException) {
    if (error is kotlinx.coroutines.CancellationException) throw error
    throw outputWriteFailure(error)
}

private inline fun <T> readMp4Source(block: () -> T): T = readSource {
    try {
        block()
    } catch (error: IllegalArgumentException) {
        throw SplitException(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP4 source", error)
    } catch (error: IndexOutOfBoundsException) {
        throw SplitException(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP4 sample table", error)
    } catch (error: ArithmeticException) {
        throw SplitException(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP4 timing", error)
    } catch (error: IllegalStateException) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        throw SplitException(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP4 source", error)
    }
}

@OptIn(UnstableApi::class)
private fun verifyAacChapter(file: File, expected: AacChapter, input: Format, checkActive: () -> Unit) {
    verifyOutput {
        check(file.length() > 0)
        var count = 0L
        var previous = -1L
        val timing = Mp4AudioTiming.read(file, checkActive)
        val format = scanMp4(file, checkActive, captureData = false, onSample = { timeUs, _, _, size ->
            check(timeUs > previous && size > 0)
            check(count > 0 || timeUs == 0L)
            previous = timeUs
            count++
        })
        val time = timing.timeline(format.sampleRate, format.encoderDelay, format.encoderPadding)
        check(format.sampleMimeType == MimeTypes.AUDIO_AAC && format.sampleRate == input.sampleRate)
        check(format.channelCount == input.channelCount && format.initializationDataEquals(input))
        check(count > 0 && count == expected.count && time.count == expected.count)
        check(time.physicalEnd == expected.physicalSamples && time.start == expected.delay)
        check(time.physicalEnd - time.end == expected.padding && time.end - time.start == expected.end - expected.start)
    }
}

@OptIn(UnstableApi::class)
private fun scanMp4(
    file: File,
    checkActive: () -> Unit,
    captureData: Boolean = true,
    onFormat: (Format) -> Unit = {},
    onSample: ((Long, ByteBuffer?, Int, Int) -> Unit)? = null,
): Format = readMp4Source {
    var audio: Format? = null
    var tracksEnded = false
    val discard = DiscardingTrackOutput()
    val extractor = Mp4Extractor(
        SubtitleParser.Factory.UNSUPPORTED,
        Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA or Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS,
    )
    try {
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                if (type != C.TRACK_TYPE_AUDIO) return discard
                return AacTrackOutput(captureData && onSample != null, { format ->
                    if (audio != null) splitFailure(SplitFailureReason.MULTIPLE_AUDIO_TRACKS, "MP4 contains multiple audio tracks")
                    checkAacFormat(format)
                    audio = format
                    onFormat(format)
                }, onSample)
            }

            override fun endTracks() { tracksEnded = true }
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        runFileExtractor(file, extractor, checkActive) { tracksEnded && onSample == null }
    } finally {
        extractor.release()
    }
    audio ?: splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "MP4 has no supported audio track")
}

@OptIn(UnstableApi::class)
internal fun runFileExtractor(
    file: File,
    extractor: Extractor,
    checkActive: () -> Unit,
    done: () -> Boolean = { false },
) {
    FileInputStream(file).use { stream ->
        val channel = stream.channel
        val length = channel.size()
        val reader = DataReader { buffer, offset, size -> channel.read(ByteBuffer.wrap(buffer, offset, size)) }
        var input = DefaultExtractorInput(reader, 0L, length)
        val position = PositionHolder()
        while (!done()) {
            checkActive()
            when (extractor.read(input, position)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> {
                    val target = position.position
                    if (target !in 0..length) throw EOFException("Invalid extractor seek")
                    channel.position(target)
                    input = DefaultExtractorInput(reader, target, length)
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun checkAacFormat(format: Format) {
    if (format.drmInitData != null) encryptedMp4()
    when (format.sampleMimeType) {
        MimeTypes.AUDIO_ALAC -> splitFailure(SplitFailureReason.ALAC_UNSUPPORTED, "ALAC is unsupported")
        MimeTypes.AUDIO_OPUS -> splitFailure(SplitFailureReason.OPUS_M4A_UNSUPPORTED, "Opus in MP4 is unsupported")
        MimeTypes.AUDIO_AAC -> if (format.sampleRate in 1..1_000_000 && format.channelCount > 0 &&
            format.initializationData.isNotEmpty()
        ) return
    }
    splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "Unsupported MP4 audio codec")
}

private fun encryptedMp4(): Nothing =
    splitFailure(SplitFailureReason.ENCRYPTED_UNSUPPORTED, "Encrypted MP4 audio")

@OptIn(UnstableApi::class)
private class AacTrackOutput(
    private val capture: Boolean,
    private val onFormat: (Format) -> Unit,
    private val onSample: ((Long, ByteBuffer?, Int, Int) -> Unit)?,
) : TrackOutput {
    private val discard = DiscardingTrackOutput()
    private var pending = if (capture) ByteArray(4096) else ByteArray(0)
    private var pendingSize = 0

    override fun format(format: Format) = onFormat(format)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_ENCRYPTION) encryptedMp4()
        if (!capture) return discard.sampleData(input, length, allowEndOfInput, sampleDataPart)
        ensureCapacity(length)
        val read = input.read(pending, pendingSize, length)
        if (read == C.RESULT_END_OF_INPUT && !allowEndOfInput) throw EOFException()
        if (read > 0) pendingSize += read
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_ENCRYPTION) encryptedMp4()
        if (capture) {
            ensureCapacity(length)
            data.readBytes(pending, pendingSize, length)
            pendingSize += length
        } else {
            data.skipBytes(length)
        }
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (cryptoData != null || flags and C.BUFFER_FLAG_ENCRYPTED != 0) encryptedMp4()
        if (size <= 0 || offset < 0) throw IOException("Invalid AAC sample size")
        val start = pendingSize - offset - size
        if (capture && start < 0) throw IOException("Incomplete AAC sample")
        val data = if (capture) ByteBuffer.wrap(pending, start, size).slice() else null
        onSample?.invoke(timeUs, data, flags, size)
        if (capture) {
            if (offset > 0) pending.copyInto(pending, 0, pendingSize - offset, pendingSize)
            pendingSize = offset
        }
    }

    private fun ensureCapacity(length: Int) {
        val needed = Math.addExact(pendingSize, length)
        if (needed > pending.size) pending = pending.copyOf(maxOf(needed, pending.size * 2))
    }
}
