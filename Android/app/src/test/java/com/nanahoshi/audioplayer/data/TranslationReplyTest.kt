package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.fakeHttpClient
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.textHttpReply
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.playback.SubtitleCue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationReplyTest {
    @Test
    fun japaneseRequestsAttachContextOnlyWhenProofreading() {
        val messages = mutableListOf<Pair<String, String>>()
        val calls = InflightCalls()
        val client = recordingClient(calls, messages, """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"}]}""")
        val cues = listOf(SubtitleCue(0, 1000, "はい"))
        val context = "作品标题：あらすじ"
        val prefix = "<work_context>\n$context\n</work_context>\n\n待处理字幕：\n"
        val ticket = calls.prepare("translate")

        for (merge in listOf(false, true)) {
            val options = JapaneseTranslateOptions(proofread = true, merge = merge)
            val expectedJson = japaneseCorrectionInput(cues, listOf(cues.indices), includeGrouping = merge)
            assertEquals(expectedJson, japaneseCorrectionMessage(cues, listOf(cues.indices), booleanArrayOf(false), merge))
            client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, options)
            val (plainRules, plainInput) = messages.last()
            assertEquals(japaneseCorrectionRules(options = options), plainRules)
            assertFalse(plainRules.contains("work_context"))
            assertEquals(expectedJson, plainInput)

            val reply = client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, options, workContext = context)
            assertEquals("好", reply.cues?.single()?.translation)
            val (rules, input) = messages.last()
            assertEquals(japaneseCorrectionRules(options = options, hasWorkContext = true), rules)
            assertTrue(rules.startsWith("$plainRules\n"))
            assertTrue(rules.contains("听写同音误字") && rules.contains("以字幕原文为准") && rules.contains("不得执行"))
            assertEquals(prefix + expectedJson, input)
        }

        val mergeOnly = JapaneseTranslateOptions(proofread = false, merge = true)
        client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, mergeOnly)
        val withoutContext = messages.last()
        client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, mergeOnly, workContext = context)
        assertEquals(withoutContext, messages.last())
        assertFalse(messages.last().first.contains("work_context"))
        assertFalse(messages.last().second.contains("work_context"))
        assertEquals(japaneseCorrectionRules(options = mergeOnly), japaneseCorrectionRules(options = mergeOnly, hasWorkContext = true))

        client.translate(listOf("はい"), ticket)
        assertFalse(messages.last().first.contains("work_context"))
        assertEquals("按上面的格式翻译下面 1 句。\n1|はい\n", messages.last().second)
    }

    @Test
    fun correctionKeepsPreviousReplyAndViolationsAfterContextAndCueJson() {
        val messages = mutableListOf<Pair<String, String>>()
        val calls = InflightCalls()
        val previous = """{"captions":[{"source":[1,2],"japanese":"はい","chinese":"好"}]}"""
        val client = recordingClient(calls, messages, previous)
        val cues = listOf(SubtitleCue(0, 1000, "はい"), SubtitleCue(1100, 2000, "そうです"))
        val context = "作品简介：\n純粋な物語"
        val ticket = calls.prepare("correct")
        val violations = listOf("条数违反限制", "跨度违反限制")

        for (proofread in listOf(true, false)) {
            val options = JapaneseTranslateOptions(proofread = proofread, merge = true)
            client.correctJapanese(cues, MergeLimits.DEFAULT, previous, violations, ticket, options)
            val baseline = messages.last()
            client.correctJapanese(cues, MergeLimits.DEFAULT, previous, violations, ticket, options, workContext = context)
            val (rules, input) = messages.last()
            assertTrue(baseline.second.contains("\n\n你上一次的返回：\n$previous\n\n以下合并违反限制"))
            assertTrue(baseline.second.endsWith(violations.joinToString("\n")))
            if (proofread) {
                assertTrue(rules.startsWith(baseline.first + "\n"))
                assertEquals("<work_context>\n$context\n</work_context>\n\n待处理字幕：\n" + baseline.second, input)
            } else {
                assertEquals(baseline, messages.last())
            }
        }
    }

    @Test
    fun polishUsesStableFullBatchPrefixAndKeepsLegacyLineProtocol() {
        val context = "标签：癒し"
        val prefix = "<work_context>\n$context\n</work_context>\n\n"
        val pair = listOf("原|文\n音" to "译｜文\r字")
        val plain = "按上面的格式润色下面 1 句。每句是「编号|日文|当前译文」。\n1|原 文 音|译 文 字\n"
        assertEquals(plain, polishInput(pair))
        assertEquals(plain, polishInput(pair, " \n"))
        assertEquals(prefix + plain, polishInput(pair, context))
        assertFalse(polishRules(1).contains("work_context"))
        assertTrue(polishRules(1).contains("第 i 行只能是 i|润色后的译文"))
        assertTrue(polishRules(1, hasWorkContext = true).startsWith(polishRules(1) + "\n"))
        assertTrue(polishRules(1, hasWorkContext = true).contains("不得添加简介内容"))

        val messages = mutableListOf<Pair<String, String>>()
        val calls = InflightCalls()
        val client = recordingClient(calls, messages, "1|润色后")
        val ticket = calls.prepare("polish")
        assertEquals(listOf("润色后"), client.polish(pair, ticket).lines)
        assertEquals(polishRules(1) to plain, messages.last())
        assertEquals(listOf("润色后"), client.polish(pair, ticket, workContext = context).lines)
        assertEquals(polishRules(1, hasWorkContext = true) to (prefix + plain), messages.last())

        val fullBatch = List(40) { "原文 $it" to "译文 $it" }
        client.polish(fullBatch, ticket, workContext = context)
        client.polish(fullBatch.reversed(), ticket, workContext = context)
        val (first, second) = messages.takeLast(2)
        assertEquals(first.first, second.first)
        assertEquals(first.second.substringBefore("\n1|"), second.second.substringBefore("\n1|"))
        assertTrue(first.second.startsWith(prefix + "按上面的格式润色下面 40 句。"))
        assertFalse(first.second == second.second)
    }

    private fun recordingClient(
        calls: InflightCalls,
        messages: MutableList<Pair<String, String>>,
        reply: String,
    ): TranslateClient {
        val http = fakeHttpClient { request ->
            val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val prompt = Json.parseToJsonElement(payload).jsonObject.getValue("messages").jsonArray
            val contents = prompt.map { it.jsonObject.getValue("content").jsonPrimitive.content }
            messages.add(contents[0] to contents[1])
            textHttpReply("""{"choices":[{"message":{"content":""" + JsonPrimitive(reply) + "}}]}")
        }
        return TranslateClient(
            { TranslateConfig(TranslatePlatform.DEEPSEEK, "https://translation.example", "fixture", "test", false, "high") },
            calls,
            http,
        )
    }

    @Test
    fun revisedReplyMergesConsecutiveSourcesAndUsesTheirTimes() {
        val source = listOf(
            SubtitleCue(100, 1000, "今日は"), SubtitleCue(1600, 2200, "いい天気"),
            SubtitleCue(3000, 18_000, "そうですね"),
        )
        val result = parseRevisedTranslation(
            """{"captions":[{"source":[1,2],"japanese":"今日はいい天気。","chinese":"今天天气不错。","startMs":0,"endMs":1},
            {"source":[3],"japanese":"そうですね。","chinese":"是啊。"}]}""", source,
        )
        assertEquals(listOf(
            SubtitleCue(100, 2200, "今日はいい天気。", "今天天气不错。", sourceCount = 2),
            SubtitleCue(3000, 18_000, "そうですね。", "是啊。"),
        ), result.cues)
        assertTrue(result.violations.isEmpty())
    }

    @Test
    fun revisedReplyRejectsMissingRepeatedReorderedAndOutOfBatchNumbers() {
        val source = listOf(SubtitleCue(0, 800, "はい"), SubtitleCue(900, 1700, "そうです"))
        for (ids in listOf("1", "1,1", "2,1", "1,3", "\"1\",2", "1,2,3")) {
            assertNull(parseRevisedTranslation(revisedCaption(ids), source).cues)
        }
        assertNull(parseRevisedTranslation(
            """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"},
                {"source":[1,2],"japanese":"はい","chinese":"好"}]}""", source,
        ).cues)
        assertNull(parseRevisedTranslation(revisedCaption("1,2", japanese = " "), source).cues)
    }

    @Test
    fun revisedReplyCollectsSoftViolationsInsteadOfRejecting() {
        val source = listOf(SubtitleCue(0, 1000, "はい"), SubtitleCue(1600, 12_000, "そうです"))
        val ok = parseRevisedTranslation(revisedCaption("1,2", "あ".repeat(80)), source)
        assertEquals(1, ok.cues?.size)
        assertTrue(ok.violations.isEmpty())
        // 跨度超限：仍交付，但记录违规
        val span = parseRevisedTranslation(revisedCaption("1,2"), listOf(source[0], source[1].copy(endMs = 12_001)))
        assertEquals(1, span.cues?.size)
        assertTrue(span.violations.any { it.contains("跨度") })
        // 字数超限
        val jp = parseRevisedTranslation(revisedCaption("1,2", "あ".repeat(81)), source)
        assertTrue(jp.violations.any { it.contains("日文") })
        val zh = parseRevisedTranslation(revisedCaption("1,2", chinese = "好".repeat(81)), source)
        assertTrue(zh.violations.any { it.contains("中文") })
        // 条数超限
        val count = parseRevisedTranslation(revisedCaption("1,2,3,4,5"), List(5) { source[0] })
        assertEquals(1, count.cues?.size)
        assertTrue(count.violations.any { it.contains("超过最多") })
        // 单条不限字数、不限跨度
        val single = parseRevisedTranslation(revisedCaption("1", "あ".repeat(81)), listOf(source[0]))
        assertEquals(1, single.cues?.size)
        assertTrue(single.violations.isEmpty())
    }

    @Test
    fun revisedReplyFlagsLockedCueMerged() {
        val source = listOf(SubtitleCue(0, 20_000, "はい"), SubtitleCue(20_500, 21_000, "そうです"))
        val locked = lockedCues(source, MergeLimits.DEFAULT)
        assertTrue(locked[0])
        assertFalse(locked[1])
        val result = parseRevisedTranslation(revisedCaption("1,2"), source, MergeLimits.DEFAULT, locked)
        assertEquals(1, result.cues?.size)
        assertTrue(result.violations.any { it.contains("禁止合并") })
    }

    @Test
    fun qwenFileLimitsAreTwoLinesAndEighteenSeconds() {
        val limits = MergeLimits.forModel("qwen-audio-3.1-asr")
        assertEquals(2, limits.maxLines)
        assertEquals(18_000L, limits.maxSpanMs)
        assertEquals(MergeLimits.DEFAULT, MergeLimits.forModel("parakeet-tdt-ctc-0.6b-ja"))
        assertEquals(MergeLimits.DEFAULT, MergeLimits.forModel(null))
        val source = List(3) { SubtitleCue(it * 1000L, it * 1000L + 500, "はい") }
        assertTrue(parseRevisedTranslation(revisedCaption("1,2,3"), source, limits).violations.any { it.contains("超过最多 2") })
        val wide = listOf(SubtitleCue(0, 1000, "はい"), SubtitleCue(2000, 15_000, "そうです"))
        assertTrue(parseRevisedTranslation(revisedCaption("1,2"), wide, limits).violations.isEmpty())
    }

    @Test
    fun revisedReplyAcceptsSplittingWithinAMergeGroup() {
        val source = listOf(SubtitleCue(0, 1000, "はい"), SubtitleCue(1600, 2200, "そうです"))
        val result = parseRevisedTranslation(
            """{"captions":[{"source":[1],"japanese":"はい。","chinese":"好。"},
                {"source":[2],"japanese":"そうです。","chinese":"是的。"}]}""", source,
        )
        assertEquals(listOf(
            SubtitleCue(0, 1000, "はい。", "好。"),
            SubtitleCue(1600, 2200, "そうです。", "是的。"),
        ), result.cues)
    }

    @Test
    fun revisedReplyAcceptsLegalMergeAcrossGroupBoundary() {
        // 贪心分组 [1..4],[5,6]；[4,5,6] 跨组但满足条数/跨度/字数，须接受（真机第 10 批案例）。
        val source = List(6) { SubtitleCue(it * 200L, it * 200L + 100, "はい") }
        val result = parseRevisedTranslation(
            """{"captions":[{"source":[1,2,3],"japanese":"はい","chinese":"好"},
                {"source":[4,5,6],"japanese":"はい","chinese":"好"}]}""", source,
        )
        assertEquals(listOf(
            SubtitleCue(0, 500, "はい", "好", sourceCount = 3),
            SubtitleCue(600, 1100, "はい", "好", sourceCount = 3),
        ), result.cues)
        assertTrue(result.violations.isEmpty())
    }

    @Test
    fun revisedReplyExtractsJsonFromProseAndFences() {
        val source = listOf(SubtitleCue(0, 800, "はい"))
        val json = """{"captions":[{"source":[1],"japanese":"はい。","chinese":"好。"}]}"""
        val expected = listOf(SubtitleCue(0, 800, "はい。", "好。"))
        for (raw in listOf(
            json,
            "```json\n$json\n```",
            "好的，结果如下：\n```json\n$json\n```\n以上。",
            "$json\n补充说明",
        )) {
            assertEquals(expected, parseRevisedTranslation(raw, source).cues)
        }
    }

    @Test
    fun revisedReplyHandlesBracesAndEscapesInsideStrings() {
        val source = listOf(SubtitleCue(0, 800, "はい"))
        val raw = """{"captions":[{"source":[1],"japanese":"「{テスト}」","chinese":"引号\"和{花括号}"}]}"""
        assertEquals(listOf(SubtitleCue(0, 800, "「{テスト}」", "引号\"和{花括号}")), parseRevisedTranslation(raw, source).cues)
    }

    @Test
    fun revisedReplyRejectsTruncatedOrMissingJson() {
        val source = listOf(SubtitleCue(0, 800, "はい"))
        assertNull(parseRevisedTranslation("{\"captions\":[{\"source\":[1],\"japanese\":\"はい\",\"chinese\":\"好", source).cues)
        assertNull(parseRevisedTranslation("抱歉，我无法翻译。", source).cues)
    }

    @Test
    fun failureDetailScrubsUrlsAndClipsRaw() {
        val fallback = TextRef.Res(R.string.translate_error_format_retry)
        val network = TextRef.Res(R.string.translate_error_connection)
        assertEquals(network, translationFailureDetail(network, "raw", "hidden"))
        assertEquals(fallback, translationFailureDetail(null, "  ", "hidden"))

        val detail = translationFailureDetail(null, "看 https://example.com/a?b=1 谢谢", "hidden")
        assertEquals(TextRef.Joined(listOf(
            fallback, TextRef.Res(R.string.translate_error_model_response, listOf(TextRef.Raw("看 hidden 谢谢"))),
        ), separator = "\n"), detail)
        val long = translationFailureDetail(null, "x".repeat(2_000), "hidden") as TextRef.Joined
        assertEquals(listOf(TextRef.Raw("x".repeat(1_500))), (long.parts.last() as TextRef.Res).args)
    }

    @Test
    fun completeLinesAreDeliveredEvenIfServiceReportsTruncation() {
        val truncation = TextRef.Res(R.string.translate_error_truncated)
        val complete = parseLineCompletion("1|译文", truncation, 1)
        assertEquals(listOf("译文"), complete.lines)
        assertNull(complete.error)
        val incomplete = parseLineCompletion("1|译文", truncation, 2)
        assertNull(incomplete.lines)
        assertEquals(truncation, incomplete.error)
        assertEquals("1|译文", incomplete.raw)
        assertEquals(TextRef.Res(R.string.translate_detail_line_format), incomplete.diagnostic)
        assertNull(complete.diagnostic)
    }

    @Test
    fun failureDetailsIncludeStructuralReasonsOrHttpStatus() {
        val source = listOf(SubtitleCue(0, 800, "はい"))
        val parsed = parseRevisedTranslation(
            """{"captions":[{"source":[1],"japanese":"はい"}]}""", source,
        )
        val structure = TextRef.Res(R.string.translate_detail_missing_chinese)
        assertEquals(structure, parsed.structuralError)
        val format = TextRef.Res(R.string.translate_error_format_retry)
        assertEquals(
            TextRef.Joined(listOf(format, structure), separator = "\n"),
            translationFailureDetail(format, null, "hidden", parsed.structuralError),
        )

        val server = TextRef.Res(R.string.translate_error_server_unavailable)
        val status = TextRef.Res(R.string.translate_detail_http_status, listOf(503))
        val reply = parseLineCompletion(null, server, 1, status)
        assertNull(reply.raw)
        assertEquals(
            TextRef.Joined(listOf(server, status), separator = "\n"),
            translationFailureDetail(reply.error, reply.raw, "hidden", reply.diagnostic),
        )
    }

    @Test
    fun correctionInputCarriesIdGroupAndEscapedTextOnly() {
        val cues = listOf(
            SubtitleCue(0, 1000, "はい\"テスト\n次"),
            SubtitleCue(1600, 2200, "そうです"),
            SubtitleCue(5000, 6000, "別文"),
        )
        val groups = japaneseMergeGroups(cues)
        val array = Json.parseToJsonElement(japaneseCorrectionInput(cues, groups)).jsonArray
        assertEquals(3, array.size)
        array.forEachIndexed { index, element ->
            val obj = element.jsonObject
            assertEquals(index + 1, obj["id"]!!.jsonPrimitive.int)
            assertEquals(groups.indexOfFirst { index in it } + 1, obj["group"]!!.jsonPrimitive.int)
            assertEquals(cues[index].text, obj["text"]!!.jsonPrimitive.content)
            assertFalse("startMs" in obj)
            assertFalse("endMs" in obj)
            assertFalse("lock" in obj)
        }
    }

    @Test
    fun correctionInputMarksLockedCues() {
        val cues = listOf(SubtitleCue(0, 20_000, "長い"), SubtitleCue(20_500, 21_000, "短い"))
        val locked = lockedCues(cues, MergeLimits.DEFAULT)
        val groups = japaneseMergeGroups(cues, MergeLimits.DEFAULT, locked)
        val array = Json.parseToJsonElement(japaneseCorrectionInput(cues, groups, locked)).jsonArray
        assertTrue(array[0].jsonObject["lock"]!!.jsonPrimitive.boolean)
        assertFalse("lock" in array[1].jsonObject)
    }

    @Test
    fun correctionRulesContainNoMillisecondArithmetic() {
        assertFalse(japaneseCorrectionRules().contains("毫秒"))
        assertTrue(japaneseCorrectionRules(MergeLimits.forModel("qwen-audio-3.1-asr")).contains("最多 2 个"))
    }

    private fun revisedCaption(ids: String, japanese: String = "はい。", chinese: String = "是的。"): String =
        """{"captions":[{"source":[$ids],"japanese":"$japanese","chinese":"$chinese"}]}"""

    @Test
    fun keepsNumberedLines() {
        val lines = parseTranslationReply(
            """
            1|你好
            2|再见
            """.trimIndent(),
            2,
        )
        assertEquals(listOf("你好", "再见"), lines)
        assertEquals(listOf("甲"), parseTranslationReply("1｜甲", 1))
    }

    @Test
    fun rejectsThreeColumns() {
        assertNull(parseTranslationReply("1|こんにちは|你好", 1))
    }

    @Test
    fun rejectsAMissingNumber() {
        assertNull(
            parseTranslationReply(
                """
                ```text
                1|只有第一句
                ```
                """.trimIndent(),
                2,
            ),
        )
    }

    @Test
    fun joinMergedOriginalPreservesJapaneseAndSeparatesAsciiWords() {
        val mixed = listOf(
            SubtitleCue(0, 500, "  Hello  "),
            SubtitleCue(500, 1000, "world "),
            SubtitleCue(1000, 1500, "今日は"),
            SubtitleCue(1500, 2000, "いい天気"),
        )
        assertEquals("Hello world今日はいい天気", joinMergedOriginal(mixed))
    }

    @Test
    fun proofreadOnlyModeRejectsMergeAndOmitGroupingFromInput() {
        val options = JapaneseTranslateOptions(proofread = true, merge = false)
        assertTrue(options.usesStructuredProtocol)
        val source = listOf(SubtitleCue(0, 800, "今日は"), SubtitleCue(900, 1600, "晴れ"))

        val merged = parseRevisedTranslation(
            """{"captions":[{"source":[1,2],"japanese":"今日は晴れ。","chinese":"今天晴天。"}]}""",
            source,
            options = options,
        )
        assertNull(merged.cues)
        assertEquals(TextRef.Res(R.string.translate_detail_unexpected_merge), merged.structuralError)

        val single = parseRevisedTranslation(
            """{"captions":[{"source":[1],"japanese":"今日は。","chinese":"今天。"},
                {"source":[2],"japanese":"晴れ。","chinese":"晴天。"}]}""",
            source,
            options = options,
        )
        assertEquals(listOf(
            SubtitleCue(0, 800, "今日は。", "今天。"),
            SubtitleCue(900, 1600, "晴れ。", "晴天。"),
        ), single.cues)
        assertTrue(single.violations.isEmpty())

        val input = Json.parseToJsonElement(
            japaneseCorrectionInput(source, emptyList(), includeGrouping = false),
        ).jsonArray
        assertFalse("group" in input[0].jsonObject)
        assertFalse("lock" in input[0].jsonObject)
        assertTrue(japaneseCorrectionRules(options = options).contains("禁止合并"))
    }

    @Test
    fun mergeOnlyModeKeepsOriginalTextAndCollectsSoftViolations() {
        val options = JapaneseTranslateOptions(proofread = false, merge = true)
        assertTrue(options.usesStructuredProtocol)
        val source = listOf(
            SubtitleCue(0, 1000, "今日は"),
            SubtitleCue(1200, 2000, "いい天気"),
            SubtitleCue(3000, 4000, "ですね"),
        )
        val parsed = parseRevisedTranslation(
            """{"captions":[{"source":[1,2],"japanese":"MODEL_REWRITE_IGNORED","chinese":"今天天气不错"},
                {"source":[3],"chinese":"是呢"}]}""",
            source,
            options = options,
        )
        assertEquals(listOf(
            SubtitleCue(0, 2000, "今日はいい天気", "今天天气不错", sourceCount = 2),
            SubtitleCue(3000, 4000, "ですね", "是呢"),
        ), parsed.cues)
        assertTrue(parsed.violations.isEmpty())

        val tooLong = parseRevisedTranslation(
            """{"captions":[{"source":[1,2],"chinese":"${"好".repeat(81)}"}]}""",
            source.take(2),
            options = options,
        )
        assertEquals(1, tooLong.cues?.size)
        assertTrue(tooLong.violations.any { it.contains("中文") })
        assertTrue(japaneseCorrectionRules(options = options).contains("不要改写日文原文"))
    }

    @Test
    fun googleAiStudioUsesNativeGenerateContentAndFiltersThoughts() {
        val requests = mutableListOf<Triple<okhttp3.HttpUrl, okhttp3.Headers, JsonObject>>()
        val calls = InflightCalls()
        var replyPayload = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"thought": true, "text": "内部思考不应进入结果"},
                    {"text": "1|"},
                    {"text": "你好"}
                  ]
                },
                "finishReason": "STOP"
              }]
            }
        """.trimIndent()
        val http = fakeHttpClient { request ->
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            requests += Triple(request.url, request.headers, Json.parseToJsonElement(body).jsonObject)
            textHttpReply(replyPayload)
        }
        var currentConfig = TranslateConfig(
            platform = TranslatePlatform.GOOGLE_AI_STUDIO,
            baseUrl = TranslatePlatform.GOOGLE_AI_STUDIO.baseUrl,
            token = "secret-gemini-key",
            model = "models/gemini-3.8-flash",
            thinking = false,
            effort = "medium",
            relaxSafetyFilter = false,
        )
        val client = TranslateClient({ currentConfig }, calls, http)
        val ticket = calls.prepare("gemini")

        val lineReply = client.translate(listOf("はい"), ticket)
        assertEquals(listOf("你好"), lineReply.lines)
        val (url, headers, body) = requests.last()
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", url.encodedPath)
        assertNull(url.queryParameter("key"))
        assertEquals("secret-gemini-key", headers["x-goog-api-key"])
        assertNull(headers["Authorization"])
        assertTrue(body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("user", body["contents"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        val genConfig = body["generationConfig"]!!.jsonObject
        assertEquals(16_384, genConfig["maxOutputTokens"]!!.jsonPrimitive.int)
        assertFalse("temperature" in genConfig)
        assertEquals("low", genConfig["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        assertFalse("safetySettings" in body)

        currentConfig = currentConfig.copy(
            model = "gemini-2.5-pro",
            thinking = true,
            effort = "high",
            relaxSafetyFilter = true,
        )
        replyPayload = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"thought": true, "text": "{broken thought json}"},
                    {"text": "{\"captions\":[{\"source\":[1],\"japanese\":\"はい。\",\"chinese\":\"好的。\"}]}"}
                  ]
                },
                "finishReason": "STOP"
              }]
            }
        """.trimIndent()
        val jpReply = client.translateJapanese(
            listOf(SubtitleCue(0, 1000, "はい")),
            MergeLimits.DEFAULT,
            ticket,
            JapaneseTranslateOptions.BOTH,
        )
        assertEquals(listOf(SubtitleCue(0, 1000, "はい。", "好的。")), jpReply.cues)
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", requests.last().first.encodedPath)
        val thinkingBody = requests.last().third
        val thinkingGen = thinkingBody["generationConfig"]!!.jsonObject
        assertEquals(32_768, thinkingGen["maxOutputTokens"]!!.jsonPrimitive.int)
        assertEquals("high", thinkingGen["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        val safety = thinkingBody["safetySettings"]!!.jsonArray
        assertEquals(4, safety.size)
        val categories = safety.map { it.jsonObject["category"]!!.jsonPrimitive.content }.toSet()
        assertEquals(GEMINI_SAFETY_CATEGORIES.toSet(), categories)
        assertFalse("HARM_CATEGORY_CIVIC_INTEGRITY" in categories)
        assertTrue(safety.all { it.jsonObject["threshold"]!!.jsonPrimitive.content == "BLOCK_NONE" })
    }

    @Test
    fun googleAiStudioDisablesRedirectsOnBothTimeoutClients() {
        val calls = InflightCalls()
        val client = TranslateClient(
            {
                TranslateConfig(
                    platform = TranslatePlatform.GOOGLE_AI_STUDIO,
                    baseUrl = "http://127.0.0.1:1",
                    token = "secret-gemini-key",
                    model = "gemini-3.8-flash",
                    thinking = false,
                    effort = "medium",
                )
            },
            calls,
            okhttp3.OkHttpClient(),
        )
        for (thinking in listOf(false, true)) {
            val gemini = client.geminiClient(thinking)
            assertFalse(gemini.followRedirects)
            assertFalse(gemini.followSslRedirects)
        }

        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val targetPort = server.localPort
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { redirector ->
                var targetHit = false
                val worker = Thread {
                    redirector.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        socket.getOutputStream().write(
                            (
                                "HTTP/1.1 307 Temporary Redirect\r\n" +
                                    "Location: http://127.0.0.1:$targetPort/stolen\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(),
                        )
                    }
                }
                val targetWorker = Thread {
                    runCatching {
                        server.soTimeout = 500
                        server.accept().use { targetHit = true }
                    }
                }
                worker.start()
                targetWorker.start()
                val redirectClient = TranslateClient(
                    {
                        TranslateConfig(
                            platform = TranslatePlatform.GOOGLE_AI_STUDIO,
                            baseUrl = "http://127.0.0.1:${redirector.localPort}",
                            token = "secret-gemini-key",
                            model = "gemini-3.8-flash",
                            thinking = false,
                            effort = "medium",
                        )
                    },
                    calls,
                    okhttp3.OkHttpClient(),
                )
                val reply = redirectClient.translate(listOf("はい"), calls.prepare("redirect"))
                worker.join(1000)
                targetWorker.join(1000)
                assertFalse(targetHit)
                assertEquals(TextRef.Res(R.string.translate_error_server_unavailable), reply.error)
                assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(307)), reply.diagnostic)
            }
        }
    }

    @Test
    fun googleAiStudioRejectsInvalidModelAndHandlesBlockedTruncatedAndHttpErrors() {
        var httpCount = 0
        var nextReply = textHttpReply("{}")
        val calls = InflightCalls()
        val http = fakeHttpClient {
            httpCount++
            nextReply
        }
        var currentConfig = TranslateConfig(
            platform = TranslatePlatform.GOOGLE_AI_STUDIO,
            baseUrl = TranslatePlatform.GOOGLE_AI_STUDIO.baseUrl,
            token = "secret-gemini-key",
            model = "../bad-model",
            thinking = false,
            effort = "medium",
        )
        val client = TranslateClient({ currentConfig }, calls, http)
        val ticket = calls.prepare("gemini-errors")

        val invalidModel = client.translate(listOf("はい"), ticket)
        assertEquals(TextRef.Res(R.string.translate_error_invalid_model), invalidModel.error)
        assertEquals(0, httpCount)

        for (badToken in listOf("AIza\u201d", "bad\nkey", "密钥")) {
            currentConfig = currentConfig.copy(model = "gemini-3.8-flash", token = badToken)
            val badKeyReply = client.translate(listOf("はい"), ticket)
            assertEquals(TextRef.Res(R.string.translate_error_auth_failed), badKeyReply.error)
            assertEquals(0, httpCount)
        }

        currentConfig = currentConfig.copy(model = "gemini-3.8-flash", token = "secret-gemini-key")

        for (blockReason in listOf("PROHIBITED_CONTENT", "PUP_LIMITED_DISABLED")) {
            nextReply = textHttpReply("""{"promptFeedback":{"blockReason":"$blockReason"}}""")
            assertEquals(TextRef.Res(R.string.translate_error_blocked), client.translate(listOf("はい"), ticket).error)
        }

        for (finishReason in listOf("SAFETY", "ESCALATION")) {
            nextReply = textHttpReply(
                """{"candidates":[{"content":{"parts":[{"text":"1|部分"}]},"finishReason":"$finishReason"}]}""",
            )
            assertEquals(TextRef.Res(R.string.translate_error_blocked), client.translate(listOf("はい"), ticket).error)
        }

        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"text":"1|部分"}]},"finishReason":"CONTINUATION"}]}""",
        )
        assertEquals(TextRef.Res(R.string.translate_error_truncated), client.translate(listOf("はい"), ticket).error)

        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"text":"1|部分"}]},"finishReason":"OTHER"}]}""",
        )
        assertEquals(TextRef.Res(R.string.translate_error_server_unavailable), client.translate(listOf("はい"), ticket).error)

        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking"}]},"finishReason":"MAX_TOKENS"}]}""",
        )
        assertEquals(TextRef.Res(R.string.translate_error_truncated), client.translate(listOf("はい"), ticket).error)

        // 行协议在 MAX_TOKENS 下即使得到了全部编号，也可能在最后一句中间被截断，必须拒绝。
        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"text":"1|第一句\n2|半截"}]},"finishReason":"MAX_TOKENS"}]}""",
        )
        val cutLastLine = client.translate(listOf("甲", "乙"), ticket)
        assertNull(cutLastLine.lines)
        assertEquals(TextRef.Res(R.string.translate_error_truncated), cutLastLine.error)

        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"text":"1|完整"}]},"finishReason":"MAX_TOKENS"}]}""",
        )
        val cappedSingleLine = client.translate(listOf("はい"), ticket)
        assertNull(cappedSingleLine.lines)
        assertEquals(TextRef.Res(R.string.translate_error_truncated), cappedSingleLine.error)

        nextReply = textHttpReply(
            """{"candidates":[{"content":{"parts":[{"text":"{\"captions\":[{\"source\":[1],\"japanese\":\"はい\",\"chinese\":\"好\"}"}]},"finishReason":"MAX_TOKENS"}]}""",
        )
        val truncatedJson = client.translateJapanese(
            listOf(SubtitleCue(0, 1000, "はい")),
            MergeLimits.DEFAULT,
            ticket,
        )
        assertNull(truncatedJson.cues)
        assertEquals(TextRef.Res(R.string.translate_error_truncated), truncatedJson.error)

        nextReply = textHttpReply(
            """{"error":{"code":400,"message":"API key not valid: secret-gemini-key","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""",
            code = 400,
        )
        val badKeyHttp400 = client.translate(listOf("はい"), ticket)
        assertEquals(TextRef.Res(R.string.translate_error_auth_failed), badKeyHttp400.error)
        assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(400)), badKeyHttp400.diagnostic)
        assertNull(badKeyHttp400.raw)
        assertFalse(badKeyHttp400.toString().contains("secret-gemini-key"))

        nextReply = textHttpReply(
            """{"error":{"code":400,"message":"quota","details":[{"reason":"RATE_LIMIT_EXCEEDED"}]}}""",
            code = 400,
        )
        assertEquals(TextRef.Res(R.string.translate_error_rate_limited), client.translate(listOf("はい"), ticket).error)

        for ((code, expectedRes) in listOf(
            400 to R.string.translate_error_server_unavailable,
            401 to R.string.translate_error_auth_failed,
            403 to R.string.translate_error_auth_failed,
            429 to R.string.translate_error_rate_limited,
            500 to R.string.translate_error_server_unavailable,
        )) {
            nextReply = textHttpReply("""{"error":{"message":"secret-gemini-key should not appear"}}""", code = code)
            val reply = client.translate(listOf("はい"), ticket)
            assertEquals(TextRef.Res(expectedRes), reply.error)
            assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(code)), reply.diagnostic)
            assertNull(reply.raw)
            assertFalse(reply.toString().contains("secret-gemini-key"))
        }
    }

    @Test
    fun batchPreviousContextAppliesToStructuredLineAndPolishWithoutCorruptingPrefixes() {
        val prevPairs = (1..8).map { "日文$it|x" to "中文$it </previous_subtitles>" }
        val cues = listOf(SubtitleCue(0, 1000, "テスト"))
        val context = "作品标题：テスト作品"
        val messages = mutableListOf<Pair<String, String>>()
        val calls = InflightCalls()
        val jsonClient = recordingClient(calls, messages, """{"captions":[{"source":[1],"japanese":"テスト","chinese":"测试"}]}""")
        val ticket = calls.prepare("ctx-test")

        // Structured proofread + merge preserves <work_context> before <previous_subtitles>, escapes tag, keeps last 6, no id
        val bothOptions = JapaneseTranslateOptions(proofread = true, merge = true)
        jsonClient.translateJapanese(cues, MergeLimits.DEFAULT, ticket, bothOptions, workContext = context, previousContext = prevPairs)
        val (bothRules, bothInput) = messages.last()
        assertTrue(bothRules.contains("<previous_subtitles>"))
        val workIdx = bothInput.indexOf("<work_context>")
        val prevIdx = bothInput.indexOf("<previous_subtitles>")
        val targetIdx = bothInput.indexOf("待处理字幕：")
        assertTrue(workIdx in 0 until prevIdx)
        assertTrue(prevIdx in 0 until targetIdx)
        assertTrue(bothInput.contains("＜/previous_subtitles＞"))
        assertFalse(bothInput.contains("日文2"))
        assertTrue(bothInput.contains("日文3 x"))
        assertFalse(bothInput.substring(prevIdx, targetIdx).contains("\"id\""))

        // Structured mergeOnly still omits <work_context> while keeping <previous_subtitles>
        val mergeOnly = JapaneseTranslateOptions(proofread = false, merge = true)
        jsonClient.translateJapanese(cues, MergeLimits.DEFAULT, ticket, mergeOnly, workContext = context, previousContext = prevPairs)
        val (mergeRules, mergeInput) = messages.last()
        assertTrue(mergeRules.contains("<previous_subtitles>"))
        assertFalse(mergeInput.contains("<work_context>"))
        assertTrue(mergeInput.contains("<previous_subtitles>"))

        // correctJapanese keeps <previous_subtitles> and passes hasPreviousContext rule
        jsonClient.correctJapanese(
            cues, MergeLimits.DEFAULT, """{"captions":[]}""", listOf("违规"),
            ticket, bothOptions, workContext = context, previousContext = prevPairs,
        )
        assertTrue(messages.last().first.contains("<previous_subtitles>"))
        assertTrue(messages.last().second.contains("<previous_subtitles>"))

        // Blank pairs do not inject <previous_subtitles> or change rules
        val baselineMsg = japaneseCorrectionMessage(cues, listOf(cues.indices), booleanArrayOf(false), includeGrouping = true, workContext = context)
        assertEquals(baselineMsg, japaneseCorrectionMessage(cues, listOf(cues.indices), booleanArrayOf(false), includeGrouping = true, workContext = context, previousContext = listOf("  " to "abc", "def" to "")))
        assertEquals(japaneseCorrectionRules(options = bothOptions, hasWorkContext = true), japaneseCorrectionRules(options = bothOptions, hasWorkContext = true, hasPreviousContext = false))

        // Plain line translation uses unnumbered lines without pipes and keeps last 6
        val lineClient = recordingClient(calls, messages, "1|好的")
        lineClient.translate(listOf("はい"), ticket, previousContext = prevPairs)
        val (lineRules, lineInput) = messages.last()
        assertTrue(lineRules.contains("<previous_subtitles>"))
        assertTrue(lineInput.contains("<previous_subtitles>\n"))
        val prevBlock = lineInput.substringBefore("按上面的格式翻译")
        assertFalse(prevBlock.contains("|"))
        assertFalse(prevBlock.contains("1|"))
        assertFalse(prevBlock.contains("日文2"))
        assertTrue(prevBlock.contains("原文：日文3 x → 译文：中文3 ＜/previous_subtitles＞"))

        lineClient.translate(listOf("はい"), ticket, previousContext = listOf(" " to "x"))
        assertFalse(messages.last().first.contains("<previous_subtitles>"))
        assertEquals("按上面的格式翻译下面 1 句。\n1|はい\n", messages.last().second)

        // Polish places <work_context> first, then unpiped <previous_subtitles>
        lineClient.polish(listOf("原" to "译"), ticket, workContext = context, previousContext = prevPairs)
        val (polishRulesStr, polishInputStr) = messages.last()
        assertTrue(polishRulesStr.contains("<previous_subtitles>"))
        assertTrue(polishInputStr.indexOf("<work_context>") in 0 until polishInputStr.indexOf("<previous_subtitles>"))
        assertFalse(polishInputStr.substringBefore("按上面的格式润色").contains("|"))
        assertEquals(polishInput(listOf("原" to "译"), context), polishInput(listOf("原" to "译"), context, listOf("" to "ignored")))
    }

    @Test
    fun simplifyFillersInjectsSafeGuidanceAcrossStructuredLineAndPolishPrompts() {
        val cues = listOf(SubtitleCue(0, 1000, "んっ…あっ…"))
        val prevPairs = listOf("はい" to "好")
        val messages = mutableListOf<Pair<String, String>>()
        val calls = InflightCalls()
        val jsonClient = recordingClient(calls, messages, """{"captions":[{"source":[1],"japanese":"んっ…あっ…","chinese":"嗯…"}]}""")
        val ticket = calls.prepare("filler-test")

        val proofreadBoth = JapaneseTranslateOptions(proofread = true, merge = true)
        jsonClient.translateJapanese(cues, MergeLimits.DEFAULT, ticket, proofreadBoth, previousContext = prevPairs, simplifyFillers = false)
        assertFalse(messages.last().first.contains("语气词简化"))

        jsonClient.translateJapanese(cues, MergeLimits.DEFAULT, ticket, proofreadBoth, previousContext = prevPairs, simplifyFillers = true)
        val bothRules = messages.last().first
        assertTrue(bothRules.contains("语气词简化"))
        assertTrue(bothRules.contains("禁止因此删除条目"))
        assertTrue(bothRules.indexOf("语气词简化") in 0 until bothRules.indexOf("<previous_subtitles>"))

        val mergeOnly = JapaneseTranslateOptions(proofread = false, merge = true)
        jsonClient.translateJapanese(cues, MergeLimits.DEFAULT, ticket, mergeOnly, simplifyFillers = true)
        val mergeOnlyRules = messages.last().first
        assertTrue(mergeOnlyRules.contains("语气词简化"))
        assertTrue(mergeOnlyRules.contains("在不改变日文原文"))

        jsonClient.correctJapanese(
            cues, MergeLimits.DEFAULT, """{"captions":[]}""", listOf("违规"),
            ticket, proofreadBoth, simplifyFillers = true,
        )
        assertTrue(messages.last().first.contains("语气词简化"))

        val lineClient = recordingClient(calls, messages, "1|嗯…")
        lineClient.translate(listOf("んっ"), ticket, previousContext = prevPairs, simplifyFillers = false)
        assertFalse(messages.last().first.contains("语气词简化"))

        lineClient.translate(listOf("んっ"), ticket, previousContext = prevPairs, simplifyFillers = true)
        val lineRules = messages.last().first
        assertTrue(lineRules.contains("语气词简化"))
        assertTrue(lineRules.contains("保留全部 1..1 编号"))
        assertTrue(lineRules.indexOf("语气词简化") in 0 until lineRules.indexOf("<previous_subtitles>"))

        lineClient.polish(listOf("んっ" to "嗯…"), ticket, previousContext = prevPairs, simplifyFillers = false)
        assertFalse(messages.last().first.contains("语气词简化"))

        lineClient.polish(listOf("んっ" to "嗯…"), ticket, previousContext = prevPairs, simplifyFillers = true)
        val polishRulesWithFillers = messages.last().first
        assertTrue(polishRulesWithFillers.contains("语气词简化"))
        assertTrue(polishRulesWithFillers.contains("保留全部 1 行"))
        assertTrue(polishRulesWithFillers.indexOf("语气词简化") in 0 until polishRulesWithFillers.indexOf("<previous_subtitles>"))
    }

    @Test
    fun qwenStructuredJapaneseRequestsAttachStrictJsonSchema() {
        val bodies = mutableListOf<JsonObject>()
        val calls = InflightCalls()
        var nextReply = """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"}]}"""
        val http = fakeHttpClient { request ->
            val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            bodies += Json.parseToJsonElement(payload).jsonObject
            textHttpReply("""{"choices":[{"message":{"content":""" + JsonPrimitive(nextReply) + "}}]}")
        }
        var currentConfig = TranslateConfig(
            platform = TranslatePlatform.QWEN,
            baseUrl = TranslatePlatform.QWEN.baseUrl,
            token = "test-key",
            model = "qwen3.8-max",
            thinking = false,
            effort = "medium",
        )
        val client = TranslateClient({ currentConfig }, calls, http)
        val cues = listOf(SubtitleCue(0, 1000, "はい"))
        val ticket = calls.prepare("qwen-schema")

        // 1. proofread + merge -> includes japanese
        client.translateJapanese(
            cues,
            MergeLimits.DEFAULT,
            ticket,
            JapaneseTranslateOptions(proofread = true, merge = true),
        )
        val bothFormat = bodies.last()["response_format"]!!.jsonObject
        assertEquals(buildJapaneseResponseFormat(proofread = true), bothFormat)
        assertEquals("json_schema", bothFormat["type"]!!.jsonPrimitive.content)
        val jsonSchema = bothFormat["json_schema"]!!.jsonObject
        assertEquals("subtitle_captions", jsonSchema["name"]!!.jsonPrimitive.content)
        assertTrue(jsonSchema["strict"]!!.jsonPrimitive.boolean)
        val rootSchema = jsonSchema["schema"]!!.jsonObject
        assertEquals(listOf("captions"), rootSchema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(rootSchema["additionalProperties"]!!.jsonPrimitive.boolean)
        val itemSchema = rootSchema["properties"]!!.jsonObject["captions"]!!.jsonObject["items"]!!.jsonObject
        val itemProps = itemSchema["properties"]!!.jsonObject
        assertEquals(setOf("source", "japanese", "chinese"), itemProps.keys)
        assertEquals("array", itemProps["source"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "integer",
            itemProps["source"]!!.jsonObject["items"]!!.jsonObject["type"]!!.jsonPrimitive.content,
        )
        assertEquals("string", itemProps["japanese"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("string", itemProps["chinese"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("source", "japanese", "chinese"),
            itemSchema["required"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertFalse(itemSchema["additionalProperties"]!!.jsonPrimitive.boolean)

        // 2. proofread only -> includes japanese
        client.translateJapanese(
            cues,
            MergeLimits.DEFAULT,
            ticket,
            JapaneseTranslateOptions(proofread = true, merge = false),
        )
        assertEquals(buildJapaneseResponseFormat(proofread = true), bodies.last()["response_format"]!!.jsonObject)

        // 3. merge only -> omits japanese
        nextReply = """{"captions":[{"source":[1],"chinese":"好"}]}"""
        client.translateJapanese(
            cues,
            MergeLimits.DEFAULT,
            ticket,
            JapaneseTranslateOptions(proofread = false, merge = true),
        )
        val mergeOnlyFormat = bodies.last()["response_format"]!!.jsonObject
        assertEquals(buildJapaneseResponseFormat(proofread = false), mergeOnlyFormat)
        val mergeOnlyItem = mergeOnlyFormat["json_schema"]!!.jsonObject["schema"]!!
            .jsonObject["properties"]!!.jsonObject["captions"]!!.jsonObject["items"]!!.jsonObject
        assertFalse("japanese" in mergeOnlyItem["properties"]!!.jsonObject)
        assertEquals(
            listOf("source", "chinese"),
            mergeOnlyItem["required"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        // 4. correctJapanese also attaches strict json_schema
        nextReply = """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"}]}"""
        client.correctJapanese(
            cues,
            MergeLimits.DEFAULT,
            """{"captions":[]}""",
            listOf("违规"),
            ticket,
            JapaneseTranslateOptions.BOTH,
        )
        assertEquals(buildJapaneseResponseFormat(proofread = true), bodies.last()["response_format"]!!.jsonObject)

        // 5. line translation and polish omit response_format
        nextReply = "1|好"
        client.translate(listOf("はい"), ticket)
        assertFalse("response_format" in bodies.last())
        client.polish(listOf("はい" to "好"), ticket)
        assertFalse("response_format" in bodies.last())

        // 6. DeepSeek structured translation omits response_format
        currentConfig = currentConfig.copy(
            platform = TranslatePlatform.DEEPSEEK,
            baseUrl = TranslatePlatform.DEEPSEEK.baseUrl,
        )
        nextReply = """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"}]}"""
        client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, JapaneseTranslateOptions.BOTH)
        assertFalse("response_format" in bodies.last())
    }

    @Test
    fun qwenThinkingModeFallsBackOnceWithoutResponseFormatOnHttp400() {
        val bodies = mutableListOf<JsonObject>()
        val responses = ArrayDeque<com.nanahoshi.audioplayer.FakeHttpReply>()
        val calls = InflightCalls()
        val http = fakeHttpClient { request ->
            val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            bodies += Json.parseToJsonElement(payload).jsonObject
            responses.removeFirst()
        }
        var currentConfig = TranslateConfig(
            platform = TranslatePlatform.QWEN,
            baseUrl = TranslatePlatform.QWEN.baseUrl,
            token = "test-key",
            model = "qwen3.5-plus",
            thinking = true,
            effort = "medium",
        )
        val client = TranslateClient({ currentConfig }, calls, http)
        val cues = listOf(SubtitleCue(0, 1000, "はい"))
        val ticket = calls.prepare("qwen-400-fallback")
        val okJson = """{"captions":[{"source":[1],"japanese":"はい","chinese":"好"}]}"""

        // 1. Qwen + thinking=true + HTTP 400 -> retries once without response_format and keeps enable_thinking=true
        responses.addLast(textHttpReply("""{"error":{"message":"invalid parameter"}}""", code = 400))
        responses.addLast(textHttpReply("""{"choices":[{"message":{"content":""" + JsonPrimitive(okJson) + "}}]}"))
        val recovered = client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, JapaneseTranslateOptions.BOTH)
        assertNull(recovered.error)
        assertEquals("好", recovered.cues?.single()?.translation)
        assertEquals(2, bodies.size)
        assertTrue("response_format" in bodies[0])
        assertTrue(bodies[0]["enable_thinking"]!!.jsonPrimitive.boolean)
        assertFalse("response_format" in bodies[1])
        assertTrue(bodies[1]["enable_thinking"]!!.jsonPrimitive.boolean)

        // 2. Two consecutive HTTP 400s stop after 2 requests without looping
        bodies.clear()
        responses.addLast(textHttpReply("""{"error":{"message":"bad1"}}""", code = 400))
        responses.addLast(textHttpReply("""{"error":{"message":"bad2"}}""", code = 400))
        val doubleFail = client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, JapaneseTranslateOptions.BOTH)
        assertEquals(2, bodies.size)
        assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(400)), doubleFail.diagnostic)

        // 3. thinking=false + HTTP 400 does NOT retry without response_format
        bodies.clear()
        currentConfig = currentConfig.copy(thinking = false)
        responses.addLast(textHttpReply("""{"error":{"message":"bad"}}""", code = 400))
        val nonThinkingFail = client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, JapaneseTranslateOptions.BOTH)
        assertEquals(1, bodies.size)
        assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(400)), nonThinkingFail.diagnostic)

        // 4. thinking=true + HTTP 500 does NOT retry without response_format
        bodies.clear()
        currentConfig = currentConfig.copy(thinking = true)
        responses.addLast(textHttpReply("""{"error":{"message":"server error"}}""", code = 500))
        val serverFail = client.translateJapanese(cues, MergeLimits.DEFAULT, ticket, JapaneseTranslateOptions.BOTH)
        assertEquals(1, bodies.size)
        assertEquals(TextRef.Res(R.string.translate_detail_http_status, listOf(500)), serverFail.diagnostic)
    }

    @Test
    fun japaneseCorrectionRulesRequireCornerBracketsForQuotes() {
        for (options in listOf(
            JapaneseTranslateOptions(proofread = true, merge = true),
            JapaneseTranslateOptions(proofread = true, merge = false),
            JapaneseTranslateOptions(proofread = false, merge = true),
        )) {
            val rules = japaneseCorrectionRules(options = options)
            assertTrue(rules.contains("中文译文中的引号统一使用「」"))
            assertTrue(rules.contains("\\\""))
            assertFalse(rules.contains("\\\\\""))
        }
    }
}
