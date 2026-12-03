package com.nanahoshi.audioplayer.data.split

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.SeekableMuxerOutput
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
@RunWith(SplitMedia3JvmRunner::class)
class M4aChapterSplitterTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun fastStartAndTrailingMoovMaintainSamplesAndTimestamps() {
        for (fastStart in listOf(true, false)) {
            val source = temporary.newFile()
            mux(source, fastStart, listOf(aac))
            val topLevel = topLevelBoxes(source)
            assertEquals(fastStart, topLevel.indexOf("moov") < topLevel.indexOf("mdat"))
            val input = extract(source)
            val result = runBlocking { split(source) }
            val output = result.map { extract(it.file) }
            assertEquals(2, result.size)
            assertPacketCoverage(input, result, output)
            for (chapter in output) {
                assertEquals(0L, chapter.pts.first())
                assertTrue(chapter.pts.zipWithNext().all { (a, b) -> a < b })
                assertEquals(MimeTypes.AUDIO_AAC, chapter.format.sampleMimeType)
                assertTrue(chapter.format.initializationDataEquals(input.format))
            }
        }
    }

    @Test
    fun preservesPrimingAndPaddingInFirstAndLastChapter() {
        val delay = 1024L
        val padding = 143L
        val audible = FRAMES * 1024L - delay - padding
        for (declaredPadding in listOf(0L, padding)) {
            val source = temporary.newFile()
            mux(source, false, listOf(aac), FRAMES * 1024L - declaredPadding)
            writeMp4AudioEdit(source, delay, audible, RATE)
            val result = runBlocking { split(source) }
            val unedited = result.map { extract(it.file) }
            assertPacketCoverage(extract(source), result, unedited, delay, padding)
            val edited = result.map { extract(it.file, ignoreEdits = false).format }
            assertEquals(delay.toInt(), edited[0].encoderDelay)
            assertEquals(0, edited[0].encoderPadding)
            assertEquals(1024, edited[1].encoderDelay)
            assertEquals(padding.toInt(), edited[1].encoderPadding)
        }
    }

    @Test
    fun rejectsNonAacMultipleAudioAndEncryptedTracks() {
        val amr = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AMR_NB).setSampleRate(8000).setChannelCount(1).build()
        val unsupported = temporary.newFile().also { mux(it, false, listOf(amr)) }
        val multi = temporary.newFile().also { mux(it, true, listOf(aac, aac)) }
        val encrypted = temporary.newFile().also { mux(it, false, listOf(aac)) }
        RandomAccessFile(encrypted, "rw").use { file ->
            val offset = file.readBytesForTest().toString(Charsets.ISO_8859_1).lastIndexOf("mp4a")
            assertTrue(offset > 0)
            file.seek(offset.toLong())
            file.writeBytes("enca")
        }
        for ((source, expected) in listOf(
            unsupported to SplitFailureReason.UNSUPPORTED_FORMAT,
            multi to SplitFailureReason.MULTIPLE_AUDIO_TRACKS,
            encrypted to SplitFailureReason.ENCRYPTED_UNSUPPORTED,
        )) {
            val error = assertThrows(SplitException::class.java) { runBlocking { AudioContainerProber().probe(source) } }
            assertEquals(expected, error.reason)
        }
    }

    @Test
    fun rejectsNonUnitMediaRate() {
        val source = temporary.newFile().also { mux(it, false, listOf(aac)) }
        writeMp4AudioEdit(source, 1024, (FRAMES - 1) * 1024L, RATE)
        RandomAccessFile(source, "rw").use { file ->
            val offset = file.readBytesForTest().toString(Charsets.ISO_8859_1).lastIndexOf("elst")
            assertTrue(offset > 0)
            file.seek(offset + 28L)
            file.writeInt(0x00020000)
        }
        val error = assertThrows(SplitException::class.java) { runBlocking { AudioContainerProber().probe(source) } }
        assertEquals(SplitFailureReason.COMPLEX_EDIT_LIST, error.reason)
    }

    private suspend fun split(source: File): List<SplitOutput> =
        AudioChapterSplitEngine().split(source, listOf(JaChapter(0, "First"), JaChapter(723, "Last")), temporary.newFolder())

    private fun assertPacketCoverage(
        input: Track,
        result: List<SplitOutput>,
        output: List<Track>,
        sourceDelay: Long = 0,
        sourcePadding: Long = 0,
    ) {
        val packetPts = input.pts.map { scaleRound(it, RATE.toLong(), 1_000_000L) }
        val boundary = packetPts.indexOfFirst { samplesToUs(it - sourceDelay, RATE) >= 723_000L }
        val pts = packetPts[boundary]
        val prevPts = packetPts[boundary - 1]
        val expectedDelay = pts - prevPts
        assertTrue(expectedDelay > 0)
        assertEquals(FRAMES + 1, output.sumOf { it.pts.size })
        assertEquals(input.payload.take(boundary * PACKET_BYTES), output[0].payload)
        assertEquals(input.payload.drop((boundary - 1) * PACKET_BYTES), output[1].payload)
        assertEquals(boundary, output[0].pts.size)
        assertEquals(FRAMES - boundary + 1, output[1].pts.size)
        assertEquals(samplesToUs(expectedDelay, RATE), output[1].pts[1])

        val audibleEnd = FRAMES * 1024L - sourcePadding
        for ((index, range) in listOf(sourceDelay to pts, pts to audibleEnd).withIndex()) {
            val (start, end) = range
            val chapter = result[index]
            assertEquals(samplesToUs(start - sourceDelay, RATE), chapter.actualStartUs)
            assertEquals(samplesToUs(end - sourceDelay, RATE), chapter.actualEndUs)
            assertEquals(samplesToUs(end - start, RATE) / 1_000L, chapter.durationMs)
            val timeline = Mp4AudioTiming.read(chapter.file, {}).timeline(RATE, 0, 0)
            assertEquals(if (index == 0) sourceDelay else expectedDelay, timeline.start)
            assertEquals(end - start, timeline.end - timeline.start)
        }
    }

    private fun mux(file: File, fastStart: Boolean, formats: List<Format>, endSamples: Long = FRAMES * 1024L) {
        FileOutputStream(file).use { output ->
            Mp4Muxer.Builder(SeekableMuxerOutput.of(output))
                .setAttemptStreamableOutputEnabled(fastStart)
                .setSampleCopyingEnabled(true)
                .build().use { muxer ->
                    val tracks = formats.map { muxer.addTrack(it) }
                    repeat(FRAMES) { frame ->
                        for (track in tracks) {
                            val data = byteArrayOf(0x21, 0x10, frame.toByte(), 0x40, frame.inv().toByte())
                            muxer.writeSampleData(
                                track, ByteBuffer.wrap(data),
                                BufferInfo(samplesToUs(frame * 1024L, RATE), data.size, C.BUFFER_FLAG_KEY_FRAME),
                            )
                        }
                    }
                    for (track in tracks) muxer.writeSampleData(
                        track, ByteBuffer.allocate(0),
                        BufferInfo(samplesToUs(endSamples, RATE), 0, C.BUFFER_FLAG_END_OF_STREAM),
                    )
                }
        }
    }

    private data class Track(val format: Format, val pts: List<Long>, val payload: List<Byte>)

    private fun extract(file: File, ignoreEdits: Boolean = true): Track {
        val pts = mutableListOf<Long>()
        val payload = ByteArrayOutputStream()
        var format: Format? = null
        val extractor = Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA or if (ignoreEdits) Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS else 0,
        )
        val track = object : TrackOutput by DiscardingTrackOutput() {
            override fun format(value: Format) { format = value }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val bytes = ByteArray(length)
                val count = input.read(bytes, 0, length)
                if (count > 0) payload.write(bytes, 0, count)
                return count
            }
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                val bytes = ByteArray(length)
                data.readBytes(bytes, 0, length)
                payload.write(bytes)
            }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                pts += timeUs
            }
        }
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_AUDIO) track else DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        try {
            runFileExtractor(file, extractor, {})
        } finally {
            extractor.release()
        }
        return Track(checkNotNull(format), pts, payload.toByteArray().toList())
    }

    private fun topLevelBoxes(file: File): List<String> = RandomAccessFile(file, "r").use { input ->
        buildList {
            while (input.filePointer < input.length()) {
                val position = input.filePointer
                val size = Integer.toUnsignedLong(input.readInt())
                val name = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                add(name)
                val length = when (size) {
                    1L -> input.readLong()
                    0L -> input.length() - position
                    else -> size
                }
                assertTrue(length >= 8)
                input.seek(position + length)
            }
        }
    }

    private fun RandomAccessFile.readBytesForTest() = ByteArray(length().toInt()).also { readFully(it) }

    private companion object {
        const val RATE = 44_100
        const val FRAMES = 90
        const val PACKET_BYTES = 5
        val aac: Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(RATE).setChannelCount(2).setInitializationData(listOf(byteArrayOf(0x12, 0x10))).build()
    }
}
