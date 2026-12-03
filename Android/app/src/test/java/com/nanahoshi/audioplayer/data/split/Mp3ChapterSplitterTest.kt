package com.nanahoshi.audioplayer.data.split

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp3.Mp3Extractor
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@OptIn(UnstableApi::class)
class Mp3ChapterSplitterTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun cbrSkipsConsecutiveId3AndApeAndWritesInfo() {
        val source = temporary.newFile("source.wav")
        val frames = (0 until 80).map { frame(9, crc = true, mark = it) }
        val ape = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("APETAGEX".toByteArray())
            putInt(2000)
            putInt(32)
        }.array()
        val id3v1 = ByteArray(128).apply { "TAG".toByteArray().copyInto(this) }
        source.outputStream().use { output ->
            output.write(id3v2(3, false))
            output.write(id3v2(4, true))
            frames.forEach(output::write)
            output.write(ape)
            output.write(id3v1)
        }
        val progress = mutableListOf<Pair<Long, Long>>()
        val listener = object : SplitProgressListener {
            override fun onChapter(completed: Int, total: Int) = Unit
            override fun onBytes(processed: Long, total: Long) { progress += processed to total }
        }
        val result = runBlocking {
            assertEquals(SplitFormat.MP3, AudioContainerProber().probe(source).format)
            split(source, listener = listener)
        }
        assertEquals(result[0].actualEndUs, result[1].actualStartUs)
        assertEquals(samplesToUs(80 * 1152L, 44_100), result.last().actualEndUs)
        val parsed = result.map { readOutput(it.file, "Info") }
        assertTrue(parsed.all { it.tag.delay == 0 && !it.header.hasCrc })
        assertFrameCoverage(frames, result, parsed)
        val audioBytes = parsed.sumOf { it.audio.size.toLong() }
        assertTrue(progress.all { (processed, total) -> processed <= total && total == audioBytes })
        assertEquals(audioBytes to audioBytes, progress.last())
    }

    @Test
    fun vbrStripsOldCrcXingAndPreservesTrimWithValidNewToc() {
        val source = temporary.newFile()
        val frames = (0 until 84).map { frame(if (it % 2 == 0) 5 else 9, version = 0, mono = true, mark = it) }
        val oldXing = frame(9, version = 0, mono = true, crc = true).apply {
            val header = checkNotNull(Mp3Header.parse(ByteBuffer.wrap(this).int))
            ByteBuffer.wrap(this).apply {
                position(header.payloadStart)
                putInt(fourCc("Xing"))
                putInt(3)
                putInt(frames.size)
                putInt(160_000)
                val lame = position()
                put("LAME3.100".toByteArray())
                position(lame + 21)
                put(byteArrayOf(12, 0x80.toByte(), 91))
            }
        }
        source.outputStream().use { output ->
            output.write(oldXing)
            frames.forEach(output::write)
        }
        val result = runBlocking { split(source) }
        val parsed = result.map { readOutput(it.file, "Xing") }
        assertEquals(200, parsed[0].tag.delay)
        assertEquals(91, parsed[1].tag.padding)
        assertEquals(11_025, parsed[0].header.sampleRate)
        assertEquals(1, parsed[0].header.channels)
        assertEquals(samplesToUs(84 * 576L - 200 - 91, 11_025), result.last().actualEndUs)
        assertFrameCoverage(frames, result, parsed, sourceDelay = 200, sourcePadding = 91)
    }

    @Test
    fun mpeg2StripsVbriAndRemainsSeekable() {
        val source = temporary.newFile()
        val vbri = frame(9, version = 2, crc = true).apply {
            ByteBuffer.wrap(this).putInt(36, fourCc("VBRI"))
        }
        val frames = (0 until 84).map { frame(9, version = 2, mark = it) }
        source.outputStream().use { output ->
            output.write(vbri)
            frames.forEach(output::write)
        }
        val result = runBlocking { split(source) }
        val parsed = result.map { readOutput(it.file, "Info") }
        assertEquals(22_050, parsed[0].header.sampleRate)
        assertFrameCoverage(frames, result, parsed)
    }

    @Test
    fun prefersNaturalBoundaryAndFallsBackToTwoFramePreroll() {
        val natural = temporary.newFile()
        val preroll = temporary.newFile()
        val audio = (0 until 85).map { index ->
            frame(5, mainDataBegin = if (index < 2) 0 else 300, mark = index)
        }
        natural.outputStream().use { output ->
            audio.forEachIndexed { index, bytes ->
                output.write(if (index in 39..42) frame(5, mark = index) else bytes)
            }
        }
        preroll.outputStream().use { output -> audio.forEach(output::write) }

        val naturalSplit = runBlocking { split(natural) }
        val naturalOutput = readOutput(naturalSplit[1].file, "Info")
        assertEquals(samplesToUs(39 * 1152L, 44_100), naturalSplit[1].actualStartUs)
        assertEquals(0, naturalOutput.tag.delay)
        assertEquals(0, naturalOutput.audio[4].toInt())
        assertEquals(0, naturalOutput.audio[5].toInt())

        val prerollSplit = runBlocking { split(preroll) }
        val parsed = prerollSplit.map { readOutput(it.file, "Info") }
        assertTrue(abs(prerollSplit[1].actualStartUs - 950_000L) <= 150_000L)
        assertEquals(2304, parsed[1].tag.delay)
        assertEquals(prerollSplit[0].actualEndUs, prerollSplit[1].actualStartUs)
        assertFrameCoverage(audio, prerollSplit, parsed)
    }

    @Test
    fun rejectsUnavailableReservoirAndStreamParameterChanges() {
        val reservoir = temporary.newFile().also { file ->
            file.outputStream().use { out ->
                repeat(80) { out.write(frame(1, mainDataBegin = if (it < 5) 0 else 280)) }
            }
        }
        val output = temporary.newFolder()
        val unsafe = assertThrows(SplitException::class.java) {
            runBlocking { split(reservoir, output) }
        }
        assertEquals(SplitFailureReason.MP3_RESERVOIR_UNSPLITTABLE, unsafe.reason)
        assertTrue(output.list().orEmpty().isEmpty())

        val changed = temporary.newFile().also { file ->
            file.outputStream().use { out -> repeat(5) { out.write(frame(9)) }; out.write(frame(9, mono = true)) }
        }
        val changes = assertThrows(SplitException::class.java) {
            runBlocking { AudioContainerProber().probe(changed) }
        }
        assertEquals(SplitFailureReason.MP3_STREAM_PARAMS_CHANGED, changes.reason)
        val truncated = temporary.newFile().apply { writeBytes(frame(9) + frame(9).copyOf(20)) }
        assertEquals(
            SplitFailureReason.SOURCE_UNREADABLE,
            assertThrows(SplitException::class.java) { runBlocking { AudioContainerProber().probe(truncated) } }.reason,
        )
    }

    private suspend fun split(
        source: File,
        directory: File = temporary.newFolder(),
        listener: SplitProgressListener? = null,
    ): List<SplitOutput> =
        AudioChapterSplitEngine().split(source, listOf(JaChapter(0, "A"), JaChapter(950, "B")), directory, listener)

    private data class Output(val header: Mp3Header, val tag: Mp3SeekFrame, val audio: ByteArray)

    private fun assertFrameCoverage(
        frames: List<ByteArray>,
        result: List<SplitOutput>,
        parsed: List<Output>,
        sourceDelay: Int = 0,
        sourcePadding: Int = 0,
    ) {
        val perFrame = parsed.first().header.samplesPerFrame
        val rate = parsed.first().header.sampleRate.toLong()
        for ((index, output) in parsed.withIndex()) {
            val start = scaleRound(result[index].actualStartUs, rate, 1_000_000L)
            val end = scaleRound(result[index].actualEndUs, rate, 1_000_000L)
            val firstCopied = ((start + sourceDelay - output.tag.delay) / perFrame).toInt()
            val reachesEof = index == result.lastIndex
            val endFrame = if (reachesEof) frames.size else ((end + sourceDelay) / perFrame).toInt()
            val copyEnd = if (reachesEof) endFrame else endFrame + 1
            assertEquals(frames.subList(firstCopied, copyEnd).flatMap { it.toList() }, output.audio.toList())
            assertEquals((copyEnd - firstCopied).toLong(), output.tag.frameCount)
            assertEquals(if (reachesEof) sourcePadding else perFrame, output.tag.padding)
            assertEquals(end - start, checkNotNull(output.tag.frameCount) * perFrame - output.tag.delay - output.tag.padding)
        }
    }

    private fun readOutput(file: File, expectedKind: String): Output {
        val output = RandomAccessFile(file, "r").use { input ->
            val header = checkNotNull(Mp3Header.parse(input.readInt()))
            input.seek(0)
            val info = ByteArray(header.frameBytes).also { input.readFully(it) }
            val tag = checkNotNull(readSeekFrame(info, header))
            assertEquals(fourCc(expectedKind), tag.kind)
            assertEquals(file.length(), tag.byteCount)
            val toc = checkNotNull(tag.toc)
            assertEquals(100, toc.size)
            assertEquals(0, toc.first())
            assertTrue(toc.toList().zipWithNext().all { (a, b) -> a <= b } && toc.last() in 1..255)
            val bytes = ByteArray((file.length() - header.frameBytes).toInt()).also { input.readFully(it) }
            val firstAudio = checkNotNull(Mp3Header.parse(ByteBuffer.wrap(bytes).int))
            assertEquals(null, readSeekFrame(bytes.copyOf(firstAudio.frameBytes), firstAudio))
            Output(header, tag, bytes)
        }
        val extractor = Mp3Extractor()
        var received = 0L
        var previous = -1L
        var seekMap: SeekMap? = null
        var format: Format? = null
        val track = object : TrackOutput by DiscardingTrackOutput() {
            override fun format(value: Format) { format = value }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                assertTrue(timeUs > previous && size > 0)
                previous = timeUs
                received++
            }
        }
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = track
            override fun endTracks() = Unit
            override fun seekMap(value: SeekMap) { seekMap = value }
        })
        try {
            runFileExtractor(file, extractor, {})
        } finally {
            extractor.release()
        }
        assertEquals(output.tag.frameCount, received)
        assertTrue(checkNotNull(seekMap).isSeekable)
        assertEquals(MimeTypes.AUDIO_MPEG, checkNotNull(format).sampleMimeType)
        assertEquals(output.tag.delay, checkNotNull(format).encoderDelay)
        assertEquals(output.tag.padding, checkNotNull(format).encoderPadding)
        assertEquals(output.header.channels, checkNotNull(format).channelCount)
        assertEquals(output.header.sampleRate, checkNotNull(format).sampleRate)
        return output
    }

    private fun frame(
        bitrateIndex: Int,
        version: Int = 3,
        mono: Boolean = false,
        crc: Boolean = false,
        mainDataBegin: Int = 0,
        mark: Int = 0,
    ): ByteArray {
        val word = 0xFFE00000.toInt() or (version shl 19) or (1 shl 17) or
            (if (crc) 0 else 1 shl 16) or (bitrateIndex shl 12) or (if (mono) 3 shl 6 else 0)
        val header = checkNotNull(Mp3Header.parse(word))
        return ByteBuffer.allocate(header.frameBytes).apply {
            putInt(word)
            if (crc) putShort(0xCAFE.toShort())
            if (version == 3) putShort((mainDataBegin shl 7).toShort()) else put(mainDataBegin.toByte())
            put(header.frameBytes - 1, mark.toByte())
        }.array()
    }

    private fun id3v2(version: Int, footer: Boolean): ByteArray {
        val payload = byteArrayOf(0, 1, 2)
        val header = byteArrayOf(0x49, 0x44, 0x33, version.toByte(), 0, if (footer) 0x10 else 0, 0, 0, 0, payload.size.toByte())
        val end = if (footer) byteArrayOf(0x33, 0x44, 0x49) + header.copyOfRange(3, 10) else ByteArray(0)
        return header + payload + end
    }
}
