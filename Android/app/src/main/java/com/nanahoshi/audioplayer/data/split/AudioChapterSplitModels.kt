package com.nanahoshi.audioplayer.data.split

import java.io.File
import java.io.IOException

enum class SplitFormat { WAV, M4A, MP3 }

enum class SplitFailureReason {
    UNSUPPORTED_FORMAT,
    ALAC_UNSUPPORTED,
    OPUS_M4A_UNSUPPORTED,
    RF64_UNSUPPORTED,
    ENCRYPTED_UNSUPPORTED,
    MULTIPLE_AUDIO_TRACKS,
    COMPLEX_EDIT_LIST,
    MP3_RESERVOIR_UNSPLITTABLE,
    MP3_STREAM_PARAMS_CHANGED,
    INSUFFICIENT_SPACE,
    OUTPUT_VERIFICATION_FAILED,
    SOURCE_UNREADABLE,
    TOO_FEW_CHAPTERS,
    WAV_SIZE_OVERFLOW,
}

class SplitException(
    val reason: SplitFailureReason,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

data class ChapterSlice(val index: Int, val title: String, val webStartMs: Long, val webEndMs: Long)

data class ChapterPlan(val slices: List<ChapterSlice>, val excludedIntroMs: Long)

data class AudioContainerProbe(
    val format: SplitFormat,
    val durationMs: Long,
    val sampleRate: Int,
    val channelCount: Int,
    val mimeType: String,
    val extension: String,
)

data class SplitOutput(
    val slice: ChapterSlice,
    val actualStartUs: Long,
    val actualEndUs: Long,
    val file: File,
    val fileName: String,
    val durationMs: Long,
    val bytes: Long,
)

interface SplitProgressListener {
    fun onChapter(completed: Int, total: Int)
    fun onBytes(processed: Long, total: Long)
}

interface AudioChapterSplitter {
    suspend fun split(
        source: File,
        slices: List<ChapterSlice>,
        outputDir: File,
        fileNames: List<String>,
        listener: SplitProgressListener? = null,
    ): List<SplitOutput>
}
