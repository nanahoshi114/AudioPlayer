package com.nanahoshi.audioplayer.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class GeminiAudioChunkerTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun longestHalfSecondPauseWins() {
        val frames = FloatArray(100) { 0.9f }
        frames.fill(0.2f, 12, 28)
        frames.fill(0.1f, 59, 83)
        assertEquals(GeminiChunkCut(71, 47, 47), chooseGeminiChunkCut(frames))
    }

    @Test
    fun shortPauseUsesMoreOverlap() {
        val frames = FloatArray(100) { 0.35f }
        frames.fill(0.34f, 32, 39)
        assertEquals(GeminiChunkCut(35, 78, 78), chooseGeminiChunkCut(frames))
    }

    @Test
    fun lowestSpeechWindowIsUsedWithoutAPause() {
        val frames = FloatArray(100) { 0.9f }
        frames.fill(0.4f, 61, 71)
        assertEquals(GeminiChunkCut(66, 156, 156), chooseGeminiChunkCut(frames))
        assertEquals(50, chooseGeminiChunkCut(FloatArray(100) { 0.75f }).cutFrame)
        assertEquals(50, chooseGeminiChunkCut(FloatArray(100) { 0.01f }).cutFrame)
    }

    @Test
    fun stereoUsesAverageOrHigherEnergyWithoutCancellation() {
        val out = ShortArray(6)
        mixStereoBlockForGemini(floatArrayOf(0f, 0.5f, -0.5f), floatArrayOf(0f, 0.25f, -0.25f), 1, 2, out, 0)
        mixStereoBlockForGemini(floatArrayOf(0.5f, -0.5f), floatArrayOf(-0.25f, 0.25f), 0, 2, out, 2)
        mixStereoBlockForGemini(floatArrayOf(0.25f, -0.25f), floatArrayOf(-1f, 1f), 0, 2, out, 4)
        assertArrayEquals(shortArrayOf(12_288, -12_288, 16_384, -16_384, -32_768, 32_767), out)
    }

    @Test
    fun quietSpeechIsKeptAndWavHeaderUsesLittleEndianPcm() {
        assertTrue(isDigitalSilence(0))
        assertTrue(isDigitalSilence(8))
        assertFalse(isDigitalSilence(9))
        assertFalse(isDigitalSilence(32_768))

        val wav = temp.newFile("audio.wav")
        RandomAccessFile(wav, "rw").use { out ->
            writeWavHeader(out, 0)
            out.write(byteArrayOf(1, 2, 3, 4))
            writeWavHeader(out, 4)
        }
        val bytes = wav.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals(40, header.getInt(4))
        assertEquals("WAVEfmt ", bytes.decodeToString(8, 16))
        assertEquals(16, header.getInt(16))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28))
        assertEquals(2, header.getShort(32).toInt())
        assertEquals(16, header.getShort(34).toInt())
        assertEquals("data", bytes.decodeToString(36, 40))
        assertEquals(4, header.getInt(40))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), bytes.copyOfRange(44, 48))
    }

    @Test
    fun orphanCleanupIsLimitedToGeminiCache() {
        temp.newFolder("gemini-whisper", "old-job").resolve("chunk.m4a").writeText("old")
        val unrelated = temp.newFile("unrelated")
        cleanupOrphanGeminiCache(temp.root)
        assertFalse(temp.root.resolve("gemini-whisper").exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun directUploadMatchesCompressedShortAudioOnly() {
        val mp3Header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0)
        val mp3 = temp.newFile("short.mp3").apply { writeBytes(mp3Header + ByteArray(256)) }
        assertEquals("audio/mp3", resolveDirectUploadMime(mp3, mp3Header, 660_000L, bilingual = false))
        assertNull(resolveDirectUploadMime(mp3, mp3Header, 660_001L, bilingual = false))
        assertEquals("audio/mp3", resolveDirectUploadMime(mp3, mp3Header, 420_000L, bilingual = true))
        assertNull(resolveDirectUploadMime(mp3, mp3Header, 420_001L, bilingual = true))
        assertNull(resolveDirectUploadMime(mp3, mp3Header, null, bilingual = false))
        assertNull(resolveDirectUploadMime(mp3, mp3Header, 0L, bilingual = false))

        val wavHeader = "RIFF\u0024\u0000\u0000\u0000WAVE".encodeToByteArray()
        val wav = temp.newFile("short.wav").apply { writeBytes(wavHeader + ByteArray(64)) }
        assertNull(resolveDirectUploadMime(wav, wavHeader, 120_000L, bilingual = false))

        val flacHeader = "fLaC".encodeToByteArray()
        val flac = temp.newFile("short.flac").apply { writeBytes(flacHeader + ByteArray(64)) }
        assertNull(resolveDirectUploadMime(flac, flacHeader, 120_000L, bilingual = false))

        val big = temp.newFile("big.mp3")
        RandomAccessFile(big, "rw").use { it.setLength(16L * 1024L * 1024L) }
        assertEquals("audio/mp3", resolveDirectUploadMime(big, mp3Header, 120_000L, bilingual = false))
        RandomAccessFile(big, "rw").use { it.setLength(16L * 1024L * 1024L + 1L) }
        assertNull(resolveDirectUploadMime(big, mp3Header, 120_000L, bilingual = false))
    }

    @Test
    fun estimateChunkCountAccountsForTailMerge() {
        assertNull(estimateGeminiChunkCount(null, bilingual = false))
        assertNull(estimateGeminiChunkCount(0L, bilingual = true))
        assertEquals(1, estimateGeminiChunkCount(660_000L, bilingual = false))
        assertEquals(2, estimateGeminiChunkCount(660_001L, bilingual = false))
        assertEquals(2, estimateGeminiChunkCount(1_260_000L, bilingual = false))
        assertEquals(3, estimateGeminiChunkCount(1_260_001L, bilingual = false))
        assertEquals(1, estimateGeminiChunkCount(420_000L, bilingual = true))
        assertEquals(2, estimateGeminiChunkCount(420_001L, bilingual = true))
        assertEquals(2, estimateGeminiChunkCount(780_000L, bilingual = true))
    }

    @Test
    fun resampleLinearIntoMatchesAllocatingResampler() {
        val total = FloatArray(1000) { index -> sin(index * 0.07f) }
        val (expected, expectedCarry) = resampleLinear(total, 48_000, 16_000)

        val split = 400
        val out1 = FloatArray(512)
        val out2 = FloatArray(512)
        val carry = FloatArray(1)
        val count1 = resampleLinearInto(null, total, split, 48_000, 16_000, carry, 0, out1)
        val second = total.copyOfRange(split, total.size)
        val count2 = resampleLinearInto(total[split - 1], second, second.size, 48_000, 16_000, carry, 0, out2)
        val actual = FloatArray(count1 + count2).apply {
            System.arraycopy(out1, 0, this, 0, count1)
            System.arraycopy(out2, 0, this, count1, count2)
        }
        assertArrayEquals(expected, actual, 1e-6f)
        assertEquals(expectedCarry, carry[0], 1e-6f)

        val passthrough = FloatArray(16)
        assertEquals(16, resampleLinearInto(null, total, 16, 16_000, 16_000, carry, 0, passthrough))
        assertArrayEquals(total.copyOfRange(0, 16), passthrough, 0f)
    }

    @Test
    fun wavPcmSourceDecodesAllSupportedFormatsAndHonorsDataBounds() {
        val wav16 = writeTestWav(
            file = temp.newFile("pcm16.wav"),
            audioFormat = 1,
            channels = 1,
            sampleRate = 16_000,
            bitsPerSample = 16,
            trailerChunk = ByteArray(12) { 0x7F },
        ) { buf ->
            buf.putShort(16_384)
            buf.putShort((-16_384).toShort())
        }
        WavPcmSource.openOrNull(wav16, keepStereo = false)!!.use { src ->
            val left = FloatArray(16)
            assertEquals(2, src.readFrames(left, null))
            assertEquals(0.5f, left[0], 1e-4f)
            assertEquals(-0.5f, left[1], 1e-4f)
            assertEquals(0, src.readFrames(left, null))
            src.close()
        }

        val wav24Stereo = writeTestWav(
            file = temp.newFile("pcm24_stereo.wav"),
            audioFormat = 1,
            channels = 2,
            sampleRate = 48_000,
            bitsPerSample = 24,
        ) { buf ->
            // L = +0.5 (0x400000), R = -0.25 (0xE00000)
            buf.put(byteArrayOf(0x00, 0x00, 0x40, 0x00, 0x00, 0xE0.toByte()))
        }
        WavPcmSource.openOrNull(wav24Stereo, keepStereo = true)!!.use { src ->
            assertTrue(src.outputStereo)
            val l = FloatArray(4)
            val r = FloatArray(4)
            assertEquals(1, src.readFrames(l, r))
            assertEquals(0.5f, l[0], 1e-4f)
            assertEquals(-0.25f, r[0], 1e-4f)
        }
        WavPcmSource.openOrNull(wav24Stereo, keepStereo = false)!!.use { src ->
            assertFalse(src.outputStereo)
            val mono = FloatArray(4)
            assertEquals(1, src.readFrames(mono, null))
            assertEquals(0.125f, mono[0], 1e-4f)
        }

        val wav32Pcm = writeTestWav(
            file = temp.newFile("pcm32.wav"),
            audioFormat = 1,
            channels = 1,
            sampleRate = 16_000,
            bitsPerSample = 32,
        ) { buf ->
            buf.putInt(1 shl 30)
            buf.putInt(-(1 shl 30))
        }
        WavPcmSource.openOrNull(wav32Pcm)!!.use { src ->
            val left = FloatArray(4)
            assertEquals(2, src.readFrames(left, null))
            assertEquals(0.5f, left[0], 1e-5f)
            assertEquals(-0.5f, left[1], 1e-5f)
        }

        val wavFloat = writeTestWav(
            file = temp.newFile("float32_stereo.wav"),
            audioFormat = 3,
            channels = 2,
            sampleRate = 44_100,
            bitsPerSample = 32,
        ) { buf ->
            buf.putFloat(0.75f)
            buf.putFloat(-0.125f)
        }
        WavPcmSource.openOrNull(wavFloat, keepStereo = true)!!.use { src ->
            val l = FloatArray(4)
            val r = FloatArray(4)
            assertEquals(1, src.readFrames(l, r))
            assertEquals(0.75f, l[0], 1e-6f)
            assertEquals(-0.125f, r[0], 1e-6f)
        }

        val rf64 = temp.newFile("rf64.wav").apply {
            writeBytes("RF64\u0010\u0000\u0000\u0000WAVE".encodeToByteArray() + ByteArray(64))
        }
        assertNull(WavPcmSource.openOrNull(rf64))
    }

    @Test
    fun directUploadRequiresWebmDocTypeForEbmlContainers() {
        fun ebmlWithDocType(docType: String): ByteArray {
            val docBytes = docType.encodeToByteArray()
            return byteArrayOf(
                0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(),
                0x42, 0x86.toByte(), 0x81.toByte(), 0x01,
                0x42, 0xF7.toByte(), 0x81.toByte(), 0x01,
                0x42, 0x82.toByte(), (0x80 or docBytes.size).toByte(),
            ) + docBytes + byteArrayOf(0x42, 0x87.toByte(), 0x81.toByte(), 0x02)
        }

        val webmHeader = ebmlWithDocType("webm")
        val webm = temp.newFile("clip.webm").apply { writeBytes(webmHeader + ByteArray(64)) }
        assertEquals("audio/webm", resolveDirectUploadMime(webm, webmHeader, 120_000L, bilingual = false))

        val mkvHeader = ebmlWithDocType("matroska")
        val mka = temp.newFile("clip.mka").apply { writeBytes(mkvHeader + ByteArray(64)) }
        assertNull(resolveDirectUploadMime(mka, mkvHeader, 120_000L, bilingual = false))

        val shortEbml = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
        val truncated = temp.newFile("short.webm").apply { writeBytes(shortEbml) }
        assertNull(resolveDirectUploadMime(truncated, shortEbml, 120_000L, bilingual = false))
    }

    @Test
    fun wavPcmSourceSanitizesNonFiniteFloatSamplesBeforeResampleAndMix() {
        val wavFloat = writeTestWav(
            file = temp.newFile("non_finite_float.wav"),
            audioFormat = 3,
            channels = 1,
            sampleRate = 48_000,
            bitsPerSample = 32,
        ) { buf ->
            buf.putFloat(Float.NaN)
            buf.putFloat(Float.POSITIVE_INFINITY)
            buf.putFloat(Float.NEGATIVE_INFINITY)
            buf.putFloat(0.5f)
        }
        val decoded = FloatArray(4)
        WavPcmSource.openOrNull(wavFloat, keepStereo = false)!!.use { src ->
            assertEquals(4, src.readFrames(decoded, null))
        }
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0.5f), decoded, 0f)

        val resampled = FloatArray(4)
        val carry = FloatArray(1)
        val outCount = resampleLinearInto(null, decoded, decoded.size, 48_000, 16_000, carry, 0, resampled)
        assertEquals(1, outCount)
        assertTrue(resampled[0].isFinite())

        val mixed = ShortArray(4)
        mixStereoBlockForGemini(decoded, decoded, 0, 4, mixed, 0)
        assertEquals(0.toShort(), mixed[0])
        assertEquals(0.toShort(), mixed[1])
        assertEquals(0.toShort(), mixed[2])
        assertEquals(16_384.toShort(), mixed[3])
    }

    private fun writeTestWav(
        file: File,
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        trailerChunk: ByteArray? = null,
        writeSamples: (ByteBuffer) -> Unit,
    ): File {
        val sampleBuf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        writeSamples(sampleBuf)
        val dataSize = sampleBuf.position()
        val dataBytes = ByteArray(dataSize).also {
            sampleBuf.flip()
            sampleBuf.get(it)
        }
        val blockAlign = channels * (bitsPerSample / 8)
        val extraChunkBytes = if (trailerChunk != null) 8 + trailerChunk.size + (trailerChunk.size and 1) else 0
        val riffSize = 4 + 24 + 8 + dataSize + (dataSize and 1) + extraChunkBytes
        val out = ByteBuffer.allocate(8 + riffSize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".encodeToByteArray()).putInt(riffSize).put("WAVE".encodeToByteArray())
        out.put("fmt ".encodeToByteArray()).putInt(16)
            .putShort(audioFormat.toShort())
            .putShort(channels.toShort())
            .putInt(sampleRate)
            .putInt(sampleRate * blockAlign)
            .putShort(blockAlign.toShort())
            .putShort(bitsPerSample.toShort())
        out.put("data".encodeToByteArray()).putInt(dataSize).put(dataBytes)
        if (dataSize and 1 == 1) out.put(0)
        if (trailerChunk != null) {
            out.put("LIST".encodeToByteArray()).putInt(trailerChunk.size).put(trailerChunk)
            if (trailerChunk.size and 1 == 1) out.put(0)
        }
        file.writeBytes(out.array())
        return file
    }
}
