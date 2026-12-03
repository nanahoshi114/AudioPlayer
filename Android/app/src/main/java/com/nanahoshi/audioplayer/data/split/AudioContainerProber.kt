package com.nanahoshi.audioplayer.data.split

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

class AudioContainerProber {
    suspend fun probe(source: File): AudioContainerProbe = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val checkActive = { context.ensureActive() }
        readSource {
            RandomAccessFile(source, "r").use { input ->
                val length = input.length()
                val first = if (length >= 4) input.readInt() else 0
                val second = if (length >= 8) input.readInt() else 0
                val third = if (length >= 12) input.readInt() else 0
                when {
                    first == fourCc("RF64") && third == fourCc("WAVE") ->
                        splitFailure(SplitFailureReason.RF64_UNSUPPORTED, "RF64 is unsupported")
                    first == fourCc("RIFF") && third == fourCc("WAVE") -> {
                        val wav = readWav(input, checkActive)
                        AudioContainerProbe(SplitFormat.WAV, wav.durationMs, wav.sampleRate, wav.channels, "audio/wav", "wav")
                    }
                    second == fourCc("ftyp") -> probeM4a(source, checkActive)
                    first ushr 8 == 0x494433 || Mp3Header.parse(first) != null -> probeMp3(input, checkActive)
                    else -> splitFailure(SplitFailureReason.UNSUPPORTED_FORMAT, "Unsupported audio container")
                }
            }
        }
    }
}
