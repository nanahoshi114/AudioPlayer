package com.nanahoshi.audioplayer.data.split

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

private const val MAX_ID3_BYTES = 64L * 1024 * 1024
private const val MAX_ID3_TAGS = 32
private const val CUT_TOLERANCE_US = 150_000L
private const val TOC_ENTRIES = 100
private const val LAME_BYTES = 36
private const val MAX_XING_BYTES = 0xFFFF_FFFFL

private val mpeg1Bitrates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val mpeg2Bitrates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val baseSampleRates = intArrayOf(44_100, 48_000, 32_000)

internal data class Mp3Header(
    val word: Int,
    val version: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitrateIndex: Int,
    val frameBytes: Int,
) {
    val samplesPerFrame get() = if (version == 3) 1152 else 576
    val hasCrc get() = word and 0x10000 == 0
    val sideStart get() = if (hasCrc) 6 else 4
    val sideBytes get() = if (version == 3) {
        if (channels == 1) 17 else 32
    } else {
        if (channels == 1) 9 else 17
    }
    val payloadStart get() = sideStart + sideBytes

    companion object {
        fun parse(word: Int): Mp3Header? {
            val version = (word ushr 19) and 3
            val bitrateIndex = (word ushr 12) and 15
            val rateIndex = (word ushr 10) and 3
            if ((word ushr 21) != 0x7FF || version == 1 || ((word ushr 17) and 3) != 1 ||
                bitrateIndex !in 1..14 || rateIndex == 3 || word and 3 == 2
            ) return null

            val sampleRate = baseSampleRates[rateIndex] / when (version) {
                3 -> 1
                2 -> 2
                else -> 4
            }
            val bitrate = (if (version == 3) mpeg1Bitrates else mpeg2Bitrates)[bitrateIndex]
            val channels = if (((word ushr 6) and 3) == 3) 1 else 2
            val frameBytes = (if (version == 3) 144_000 else 72_000) * bitrate / sampleRate + ((word ushr 9) and 1)
            return Mp3Header(word, version, sampleRate, channels, bitrateIndex, frameBytes)
                .takeIf { it.frameBytes > it.payloadStart }
        }
    }
}

internal data class Mp3SeekFrame(
    val kind: Int,
    val frameCount: Long?,
    val byteCount: Long?,
    val toc: IntArray?,
    val delay: Int = 0,
    val padding: Int = 0,
)

private data class Mp3Frame(
    val offset: Long,
    val payloadBefore: Long,
    val mainDataBegin: Int,
    val bitrateIndex: Int,
) {
    var earliestRequired: Long = payloadBefore - mainDataBegin
}

private class Mp3Layout(
    val header: Mp3Header,
    val frames: List<Mp3Frame>,
    val audioEnd: Long,
    val seekFrame: Mp3SeekFrame?,
) {
    val delay get() = seekFrame?.delay ?: 0
    val padding get() = seekFrame?.padding ?: 0
    val totalSamples get() = frameSamples(frames.size) - delay - padding

    fun frameSamples(frame: Int): Long = frame.toLong() * header.samplesPerFrame
    fun frameUs(frame: Int): Long = samplesToUs((frameSamples(frame) - delay).coerceAtLeast(0), header.sampleRate)
    fun offset(frame: Int): Long = if (frame == frames.size) audioEnd else frames[frame].offset
    fun canStart(audibleFrame: Int, firstCopied: Int): Boolean =
        frames[audibleFrame].earliestRequired >= frames[firstCopied].payloadBefore
}

internal fun probeMp3(input: RandomAccessFile, checkActive: () -> Unit): AudioContainerProbe {
    val mp3 = readMp3(input, checkActive)
    return AudioContainerProbe(
        SplitFormat.MP3, samplesToUs(mp3.totalSamples, mp3.header.sampleRate) / 1_000L,
        mp3.header.sampleRate, mp3.header.channels, "audio/mpeg", "mp3",
    )
}

private fun readMp3(input: RandomAccessFile, checkActive: () -> Unit, requireSync: Boolean = true): Mp3Layout {
    val start = skipId3v2(input)
    val end = skipMp3Trailers(input, start)
    var position = start
    var format: Mp3Header? = null
    var seekFrame: Mp3SeekFrame? = null
    var payload = 0L
    val frames = ArrayList<Mp3Frame>()
    val reader = Mp3FrameReader(input)
    var physicalFrames = 0

    while (position < end) {
        checkActive()
        val bytesLeft = end - position
        val header = if (bytesLeft >= 4) Mp3Header.parse(reader.wordAt(position)) else null
        if (header == null) {
            val reason = if (format == null) SplitFailureReason.UNSUPPORTED_FORMAT else SplitFailureReason.SOURCE_UNREADABLE
            splitFailure(reason, "Invalid MPEG Layer III frame header")
        }
        if (header.frameBytes > bytesLeft) {
            splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Truncated MPEG Layer III frame")
        }
        val previous = format
        if (previous != null && (header.sampleRate != previous.sampleRate || header.channels != previous.channels)) {
            splitFailure(SplitFailureReason.MP3_STREAM_PARAMS_CHANGED, "MP3 sample rate or channel count changed")
        }
        format = header
        if (position == start) seekFrame = readSeekFrame(reader.frameAt(position, header.frameBytes), header)

        if (position != start || seekFrame == null) {
            val side = position + header.sideStart
            val first = reader.byteAt(side)
            val mainDataBegin = if (header.version == 3) (first shl 1) or (reader.byteAt(side + 1) ushr 7) else first
            frames += Mp3Frame(position, payload, mainDataBegin, header.bitrateIndex)
            payload += header.frameBytes - header.payloadStart
        }
        physicalFrames++
        position += header.frameBytes
    }
    if (format == null || frames.isEmpty() || (requireSync && physicalFrames < 2)) {
        splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "Missing consecutive MPEG Layer III frames")
    }
    for (index in frames.lastIndex - 1 downTo 0) {
        checkActive()
        frames[index].earliestRequired = minOf(frames[index].earliestRequired, frames[index + 1].earliestRequired)
    }
    val layout = Mp3Layout(format, frames, end, seekFrame)
    if (layout.totalSamples <= 0L) splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP3 delay or padding")
    return layout
}

private class Mp3FrameReader(private val input: RandomAccessFile) {
    private val buffer = ByteArray(64 * 1024)
    private var start = -1L
    private var length = 0

    private fun ensure(position: Long, count: Int): Int {
        if (position < start || position + count > start + length) {
            input.seek(position)
            start = position
            length = minOf(buffer.size.toLong(), input.length() - position).toInt()
            input.readFully(buffer, 0, length)
        }
        if (position + count > start + length) throw java.io.EOFException()
        return (position - start).toInt()
    }

    fun byteAt(position: Long): Int = buffer[ensure(position, 1)].toInt() and 0xFF

    fun wordAt(position: Long): Int {
        val index = ensure(position, 4)
        return buffer.readWord(index)
    }

    fun frameAt(position: Long, count: Int): ByteArray {
        val index = ensure(position, count)
        return buffer.copyOfRange(index, index + count)
    }
}

private fun skipId3v2(input: RandomAccessFile): Long {
    var offset = 0L
    var tagCount = 0
    val size = input.length()
    while (size - offset >= 3) {
        input.seek(offset)
        if (input.readUnsignedShort() != 0x4944 || input.readUnsignedByte() != 0x33) break
        val version = input.readUnsignedByte()
        input.readUnsignedByte() // Revision.
        val flags = input.readUnsignedByte()
        var payload = 0L
        repeat(4) {
            val next = input.readUnsignedByte()
            if (next >= 128) splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Invalid ID3v2 size")
            payload = (payload shl 7) or next.toLong()
        }
        val footer = if (version == 4 && flags and 0x10 != 0) 10 else 0
        offset += 10 + payload + footer
        if (version !in 2..4 || ++tagCount > MAX_ID3_TAGS || offset > minOf(size, MAX_ID3_BYTES)) {
            splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Invalid or oversized ID3v2 tags")
        }
    }
    return offset
}

private fun skipMp3Trailers(input: RandomAccessFile, start: Long): Long {
    var end = input.length()
    val signature = ByteArray(8)
    repeat(MAX_ID3_TAGS) {
        if (end - start >= 128) {
            input.seek(end - 128)
            if (input.readUnsignedShort() == 0x5441 && input.readUnsignedByte() == 0x47) {
                end -= 128
                return@repeat
            }
        }
        if (end - start >= 32) {
            input.seek(end - 32)
            input.readFully(signature)
            if (String(signature, Charsets.US_ASCII) == "APETAGEX") {
                val version = Integer.reverseBytes(input.readInt())
                val length = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
                input.readInt() // Item count.
                val flags = Integer.reverseBytes(input.readInt())
                val headerBytes = if (flags and Int.MIN_VALUE != 0) 32L else 0L
                if (version !in setOf(1000, 2000) || length < 32 || length + headerBytes > end - start) {
                    splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Invalid APE tag length")
                }
                end -= length + headerBytes
                return@repeat
            }
        }
        return end
    }
    splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Too many MP3 trailing tags")
}

internal fun readSeekFrame(frame: ByteArray, header: Mp3Header): Mp3SeekFrame? {
    // Some encoders keep Xing at the unprotected offset even when the audio header signals CRC.
    val xingOffsets = listOf(header.payloadStart, 4 + header.sideBytes).distinct()
    for (offset in xingOffsets) {
        val kind = frame.readWord(offset)
        if (kind != fourCc("Xing") && kind != fourCc("Info")) continue
        if (frame.size - offset < 8) return Mp3SeekFrame(kind, null, null, null)
        val data = ByteBuffer.wrap(frame)
        data.position(offset + 4)
        val flags = data.int
        val needed = (if (flags and 1 != 0) 4 else 0) + (if (flags and 2 != 0) 4 else 0) +
            (if (flags and 4 != 0) TOC_ENTRIES else 0) + (if (flags and 8 != 0) 4 else 0)
        if (data.remaining() < needed) return Mp3SeekFrame(kind, null, null, null)
        val frames = if (flags and 1 != 0) Integer.toUnsignedLong(data.int) else null
        val bytes = if (flags and 2 != 0) Integer.toUnsignedLong(data.int) else null
        val toc = if (flags and 4 != 0) IntArray(TOC_ENTRIES) { data.get().toInt() and 0xFF } else null
        if (flags and 8 != 0) data.int
        val extension = data.position()
        val encoder = frame.readWord(extension)
        val trim = if (frame.size - extension >= 24 && encoder in listOf(fourCc("LAME"), fourCc("Lavf"), fourCc("Lavc"))) {
            frame.readWord(extension + 20) and 0xFFFFFF
        } else 0
        return Mp3SeekFrame(kind, frames, bytes, toc, trim ushr 12, trim and 0xFFF)
    }
    val vbri = fourCc("VBRI")
    if (frame.readWord(36) == vbri || (header.hasCrc && frame.readWord(38) == vbri)) {
        return Mp3SeekFrame(vbri, null, null, null)
    }
    return null
}

private fun ByteArray.readWord(offset: Int): Int {
    if (offset < 0 || size - offset < 4) return 0
    return ((this[offset].toInt() and 0xFF) shl 24) or ((this[offset + 1].toInt() and 0xFF) shl 16) or
        ((this[offset + 2].toInt() and 0xFF) shl 8) or (this[offset + 3].toInt() and 0xFF)
}

private data class Mp3Boundary(val frame: Int, val firstCopied: Int, val actualUs: Long, val delay: Int)

private fun Mp3Layout.cutAt(targetUs: Long, previous: Mp3Boundary): Mp3Boundary {
    val perFrame = header.samplesPerFrame
    val nearest = (scaleFloor(targetUs, header.sampleRate.toLong(), 1_000_000L) + delay) / perFrame
    val window = (scaleFloor(CUT_TOLERANCE_US, header.sampleRate.toLong(), 1_000_000L) / perFrame + 2).toInt()
    val candidates = (maxOf(previous.frame + 1L, nearest - window)..minOf(frames.lastIndex.toLong(), nearest + window))
        .map(Long::toInt)
        .filter { distanceWithinBudget(it, targetUs) && frameSamples(it) < frameSamples(frames.size) - padding }
        .sortedWith(compareBy { abs(frameUs(it) - targetUs) })
    for (frame in candidates) {
        if (frames[frame].mainDataBegin == 0 && canStart(frame, frame)) {
            return Mp3Boundary(frame, frame, frameUs(frame), 0)
        }
    }
    for (frame in candidates) {
        for (preroll in 1..2) {
            val firstCopied = frame - preroll
            if (firstCopied >= 0 && canStart(frame, firstCopied)) {
                return Mp3Boundary(frame, firstCopied, frameUs(frame), preroll * perFrame)
            }
        }
    }
    splitFailure(SplitFailureReason.MP3_RESERVOIR_UNSPLITTABLE, "No safe MP3 boundary within 150 ms")
}

private fun Mp3Layout.distanceWithinBudget(frame: Int, targetUs: Long): Boolean =
    frameSamples(frame) >= delay && abs(frameUs(frame) - targetUs) <= CUT_TOLERANCE_US

private fun Mp3Layout.boundaries(slices: List<ChapterSlice>): List<Mp3Boundary> {
    val start = if (slices.first().webStartMs == 0L) {
        if (!canStart(delay / header.samplesPerFrame, 0)) {
            splitFailure(SplitFailureReason.MP3_RESERVOIR_UNSPLITTABLE, "MP3 begins with unavailable audio data")
        }
        Mp3Boundary(0, 0, 0, delay)
    } else {
        cutAt(slices.first().webStartMs * 1_000L, Mp3Boundary(-1, -1, 0, 0))
    }
    val boundaries = mutableListOf(start)
    slices.drop(1).forEach { boundaries += cutAt(it.webStartMs * 1_000L, boundaries.last()) }

    val durationUs = samplesToUs(totalSamples, header.sampleRate)
    val endMs = slices.last().webEndMs
    if (endMs == durationUs / 1_000L) {
        boundaries += Mp3Boundary(frames.size, frames.size, durationUs, 0)
    } else {
        val requestedUs = endMs * 1_000L
        val samples = scaleFloor(requestedUs, header.sampleRate.toLong(), 1_000_000L) + delay
        val perFrame = header.samplesPerFrame
        val lastFrame = ((samples + perFrame / 2) / perFrame).coerceAtMost(frames.size.toLong()).toInt()
        if (lastFrame <= boundaries.last().frame) {
            splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Empty MP3 chapter")
        }
        boundaries += Mp3Boundary(lastFrame, lastFrame, minOf(frameUs(lastFrame), durationUs), 0)
    }
    return boundaries
}

internal fun validateMp3Boundaries(input: RandomAccessFile, slices: List<ChapterSlice>, checkActive: () -> Unit) {
    readMp3(input, checkActive).boundaries(slices)
}

class Mp3ChapterSplitter : AudioChapterSplitter {
    override suspend fun split(
        source: File,
        slices: List<ChapterSlice>,
        outputDir: File,
        fileNames: List<String>,
        listener: SplitProgressListener?,
    ): List<SplitOutput> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        readSource { RandomAccessFile(source, "r") }.use { input ->
            val mp3 = readSource { readMp3(input, { context.ensureActive() }) }
            checkSlices(slices, samplesToUs(mp3.totalSamples, mp3.header.sampleRate) / 1_000L)
            val cuts = mp3.boundaries(slices)
            fun copyEnd(end: Mp3Boundary): Int = if (end.frame < mp3.frames.size) end.frame + 1 else end.frame
            val total = cuts.zipWithNext().sumOf { (start, end) ->
                mp3.offset(copyEnd(end)) - mp3.offset(start.firstCopied)
            }
            var processed = 0L
            writeChapters(outputDir, fileNames, slices.size, total + 1_500L * slices.size) { files ->
                val buffer = ByteArray(64 * 1024)
                files.mapIndexed { index, file ->
                    context.ensureActive()
                    val start = cuts[index]
                    val end = cuts[index + 1]
                    val lastCopied = copyEnd(end)
                    val sourcePadding = if (end.frame == mp3.frames.size) mp3.padding else 0
                    val padding = if (lastCopied > end.frame) mp3.header.samplesPerFrame else sourcePadding
                    val template = mp3.seekHeader(start.firstCopied)
                    val audioBytes = mp3.offset(lastCopied) - mp3.offset(start.firstCopied)
                    val chapterBytes = audioBytes + template.frameBytes
                    val frameCount = lastCopied - start.firstCopied
                    if (chapterBytes > MAX_XING_BYTES || end.actualUs <= start.actualUs) {
                        splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Invalid MP3 chapter size or duration")
                    }
                    val cbr = (start.firstCopied until lastCopied).all {
                        context.ensureActive()
                        mp3.frames[it].bitrateIndex == mp3.frames[start.firstCopied].bitrateIndex
                    }
                    fun chapterOffset(frame: Int): Long = template.frameBytes + mp3.offset(frame) - mp3.offset(start.firstCopied)
                    val toc = IntArray(TOC_ENTRIES) { percent ->
                        // The Xing time axis includes both preroll and postroll.
                        if (percent == 0) return@IntArray 0
                        val step = percent.toLong() * frameCount
                        val frame = start.firstCopied + (step / TOC_ENTRIES).toInt()
                        val at = chapterOffset(frame)
                        val interpolated = at + (chapterOffset(frame + 1) - at) * (step % TOC_ENTRIES) / TOC_ENTRIES
                        (interpolated * 256 / chapterBytes).toInt().coerceIn(0, 255)
                    }
                    val tag = makeSeekFrame(template, cbr, frameCount, chapterBytes, toc, start.delay, padding)
                    RandomAccessFile(file, "rw").use { output ->
                        output.setLength(template.frameBytes.toLong())
                        output.seek(template.frameBytes.toLong())
                        readSource { input.seek(mp3.offset(start.firstCopied)) }
                        var remaining = audioBytes
                        while (remaining > 0) {
                            context.ensureActive()
                            val count = minOf(remaining, buffer.size.toLong()).toInt()
                            readSource { input.readFully(buffer, 0, count) }
                            output.write(buffer, 0, count)
                            remaining -= count
                            processed += count
                            listener?.onBytes(processed, total)
                        }
                        output.seek(0)
                        output.write(tag)
                    }
                    verifyOutput {
                        check(file.length() == chapterBytes)
                        val written = RandomAccessFile(file, "r").use { result ->
                            readMp3(result, { context.ensureActive() }, requireSync = false)
                        }
                        val seek = checkNotNull(written.seekFrame)
                        check(seek.kind == fourCc(if (cbr) "Info" else "Xing"))
                        check(seek.frameCount == frameCount.toLong() && seek.byteCount == chapterBytes)
                        check(seek.toc != null && seek.toc.contentEquals(toc))
                        check((1 until seek.toc.size).all { seek.toc[it - 1] <= seek.toc[it] })
                        check(written.frames.size == frameCount && written.delay == start.delay && written.padding == padding)
                        check(written.canStart(start.delay / mp3.header.samplesPerFrame, 0))
                        val audibleSamples = mp3.frameSamples(end.frame - start.firstCopied) - start.delay - sourcePadding
                        check(written.totalSamples == audibleSamples)
                        check(abs(samplesToUs(written.totalSamples, written.header.sampleRate) -
                            (end.actualUs - start.actualUs)) <= 1)
                    }
                    listener?.onChapter(index + 1, slices.size)
                    SplitOutput(slices[index], start.actualUs, end.actualUs, file, file.name,
                        (end.actualUs - start.actualUs) / 1_000L, file.length())
                }
            }
        }
    }
}

private fun Mp3Layout.seekHeader(first: Int): Mp3Header {
    val base = (header.word or 0x10000) and 0xF23F.inv() // Preserve version, sample rate, and channel mode.
    val preferredIndex = frames[first].bitrateIndex
    val preferred = Mp3Header.parse(base or (preferredIndex shl 12))
    val requiredBytes = (preferred?.payloadStart ?: (4 + header.sideBytes)) + 20 + TOC_ENTRIES + LAME_BYTES
    if (preferred != null && preferred.frameBytes >= requiredBytes) return preferred
    return (1..14).firstNotNullOfOrNull { index ->
        Mp3Header.parse(base or (index shl 12))?.takeIf { it.frameBytes >= requiredBytes }
    } ?: splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "No MPEG frame can hold the seek header")
}

private fun makeSeekFrame(
    header: Mp3Header,
    cbr: Boolean,
    frames: Int,
    bytes: Long,
    toc: IntArray,
    delay: Int,
    padding: Int,
): ByteArray {
    val frame = ByteBuffer.allocate(header.frameBytes)
    frame.putInt(header.word)
    frame.position(header.payloadStart)
    frame.putInt(fourCc(if (cbr) "Info" else "Xing"))
    frame.putInt(15)
    frame.putInt(frames)
    frame.putInt(bytes.toInt())
    toc.forEach { frame.put(it.toByte()) }
    frame.putInt(0)
    val lame = frame.position()
    frame.put("LAME3.100".toByteArray(Charsets.US_ASCII))
    frame.put((if (cbr) 1 else 3).toByte())
    frame.position(lame + 21)
    frame.put((delay ushr 4).toByte())
    frame.put(((delay shl 4) or (padding ushr 8)).toByte())
    frame.put(padding.toByte())
    frame.putInt(lame + 28, bytes.toInt())
    frame.putShort(lame + 34, lameCrc(frame.array(), lame + 34).toShort())
    return frame.array()
}

private fun lameCrc(bytes: ByteArray, count: Int): Int {
    var crc = 0
    for (index in 0 until count) {
        crc = crc xor (bytes[index].toInt() and 0xFF)
        repeat(8) { crc = (crc ushr 1) xor (if (crc and 1 != 0) 0xA001 else 0) }
    }
    return crc
}
