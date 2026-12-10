package com.nanahoshi.audioplayer.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.withIsolatedApp
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CredentialIsolationAndroidTest {
    @Test
    fun whisperRejectsAStaleJobEndpointBeforeSendingTheSavedKey() = runBlocking {
        withIsolatedApp { app ->
            val credentials = CredentialStore(app)
            credentials.saveWhisper("https://old.example/v1", "secret-old-key", WHISPER_MODEL_QWEN3)
            val file = File(app.cacheDir, "fixture-${UUID.randomUUID()}.mp3").apply { writeText("audio") }
            try {
                // 任务排队后用户改了地址：不能在旧地址携带新密钥发请求。
                credentials.saveWhisper("https://new.example/v1", "secret-new-key", WHISPER_MODEL_QWEN3)
                val calls = InflightCalls()
                val client = WhisperClient(credentials, calls)
                val failure = runCatching {
                    client.transcribeQwen3(
                        file = file,
                        base = "https://old.example/v1",
                        durationMs = 1000,
                        ticket = calls.prepare("whisper-fixture"),
                    )
                }.exceptionOrNull()
                assertTrue(failure is WhisperException)
                assertEquals(
                    TextRef.Res(R.string.whisper_error_endpoint_changed),
                    (failure as WhisperException).userText,
                )
                assertFalse(failure.message.orEmpty().contains("secret-new-key"))
                assertFalse(failure.message.orEmpty().contains("secret-old-key"))
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun translateUsesAnImmutableConfigSnapshotWithoutCrossPlatformKeyLeakage() = runBlocking {
        withIsolatedApp { app ->
            val credentials = CredentialStore(app)
            credentials.saveTranslate(TranslatePlatform.QWEN, "key-qwen", "")
            val qwenConfig = credentials.translateConfig()
            credentials.saveTranslate(TranslatePlatform.DEEPSEEK, "key-deepseek", "")
            val deepseekConfig = credentials.translateConfig()

            val seen = mutableListOf<Pair<String, String?>>()
            var failNext = false
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                seen += request.url.host to request.header("Authorization")
                if (failNext) {
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(500).message("fixture")
                        .body(" ".toResponseBody("text/plain".toMediaType())).build()
                } else {
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                        .body(
                            """{"choices":[{"message":{"content":"1|你好"},"finish_reason":"stop"}]}"""
                                .toResponseBody("application/json".toMediaType()),
                        ).build()
                }
            }.build()
            val calls = InflightCalls()
            val client = TranslateClient(credentials, calls)
            replaceClient(client, "http", http)
            replaceClient(client, "thinkingHttp", http)

            val first = client.translate(listOf("hello"), calls.prepare("translate-a"), qwenConfig)
            assertEquals(listOf("你好"), first.lines)
            // 切到另一平台后继续用旧快照：仍访问原平台地址与原密钥。
            val second = client.translate(listOf("hello"), calls.prepare("translate-a"), qwenConfig)
            assertEquals(listOf("你好"), second.lines)
            val third = client.translate(listOf("hello"), calls.prepare("translate-b"), deepseekConfig)
            assertEquals(listOf("你好"), third.lines)

            assertEquals(
                listOf(
                    TranslatePlatform.QWEN.baseUrl.substringAfter("://").substringBefore('/') to "Bearer key-qwen",
                    TranslatePlatform.QWEN.baseUrl.substringAfter("://").substringBefore('/') to "Bearer key-qwen",
                    TranslatePlatform.DEEPSEEK.baseUrl.substringAfter("://").substringBefore('/') to "Bearer key-deepseek",
                ),
                seen,
            )

            failNext = true
            val failed = client.translate(listOf("hello"), calls.prepare("translate-b"), deepseekConfig)
            assertNotNull(failed.error)
            assertFalse(failed.toString().contains("key-deepseek"))
            assertFalse(failed.toString().contains("key-qwen"))
            assertFalse(failed.raw.orEmpty().contains("key-deepseek"))
        }
    }

    @Test
    fun googleAiStudioUsesHeaderAuthAndSnapshotsRelaxSafetyFlag() = runBlocking {
        withIsolatedApp { app ->
            val credentials = CredentialStore(app)
            assertFalse(credentials.translateGoogleRelaxSafety())
            credentials.saveTranslate(TranslatePlatform.GOOGLE_AI_STUDIO, "key-google", "")
            val googleConfig = credentials.translateConfig()
            assertFalse(googleConfig.relaxSafetyFilter)

            credentials.saveTranslateGoogleRelaxSafety(true)
            val googleRelaxedConfig = credentials.translateConfig()
            assertTrue(googleRelaxedConfig.relaxSafetyFilter)

            credentials.saveTranslate(TranslatePlatform.QWEN, "key-qwen", "")
            val qwenConfig = credentials.translateConfig()
            assertFalse(qwenConfig.relaxSafetyFilter)

            val seen = mutableListOf<Triple<String, String?, String?>>()
            val seenBodies = mutableListOf<String>()
            var statusCode = 200
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val buffer = okio.Buffer()
                request.body?.writeTo(buffer)
                seenBodies += buffer.readUtf8()
                seen += Triple(
                    request.url.host,
                    request.header("x-goog-api-key"),
                    request.header("Authorization"),
                )
                assertNull(request.url.queryParameter("key"))
                if (statusCode != 200) {
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(statusCode).message("fixture")
                        .body(" ".toResponseBody("text/plain".toMediaType())).build()
                } else {
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                        .body(
                            """{"candidates":[{"content":{"parts":[{"text":"1|你好"}]},"finishReason":"STOP"}]}"""
                                .toResponseBody("application/json".toMediaType()),
                        ).build()
                }
            }.build()
            val calls = InflightCalls()
            val client = TranslateClient(credentials, calls)
            replaceClient(client, "http", http)
            replaceClient(client, "thinkingHttp", http)

            val reply = client.translate(listOf("hello"), calls.prepare("translate-google"), googleConfig)
            assertEquals(listOf("你好"), reply.lines)
            assertFalse(seenBodies.last().contains("\"safetySettings\""))

            val relaxedReply = client.translate(listOf("hello"), calls.prepare("translate-google-relaxed"), googleRelaxedConfig)
            assertEquals(listOf("你好"), relaxedReply.lines)
            assertTrue(seenBodies.last().contains("\"safetySettings\""))
            assertTrue(seenBodies.last().contains("BLOCK_NONE"))

            val googleHost = TranslatePlatform.GOOGLE_AI_STUDIO.baseUrl.substringAfter("://").substringBefore('/')
            assertEquals(
                listOf(
                    Triple(googleHost, "key-google", null),
                    Triple(googleHost, "key-google", null),
                ),
                seen,
            )

            statusCode = 401
            val failed = client.translate(listOf("hello"), calls.prepare("translate-google-err"), googleConfig)
            assertNotNull(failed.error)
            assertFalse(failed.toString().contains("key-google"))
            assertFalse(failed.raw.orEmpty().contains("key-google"))

            credentials.clearTranslate(TranslatePlatform.GOOGLE_AI_STUDIO)
            assertEquals(null, credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertTrue(credentials.translateGoogleRelaxSafety())
        }
    }

    @Test
    fun googleAiStudioWhisperAndTranslateCredentialsAreIsolated() = runBlocking {
        withIsolatedApp { app ->
            val credentials = CredentialStore(app)

            assertNull(credentials.whisperToken(WHISPER_MODEL_GEMINI))
            assertEquals("", credentials.whisperModelNameInput(WHISPER_MODEL_GEMINI))
            assertEquals(GEMINI_DEFAULT_MODEL, credentials.whisperModelName(WHISPER_MODEL_GEMINI))
            assertTrue(credentials.whisperGeminiBilingual())
            assertFalse(credentials.whisperGeminiThinking())
            assertEquals("medium", credentials.whisperGeminiEffort())
            assertFalse(credentials.whisperGeminiRelaxSafety())
            assertTrue(credentials.whisperGeminiSimplifyFillers())
            assertNull(credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertEquals(GEMINI_DEFAULT_MODEL, credentials.translateModel(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertFalse(credentials.translateGoogleRelaxSafety())
            assertFalse(credentials.translateSimplifyFillers())

            // 先保存并修改翻译侧配置：听写侧配置与默认开关不得受到任何影响。
            credentials.saveTranslate(TranslatePlatform.GOOGLE_AI_STUDIO, "translate-google-key", "gemini-3.5-flash-lite")
            credentials.saveTranslateGoogleRelaxSafety(true)
            credentials.saveTranslateSimplifyFillers(true)
            credentials.saveTranslateThinking(true)
            credentials.saveTranslateEffort(TranslatePlatform.GOOGLE_AI_STUDIO, "high")

            assertNull(credentials.whisperToken(WHISPER_MODEL_GEMINI))
            assertEquals("", credentials.whisperModelNameInput(WHISPER_MODEL_GEMINI))
            assertFalse(credentials.whisperGeminiRelaxSafety())
            assertTrue(credentials.whisperGeminiSimplifyFillers())
            assertFalse(credentials.whisperGeminiThinking())
            assertEquals("medium", credentials.whisperGeminiEffort())

            // 再保存并修改听写侧配置：翻译侧口令、模型名与行为开关保持独立不变。
            credentials.saveWhisper("", "whisper-google-key", WHISPER_MODEL_GEMINI, "gemini-3.8-flash")
            credentials.saveWhisperGeminiBilingual(false)
            credentials.saveWhisperGeminiThinking(true)
            credentials.saveWhisperGeminiEffort("low")
            credentials.saveWhisperGeminiRelaxSafety(false)
            credentials.saveWhisperGeminiSimplifyFillers(false)

            val whisperConfig = credentials.geminiWhisperConfig()
            assertEquals("whisper-google-key", whisperConfig.token)
            assertEquals("gemini-3.8-flash", whisperConfig.model)
            assertFalse(whisperConfig.bilingual)
            assertTrue(whisperConfig.thinking)
            assertEquals("low", whisperConfig.effort)
            assertFalse(whisperConfig.relaxSafetyFilter)
            assertFalse(whisperConfig.simplifyFillers)

            assertEquals("translate-google-key", credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertEquals("gemini-3.5-flash-lite", credentials.translateModel(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertTrue(credentials.translateGoogleRelaxSafety())
            assertTrue(credentials.translateSimplifyFillers())
            assertTrue(credentials.translateThinking())
            assertEquals("high", credentials.translateEffort(TranslatePlatform.GOOGLE_AI_STUDIO))

            // 清除翻译侧配置：听写侧口令、模型名与听写行为开关保持完整。
            credentials.saveWhisperGeminiRelaxSafety(true)
            credentials.saveWhisperGeminiBilingual(true)
            credentials.clearTranslate(TranslatePlatform.GOOGLE_AI_STUDIO)

            assertNull(credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertEquals("", credentials.translateModelInput(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertEquals("whisper-google-key", credentials.whisperToken(WHISPER_MODEL_GEMINI))
            assertEquals("gemini-3.8-flash", credentials.whisperModelName(WHISPER_MODEL_GEMINI))
            assertTrue(credentials.whisperGeminiRelaxSafety())
            assertTrue(credentials.whisperGeminiBilingual())

            // 重新写入翻译侧后清除听写侧：翻译侧口令、模型名与开关不受影响。
            credentials.saveTranslate(TranslatePlatform.GOOGLE_AI_STUDIO, "translate-google-key-2", "gemini-3.5-flash-lite")
            credentials.clearWhisper(WHISPER_MODEL_GEMINI)

            assertNull(credentials.whisperToken(WHISPER_MODEL_GEMINI))
            assertEquals("", credentials.whisperModelNameInput(WHISPER_MODEL_GEMINI))
            assertNull(credentials.whisperBaseUrl(WHISPER_MODEL_GEMINI))
            assertFalse(credentials.hasWhisper(WHISPER_MODEL_GEMINI))
            assertEquals("translate-google-key-2", credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertEquals("gemini-3.5-flash-lite", credentials.translateModel(TranslatePlatform.GOOGLE_AI_STUDIO))
            assertTrue(credentials.translateGoogleRelaxSafety())
            assertTrue(credentials.translateThinking())
            assertEquals("high", credentials.translateEffort(TranslatePlatform.GOOGLE_AI_STUDIO))
        }
    }

    private fun replaceClient(target: TranslateClient, field: String, value: OkHttpClient) {
        TranslateClient::class.java.getDeclaredField(field).apply { isAccessible = true }.set(target, value)
    }
}