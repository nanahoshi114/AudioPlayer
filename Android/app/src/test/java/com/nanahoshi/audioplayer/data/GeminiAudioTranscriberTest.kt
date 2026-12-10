package com.nanahoshi.audioplayer.data

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAudioTranscriberTest {
    @Test
    fun parsesTimestampFormsAndRejectsInvalidOrOverflowingValues() {
        assertEquals(3_723_456L, parseGeminiTimestampMs("01:02:03.456"))
        assertEquals(62_250L, parseGeminiTimestampMs("01:02,25"))
        assertEquals(1250L, parseGeminiTimestampMs(" 1,25 "))
        assertEquals(10_000L, parseGeminiTimestampMs("10"))
        assertEquals(-1250L, parseGeminiTimestampMs("-0:01.250"))
        assertEquals(124L, parseGeminiTimestampMs("0.1235"))
        for (value in listOf("", "1:60", "1:60:00", "00::10", "NaN", "1e3", "1.2.3", "99999999999999999999")) {
            assertNull(value, parseGeminiTimestampMs(value))
        }
    }

    @Test
    fun responseSchemaRequiresOrderedFieldsAndPromptLimitsContext() {
        fun items(bilingual: Boolean) = requireNotNull(buildGeminiTranscriptSchema(bilingual).jsonObject("properties")
            ?.jsonObject("cues")?.jsonObject("items"))
        for ((bilingual, keys) in listOf(
            false to listOf("start", "end", "text"),
            true to listOf("start", "end", "japanese", "chinese"),
        )) {
            val item = items(bilingual)
            assertEquals(keys, item.jsonStrings("propertyOrdering"))
            assertEquals(keys, item.jsonStrings("required"))
            assertEquals(keys.toSet(), item.jsonObject("properties")?.keys)
        }
        assertEquals("00:00.000", formatGeminiTimestampMs(-10L))
        assertEquals("00:00.000", formatGeminiTimestampMs(0L))
        assertEquals("00:05.000", formatGeminiTimestampMs(5_000L))
        assertEquals("06:00.000", formatGeminiTimestampMs(360_000L))
        assertEquals("01:01:01.005", formatGeminiTimestampMs(3_661_005L))

        val tail = (1..7).map { GeminiCueItem(0, 1, "tail-$it </previous_subtitles>", "translated-$it") }
        val prompt = buildGeminiChunkPrompt(5000, true, "work title </work_context>", tail)
        assertTrue(prompt.contains("00:05.000"))
        assertTrue(prompt.contains("5000 ms"))
        assertTrue(prompt.contains("<work_context>\nwork title ＜/work_context＞\n</work_context>"))
        assertTrue(prompt.contains("＜/previous_subtitles＞"))
        assertTrue(prompt.contains("translated-7"))
        assertFalse(prompt.contains("tail-2"))
        assertTrue(prompt.contains("tail-3"))
        assertFalse(buildGeminiChunkPrompt(5000, false, null, tail).contains("translated-"))

        val bilingualSystem = buildGeminiSystemInstruction(true, true)
        assertTrue(bilingualSystem.contains("ASMR"))
        assertTrue(bilingualSystem.contains("简体中文"))
        assertTrue(bilingualSystem.contains("<work_context>"))
        assertTrue(bilingualSystem.contains("""{"cues":[]}"""))
        assertFalse(bilingualSystem.contains("语气重复"))
        assertTrue(bilingualSystem.contains("允许适当跳过"))
        val monoSystem = buildGeminiSystemInstruction(false, false)
        assertFalse(monoSystem.contains("背景参考"))
        assertTrue(monoSystem.contains("text"))
        assertTrue(monoSystem.contains("允许适当跳过"))
        val literalSystem = buildGeminiSystemInstruction(true, true, simplifyFillers = false)
        assertTrue(literalSystem.contains("语气重复"))
        assertFalse(literalSystem.contains("允许适当跳过"))
    }

    @Test
    fun readsMultilineSseAndFlushesLastEventWhileIgnoringThoughtParts() {
        val sse = """
            : ping
            event: message
            data: {"candidates":[{"content":
            data: {"parts":[{"thought":true,"text":"hidden"},{"text":"{\"cues\":"}]}}]}

            data: {"candidates":[{"content":{"parts":[{"text":"[]}"}]},"finishReason":"STOP"}]}

            data: [DONE]
        """.trimIndent()
        val deltas = mutableListOf<Int>()
        val outcome = sse.reader().buffered().use { parseGeminiSseStream(it, deltas::add) }
        assertEquals("""{"cues":[]}""", outcome.text)
        assertEquals(outcome.text.length, deltas.sum())
        assertEquals("STOP", outcome.finishReason)
        assertNull(outcome.blockReason)
        assertFalse(outcome.malformed)

        val withoutTerminator = """data: {"candidates":[{"finishReason":"MAX_TOKENS"}]}"""
        assertEquals("MAX_TOKENS", withoutTerminator.reader().buffered().use { parseGeminiSseStream(it) }.finishReason)
    }

    @Test
    fun detectsSseBlockAndMalformedEvents() {
        val blocked = """data: {"promptFeedback":{"blockReason":"SAFETY"}}"""
        assertEquals("SAFETY", blocked.reader().buffered().use { parseGeminiSseStream(it) }.blockReason)
        val sse = "data: broken\n\ndata: " + """{"candidates":[{"finishReason":"PROHIBITED_CONTENT"}]}"""
        val result = sse.reader().buffered().use { parseGeminiSseStream(it) }
        assertTrue(result.malformed)
        assertEquals("PROHIBITED_CONTENT", result.finishReason)
    }

    @Test
    fun clampsDropsAndRepairsCues() {
        val raw = """{"cues":[
            {"start":"3.999","end":"3","text":"near end"},
            {"start":"-1.25","end":"1.5","text":"early"},
            {"start":"2","end":"100","text":"clamped"},
            {"start":"1.6","end":"1.6","text":"fixed"},
            {"start":"4","end":"5","text":"past end"}
        ]}""".trimIndent()
        assertEquals(GeminiChunkParse.Success(listOf(
            GeminiCueItem(0, 1500, "early"),
            GeminiCueItem(1600, 3600, "fixed"),
            GeminiCueItem(2000, 4000, "clamped"),
            GeminiCueItem(3999, 4000, "near end"),
        )), parseGeminiChunkCues(raw, 4000, false))
        assertEquals(GeminiChunkParse.Success(emptyList()), parseGeminiChunkCues("""{"cues":[]}""", 4000, true))
        assertEquals(GeminiChunkParse.Malformed, parseGeminiChunkCues("", 4000, false))
        assertEquals(GeminiChunkParse.Malformed, parseGeminiChunkCues("""{"cues":[{"text":"x"}]}""", 4000, false))
        assertEquals(GeminiChunkParse.Malformed, parseGeminiChunkCues("""{"cues":[{"start":"0","end":"1","text":"  "}]}""", 4000, false))
        assertEquals(GeminiChunkParse.Malformed, parseGeminiChunkCues("""{"cues":[{"start":"0","end":"1","japanese":"  ","chinese":""}]}""", 4000, true))
    }

    @Test
    fun bilingualResultRequiresTranslationForEveryJapaneseCue() {
        val good = """{"start":"0","end":"1","japanese":"こんにちは","chinese":"你好"}"""
        assertEquals(GeminiChunkParse.Success(listOf(GeminiCueItem(0, 1000, "こんにちは", "你好"))),
            parseGeminiChunkCues("""{"cues":[$good]}""", 3000, true))
        for (chinese in listOf("", ""","chinese":"  """", ""","chinese":null""", ""","chinese":5""")) {
            val missing = """{"start":"1","end":"2","japanese":"またね"$chinese}"""
            assertEquals(GeminiChunkParse.MissingTranslation, parseGeminiChunkCues("""{"cues":[$good,$missing]}""", 3000, true))
        }
    }

    @Test
    fun catchesConsecutiveAndDistributedRepetitionAtTheirThresholds() {
        fun parse(lines: List<String>): GeminiChunkParse {
            val payload = buildJsonObject {
                put("cues", buildJsonArray {
                    for ((index, line) in lines.withIndex()) add(buildJsonObject {
                        put("start", index.toString())
                        put("end", (index + 1).toString())
                        put("text", line)
                    })
                })
            }
            return parseGeminiChunkCues(payload.toString(), 100_000, false)
        }
        val normalLoop = listOf("Ｈｅｌｌｏ！", "hello", "HELLO.", "hello", "hello？", "hello")
        val normalStreakRes = parse(normalLoop)
        assertEquals(
            GeminiChunkParse.RepetitionLoop(
                RepetitionLoopStats(reason = "streak", shortCue = false, textLen = 5, streak = 6, count = 6, totalCues = 6),
            ),
            normalStreakRes,
        )
        assertTrue(parse(normalLoop.take(5)) is GeminiChunkParse.Success)

        val distributedNormal = (1..8).flatMap { listOf("またあした", "line $it", "other $it") }
        assertEquals(
            GeminiChunkParse.RepetitionLoop(
                RepetitionLoopStats(reason = "distributed", shortCue = false, textLen = 5, streak = 1, count = 8, totalCues = 24),
            ),
            parse(distributedNormal),
        )
        assertTrue(parse(distributedNormal + listOf("9", "10", "11")) is GeminiChunkParse.Success)

        val shortLoop = listOf("んっ！", "んっ", "んっ…", "んっ？", "んっ", "んっ！", "んっ", "んっ", "んっ。", "んっ", "んっ", "んっ")
        assertTrue(parse(shortLoop.take(11)) is GeminiChunkParse.Success)
        assertEquals(
            GeminiChunkParse.RepetitionLoop(
                RepetitionLoopStats(reason = "streak", shortCue = true, textLen = 2, streak = 12, count = 12, totalCues = 12),
            ),
            parse(shortLoop),
        )

        val shortDistributedPass15 = (1..13).flatMap { listOf("うん", "line-$it") } + listOf("うん", "うん")
        assertTrue(parse(shortDistributedPass15) is GeminiChunkParse.Success)
        val shortDistributedHit16 = (1..16).flatMap { listOf("うん", "line-$it") }
        assertEquals(
            GeminiChunkParse.RepetitionLoop(
                RepetitionLoopStats(reason = "distributed", shortCue = true, textLen = 2, streak = 1, count = 16, totalCues = 32),
            ),
            parse(shortDistributedHit16),
        )
        assertTrue(parse(shortDistributedHit16 + listOf("extra-tail")) is GeminiChunkParse.Success)
    }

    @Test
    fun overlapUsesTemporalAndJapaneseSimilarityAndKeepsOneWholeBilingualCue() {
        val early = GeminiCueItem(3000, 4200, "same greeting", "early")
        val prior = GeminiCueItem(8200, 9500, "ｈｅｌｌｏ！！", "previous translation")
        val next = GeminiCueItem(8500, 10_300, "hello again", "next translation")
        val later = GeminiCueItem(15_000, 16_000, "hello again", "later")
        assertEquals(listOf(early, next, later), mergeGeminiChunkCues(
            listOf(early, prior), listOf(next, later), 0, 10_000, 6000, 20_000,
        ))
        val jaccardLeft = GeminiCueItem(6000, 7100, "abcdefghi", "prior")
        val jaccardRight = GeminiCueItem(6100, 7200, "abcdefghz", "next")
        assertEquals(listOf(jaccardLeft), mergeGeminiChunkCues(
            listOf(jaccardLeft), listOf(jaccardRight), 0, 10_000, 6000, 20_000,
        ))
        val firstBackchannel = GeminiCueItem(6200, 6600, "うん", "嗯")
        val secondBackchannel = GeminiCueItem(9000, 9500, "うん", "嗯")
        assertEquals(listOf(firstBackchannel, secondBackchannel), mergeGeminiChunkCues(
            listOf(firstBackchannel), listOf(secondBackchannel), 0, 10_000, 6000, 20_000,
        ))

        val disjointShort = GeminiCueItem(6000, 6400, "そう", "是吗")
        val disjointLong = GeminiCueItem(7000, 7600, "そうだね", "是啊")
        assertEquals(listOf(disjointShort, disjointLong), mergeGeminiChunkCues(
            listOf(disjointShort), listOf(disjointLong), 0, 10_000, 5000, 20_000,
        ))

        val shortInterjection = GeminiCueItem(6200, 6500, "あ", "啊")
        val longSentence = GeminiCueItem(6700, 8500, "あ、おはよう、今日はいい天気だね", "啊，早安，今天天气真好")
        assertEquals(listOf(shortInterjection, longSentence), mergeGeminiChunkCues(
            listOf(shortInterjection), listOf(longSentence), 0, 10_000, 5000, 20_000,
        ))

        val overlappingShort = GeminiCueItem(8200, 8600, "そう", "是吗")
        val overlappingLong = GeminiCueItem(8250, 8800, "そうだね", "是啊")
        assertEquals(listOf(overlappingLong), mergeGeminiChunkCues(
            listOf(overlappingShort), listOf(overlappingLong), 0, 10_000, 5000, 20_000,
        ))
    }

    @Test
    fun chunkDoneFractionWaitsForCompletionWhenDurationUnknown() {
        assertNull(geminiChunkDoneFraction(null, chunkEndMs = 300_000L, lastKnownEndMs = 300_000L, allCompleted = false))
        assertNull(geminiChunkDoneFraction(0L, chunkEndMs = 300_000L, lastKnownEndMs = 300_000L, allCompleted = false))
        assertEquals(1f, geminiChunkDoneFraction(null, chunkEndMs = 600_000L, lastKnownEndMs = 600_000L, allCompleted = true)!!, 1e-6f)
        assertEquals(0.6f, geminiChunkDoneFraction(1_000_000L, chunkEndMs = 500_000L, lastKnownEndMs = 1_000_000L, allCompleted = false)!!, 1e-6f)
    }

    @Test
    fun seamResolvesOverlappingFragmentsButKeepsUnmatchedSpeech() {
        val left = GeminiCueItem(8100, 9200, "partial", "left")
        val right = GeminiCueItem(8200, 9800, "different fragment", "right")
        val unique = GeminiCueItem(9900, 10_000, "unique", "unique translation")
        val beforeSeam = GeminiCueItem(7000, 7600, "before seam", "before")
        val unreliableEarly = GeminiCueItem(7150, 7800, "other words", "other")
        assertEquals(listOf(beforeSeam, right, unique), mergeGeminiChunkCues(
            listOf(beforeSeam, left, unique), listOf(unreliableEarly, right), 0, 10_000, 6000, 20_000,
        ))
    }

    @Test
    fun acceptsOnlySameOriginUploadUrlsAndSafeFileNames() {
        val base = GEMINI_API_BASE.toHttpUrl()
        assertTrue(isSameGoogleApiOrigin("$GEMINI_API_BASE/upload/v1beta/files?upload_id=sample", base))
        assertTrue(isSameGoogleApiOrigin("https://generativelanguage.googleapis.com:443/v1beta/files/a", base))
        for (url in listOf(
            "http://generativelanguage.googleapis.com/upload",
            "https://generativelanguage.googleapis.com:444/upload",
            "https://generativelanguage.googleapis.com.example.test/upload",
            "https://user@generativelanguage.googleapis.com/upload",
            "$GEMINI_API_BASE/upload#fragment",
            "/upload",
        )) assertFalse(url, isSameGoogleApiOrigin(url, base))
        assertTrue(isValidGeminiFileName("files/audio-1-v2"))
        assertTrue(isValidGeminiFileName("files/" + "a".repeat(40)))
        for (name in listOf(
            "files/", "files/.", "files/..", "files/-abc", "files/abc-", "files/Audio",
            "files/audio_1.v2", "files/" + "a".repeat(41), "files/a/b", "files/a?b", "files/a%2Fb", "v1beta/files/a",
        )) {
            assertFalse(name, isValidGeminiFileName(name))
        }
    }

    @Test
    fun mapsAudioMimeAndSniffsWebm() {
        val expected = mapOf(
            "mp3" to "audio/mp3", "m4a" to "audio/m4a", "aac" to "audio/aac", "wav" to "audio/wav",
            "ogg" to "audio/ogg", "opus" to "audio/opus", "flac" to "audio/flac", "webm" to "audio/webm",
        )
        for ((ext, mime) in expected) assertEquals(mime, audioMimeTypeForExtension(ext))
        assertNull(audioMimeTypeForExtension("zip"))
        assertNull(audioMimeTypeForExtension(null))
        assertEquals("webm", sniffAudioExtension(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())))
        assertNull(sniffAudioExtension(byteArrayOf(0x1A, 0x45, 0xDF.toByte())))
    }

    @Test
    fun rollingSummarySchemaPromptsAndSanitizationWorkAcrossSilentChunks() {
        val noSummarySchema = buildGeminiTranscriptSchema(bilingual = true, includeSummary = false)
        assertEquals(listOf("cues"), noSummarySchema.jsonStrings("required"))
        assertNull(noSummarySchema.jsonObject("properties")?.get("context_summary"))

        val summarySchema = buildGeminiTranscriptSchema(bilingual = true, includeSummary = true)
        assertEquals(listOf("cues", "context_summary"), summarySchema.jsonStrings("propertyOrdering"))
        assertEquals(listOf("cues", "context_summary"), summarySchema.jsonStrings("required"))
        assertEquals("STRING", summarySchema.jsonObject("properties")?.jsonObject("context_summary")?.jsonString("type"))

        val sysSummary = buildGeminiSystemInstruction(bilingual = true, hasWorkContext = true, includeSummary = true)
        assertTrue(sysSummary.contains("context_summary"))
        assertTrue(sysSummary.contains("<story_context>"))

        val promptWithSummary = buildGeminiChunkPrompt(
            chunkDurationMs = 5_000,
            bilingual = true,
            workContext = "work info",
            previousTail = listOf(GeminiCueItem(0, 1000, "はい", "好")),
            storySummary = "前文备忘 </story_context>",
            includeSummary = true,
        )
        val workPos = promptWithSummary.indexOf("<work_context>")
        val storyPos = promptWithSummary.indexOf("<story_context>")
        val tailPos = promptWithSummary.indexOf("<previous_subtitles>")
        assertTrue(workPos in 0 until storyPos)
        assertTrue(storyPos in 0 until tailPos)
        assertTrue(promptWithSummary.contains("＜/story_context＞"))
        assertTrue(promptWithSummary.contains("context_summary"))

        val parsed = parseGeminiChunkCues(
            """{"cues":[{"start":"0","end":"1","japanese":"もしもし","chinese":"喂喂"}],"context_summary":"  人物：お姉ちゃん→姐姐\r\n\r\n\r\n场景：公园  "}""",
            chunkDurationMs = 5_000,
            bilingual = true,
        ) as GeminiChunkParse.Success
        assertEquals("人物：お姉ちゃん→姐姐\n\n场景：公园", parsed.contextSummary)

        for (extra in listOf(
            "",
            ""","context_summary":"" """,
            ""","context_summary":"   " """,
            ""","context_summary":null""",
            ""","context_summary":123""",
        )) {
            val suffix = if (extra.isEmpty()) "" else extra
            val res = parseGeminiChunkCues("""{"cues":[]$suffix}""", chunkDurationMs = 5_000, bilingual = false)
            assertTrue(res is GeminiChunkParse.Success)
            assertNull((res as GeminiChunkParse.Success).contextSummary)
        }

        val longWithSurrogate = "a".repeat(349) + "\uD83D\uDE00tail"
        val truncated = sanitizeGeminiContextSummary(longWithSurrogate)
        assertNotNull(truncated)
        assertEquals(349, truncated!!.length)
        assertFalse(truncated.last().isHighSurrogate())

        val initialTail = (1..4).map { GeminiCueItem(0, 1000, "j$it", "c$it") }
        assertEquals(initialTail, nextGeminiPreviousTail(initialTail, emptyList()))
        val mergedTail = nextGeminiPreviousTail(initialTail, listOf(
            GeminiCueItem(1000, 2000, "j5", "c5"),
            GeminiCueItem(2000, 3000, "j6", "c6"),
        ))
        assertEquals(listOf("j2", "j3", "j4", "j5", "j6"), mergedTail.map { it.text })
    }
}
