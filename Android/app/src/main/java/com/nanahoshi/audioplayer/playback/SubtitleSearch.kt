package com.nanahoshi.audioplayer.playback

import java.text.Normalizer

data class SubtitleSearchMatch(val cueIndex: Int, val cue: SubtitleCue)

private fun normalized(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

internal fun matchesSubtitleText(text: String, query: String) =
    normalized(text).contains(normalized(query).trim(), ignoreCase = true)

fun searchSubtitleCues(
    cues: List<SubtitleCue>,
    query: String,
    displayMode: SubtitleDisplayMode = SubtitleDisplayMode.BILINGUAL,
): List<SubtitleSearchMatch> {
    val needle = normalized(query).trim()
    if (needle.isEmpty()) return emptyList()
    return cues.mapIndexedNotNull { index, cue ->
        fun matches(line: String) = normalized(line).contains(needle, ignoreCase = true)
        val matched = when (displayMode) {
            SubtitleDisplayMode.ORIGINAL -> matches(cue.text)
            SubtitleDisplayMode.TRANSLATED -> matches(cue.line(true))
            SubtitleDisplayMode.BILINGUAL -> matches(cue.text) || matches(cue.translation.orEmpty())
        }
        if (matched) SubtitleSearchMatch(index, cue) else null
    }
}

fun findHighlightRanges(text: String, query: String): List<IntRange> {
    val needle = normalized(query).trim()
    if (needle.isEmpty()) return emptyList()
    val folded = normalized(text)
    // Map normalized UTF-16 units back to whole source code points. Combining marks
    // (including half-width kana voicing marks) may revise the previous prefix.
    val changed = folded != text
    val starts = IntArray(if (changed) folded.length else 0)
    val ends = IntArray(starts.size)
    if (changed) {
        var i = 0
        var offset = 0
        while (i < text.length) {
            val start = i
            var part: String
            do {
                i += Character.charCount(text.codePointAt(i))
                part = normalized(text.substring(start, i))
                // Extend a composing sequence (kana, Hangul, accents) until it aligns.
                if (folded.startsWith(part, offset)) break
                if (i == text.length || i - start > 64) return emptyList()
            } while (true)
            repeat(part.length) {
                starts[offset] = start
                ends[offset++] = i - 1
            }
        }
        if (offset != folded.length) return emptyList()
    }
    return buildList {
        var from = 0
        while (true) {
            val index = folded.indexOf(needle, from, ignoreCase = true)
            if (index < 0) break
            from = index + needle.length
            val range = if (!changed) index until from else starts[index]..ends[from - 1]
            if (lastOrNull() != range) add(range)
        }
    }
}
