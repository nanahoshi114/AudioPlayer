package com.nanahoshi.audioplayer.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com"
internal const val GEMINI_DEFAULT_MODEL = "gemini-3.8-flash"

private val GEMINI_CODE_FENCE = Regex("```[a-zA-Z]*")
private val GEMINI_ERROR_URL = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://|www\.)[^\s"'<>]+""")
private val GEMINI_BEARER = Regex("""(?i)\bbearer[ \t]+[^\s"'<>]+""")

private val GEMINI_MODEL_ID = Regex("^[A-Za-z0-9._-]+$")

internal val GEMINI_SAFETY_CATEGORIES = listOf(
    "HARM_CATEGORY_HARASSMENT",
    "HARM_CATEGORY_HATE_SPEECH",
    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
    "HARM_CATEGORY_DANGEROUS_CONTENT",
)

internal const val GEMINI_SAFETY_THRESHOLD_RELAXED = "BLOCK_NONE"

internal fun resolveGeminiModel(model: String): String = when (model.lowercase()) {
    "gemini-2.5-pro" -> GEMINI_DEFAULT_MODEL
    "gemini-2.5-flash" -> "gemini-3.5-flash-lite"
    else -> model
}

internal fun normalizeGeminiModel(raw: String): String? {
    val stripped = raw.trim().removePrefix("models/")
    if (stripped.isEmpty() || stripped == "." || stripped == "..") return null
    return stripped.takeIf { GEMINI_MODEL_ID.matches(it) }?.let(::resolveGeminiModel)
}

internal fun geminiThinkingConfig(
    model: String,
    enabled: Boolean,
    effort: String,
): Map<String, Any> {
    val level = TranslatePlatform.GOOGLE_AI_STUDIO.effortOrDefault(effort)
    val lower = resolveGeminiModel(model).lowercase()
    if (lower.startsWith("gemini-2.5-")) {
        val budget = if (!enabled) {
            if (lower.startsWith("gemini-2.5-pro")) 1024 else 0
        } else {
            when (level) {
                "low" -> 1024
                "high" -> 24_576
                else -> 8192
            }
        }
        return mapOf("thinkingBudget" to budget)
    }
    return mapOf("thinkingLevel" to if (enabled) level else "low")
}

internal val GEMINI_BLOCKED_FINISH_REASONS = setOf(
    "SAFETY",
    "PROHIBITED_CONTENT",
    "BLOCKLIST",
    "SPII",
    "RECITATION",
    "ESCALATION",
    "IMAGE_SAFETY",
    "IMAGE_PROHIBITED_CONTENT",
    "IMAGE_RECITATION",
)

internal fun String.isValidHttpHeaderValue(): Boolean =
    isNotEmpty() && all { it == '\t' || it in '\u0020'..'\u007e' }

internal fun buildGeminiSafetySettings(): JsonArray = buildJsonArray {
    for (category in GEMINI_SAFETY_CATEGORIES) {
        add(buildJsonObject {
            put("category", category)
            put("threshold", GEMINI_SAFETY_THRESHOLD_RELAXED)
        })
    }
}

internal enum class GeminiHttpErrorKind { AUTH, RATE_LIMITED, MODEL_NOT_FOUND, BAD_REQUEST, TRANSIENT, SERVER }

internal fun classifyGeminiHttpError(code: Int, errorBody: String?): GeminiHttpErrorKind = when (code) {
    400 -> {
        val reasons = parseJsonObjectOrNull(errorBody)?.jsonObject("error")
            ?.jsonObjects("details").orEmpty().mapNotNull { it.jsonString("reason") }
        when {
            reasons.any { it.startsWith("API_KEY_") } -> GeminiHttpErrorKind.AUTH
            "RATE_LIMIT_EXCEEDED" in reasons -> GeminiHttpErrorKind.RATE_LIMITED
            else -> GeminiHttpErrorKind.BAD_REQUEST
        }
    }
    401, 403 -> GeminiHttpErrorKind.AUTH
    404 -> GeminiHttpErrorKind.MODEL_NOT_FOUND
    429 -> GeminiHttpErrorKind.RATE_LIMITED
    500, 502, 503, 504 -> GeminiHttpErrorKind.TRANSIENT
    else -> GeminiHttpErrorKind.SERVER
}

internal fun extractGeminiNonThoughtText(parts: JsonArray?): String = buildString {
    for (part in parts.jsonObjects()) {
        if (part.jsonBool("thought") != true) append(part["text"].jsonTextOrNull().orEmpty())
    }
}

internal fun sanitizeGeminiErrorText(text: String, token: String): String {
    val withoutUrls = text.replace(GEMINI_BEARER, "").replace(GEMINI_ERROR_URL, "")
    return (if (token.isEmpty()) withoutUrls else withoutUrls.replace(token, ""))
        .trim().take(1500).trimEnd()
}

/** 剥掉任意位置的代码围栏，取首个配平的 JSON 对象；字符串内的花括号和转义引号不参与配平。 */
internal fun extractJsonObject(raw: String): String? {
    val cleaned = raw.replace(GEMINI_CODE_FENCE, "").replace("```", "")
    val start = cleaned.indexOf('{').takeIf { it >= 0 } ?: return null
    var depth = 0
    var inString = false
    var escaped = false
    for (index in start until cleaned.length) {
        val ch = cleaned[index]
        if (inString) {
            when {
                escaped -> escaped = false
                ch == '\\' -> escaped = true
                ch == '"' -> inString = false
            }
        } else when (ch) {
            '"' -> inString = true
            '{' -> depth++
            '}' -> if (--depth == 0) return cleaned.substring(start, index + 1)
        }
    }
    return null
}

