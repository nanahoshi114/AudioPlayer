package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class QwenFileTranscriber(
    private val calls: InflightCalls,
    root: OkHttpClient = HttpRoots.shared,
) {
    private val http = root.newBuilder()
        .eventListenerFactory(ProgressNetworkEvents.factory)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .writeTimeout(30, TimeUnit.MINUTES)
        .build()

    suspend fun transcribe(
        file: File?,
        base: String,
        ticket: InflightCalls.Ticket,
        token: String,
        remoteId: String?,
        submittedAt: Long?,
        onSubmitted: suspend (String, Long) -> Unit,
    ): List<WhisperCue> {
        val origin = qwenHttpOrigin(base)?.toHttpUrlOrNull() ?: throw WhisperException(TextRef.Res(R.string.whisper_error_invalid_base))
        val taskId = remoteId ?: run {
            if (file == null) throw WhisperException(TextRef.Res(R.string.whisper_audio_missing_download))
            if (file.length() > QWEN_TEMP_BYTES) throw WhisperException(TextRef.Res(R.string.whisper_error_too_large))
            ticket.progress?.phase(ProgressPhase.UPLOAD_POLICY)
            val key = upload(policy(origin, ticket, token), file, ticket)
            ticket.progress?.phase(ProgressPhase.SUBMITTING)
            submit(origin, "oss://$key", ticket, token).also { id ->
                onSubmitted(id, System.currentTimeMillis())
            }
        }
        if (remoteId != null) ticket.progress?.phase(ProgressPhase.RESTORING_REMOTE)
        val now = System.currentTimeMillis()
        val remaining = QWEN_POLL_TIMEOUT_MS - (now - (submittedAt ?: now)).coerceAtLeast(0L)
        val resultUrl = if (remaining > 0) {
            withTimeoutOrNull(remaining) { poll(origin, taskId, ticket, token, singleQuery = false) }
        } else {
            withTimeoutOrNull(15_000L) { poll(origin, taskId, ticket, token, singleQuery = true) }
        } ?: throw WhisperException(TextRef.Res(R.string.whisper_error_timeout))
        ticket.progress?.phase(ProgressPhase.FETCHING_RESULT)
        val payload = download(resultUrl, ticket)
        return cuesFromQwenPayload(payload)
    }

    private suspend fun policy(origin: HttpUrl, ticket: InflightCalls.Ticket, token: String): JsonObject {
        val url = origin.newBuilder()
            .addPathSegment("api")
            .addPathSegment("v1")
            .addPathSegment("uploads")
            .addQueryParameter("action", "getPolicy")
            .addQueryParameter("model", QWEN_FILE_MODEL)
            .build()
        val json = get(url, ticket, token)
        return json.jsonObject("data") ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
    }

    private fun upload(policy: JsonObject, file: File, ticket: InflightCalls.Ticket): String {
        val host = policy.jsonStringOrEmpty("upload_host").toHttpUrlOrNull() ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
        val dir = policy.jsonStringOrEmpty("upload_dir").trim().trim('/')
        if (dir.isEmpty()) throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
        val header = file.inputStream().use { input ->
            val buffer = ByteArray(16)
            val count = input.read(buffer)
            if (count <= 0) ByteArray(0) else buffer.copyOf(count)
        }
        val name = audioUploadName(file.name, header).replace("/", "_")
        val key = "$dir/$name"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("OSSAccessKeyId", policy.jsonStringOrEmpty("oss_access_key_id"))
            .addFormDataPart("Signature", policy.jsonStringOrEmpty("signature"))
            .addFormDataPart("policy", policy.jsonStringOrEmpty("policy"))
            .addFormDataPart("x-oss-object-acl", policy.jsonStringOrEmpty("x_oss_object_acl"))
            .addFormDataPart("x-oss-forbid-overwrite", policy.jsonStringOrEmpty("x_oss_forbid_overwrite"))
            .addFormDataPart("key", key)
            .addFormDataPart("success_action_status", "200")
            .addFormDataPart("file", name, file.asRequestBody(AUDIO.toMediaType()).withUploadProgress(ticket.progress))
            .build()
        execute(Request.Builder().url(host).post(body), ticket, authorize = false) { response ->
            if (!response.isSuccessful) throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
        }
        return key
    }

    private fun submit(origin: HttpUrl, ossUrl: String, ticket: InflightCalls.Ticket, token: String): String {
        val url = origin.newBuilder()
            .addPathSegment("api")
            .addPathSegment("v1")
            .addPathSegment("services")
            .addPathSegment("audio")
            .addPathSegment("asr")
            .addPathSegment("transcription")
            .build()
        val payload = buildJsonObject {
            put("model", QWEN_FILE_MODEL)
            putJsonObject("input") {
                putJsonArray("file_urls") { add(JsonPrimitive(ossUrl)) }
            }
            putJsonObject("parameters") {
                putJsonArray("language_hints") { add(JsonPrimitive("ja")) }
            }
        }.toString()
        val json = execute(
            Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("X-DashScope-Async", "enable")
                .header("X-DashScope-OssResourceResolve", "enable")
                .post(payload.toRequestBody(JSON.toMediaType())),
            ticket,
            authorize = true,
            token = token,
        ) { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw WhisperException(qwenErrorMessage(text))
            parseObject(text)
        }
        val output = json.jsonObject("output") ?: throw WhisperException(qwenErrorMessage(json.toString()))
        val id = output.jsonStringOrEmpty("task_id")
        if (id.isBlank()) throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
        return id
    }

    private suspend fun poll(
        origin: HttpUrl, taskId: String, ticket: InflightCalls.Ticket, token: String, singleQuery: Boolean,
    ): String? {
        val url = origin.newBuilder()
            .addPathSegment("api")
            .addPathSegment("v1")
            .addPathSegment("tasks")
            .addPathSegment(taskId)
            .build()
        while (true) {
            val json = get(url, ticket, token)
            val output = json.jsonObject("output") ?: throw WhisperException(qwenErrorMessage(json.toString()))
            val status = output.jsonStringOrEmpty("task_status")
            ticket.progress?.phase(when (status) {
                "PENDING" -> ProgressPhase.REMOTE_PENDING
                "RUNNING" -> ProgressPhase.REMOTE_RUNNING
                "UNKNOWN" -> ProgressPhase.REMOTE_UNKNOWN
                "SUCCEEDED" -> ProgressPhase.FETCHING_RESULT
                "FAILED" -> ProgressPhase.REMOTE_FAILED
                else -> ProgressPhase.REMOTE_UNKNOWN
            })
            when (status) {
                "PENDING", "RUNNING", "UNKNOWN" -> {
                    if (singleQuery) return null
                    delay(2_000)
                }
                "SUCCEEDED" -> {
                    val result = (output.jsonArray("results")?.getOrNull(0) as? JsonObject)
                        ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
                    if (result.jsonString("subtask_status") == "FAILED") {
                        throw WhisperException(result.jsonString("message")?.takeIf { it.isNotBlank() }?.take(80)?.let(TextRef::Raw) ?: TextRef.Res(R.string.whisper_error_failed))
                    }
                    return result.jsonString("transcription_url")?.takeIf { it.isNotBlank() }
                        ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
                }
                else -> {
                    val result = output.jsonArray("results")?.getOrNull(0) as? JsonObject
                    val message = result?.jsonString("message")?.takeIf { it.isNotBlank() }
                        ?: output.jsonString("message")?.takeIf { it.isNotBlank() }
                    throw WhisperException(message?.take(80)?.let(TextRef::Raw) ?: TextRef.Res(R.string.whisper_error_failed))
                }
            }
        }
    }

    private fun download(url: String, ticket: InflightCalls.Ticket): String {
        val parsed = url.toHttpUrlOrNull() ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
        return execute(Request.Builder().url(parsed).get(), ticket, authorize = false) { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
            text
        }
    }

    private suspend fun get(url: HttpUrl, ticket: InflightCalls.Ticket, token: String): JsonObject {
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        val call = http.newCall(request)
        if (!calls.begin(ticket, call)) throw CancellationException()
        try {
            return call.withResponse { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw WhisperException(qwenErrorMessage(text))
                parseObject(text)
            }
        } catch (error: IOException) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            throw WhisperException(TextRef.Res(R.string.whisper_error_connection))
        } finally {
            calls.end(ticket, call)
        }
    }

    private fun <T> execute(
        builder: Request.Builder,
        ticket: InflightCalls.Ticket,
        authorize: Boolean,
        token: String? = null,
        read: (Response) -> T,
    ): T {
        if (authorize) {
            if (token.isNullOrBlank()) throw WhisperException(TextRef.Res(R.string.whisper_error_missing_key))
            builder.header("Authorization", "Bearer $token")
        }
        val call = http.newCall(builder.taskProgress(ticket.progress, false).build())
        if (!calls.begin(ticket, call)) throw CancellationException()
        try {
            return call.execute().use(read)
        } catch (error: WhisperException) {
            throw error
        } catch (error: IOException) {
            if (call.isCanceled()) throw CancellationException()
            throw WhisperException(TextRef.Res(R.string.whisper_error_connection))
        } finally {
            calls.end(ticket, call)
        }
    }

    private fun parseObject(text: String): JsonObject =
        parseJsonObjectOrNull(text) ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))

    private companion object {
        const val AUDIO = "application/octet-stream"
        const val JSON = "application/json"
    }
}
