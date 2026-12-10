package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.text.TextRef
import android.content.Context
import androidx.annotation.StringRes
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.playback.GeneratedSubtitles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

internal const val WHISPER_MODEL_QWEN = "qwen-audio-3.1-asr"
internal const val WHISPER_MODEL_GEMINI = "google-ai-studio"
internal const val GEMINI_WHISPER_MAX_BYTES = 2L * 1024L * 1024L * 1024L

internal const val WHISPER_MODEL_QWEN3 = "qwen3-asr"
internal const val SENSE_VOICE_MODEL = "sense-voice-small"
internal const val PARAKEET_MODEL = "parakeet-tdt-ctc-0.6b-ja"
internal const val QWEN3_ASR_MODEL = "Qwen/Qwen3-ASR-1.7B"
internal const val QWEN_FILE_MODEL = "qwen-audio-3.1-asr-flash-filetrans"

internal const val QWEN_TEMP_BYTES = 1024L * 1024L * 1024L

/** 文件转写轮询的总上限；服务端长期 RUNNING 时不能让任务永久占住串行队列。 */
internal const val QWEN_POLL_TIMEOUT_MS = 30 * 60 * 1000L
internal const val QWEN3_POLL_INTERVAL_MS = 3_000L
internal const val QWEN3_RECOVERY_GRACE_MS = 15_000L
internal val QWEN3_RETRY_BACKOFF_MS = longArrayOf(3_000L, 5_000L, 8_000L, 10_000L)

internal const val QWEN_WHISPER_BASE = "https://dashscope.aliyuncs.com"

@Serializable
internal data class Qwen3RemoteJob(val jobId: String, val statusUrl: String, val resultUrl: String)

private val qwen3RemoteJobJson = Json { ignoreUnknownKeys = true }

internal fun encodeQwen3RemoteJob(job: Qwen3RemoteJob): String = qwen3RemoteJobJson.encodeToString(job)

internal fun decodeQwen3RemoteJob(raw: String?): Qwen3RemoteJob? =
    raw?.let { runCatching { qwen3RemoteJobJson.decodeFromString<Qwen3RemoteJob>(it) }.getOrNull() }
        ?.takeIf { it.jobId.isNotBlank() && isQwen3RelativePath(it.statusUrl) && isQwen3RelativePath(it.resultUrl) }

internal fun isQwen3RelativePath(path: String): Boolean = path.startsWith('/') && !path.startsWith("//")

@StringRes
internal fun whisperModelLabelRes(model: String): Int? = when (model) {
    WHISPER_MODEL_QWEN -> R.string.settings_model_qwen_audio
    WHISPER_MODEL_GEMINI -> R.string.settings_model_google_ai_studio
    WHISPER_MODEL_QWEN3 -> R.string.settings_model_qwen3
    SENSE_VOICE_MODEL -> R.string.settings_model_sensevoice
    PARAKEET_MODEL -> R.string.settings_model_parakeet
    else -> null
}

internal fun whisperModelLabel(context: Context, model: String): String =
    whisperModelLabelRes(model)?.let { context.getString(it) } ?: SENSE_VOICE_MODEL

internal fun knownWhisperModel(model: String?): String? =
    model?.takeIf {
        it == WHISPER_MODEL_QWEN ||
            it == WHISPER_MODEL_QWEN3 ||
            it == WHISPER_MODEL_GEMINI ||
            isOnDeviceWhisperModel(it)
    }

internal fun isCloudWhisperModel(model: String?): Boolean = model == WHISPER_MODEL_QWEN || model == WHISPER_MODEL_GEMINI

internal fun isResumableQwen3Remote(job: WhisperJobEntity): Boolean =
    knownWhisperModel(job.model) == WHISPER_MODEL_QWEN3 && !job.remoteJobId.isNullOrBlank()

internal fun isResumableRemoteWhisper(job: WhisperJobEntity): Boolean =
    isResumableQwen3Remote(job) || (knownWhisperModel(job.model) == WHISPER_MODEL_QWEN && !job.remoteJobId.isNullOrBlank())

internal fun canRunWhisperJob(job: WhisperJobEntity): Boolean =
    (job.status == DownloadStatus.QUEUED ||
        (job.status == DownloadStatus.RUNNING && knownWhisperModel(job.model) != WHISPER_MODEL_GEMINI &&
            (knownWhisperModel(job.model) != WHISPER_MODEL_QWEN3 || isResumableQwen3Remote(job)))) &&
        job.fingerprint.isNotBlank() && (job.localPath != null || isResumableRemoteWhisper(job))

/** 完全在本机运行的听写模型：没有地址和 API Key，模型文件下载到手机里。 */
internal fun isOnDeviceWhisperModel(model: String?): Boolean = OfflineWhisperModel.fromId(model) != null

internal fun missingOfflineWhisperModelMessage(model: String): TextRef =
    TextRef.Res(
        R.string.whisper_error_download_model_first,
        listOf(whisperModelLabelRes(model)?.let { TextRef.Res(it) } ?: TextRef.Raw(SENSE_VOICE_MODEL)),
    )

internal fun hasActiveOfflineWhisperJob(jobs: List<WhisperJobEntity>, model: OfflineWhisperModel): Boolean =
    jobs.any {
        (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING) &&
            it.model == model.id
    }

internal fun whisperModelsMatch(stored: String?, requested: String): Boolean =
    knownWhisperModel(stored) == requested

internal fun generatedSubtitlesMatch(
    subtitles: GeneratedSubtitles,
    model: String,
    endpoint: String?,
    latestDone: WhisperJobEntity,
): Boolean {
    val origin = subtitles.origin
    return if (origin == null) {
        whisperModelsMatch(latestDone.model, model) && sameWhisperEndpoint(latestDone.endpoint, endpoint, model)
    } else {
        whisperModelsMatch(origin.model, model) && sameWhisperEndpoint(origin.endpoint, endpoint, model)
    }
}

/**
 * 比较两条听写地址是否指向同一个服务。线上接口以前要填到 `/v1`，现在只存主机基址，
 * 所以按本次请求的模型去掉 `/v1` 再比。本机模型没有地址，双方都是 null 视为同一个。
 */
internal fun sameWhisperEndpoint(a: String?, b: String?, model: String?): Boolean {
    if (a == null && b == null) return true
    val left = canonicalWhisperEndpoint(a, model) ?: return false
    return left == canonicalWhisperEndpoint(b, model)
}

internal fun canonicalWhisperEndpoint(raw: String?, model: String?): String? {
    val base = raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    return when (knownWhisperModel(model)) {
        WHISPER_MODEL_QWEN3 -> base.removeSuffix("/v1")
        WHISPER_MODEL_GEMINI -> if ("/models/" in base || base.endsWith("/models")) {
            geminiModelFromEndpoint(raw?.trim())?.let(::geminiWhisperEndpoint)
        } else base
        else -> base
    }
}

internal fun geminiWhisperEndpoint(rawModel: String?): String? {
    val model = if (rawModel.isNullOrBlank()) GEMINI_DEFAULT_MODEL else normalizeGeminiModel(rawModel) ?: return null
    return "$GEMINI_API_BASE/models/$model"
}

internal fun geminiModelFromEndpoint(endpoint: String?): String? {
    val prefix = "$GEMINI_API_BASE/models/"
    if (endpoint == null || !endpoint.startsWith(prefix)) return null
    val model = endpoint.removePrefix(prefix)
    if (model.any { it == '/' || it == '?' || it == '#' || it.isWhitespace() }) return null
    return normalizeGeminiModel(model)
}

internal fun officialWhisperBase(model: String?): String? = when (model) {
    WHISPER_MODEL_QWEN -> QWEN_WHISPER_BASE
    WHISPER_MODEL_GEMINI -> GEMINI_API_BASE
    else -> null
}

internal fun effectiveWhisperBase(model: String?, saved: String?): String? {
    val known = knownWhisperModel(model)
    if (known == WHISPER_MODEL_GEMINI) return geminiWhisperEndpoint(geminiModelFromEndpoint(saved))
    if (isCloudWhisperModel(known)) return officialWhisperBase(known)
    if (isOnDeviceWhisperModel(known)) return null
    return saved?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
}

internal fun whisperTranscriptionBase(base: String): String {
    val trimmed = base.trim().trimEnd('/')
    return if (trimmed.endsWith("/v1")) trimmed else "$trimmed/v1"
}

/** 优先名称含 qwen3-asr 的模型；单模型自定义名沿用；多模型无匹配时宁可失败也不猜，避免把音频上传给非 ASR 模型。 */
internal fun resolveQwen3Model(ids: List<String>): String {
    val cleaned = ids.map { it.trim() }.filter { it.isNotEmpty() }
    return cleaned.firstOrNull { it.contains("qwen3-asr", ignoreCase = true) }
        ?: cleaned.singleOrNull()
        ?: if (cleaned.isEmpty()) QWEN3_ASR_MODEL
        else throw WhisperException(TextRef.Res(R.string.whisper_error_model_ambiguous))
}

internal fun qwen3TranscriptText(raw: String): String {
    val marker = "<asr_text>"
    val at = raw.indexOf(marker)
    return (if (at >= 0) raw.substring(at + marker.length) else raw).trim()
}

internal fun cueFromWholeTranscript(text: String, durationMs: Long): List<WhisperCue> {
    val line = qwen3TranscriptText(text)
    if (line.isEmpty()) return emptyList()
    if (durationMs <= 1L) throw WhisperException(TextRef.Res(R.string.whisper_error_no_timestamps))
    return listOf(WhisperCue(0L, durationMs, line))
}

internal fun groupTimedPieces(pieces: List<WhisperCue>): List<WhisperCue> {
    if (pieces.isEmpty()) return emptyList()
    val cues = mutableListOf<WhisperCue>()
    val buffer = StringBuilder()
    var start = 0L
    var end = 0L
    fun flush() {
        val line = qwen3TranscriptText(buffer.toString())
        buffer.clear()
        if (line.isEmpty()) return
        val stop = if (end > start) end else start + 1
        cues += WhisperCue(start, stop, line)
    }
    for (piece in pieces) {
        if (buffer.isEmpty()) start = piece.startMs
        buffer.append(piece.text)
        end = piece.endMs
        if (buffer.lastOrNull() in QWEN3_SENTENCE_END) flush()
    }
    flush()
    return cues
}

private const val QWEN3_PAUSE_MS = 480L
private const val QWEN3_TARGET_CUE_MS = 6_000L
private const val QWEN3_TARGET_CUE_CHARS = 40
private const val QWEN3_LOOKBACK_MS = 1_500L
private const val QWEN3_SECONDARY_PAUSE_MS = 240L
private const val QWEN3_MIN_CUE_MS = 1_000L
private const val QWEN3_MIN_CUE_CHARS = 6
private const val QWEN3_HARD_MAX_CUE_MS = 10_000L
private const val QWEN3_HARD_MAX_CUE_CHARS = 50
private const val QWEN3_ASR_MARKER = "<asr_text>"

private val QWEN3_SENTENCE_END = charArrayOf('。', '！', '？', '!', '?').toSet()
private val QWEN3_SOFT_BREAK = setOf('、', '，', ',', '；', ';')
private val QWEN3_PUNCTUATION = Regex("""[\p{P}\s]+""")
private val QWEN3_OPENING_PUNCTUATION = setOf(CharCategory.START_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION)
private val QWEN3_CLOSING_PUNCTUATION = setOf(CharCategory.END_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION)
private val QWEN3_FORMAT_GAP_CATEGORIES = setOf(
    CharCategory.DASH_PUNCTUATION,
    CharCategory.START_PUNCTUATION,
    CharCategory.END_PUNCTUATION,
    CharCategory.CONNECTOR_PUNCTUATION,
    CharCategory.OTHER_PUNCTUATION,
    CharCategory.INITIAL_QUOTE_PUNCTUATION,
    CharCategory.FINAL_QUOTE_PUNCTUATION,
)

/**
 * 将 Qwen3-ASR 返回的词/字级时间戳按标点、停顿与长度限制合并为字幕条。
 * 若同时提供了完整 `rawTranscript`，优先在不改动原有词序的前提下对齐恢复标点与空格。
 */
internal fun groupQwen3TimedPieces(pieces: List<WhisperCue>, rawTranscript: String = ""): List<WhisperCue> {
    val cleaned = stripAsrTextMarker(pieces).filter { it.text.isNotBlank() }
    if (cleaned.isEmpty()) return emptyList()
    val formatted = attachTranscriptFormatting(cleaned, rawTranscript)
    val workingPieces = formatted ?: cleaned
    val insertAsciiSpaces = formatted == null
    val words = workingPieces.indices.filter { workingPieces[it].text.isNotBlank() }
    if (words.isEmpty()) return emptyList()

    return buildList {
        var first = 0
        while (first < words.size) {
            val startMs = workingPieces[words[first]].startMs
            var previous = first
            var characterCount = 0
            var hasText = false
            var sentenceEnded = false
            var endsWithSoftBreak = false
            var endsWithOpeningQuote = false
            var softBreak: Int? = null
            var shortPause: Int? = null
            var next = first
            while (next < words.size) {
                val piece = workingPieces[words[next]]
                val text = piece.text.trim()
                val punctuationOnly = QWEN3_PUNCTUATION.matches(text)
                val trailingPunctuation = punctuationOnly && text.first().category !in QWEN3_OPENING_PUNCTUATION
                val characters = text.count { !it.isWhitespace() && !it.isLowSurrogate() }
                val lastPiece = workingPieces[words[previous]]
                val gap = piece.startMs - lastPiece.endMs
                val candidateEndMs = maxOf(lastPiece.endMs, piece.endMs)
                if (hasText && !trailingPunctuation && !endsWithOpeningQuote) {
                    if (gap >= 0) {
                        if (sentenceEnded || gap >= QWEN3_PAUSE_MS) break
                        if (lastPiece.endMs - startMs >= QWEN3_MIN_CUE_MS &&
                            characterCount >= QWEN3_MIN_CUE_CHARS
                        ) {
                            if (endsWithSoftBreak) softBreak = next
                            if (gap >= QWEN3_SECONDARY_PAUSE_MS) shortPause = next
                        }
                        if (candidateEndMs - startMs > QWEN3_TARGET_CUE_MS ||
                            characterCount + characters > QWEN3_TARGET_CUE_CHARS
                        ) {
                            val earliest = lastPiece.endMs - QWEN3_LOOKBACK_MS
                            val cut = softBreak?.takeIf { workingPieces[words[it - 1]].endMs >= earliest }
                                ?: shortPause?.takeIf { workingPieces[words[it - 1]].endMs >= earliest }
                            if (cut != null) {
                                next = cut
                                break
                            }
                        }
                    }
                    if ((candidateEndMs - startMs > QWEN3_HARD_MAX_CUE_MS ||
                            characterCount + characters > QWEN3_HARD_MAX_CUE_CHARS) &&
                        (gap >= 0 || piece.startMs > startMs)
                    ) {
                        val earliest = lastPiece.endMs - QWEN3_LOOKBACK_MS
                        val cut = findBestPauseCut(workingPieces, words, first, next, startMs, earliest)
                        if (cut != null) next = cut
                        break
                    }
                }
                characterCount += characters
                hasText = hasText || !punctuationOnly
                val last = text.trimEnd { it.category in QWEN3_CLOSING_PUNCTUATION }.lastOrNull()
                sentenceEnded = last in QWEN3_SENTENCE_END || (trailingPunctuation && sentenceEnded)
                endsWithSoftBreak = last in QWEN3_SOFT_BREAK || (last == null && endsWithSoftBreak)
                endsWithOpeningQuote = text.last().category in QWEN3_OPENING_PUNCTUATION
                previous = next
                next++
            }
            var cueEndMs = startMs + 1
            for (index in first until next) {
                cueEndMs = maxOf(cueEndMs, workingPieces[words[index]].endMs)
            }
            val slice = words.subList(first, next).map { workingPieces[it] }
            val line = joinPieceTexts(slice, insertAsciiSpaces)
            if (line.isNotEmpty()) {
                add(WhisperCue(startMs, cueEndMs, line))
            }
            first = next
        }
    }
}

private fun stripAsrTextMarker(pieces: List<WhisperCue>): List<WhisperCue> {
    val markerIndex = pieces.indexOfLast { it.text.contains(QWEN3_ASR_MARKER) }
    if (markerIndex < 0) return pieces
    val markerPiece = pieces[markerIndex]
    val after = markerPiece.text.substringAfterLast(QWEN3_ASR_MARKER)
    return buildList {
        if (after.isNotBlank()) add(markerPiece.copy(text = after))
        for (index in markerIndex + 1 until pieces.size) {
            add(pieces[index])
        }
    }
}

private fun attachTranscriptFormatting(pieces: List<WhisperCue>, rawTranscript: String): List<WhisperCue>? {
    val clean = qwen3TranscriptText(rawTranscript)
    if (clean.isEmpty() || pieces.isEmpty()) return null
    val texts = ArrayList<String>(pieces.size)
    val matchStarts = IntArray(pieces.size)
    val matchEnds = IntArray(pieces.size)
    var cursor = 0
    for (index in pieces.indices) {
        val token = pieces[index].text.trim()
        if (token.isEmpty()) return null
        while (cursor < clean.length && !clean.startsWith(token, cursor, ignoreCase = true)) {
            if (!isTranscriptFormatGapChar(clean[cursor])) return null
            cursor++
        }
        if (cursor >= clean.length || !clean.startsWith(token, cursor, ignoreCase = true)) return null
        matchStarts[index] = cursor
        matchEnds[index] = cursor + token.length
        texts += clean.substring(cursor, cursor + token.length)
        cursor += token.length
    }
    val tail = clean.substring(cursor)
    if (tail.any { !isTranscriptFormatGapChar(it) }) return null

    if (matchStarts[0] > 0) {
        texts[0] = clean.substring(0, matchStarts[0]) + texts[0]
    }
    for (index in 1 until pieces.size) {
        val gap = clean.substring(matchEnds[index - 1], matchStarts[index])
        if (gap.isEmpty()) continue
        val splitAt = gap.indexOfFirst {
            it.isWhitespace() || it.category in QWEN3_OPENING_PUNCTUATION
        }
        if (splitAt < 0) {
            texts[index - 1] = texts[index - 1] + gap
        } else {
            texts[index - 1] = texts[index - 1] + gap.substring(0, splitAt)
            texts[index] = gap.substring(splitAt) + texts[index]
        }
    }
    val trimmedTail = tail.trimEnd()
    if (trimmedTail.isNotEmpty()) {
        texts[texts.lastIndex] = texts.last() + trimmedTail
    }
    return pieces.indices.map { index -> pieces[index].copy(text = texts[index]) }
}

private fun isTranscriptFormatGapChar(ch: Char): Boolean =
    ch.isWhitespace() || ch == '～' || ch == '~' || ch.category in QWEN3_FORMAT_GAP_CATEGORIES

private fun findBestPauseCut(
    pieces: List<WhisperCue>,
    words: List<Int>,
    first: Int,
    next: Int,
    startMs: Long,
    earliest: Long,
): Int? {
    var bestCut: Int? = null
    var bestPause = 0L
    var prefixChars = 0
    var prefixHasText = false
    for (left in first until next - 1) {
        val leftPiece = pieces[words[left]]
        val leftText = leftPiece.text.trim()
        val leftPunctuationOnly = QWEN3_PUNCTUATION.matches(leftText)
        prefixChars += leftText.count { !it.isWhitespace() && !it.isLowSurrogate() }
        prefixHasText = prefixHasText || !leftPunctuationOnly
        val leftEndsWithOpeningQuote = leftText.last().category in QWEN3_OPENING_PUNCTUATION
        val candidate = left + 1
        val rightPiece = pieces[words[candidate]]
        val rightText = rightPiece.text.trim()
        val rightTrailingPunctuation =
            QWEN3_PUNCTUATION.matches(rightText) && rightText.first().category !in QWEN3_OPENING_PUNCTUATION
        if (!prefixHasText || rightTrailingPunctuation || leftEndsWithOpeningQuote) continue
        if (leftPiece.endMs < earliest) continue
        if (leftPiece.endMs - startMs < QWEN3_MIN_CUE_MS || prefixChars < QWEN3_MIN_CUE_CHARS) continue
        val pause = rightPiece.startMs - leftPiece.endMs
        if (pause > 0L && pause >= bestPause) {
            bestPause = pause
            bestCut = candidate
        }
    }
    return bestCut
}

private fun joinPieceTexts(pieces: List<WhisperCue>, insertAsciiSpaces: Boolean): String {
    if (!insertAsciiSpaces) return qwen3TranscriptText(pieces.joinToString("") { it.text })
    val builder = StringBuilder()
    for (piece in pieces) {
        val part = piece.text
        if (builder.isNotEmpty() && part.isNotEmpty() && isAsciiAlphanumeric(builder.last()) && isAsciiAlphanumeric(part.first())) {
            builder.append(' ')
        }
        builder.append(part)
    }
    return qwen3TranscriptText(builder.toString())
}

private fun isAsciiAlphanumeric(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'

internal fun qwenHttpOrigin(base: String): String? {
    val trimmed = base.trim()
    if (trimmed.isEmpty()) return null
    val swapped = when {
        trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
        trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
        trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        else -> "https://$trimmed"
    }
    val uri = try {
        URI(swapped)
    } catch (_: Exception) {
        return null
    }
    val host = uri.host ?: return null
    val scheme = uri.scheme ?: return null
    val port = if (uri.port != -1) ":${uri.port}" else ""
    return "$scheme://$host$port"
}
