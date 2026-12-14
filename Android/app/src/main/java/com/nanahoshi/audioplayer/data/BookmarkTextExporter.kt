package com.nanahoshi.audioplayer.data

import java.util.Locale

data class ExportableBookmark(
    val trackTitle: String?,
    val workTitle: String?,
    val positionMs: Long,
    val endPositionMs: Long?,
    val note: String,
    val subtitleExcerpt: String?,
    val createdAtMs: Long,
)

// Drop the entire affected line: paths, cookie headers and credentials may contain spaces.
private val privateText = Regex(
    """(?i)[/\\]|(?:https?|file|content|intent|data|mailto):|www\.|%2f|%5c|""" +
        """(?:bili_jct|dedeuserid|sapisid|__secure-3papisid|sid)\s*=|""" +
        """cookie|sessdata|bearer|token|authorization|api[ _-]?key|passw(?:or)?d|secret|""" +
        """(?:sign(?:ature)?|auth|sessionid|key)\s*[:=]|sk-[\w-]+|[a-z0-9_-]{32,}"""
)

internal fun safeSnapshot(value: String?): String? = value?.lineSequence()
    ?.filterNot { privateText.containsMatchIn(it) }
    ?.joinToString("\n")?.trim()?.takeIf { it.isNotEmpty() }

private fun timestamp(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    val minutes = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60)
    return if (seconds >= 3600) (seconds / 3600).toString() + ":" + minutes else minutes
}

fun formatBookmarksAsPlainText(entries: List<ExportableBookmark>, headerTitle: String? = null): String =
    buildList {
        safeSnapshot(headerTitle)?.let { add(it) }
        for (entry in entries) {
            val end = entry.endPositionMs?.takeIf { it != Long.MAX_VALUE && it > entry.positionMs.coerceAtLeast(0) }
            val time = timestamp(entry.positionMs) + (end?.let { " - " + timestamp(it) } ?: "")
            val title = listOfNotNull(safeSnapshot(entry.workTitle), safeSnapshot(entry.trackTitle))
                .distinct().joinToString(" · ")
            add(listOfNotNull("[$time] $title".trimEnd(), safeSnapshot(entry.note),
                safeSnapshot(entry.subtitleExcerpt)).joinToString("\n"))
        }
    }.joinToString("\n\n")
