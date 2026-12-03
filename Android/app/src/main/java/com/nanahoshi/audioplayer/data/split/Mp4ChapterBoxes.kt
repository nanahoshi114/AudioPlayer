package com.nanahoshi.audioplayer.data.split

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

private const val UINT32_MAX = 0xFFFF_FFFFL

private data class Mp4Box(val start: Long, val body: Long, val end: Long, val type: Int)

private fun RandomAccessFile.boxes(start: Long, end: Long): Sequence<Mp4Box> = sequence {
    var next = start
    while (next < end) {
        if (end - next < 8) malformedMp4()
        seek(next)
        val size32 = readU32()
        val type = readInt()
        val size = when (size32) {
            0L -> end - next
            1L -> if (end - next >= 16) readLong() else malformedMp4()
            else -> size32
        }
        val body = filePointer
        if (size < body - next || size > end - next) malformedMp4()
        yield(Mp4Box(next, body, next + size, type))
        next += size
    }
}

private fun RandomAccessFile.child(parent: Mp4Box, type: String): Mp4Box? =
    boxes(parent.body, parent.end).firstOrNull { it.type == fourCc(type) }

private fun RandomAccessFile.requiredChild(parent: Mp4Box, type: String): Mp4Box =
    child(parent, type) ?: malformedMp4()

private fun RandomAccessFile.readU32(): Long = Integer.toUnsignedLong(readInt())

private fun malformedMp4(): Nothing =
    splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Invalid MP4 box layout")

private fun unsupportedEdit(): Nothing =
    splitFailure(SplitFailureReason.COMPLEX_EDIT_LIST, "Unsupported MP4 audio edit")

private data class Mp4AudioEdit(val startTicks: Long, val durationTicks: Long, val movieScale: Long)

internal data class Mp4AudioTimeline(
    val count: Long,
    val physicalEnd: Long,
    val start: Long,
    val end: Long,
    val sampleRate: Int,
) {
    val durationMs get() = us(end - start) / 1_000L
    fun us(samples: Long): Long = samplesToUs(samples, sampleRate)
}

internal class Mp4AudioTiming private constructor(
    private val timeScale: Long,
    private val sttsSamples: Long,
    private val decodedTicks: Long,
    private val regularDelta: Long,
    private val lastDelta: Long,
    private val edit: Mp4AudioEdit?,
) {
    fun timeline(sampleRate: Int, encoderDelay: Int, encoderPadding: Int): Mp4AudioTimeline {
        val rate = sampleRate.toLong()
        val declaredEnd = scaleRound(decodedTicks, rate, timeScale)
        var physicalEnd = declaredEnd
        val hasGaplessTag = encoderDelay != 0 || encoderPadding != 0
        // An AAC encoder can shorten the final stts entry while retaining the whole access unit.
        if ((edit != null || hasGaplessTag) && regularDelta > lastDelta && sttsSamples > 1) {
            val framePcmSamples = scaleRound(regularDelta, rate, timeScale)
            if (framePcmSamples in AAC_FRAME_SIZES) {
                physicalEnd = scaleRound(Math.addExact(decodedTicks, regularDelta - lastDelta), rate, timeScale)
            }
        }
        var audibleStart = encoderDelay.toLong()
        var audibleEnd = physicalEnd - encoderPadding
        if (edit != null) {
            val editStart = scaleRound(edit.startTicks, rate, timeScale)
            val editEnd = if (edit.durationTicks == 0L) declaredEnd
            else Math.addExact(editStart, scaleRound(edit.durationTicks, rate, edit.movieScale))
            val rounding = (rate + edit.movieScale - 1) / edit.movieScale
            if (editEnd - rounding > physicalEnd) unsupportedEdit()
            audibleStart = editStart
            audibleEnd = when {
                physicalEnd > declaredEnd && abs(editEnd - declaredEnd) <= rounding -> declaredEnd
                else -> minOf(editEnd, physicalEnd)
            }
            if (hasGaplessTag) {
                val taggedEnd = physicalEnd - encoderPadding
                if (abs(encoderDelay - editStart) > 1 || abs(taggedEnd - audibleEnd) > rounding) unsupportedEdit()
                audibleStart = encoderDelay.toLong()
                audibleEnd = taggedEnd
            }
        }
        val delta = maxOf(regularDelta, lastDelta)
        val trimWindow = scaleRound(delta, rate, timeScale) * 3
        if (audibleStart < 0 || audibleEnd > physicalEnd || audibleEnd <= audibleStart ||
            audibleStart > trimWindow || physicalEnd - audibleEnd > trimWindow
        ) unsupportedEdit()
        return Mp4AudioTimeline(sttsSamples, physicalEnd, audibleStart, audibleEnd, sampleRate)
    }

    companion object {
        private val AAC_FRAME_SIZES = setOf(480L, 512L, 960L, 1_024L, 1_920L, 2_048L)

        fun read(file: File, checkActive: () -> Unit): Mp4AudioTiming = RandomAccessFile(file, "r").use { input ->
            input.readTiming(checkActive)
        }

        private fun RandomAccessFile.readTiming(checkActive: () -> Unit): Mp4AudioTiming {
            val top = boxes(0, length())
            val moov = top.firstOrNull { checkActive(); it.type == fourCc("moov") }
                ?: splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "Missing MP4 movie box")
            val audioTracks = boxes(moov.body, moov.end).filter { it.type == fourCc("trak") }.mapNotNull { track ->
                checkActive()
                val media = requiredChild(track, "mdia")
                val handler = requiredChild(media, "hdlr")
                if (handler.end - handler.body < 12) malformedMp4()
                seek(handler.body + 8)
                if (readInt() == fourCc("soun")) track to media else null
            }.toList()
            if (audioTracks.size > 1) {
                splitFailure(SplitFailureReason.MULTIPLE_AUDIO_TRACKS, "MP4 contains multiple audio tracks")
            }
            val (track, media) = audioTracks.singleOrNull()
                ?: splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "MP4 has no audio track")
            val table = requiredChild(requiredChild(media, "minf"), "stbl")
            val description = requiredChild(table, "stsd")
            if (description.end - description.body < 8) malformedMp4()
            if (child(table, "senc") != null ||
                boxes(description.body + 8, description.end).any { it.type == fourCc("enca") }
            ) splitFailure(SplitFailureReason.ENCRYPTED_UNSUPPORTED, "Encrypted MP4 audio")
            val mediaScale = readTimescale(requiredChild(media, "mdhd"))
            val edits = child(track, "edts")?.let { requiredChild(it, "elst") }
            val edit = edits?.let { readEdit(it, readTimescale(requiredChild(moov, "mvhd"))) }

            val stts = requiredChild(table, "stts")
            if (stts.end - stts.body < 8) malformedMp4()
            seek(stts.body + 4)
            val entries = readU32()
            if (entries == 0L || entries > (stts.end - filePointer) / 8) malformedMp4()
            var samples = 0L
            var total = 0L
            var regular = 0L
            var last = 0L
            for (index in 0 until entries) {
                checkActive()
                val count = readU32()
                val delta = readU32()
                if (count == 0L || delta == 0L) malformedMp4()
                if (index < entries - 1 || count > 1) {
                    regular = when {
                        index == 0L -> delta
                        regular == delta -> regular
                        else -> -1
                    }
                }
                last = delta
                samples = Math.addExact(samples, count)
                total = Math.addExact(total, Math.multiplyExact(count, delta))
            }
            return Mp4AudioTiming(mediaScale, samples, total, regular, last, edit)
        }

        private fun RandomAccessFile.readTimescale(box: Mp4Box): Long {
            seek(box.body)
            val offset = when (readUnsignedByte()) {
                0 -> 12L
                1 -> 20L
                else -> malformedMp4()
            }
            if (box.end - box.body < offset + 4) malformedMp4()
            seek(box.body + offset)
            return readU32().also { if (it == 0L) malformedMp4() }
        }

        private fun RandomAccessFile.readEdit(box: Mp4Box, movieScale: Long): Mp4AudioEdit? {
            if (box.end - box.body < 8) unsupportedEdit()
            seek(box.body)
            val version = readInt() ushr 24
            val count = readU32()
            if (count == 0L) return null
            if (count != 1L) unsupportedEdit()
            val duration: Long
            val start: Long
            when (version) {
                0 -> {
                    if (box.end - filePointer != 12L) unsupportedEdit()
                    duration = readU32()
                    start = readInt().toLong()
                }
                1 -> {
                    if (box.end - filePointer != 20L) unsupportedEdit()
                    duration = readLong()
                    start = readLong()
                }
                else -> unsupportedEdit()
            }
            if (duration < 0 || start < 0 || readInt() != 0x00010000) unsupportedEdit()
            return Mp4AudioEdit(start, duration, movieScale)
        }
    }
}

// Mp4Muxer writes the physical AAC samples. Add a single edit to its trailing moov to preserve
// sample-accurate priming/padding, without moving mdat or changing any chunk offsets.
internal fun writeMp4AudioEdit(file: File, start: Long, duration: Long, sampleRate: Int) {
    RandomAccessFile(file, "rw").use { output ->
        val moov = output.boxes(0, output.length()).last()
        check(moov.type == fourCc("moov") && moov.end == output.length())
        val movieHeader = output.requiredChild(moov, "mvhd")
        val track = output.requiredChild(moov, "trak")
        val trackHeader = output.requiredChild(track, "tkhd")
        check(output.child(track, "edts") == null)
        val edit = ByteBuffer.allocate(44)
            .putInt(44).putInt(fourCc("edts"))
            .putInt(36).putInt(fourCc("elst"))
            .putInt(1 shl 24).putInt(1)
            .putLong(duration).putLong(start).putInt(0x00010000).array()

        val newMovieHeader = output.presentationHeader(movieHeader, duration, sampleRate)
        val newTrackHeader = output.presentationHeader(trackHeader, duration, null)
        val movieGrowth = newMovieHeader.size - (movieHeader.end - movieHeader.start)
        val trackGrowth = newTrackHeader.size - (trackHeader.end - trackHeader.start) + edit.size
        val old = ByteArray(Math.toIntExact(moov.end - moov.start))
        output.seek(moov.start)
        output.readFully(old)
        val original = ByteBuffer.wrap(old)
        check(moov.body - moov.start == 8L && track.body - track.start == 8L)
        original.putInt(0, Math.toIntExact(old.size + movieGrowth + trackGrowth))
        original.putInt(Math.toIntExact(track.start - moov.start), Math.toIntExact(track.end - track.start + trackGrowth))
        val mvhdStart = Math.toIntExact(movieHeader.start - moov.start)
        val mvhdEnd = Math.toIntExact(movieHeader.end - moov.start)
        val tkhdStart = Math.toIntExact(trackHeader.start - moov.start)
        val tkhdEnd = Math.toIntExact(trackHeader.end - moov.start)
        check(mvhdEnd <= tkhdStart)

        output.seek(moov.start)
        output.write(old, 0, mvhdStart)
        output.write(newMovieHeader)
        output.write(old, mvhdEnd, tkhdStart - mvhdEnd)
        output.write(newTrackHeader)
        output.write(edit)
        output.write(old, tkhdEnd, old.size - tkhdEnd)
        output.setLength(output.filePointer)
    }
}

private fun RandomAccessFile.presentationHeader(box: Mp4Box, duration: Long, movieScale: Int?): ByteArray {
    val old = ByteArray(Math.toIntExact(box.end - box.start))
    seek(box.start)
    readFully(old)
    val header = ByteBuffer.wrap(old)
    check(box.body - box.start == 8L && header.getInt(8) ushr 24 == 0)
    val isMovie = movieScale != null
    val durationAt = if (isMovie) 24 else 28
    if (duration <= UINT32_MAX) {
        if (movieScale != null) header.putInt(20, movieScale)
        header.putInt(durationAt, duration.toInt())
        return old
    }

    // Version 1 widens creation time, modification time, and duration.
    val widened = ByteBuffer.allocate(old.size + 12)
    widened.putInt(widened.capacity()).putInt(box.type)
    widened.putInt(header.getInt(8) or (1 shl 24))
    widened.putLong(Integer.toUnsignedLong(header.getInt(12)))
    widened.putLong(Integer.toUnsignedLong(header.getInt(16)))
    if (movieScale != null) widened.putInt(movieScale) else widened.put(old, 20, 8)
    widened.putLong(duration)
    widened.put(old, durationAt + 4, old.size - durationAt - 4)
    return widened.array()
}

internal fun scaleRound(value: Long, multiplier: Long, divisor: Long): Long {
    val remainder = Math.multiplyExact(value % divisor, multiplier)
    val rounded = remainder / divisor + if (remainder % divisor >= (divisor + 1) / 2) 1 else 0
    return Math.addExact(Math.multiplyExact(value / divisor, multiplier), rounded)
}
