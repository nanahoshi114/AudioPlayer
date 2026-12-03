package com.nanahoshi.audioplayer.data.split

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.Locale

internal fun splitFailure(reason: SplitFailureReason, message: String): Nothing =
    throw SplitException(reason, message)

internal inline fun <T> readSource(block: () -> T): T = try {
    block()
} catch (error: SplitException) {
    throw error
} catch (error: IOException) {
    throw SplitException(SplitFailureReason.SOURCE_UNREADABLE, "Could not read audio source", error)
}

internal inline fun <T> verifyOutput(block: () -> T): T = try {
    block()
} catch (error: IOException) {
    throw SplitException(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Could not verify chapter", error)
} catch (error: IllegalArgumentException) {
    throw SplitException(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Invalid chapter data", error)
} catch (error: IllegalStateException) {
    if (error is kotlinx.coroutines.CancellationException) throw error
    throw SplitException(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Invalid chapter data", error)
}

internal fun checkSlices(slices: List<ChapterSlice>, durationMs: Long) {
    if (slices.size < 2) splitFailure(SplitFailureReason.TOO_FEW_CHAPTERS, "Fewer than two chapters")
    if (slices.any { it.webStartMs < 0 || it.webStartMs >= it.webEndMs || it.webEndMs > durationMs } ||
        slices.zipWithNext().any { (a, b) -> a.webEndMs != b.webStartMs }
    ) {
        splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Invalid chapter intervals")
    }
}

// Divide before multiplying so PCM positions and timestamps remain exact without overflow.
internal fun scaleFloor(value: Long, multiplier: Long, divisor: Long): Long =
    Math.addExact(
        Math.multiplyExact(value / divisor, multiplier),
        Math.multiplyExact(value % divisor, multiplier) / divisor,
    )

internal fun samplesToUs(samples: Long, sampleRate: Int): Long =
    scaleFloor(samples, 1_000_000L, sampleRate.toLong())

internal suspend fun writeChapters(
    directory: File,
    names: List<String>,
    chapterCount: Int,
    requiredBytes: Long,
    write: suspend (List<File>) -> List<SplitOutput>,
): List<SplitOutput> {
    val invalidOutput = SplitFailureReason.OUTPUT_VERIFICATION_FAILED
    if (names.size != chapterCount || names.map { it.lowercase(Locale.ROOT) }.toSet().size != names.size ||
        names.any { it.isBlank() || it == "." || it == ".." || it.any { c -> c.isISOControl() || c in "/\\" } }
    ) {
        splitFailure(invalidOutput, "Invalid chapter file names")
    }
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        splitFailure(invalidOutput, "Could not create output directory")
    }
    val targets = names.map { File(directory, it) }
    if (targets.any { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) {
        splitFailure(invalidOutput, "A chapter file already exists")
    }
    if (directory.usableSpace in 1 until requiredBytes) {
        splitFailure(SplitFailureReason.INSUFFICIENT_SPACE, "Insufficient space for audio chapters")
    }

    val reserved = mutableListOf<File>()
    var staging: File? = null
    var published = false
    try {
        staging = Files.createTempDirectory(directory.toPath(), ".chapter-split-").toFile()
        val temporary = names.map { File(staging, it) }
        val outputs = write(temporary)
        for (index in targets.indices) {
            currentCoroutineContext().ensureActive()
            val target = targets[index]
            if (!target.createNewFile()) splitFailure(invalidOutput, "A chapter file already exists")
            reserved += target
            Files.move(temporary[index].toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        val result = outputs.mapIndexed { index, output -> output.copy(file = targets[index]) }
        published = true
        return result
    } catch (error: SplitException) {
        throw error
    } catch (error: IOException) {
        throw outputWriteFailure(error)
    } finally {
        if (!published) reserved.forEach { it.delete() }
        staging?.deleteRecursively()
    }
}

internal fun outputWriteFailure(error: Throwable): SplitException {
    val full = generateSequence(error) { it.cause }.any {
        it.message?.let { text -> text.contains("no space left", ignoreCase = true) || "ENOSPC" in text } == true
    }
    val reason = if (full) SplitFailureReason.INSUFFICIENT_SPACE else SplitFailureReason.OUTPUT_VERIFICATION_FAILED
    return SplitException(reason, "Could not write audio chapters", error)
}
