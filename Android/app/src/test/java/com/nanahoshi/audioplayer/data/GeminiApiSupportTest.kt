package com.nanahoshi.audioplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiApiSupportTest {
    @Test
    fun modelNormalizationPreservesSafeIdsAndResolvesRetiredModels() {
        assertEquals(GEMINI_DEFAULT_MODEL, normalizeGeminiModel("  models/Gemini-2.5-Pro "))
        assertEquals("gemini-3.5-flash-lite", normalizeGeminiModel("gemini-2.5-flash"))
        assertEquals("gemini_custom.v1..rc", normalizeGeminiModel("gemini_custom.v1..rc"))
        for (invalid in listOf("", ".", "..", "models/", "models/../other", "a?alt=sse", "a#b", "a:b", "a%2Fb", "a\nb")) {
            assertNull(invalid, normalizeGeminiModel(invalid))
        }
    }

    @Test
    fun thinkingAndSafetyAreSharedByBothGeminiCallers() {
        assertEquals(mapOf("thinkingLevel" to "low"), geminiThinkingConfig(GEMINI_DEFAULT_MODEL, false, "high"))
        assertEquals(mapOf("thinkingLevel" to "medium"), geminiThinkingConfig(GEMINI_DEFAULT_MODEL, true, "invalid"))
        assertEquals(mapOf("thinkingBudget" to 24_576), geminiThinkingConfig("gemini-2.5-flash-lite", true, "high"))

        val settings = buildGeminiSafetySettings().jsonObjects()
        assertEquals(4, settings.size)
        assertEquals(GEMINI_SAFETY_CATEGORIES, settings.map { it.jsonString("category") })
        assertTrue(settings.all { it.jsonString("threshold") == "BLOCK_NONE" })
    }

    @Test
    fun http400ReadsStructuredReasonsAndOtherCodesKeepTheirOwnMeaning() {
        val key = """{"error":{"details":[null,{"reason":"API_KEY_INVALID"}]}}"""
        val limit = """{"error":{"details":[{"reason":"RATE_LIMIT_EXCEEDED"}]}}"""
        assertEquals(GeminiHttpErrorKind.AUTH, classifyGeminiHttpError(400, key))
        assertEquals(GeminiHttpErrorKind.RATE_LIMITED, classifyGeminiHttpError(400, limit))
        assertEquals(GeminiHttpErrorKind.BAD_REQUEST, classifyGeminiHttpError(400, "API_KEY_INVALID"))
        assertEquals(GeminiHttpErrorKind.AUTH, classifyGeminiHttpError(401, null))
        assertEquals(GeminiHttpErrorKind.AUTH, classifyGeminiHttpError(403, null))
        assertEquals(GeminiHttpErrorKind.MODEL_NOT_FOUND, classifyGeminiHttpError(404, null))
        assertEquals(GeminiHttpErrorKind.RATE_LIMITED, classifyGeminiHttpError(429, null))
        for (code in listOf(500, 502, 503, 504)) {
            assertEquals(GeminiHttpErrorKind.TRANSIENT, classifyGeminiHttpError(code, null))
        }
        assertEquals(GeminiHttpErrorKind.SERVER, classifyGeminiHttpError(307, null))
    }

    @Test
    fun headersAndDiagnosticsRejectOrStripSecrets() {
        assertTrue("sample-key_123".isValidHttpHeaderValue())
        for (invalid in listOf("", "abc\r\nx: y", "abc\u0000", "a\u007f", "café")) {
            assertFalse(invalid.isValidHttpHeaderValue())
        }
        val sanitized = sanitizeGeminiErrorText(
            "bad https://example.test/file?key=sample-key Bearer bearer-secret sample-key",
            "sample-key",
        )
        assertEquals("bad", sanitized)
        assertEquals(1500, sanitizeGeminiErrorText("x".repeat(2000), "").length)
    }

    @Test
    fun sharedJsonHelpersSkipThoughtsAndBalanceQuotedBraces() {
        val parts = parseJsonArrayOrNull("""[null,{"thought":true,"text":"hidden"},{"text":"one "},{"text":2},{"text":"two"}]""")
        assertEquals("one two", extractGeminiNonThoughtText(parts))
        val objectText = """{"a":"\"}","b":{"c":1}}"""
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(objectText, extractJsonObject("Intro $fence" + "json\n$objectText\n$fence suffix"))
        assertNull(extractJsonObject("""{"a":"}" """))
    }
}
