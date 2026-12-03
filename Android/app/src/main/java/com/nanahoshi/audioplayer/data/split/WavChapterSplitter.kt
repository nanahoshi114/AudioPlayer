package com.nanahoshi.audioplayer.data.split

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

private const val UINT_MAX = 0xFFFF_FFFFL
private const val COPY_BLOCK = 1024L * 1024L
private val FLOAT_GUID = byteArrayOf(3, 0, 0, 0, 0, 0, 0x10, 0, -128, 0, 0, -86, 0, 0x38, -101, 0x71)
private val PCM_GUID = FLOAT_GUID.clone().apply { this[0] = 1 }

internal data class WavLayout(
    val fmt: ByteArray,
    val floatingPoint: Boolean,
    val sampleRate: Int,
    val channels: Int,
    val blockAlign: Int,
    val dataOffset: Long,
    val dataSize: Long,
) {
    val frames get() = dataSize / blockAlign
    val durationMs get() = scaleFloor(frames, 1_000L, sampleRate.toLong())

    fun headerSize(): Long = 12L + 8 + fmt.size + (fmt.size and 1) + (if (floatingPoint) 12 else 0) + 8
}

internal fun readWav(input: RandomAccessFile, checkActive: () -> Unit): WavLayout {
    val unsupported = SplitFailureReason.UNSUPPORTED_FORMAT
    fun malformed(message: String): Nothing = splitFailure(unsupported, message)
    input.seek(0)
    val riff = input.readInt()
    if (riff == fourCc("RF64")) splitFailure(SplitFailureReason.RF64_UNSUPPORTED, "RF64 is unsupported")
    val riffEnd = input.readLeUInt() + 8
    if (riff != fourCc("RIFF") || input.readInt() != fourCc("WAVE") ||
        riffEnd !in 12..input.length()
    ) malformed("Invalid RIFF/WAVE header")

    var fmt: ByteArray? = null
    var dataOffset = -1L
    var dataSize = 0L
    while (input.filePointer < riffEnd) {
        checkActive()
        if (riffEnd - input.filePointer < 8) malformed("Truncated WAVE chunk header")
        val type = input.readInt()
        val size = input.readLeUInt()
        val body = input.filePointer
        val next = body + size + (size and 1)
        if (next > riffEnd) malformed("Truncated WAVE chunk")
        when (type) {
            fourCc("fmt ") -> {
                if (fmt != null || size !in 16..(18L + 0xFFFFL)) malformed("Invalid WAVE format chunk")
                fmt = ByteArray(size.toInt()).also { input.readFully(it) }
            }
            fourCc("data") -> {
                if (dataOffset >= 0) malformed("Multiple WAVE data chunks")
                dataOffset = body
                dataSize = size
            }
            fourCc("LIST") -> if (size >= 4 && input.readInt() == fourCc("wavl")) {
                malformed("WAVE sample lists are unsupported")
            }
        }
        input.seek(next)
    }

    val format = fmt ?: malformed("Missing WAVE format chunk")
    val fields = ByteBuffer.wrap(format).order(ByteOrder.LITTLE_ENDIAN)
    val encoding = fields.getShort(0).toInt() and 0xFFFF
    val channels = fields.getShort(2).toInt() and 0xFFFF
    val sampleRate = fields.getInt(4)
    val blockAlign = fields.getShort(12).toInt() and 0xFFFF
    val floatingPoint = when (encoding) {
        1 -> false
        3 -> true
        0xFFFE -> {
            if (format.size < 40) malformed("Truncated WAVE extensible format")
            val extensionSize = fields.getShort(16).toInt() and 0xFFFF
            if (extensionSize < 22 || format.size < 18 + extensionSize) malformed("Invalid WAVE extensible size")
            val guid = format.copyOfRange(24, 40)
            when {
                guid.contentEquals(PCM_GUID) -> false
                guid.contentEquals(FLOAT_GUID) -> true
                else -> malformed("Unsupported WAVE extensible subtype")
            }
        }
        else -> malformed("Compressed WAVE is unsupported")
    }
    if (channels <= 0 || sampleRate <= 0 || blockAlign <= 0 || dataOffset < 0 ||
        dataSize <= 0 || dataSize % blockAlign != 0L
    ) malformed("Invalid WAVE sample layout")
    return WavLayout(format, floatingPoint, sampleRate, channels, blockAlign, dataOffset, dataSize)
}

class WavChapterSplitter : AudioChapterSplitter {
    override suspend fun split(
        source: File,
        slices: List<ChapterSlice>,
        outputDir: File,
        fileNames: List<String>,
        listener: SplitProgressListener?,
    ): List<SplitOutput> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        readSource { RandomAccessFile(source, "r") }.use { input ->
            val wav = readSource { readWav(input) { context.ensureActive() } }
            checkSlices(slices, wav.durationMs)
            val boundaries = (slices.map { it.webStartMs } + slices.last().webEndMs)
                .mapIndexed { index, ms ->
                    if (index == slices.size && ms == wav.durationMs) wav.frames
                    else scaleFloor(ms, wav.sampleRate.toLong(), 1_000L)
                }
            val sizes = boundaries.zipWithNext { start, end ->
                if (end <= start) splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Empty WAVE chapter")
                val bytes = (end - start) * wav.blockAlign
                if (wav.headerSize() + bytes + (bytes and 1) - 8 > UINT_MAX) {
                    splitFailure(SplitFailureReason.WAV_SIZE_OVERFLOW, "Chapter exceeds RIFF size limit")
                }
                bytes
            }
            val total = sizes.sum()
            var processed = 0L
            writeChapters(outputDir, fileNames, slices.size, total + (wav.headerSize() + 1) * slices.size) { files ->
                files.mapIndexed { index, file ->
                    val bytes = sizes[index]
                    val start = boundaries[index]
                    val end = boundaries[index + 1]
                    FileOutputStream(file).use { output ->
                        val header = DataOutputStream(output)
                        header.writeInt(fourCc("RIFF"))
                        header.writeLeInt(wav.headerSize() + bytes + (bytes and 1) - 8)
                        header.writeInt(fourCc("WAVE"))
                        header.writeInt(fourCc("fmt "))
                        header.writeLeInt(wav.fmt.size.toLong())
                        header.write(wav.fmt)
                        if (wav.fmt.size and 1 != 0) header.writeByte(0)
                        if (wav.floatingPoint) {
                            header.writeInt(fourCc("fact"))
                            header.writeLeInt(4)
                            header.writeLeInt(end - start)
                        }
                        header.writeInt(fourCc("data"))
                        header.writeLeInt(bytes)
                        copyPcm(input.channel, output.channel, wav.dataOffset + start * wav.blockAlign, bytes) {
                            processed += it
                            listener?.onBytes(processed, total)
                        }
                        if (bytes and 1 != 0L) header.writeByte(0)
                    }
                    verifyOutput {
                        val result = RandomAccessFile(file, "r").use { readWav(it) { context.ensureActive() } }
                        check(result.dataSize == bytes && result.fmt.contentEquals(wav.fmt))
                    }
                    val startUs = samplesToUs(start, wav.sampleRate)
                    val endUs = samplesToUs(end, wav.sampleRate)
                    listener?.onChapter(index + 1, slices.size)
                    SplitOutput(slices[index], startUs, endUs, file, file.name, (endUs - startUs) / 1_000L, file.length())
                }
            }
        }
    }
}

private suspend fun copyPcm(
    source: FileChannel,
    destination: FileChannel,
    start: Long,
    length: Long,
    onBytes: (Long) -> Unit,
) {
    val context = currentCoroutineContext()
    var copied = 0L
    var stalled = 0
    var buffer: ByteBuffer? = null
    while (copied < length) {
        context.ensureActive()
        val remaining = length - copied
        val fallback = buffer
        val count = if (fallback == null) {
            source.transferTo(start + copied, minOf(COPY_BLOCK, remaining), destination).also {
                stalled = if (it == 0L) stalled + 1 else 0
                if (stalled >= 2) buffer = ByteBuffer.allocate(64 * 1024)
            }
        } else {
            fallback.clear()
            fallback.limit(minOf(fallback.capacity().toLong(), remaining).toInt())
            val read = readSource { source.read(fallback, start + copied) }
            if (read <= 0) splitFailure(SplitFailureReason.SOURCE_UNREADABLE, "Truncated WAVE sample data")
            fallback.flip()
            while (fallback.hasRemaining()) {
                context.ensureActive()
                destination.write(fallback)
            }
            read.toLong()
        }
        copied += count
        if (count > 0) onBytes(count)
    }
}

internal fun fourCc(value: String): Int = value.fold(0) { code, c -> (code shl 8) or c.code }

private fun RandomAccessFile.readLeUInt(): Long = Integer.reverseBytes(readInt()).toLong() and UINT_MAX

private fun DataOutputStream.writeLeInt(value: Long) = writeInt(Integer.reverseBytes(value.toInt()))
