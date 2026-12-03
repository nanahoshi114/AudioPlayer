package com.nanahoshi.audioplayer.data.split

import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavChapterSplitterTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun pcm16And24PreserveEveryByteWithOddChunksAndTailSamples() {
        for (bits in listOf(16, 24)) {
            val width = bits / 8
            val format = waveFormat(1, bits, 11_025)
            val frames = 13_101
            val pcm = ByteArray(frames * width) { (it * 37 + bits).toByte() }
            val source = temporary.newFile("pcm$bits.bin")
            writeWav(source, format, pcm)
            val directory = temporary.newFolder("pcm$bits")
            val outputs = runBlocking {
                assertEquals(SplitFormat.WAV, AudioContainerProber().probe(source).format)
                AudioChapterSplitEngine().split(source, listOf(JaChapter(0, "First"), JaChapter(503, "Last")), directory)
            }
            assertEquals(502_947L, outputs.first().actualEndUs)
            assertEquals(outputs[0].actualEndUs, outputs[1].actualStartUs)
            assertEquals(samplesToUs(frames.toLong(), 11_025), outputs.last().actualEndUs)
            val data = ByteArrayOutputStream()
            for (output in outputs) {
                val chunks = chunks(output.file)
                assertArrayEquals(format, chunks.getValue("fmt "))
                assertEquals(false, chunks.containsKey("fact"))
                data.write(chunks.getValue("data"))
                assertTrue(output.file.length() % 2L == 0L)
            }
            assertArrayEquals(pcm, data.toByteArray())
        }
    }

    @Test
    fun floatAndExtensibleFloatRebuildFact() {
        for (encoding in listOf(3, 0xFFFE)) {
            val format = waveFormat(encoding, 32, 8_000)
            val pcm = ByteBuffer.allocate(8_008 * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                repeat(8_008) { putFloat((it % 127) / 127f) }
            }.array()
            val source = temporary.newFile("float$encoding.wav")
            writeWav(source, format, pcm, extraChunks = listOf("fact" to leInt(450)))
            val output = runBlocking {
                AudioChapterSplitEngine().split(
                    source, listOf(JaChapter(0, "A"), JaChapter(501, "B")), temporary.newFolder(),
                )
            }
            val chunkList = output.map { chunks(it.file) }
            assertArrayEquals(leInt(4_008), chunkList[0].getValue("fact"))
            assertArrayEquals(leInt(4_000), chunkList[1].getValue("fact"))
            assertArrayEquals(format, chunkList[0].getValue("fmt "))
            assertArrayEquals(format, chunkList[1].getValue("fmt "))
            assertArrayEquals(pcm, chunkList.flatMap { it.getValue("data").asIterable() }.toByteArray())
        }
    }

    @Test
    fun rejectsRf64UnknownGuidMultipleDataWavlAndTruncatedSamples() {
        val pcm = ByteArray(1600)
        val format = waveFormat(1, 16, 8_000)
        val unknownGuid = waveFormat(0xFFFE, 32, 8_000).apply { this[39] = 0 }
        val cases = listOf(
            temporary.newFile().apply { writeWav(this, format, pcm, signature = "RF64") } to
                SplitFailureReason.RF64_UNSUPPORTED,
            temporary.newFile().apply { writeWav(this, unknownGuid, pcm) } to SplitFailureReason.UNSUPPORTED_FORMAT,
            temporary.newFile().apply { writeWav(this, format, pcm, listOf("data" to pcm)) } to
                SplitFailureReason.UNSUPPORTED_FORMAT,
            temporary.newFile().apply { writeWav(this, format, pcm, listOf("LIST" to "wavl".toByteArray())) } to
                SplitFailureReason.UNSUPPORTED_FORMAT,
            temporary.newFile().apply { writeWav(this, format, pcm.copyOf(pcm.size - 1)) } to
                SplitFailureReason.UNSUPPORTED_FORMAT,
        )
        for ((file, reason) in cases) {
            val failure = assertThrows(SplitException::class.java) { runBlocking { AudioContainerProber().probe(file) } }
            assertEquals(reason, failure.reason)
        }
    }

    @Test
    fun preservesExistingOutputAndRollsBackOnCancellation() {
        val source = temporary.newFile().also { writeWav(it, waveFormat(1, 16, 8_000), ByteArray(16_000)) }
        val chapters = listOf(JaChapter(0, "A"), JaChapter(500, "B"))
        val directory = temporary.newFolder()
        val existing = File(directory, "02 - B.wav").apply { writeText("existing") }
        assertThrows(SplitException::class.java) {
            runBlocking { AudioChapterSplitEngine().split(source, chapters, directory) }
        }
        assertEquals("existing", existing.readText())
        assertFalse(File(directory, "01 - A.wav").exists())

        val cancelled = temporary.newFolder()
        val cancelFirst = object : SplitProgressListener {
            override fun onChapter(completed: Int, total: Int) {
                throw kotlinx.coroutines.CancellationException("test")
            }

            override fun onBytes(processed: Long, total: Long) = Unit
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking { AudioChapterSplitEngine().split(source, chapters, cancelled, cancelFirst) }
        }
        assertTrue(cancelled.list().orEmpty().isEmpty())
    }

    private fun waveFormat(encoding: Int, bits: Int, sampleRate: Int): ByteArray =
        ByteBuffer.allocate(if (encoding == 0xFFFE) 40 else 16).order(ByteOrder.LITTLE_ENDIAN).apply {
            val width = bits / 8
            putShort(encoding.toShort())
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * width)
            putShort(width.toShort())
            putShort(bits.toShort())
            if (encoding == 0xFFFE) {
                putShort(22)
                putShort(bits.toShort())
                putInt(4)
                put(byteArrayOf(3, 0, 0, 0, 0, 0, 0x10, 0, -128, 0, 0, -86, 0, 0x38, -101, 0x71))
            }
        }.array()

    private fun writeWav(
        file: File, format: ByteArray, pcm: ByteArray,
        extraChunks: List<Pair<String, ByteArray>> = emptyList(),
        signature: String = "RIFF",
    ) {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray())
        val chunks = listOf(
            "JUNK" to byteArrayOf(42),
            "fmt " to format,
            "LIST" to "INFO ".toByteArray(),
        ) + extraChunks + listOf("data" to pcm)
        for ((name, data) in chunks) {
            body.write(name.toByteArray())
            body.write(leInt(data.size))
            body.write(data)
            if (data.size and 1 != 0) body.write(0)
        }
        file.outputStream().use {
            it.write(signature.toByteArray())
            it.write(leInt(body.size()))
            body.writeTo(it)
        }
    }

    private fun chunks(file: File): Map<String, ByteArray> = RandomAccessFile(file, "r").use { input ->
        input.seek(4)
        assertEquals(input.length() - 8L, Integer.toUnsignedLong(Integer.reverseBytes(input.readInt())))
        input.seek(12)
        buildMap {
            while (input.filePointer < input.length()) {
                val name = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                val size = Integer.reverseBytes(input.readInt())
                put(name, ByteArray(size).also { input.readFully(it) })
                if (size and 1 != 0) assertEquals(0, input.readUnsignedByte())
            }
        }
    }

    private fun leInt(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}
