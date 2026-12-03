package com.nanahoshi.audioplayer.data.split

import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import java.util.Locale

class ChapterSlicePlanner {
    fun plan(chapters: List<JaChapter>, totalDurationMs: Long): ChapterPlan {
        val valid = chapters.asSequence()
            .filter { it.startMs in 0 until totalDurationMs }
            .sortedBy { it.startMs }
            .distinctBy { it.startMs }
        val boundaries = mutableListOf<JaChapter>()
        for (entry in valid) {
            val previous = boundaries.lastOrNull()
            val chapter = if (previous == null && entry.startMs < 2_000L) entry.copy(startMs = 0) else entry
            if (previous == null || chapter.startMs - previous.startMs >= 500L) {
                boundaries += chapter
            }
        }
        while (boundaries.size > 1 && totalDurationMs - boundaries.last().startMs < 500L) {
            boundaries.removeAt(boundaries.lastIndex)
        }
        if (boundaries.size < 2) {
            splitFailure(SplitFailureReason.TOO_FEW_CHAPTERS, "Fewer than two effective chapters")
        }
        val slices = boundaries.mapIndexed { index, chapter ->
            ChapterSlice(
                index + 1,
                chapter.title,
                chapter.startMs,
                boundaries.getOrNull(index + 1)?.startMs ?: totalDurationMs,
            )
        }
        return ChapterPlan(slices, boundaries.first().startMs)
    }

    fun buildChapterFileNames(slices: List<ChapterSlice>, extension: String): List<String> {
        if (extension.isEmpty() || extension.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' }) {
            splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Invalid chapter file extension")
        }
        val digits = if (slices.size >= 100) 3 else 2
        val used = mutableSetOf<String>()
        return slices.map { slice ->
            val prefix = String.format(Locale.ROOT, "%0${digits}d - ", slice.index)
            val title = slice.title
                .filterNot { it.isISOControl() || it in "\\/:*?\"<>|" }
                .replace(Regex("[\\p{Z}\\s]+"), " ")
                .trim()
                .takeUnless { it.isEmpty() || it == "." || it == ".." }
                ?: "Chapter"
            var duplicate = 1
            var candidate: String
            do {
                val suffix = if (duplicate == 1) ".$extension" else " ($duplicate).$extension"
                val budget = 200 - prefix.length - suffix.length
                if (budget <= 0) {
                    splitFailure(SplitFailureReason.OUTPUT_VERIFICATION_FAILED, "Chapter file prefix and suffix exceed the byte limit")
                }
                candidate = prefix + truncateUtf8(title, budget).trimEnd() + suffix
                duplicate++
            } while (!used.add(candidate.lowercase(Locale.ROOT)))
            candidate
        }
    }

    private fun truncateUtf8(value: String, budget: Int): String {
        var end = 0
        var bytes = 0
        while (end < value.length) {
            val codePoint = value.codePointAt(end)
            val width = when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
            if (bytes + width > budget) break
            bytes += width
            end += Character.charCount(codePoint)
        }
        return value.substring(0, end)
    }
}
