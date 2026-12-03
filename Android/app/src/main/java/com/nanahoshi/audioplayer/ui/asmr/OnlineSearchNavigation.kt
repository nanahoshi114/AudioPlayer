package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.dlsite.DlsiteGenres
import com.nanahoshi.audioplayer.dlsite.DlsiteSearchSite

internal sealed interface PendingOnlineSearch {
    val id: Long

    data class WorkPiece(override val id: Long, val piece: SearchPiece) : PendingOnlineSearch
    data class BiliUploader(override val id: Long, val name: String) : PendingOnlineSearch
}

internal fun searchPieceForTag(tag: String): SearchPiece? {
    val cleaned = tag.replace("$", "").trim()
    if (cleaned.isBlank()) return null

    val genre = DlsiteGenres.all.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
        ?: DlsiteGenres.all.singleOrNull { candidate ->
            candidate.name.split('/').any { it.trim().equals(cleaned, ignoreCase = true) }
        }
    return SearchPiece(PieceKind.TAG, cleaned, genre?.id)
}

internal fun searchPieceForCircle(circle: String): SearchPiece? {
    val cleaned = circle.replace("$", "").trim()
    return cleaned.takeIf { it.isNotBlank() }?.let { SearchPiece(PieceKind.CIRCLE, it) }
}

internal fun searchPieceForVa(va: String): SearchPiece? {
    val cleaned = va.replace("$", "").trim()
    return cleaned.takeIf { it.isNotBlank() }?.let { SearchPiece(PieceKind.VA, it) }
}

internal fun shouldSkipDlsiteSearch(text: String, pieces: List<SearchPiece>): Boolean =
    text.isBlank() && pieces.isNotEmpty() && pieces.all { it.kind == PieceKind.TAG && it.genreId == null }

internal fun shouldSkipAsmrSearch(
    site: DlsiteSearchSite,
    language: OnlineLanguageFilter?,
    excludeAi: Boolean,
): Boolean = site == DlsiteSearchSite.GIRLS ||
    excludeAi ||
    (language != null && language.asmrLangToken == null)

internal data class DlsiteSearchPlan(
    val skip: Boolean,
    val keyword: String,
)

/**
 * 仅搜 DLsite 且用户只选了未映射标签时，把标签名并入关键词，避免两路同时跳过。
 */
internal fun resolveDlsiteSearchPlan(
    text: String,
    pieces: List<SearchPiece>,
    skipAsmr: Boolean,
): DlsiteSearchPlan {
    val trimmedText = text.trim()
    if (!shouldSkipDlsiteSearch(text, pieces)) {
        return DlsiteSearchPlan(skip = false, keyword = trimmedText)
    }
    if (!skipAsmr) {
        return DlsiteSearchPlan(skip = true, keyword = trimmedText)
    }
    val fallbackKeyword = pieces
        .asSequence()
        .filter { it.kind == PieceKind.TAG && it.genreId == null }
        .map { it.name.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return DlsiteSearchPlan(skip = fallbackKeyword.isBlank(), keyword = fallbackKeyword)
}
