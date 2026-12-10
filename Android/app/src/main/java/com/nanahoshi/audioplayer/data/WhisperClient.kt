package com.nanahoshi.audioplayer.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingError
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

class WhisperException(
    override val userText: TextRef,
    cause: Throwable? = null,
) : Exception(userText.debugString(), cause), UserFacingError {
    constructor(message: String) : this(TextRef.Raw(message))
}

data class WhisperCue(val startMs: Long, val endMs: Long, val text: String)

class WhisperClient internal constructor(
    private val lookupCredentials: (String?) -> Pair<String?, String?>,
    private val calls: InflightCalls,
    root: OkHttpClient = HttpRoots.shared,
    private val pollIntervalMs: Long = QWEN3_POLL_INTERVAL_MS,
    private val pollTimeoutMs: Long = QWEN_POLL_TIMEOUT_MS,
    private val recoveryGraceMs: Long = QWEN3_RECOVERY_GRACE_MS,
    private val backoffDelaysMs: LongArray = QWEN3_RETRY_BACKOFF_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        credentials: CredentialStore,
        calls: InflightCalls,
        root: OkHttpClient = HttpRoots.shared,
    ) : this(credentials::whisperCredentials, calls, root)

    private val http = root.newBuilder()
        .eventListenerFactory(ProgressNetworkEvents.factory)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .writeTimeout(30, TimeUnit.MINUTES)
        .build()
    private val onlineHttp = http.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .build()
    private val qwen3UploadHttp = onlineHttp.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val qwen3PollHttp = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // OkHttp otherwise repeats a 503 with Retry-After: 0 even with connection retries disabled.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }
        .build()

    internal suspend fun transcribeQwen3(
        file: File?,
        base: String,
        durationMs: Long,
        ticket: InflightCalls.Ticket,
        credentialModel: String? = null,
        remoteJob: Qwen3RemoteJob? = null,
        submittedAt: Long? = null,
        onSubmitted: suspend (Qwen3RemoteJob, Long) -> Unit = { _, _ -> },
    ): List<WhisperCue> {
        val origin = base.toHttpUrlOrNull()
            ?: throw WhisperException(TextRef.Res(R.string.whisper_error_invalid_base))
        val modelKey = credentialModel ?: WHISPER_MODEL_QWEN3
        val (configuredBase, savedToken) = lookupCredentials(modelKey)
        if (configuredBase != canonicalWhisperEndpoint(base, modelKey)) {
            throw WhisperException(TextRef.Res(R.string.whisper_error_endpoint_changed))
        }
        val token = savedToken?.takeIf { it.isNotBlank() }
            ?: throw WhisperException(TextRef.Res(R.string.whisper_error_missing_key))
        if (remoteJob != null) {
            ticket.progress?.phase(ProgressPhase.RESTORING_REMOTE)
            return pollAndFetchQwen3(origin, remoteJob, submittedAt, durationMs, ticket, token)
        }
        if (file == null || !file.isFile) {
            throw WhisperException(TextRef.Res(R.string.whisper_audio_missing_download))
        }

        ticket.progress?.phase(ProgressPhase.MODEL_INFO)
        val model = resolveQwen3Model(listedModelIds(origin, ticket, token))
        val transcriptionUrl = endpoint(origin, "audio", "transcriptions")
        val submitUrl = endpoint(transcriptionUrl, "jobs")
        val job = executeWithoutRetry(
            qwen3UploadHttp,
            Request.Builder().url(submitUrl).post(qwen3Body(file, model, ticket.progress, async = true)),
            ticket,
            token,
        ) { response ->
            when (response.code) {
                202 -> {
                    val payload = parseObject(response.body?.string().orEmpty())
                    val jobId = payload["job_id"].jsonTextOrNull()?.takeIf { it.isNotBlank() }
                        ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))
                    val status = payload["status_url"].jsonTextOrNull()?.takeIf { it.isNotBlank() }
                        ?: response.header("Location").orEmpty()
                    val result = payload["result_url"].jsonTextOrNull().orEmpty()
                    Qwen3RemoteJob(
                        jobId,
                        resolveSameOriginRelativePath(submitUrl, origin, status),
                        resolveSameOriginRelativePath(submitUrl, origin, result),
                    )
                }
                404, 405, 501 -> null
                else -> throw WhisperException(readError(response.body?.string().orEmpty(), response.code, token))
            }
        }
        if (job != null) {
            val at = clockMs()
            onSubmitted(job, at)
            return pollAndFetchQwen3(origin, job, at, durationMs, ticket, token)
        }

        return executeWithoutRetry(
            qwen3UploadHttp,
            Request.Builder().url(transcriptionUrl).post(qwen3Body(file, model, ticket.progress, async = false)),
            ticket,
            token,
        ) { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw WhisperException(readError(text, response.code, token))
            cuesFromQwen3(parseObject(text), durationMs)
        }
    }

    private fun qwen3Body(file: File, model: String, reporter: TaskReporter?, async: Boolean): RequestBody {
        val afterUpload = if (async) ProgressPhase.SUBMITTING else ProgressPhase.WAITING_TRANSCRIPT
        val audio = file.asRequestBody(AUDIO.toMediaType()).withUploadProgress(reporter, afterUpload)
        return MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", uploadName(file), audio)
            .addFormDataPart("model", model)
            .addFormDataPart("language", "ja")
            .addFormDataPart("response_format", "json")
            .apply { if (async) addFormDataPart("timestamps", "true") }
            .build()
            .asOneShot()
    }

    private suspend fun <T> execute(
        client: OkHttpClient,
        builder: Request.Builder,
        ticket: InflightCalls.Ticket,
        token: String,
        read: (Response) -> T,
    ): T {
        val request = builder.header("Authorization", "Bearer $token").taskProgress(ticket.progress, false).build()
        val call = client.newCall(request)
        if (!calls.begin(ticket, call)) throw CancellationException()
        try {
            return call.withResponse { response -> withContext(Dispatchers.IO) { read(response) } }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (call.isCanceled()) throw CancellationException()
            throw error
        } finally {
            calls.end(ticket, call)
        }
    }

    private suspend fun <T> executeWithoutRetry(
        client: OkHttpClient,
        builder: Request.Builder,
        ticket: InflightCalls.Ticket,
        token: String,
        read: (Response) -> T,
    ): T = try {
        execute(client, builder, ticket, token, read)
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        throw WhisperException(TextRef.Res(R.string.whisper_error_connection))
    }

    private fun endpoint(base: HttpUrl, vararg parts: String): HttpUrl =
        base.newBuilder().apply {
            parts.forEach { addPathSegment(it) }
        }.build()

    private fun resolveSameOriginRelativePath(referenceUrl: HttpUrl, originUrl: HttpUrl, rawUrl: String): String {
        val url = rawUrl.trim().takeIf { it.isNotEmpty() }?.let(referenceUrl::resolve) ?: invalidRemoteUrl()
        if (!sameOrigin(url, originUrl) || !isQwen3RelativePath(url.encodedPath)) invalidRemoteUrl()
        return url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
    }

    private fun rebuildSameOriginUrl(originUrl: HttpUrl, storedRelativeUrl: String): HttpUrl {
        if (!isQwen3RelativePath(storedRelativeUrl)) invalidRemoteUrl()
        val path = storedRelativeUrl.substringBefore('?')
        val query = storedRelativeUrl.substringAfter('?', "").takeIf { '?' in storedRelativeUrl }
        val url = originUrl.newBuilder().encodedPath(path).encodedQuery(query).fragment(null).build()
        if (!sameOrigin(url, originUrl) || !isQwen3RelativePath(url.encodedPath)) invalidRemoteUrl()
        return url
    }

    private fun sameOrigin(url: HttpUrl, origin: HttpUrl): Boolean =
        url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port

    private fun invalidRemoteUrl(): Nothing =
        throw WhisperException(TextRef.Res(R.string.whisper_error_invalid_remote_url))

    private suspend fun listedModelIds(
        base: HttpUrl,
        ticket: InflightCalls.Ticket,
        token: String,
    ): List<String> =
        executeWithoutRetry(qwen3PollHttp, Request.Builder().url(endpoint(base, "models")).get(), ticket, token) { response ->
            if (response.code == 401 || response.code == 403) {
                throw WhisperException(readError(response.body?.string().orEmpty(), response.code, token))
            }
            if (!response.isSuccessful) return@executeWithoutRetry emptyList()
            val text = response.body?.string().orEmpty()
            val array = parseJsonObjectOrNull(text)?.jsonArray("data") ?: return@executeWithoutRetry emptyList()
            array.jsonObjects().mapNotNull { it.jsonString("id")?.takeIf(String::isNotBlank) }
        }

    private suspend fun pollAndFetchQwen3(
        origin: HttpUrl,
        job: Qwen3RemoteJob,
        submittedAt: Long?,
        durationMs: Long,
        ticket: InflightCalls.Ticket,
        token: String,
    ): List<WhisperCue> {
        val statusUrl = rebuildSameOriginUrl(origin, job.statusUrl)
        val resultUrl = rebuildSameOriginUrl(origin, job.resultUrl)
        val now = clockMs()
        val remaining = pollTimeoutMs - (now - (submittedAt ?: now)).coerceAtLeast(0L)
        val singleQuery = remaining <= 0L
        return withTimeoutOrNull(if (singleQuery) recoveryGraceMs else remaining) {
            pollQwen3(statusUrl, resultUrl, durationMs, ticket, token, singleQuery)
        } ?: throw WhisperException(TextRef.Res(R.string.whisper_error_timeout))
    }

    private suspend fun pollQwen3(
        statusUrl: HttpUrl,
        resultUrl: HttpUrl,
        durationMs: Long,
        ticket: InflightCalls.Ticket,
        token: String,
        singleQuery: Boolean,
    ): List<WhisperCue>? {
        val reporter = ticket.progress
        var retries = 0
        while (true) {
            val reply = executePollGet(statusUrl, ticket, token)
            if (reply == null || reply.code in QWEN3_TRANSIENT_STATUS_CODES) {
                if (singleQuery) return null
                reporter?.clearUnits()
                reporter?.phase(ProgressPhase.REMOTE_UNKNOWN)
                reporter?.retry()
                delay(backoffDelay(retries++))
                continue
            }
            if (reply.code != 200) throw WhisperException(readError(reply.text, reply.code, token, remoteJobQuery = true))

            retries = 0
            val payload = parseObject(reply.text)
            val status = payload["status"].jsonTextOrNull()
            if (status != "running") reporter?.clearUnits()
            when (status) {
                "queued", "pending" -> reporter?.phase(ProgressPhase.REMOTE_PENDING)
                "running" -> reportRemoteRunning(reporter, payload)
                "succeeded" -> {
                    reporter?.phase(ProgressPhase.FETCHING_RESULT)
                    fetchQwen3Result(resultUrl, durationMs, ticket, token, singleQuery)?.let { return it }
                }
                "failed" -> {
                    reporter?.phase(ProgressPhase.REMOTE_FAILED)
                    val code = payload.jsonObject("error")?.jsonInt("status_code") ?: reply.code
                    throw WhisperException(readError(reply.text, code, token))
                }
                else -> reporter?.phase(ProgressPhase.REMOTE_UNKNOWN)
            }
            if (singleQuery) return null
            delay(pollIntervalMs)
        }
    }

    private fun reportRemoteRunning(reporter: TaskReporter?, payload: JsonObject?) {
        if (reporter == null) return
        reporter.phase(ProgressPhase.REMOTE_RUNNING)
        val stage = payload?.get("stage").jsonTextOrNull()
        if (stage == "uploading") {
            val done = payload?.jsonLong("uploaded_parts")?.takeIf { it >= 0 }
            val total = payload?.jsonLong("total_parts")?.takeIf { it > 0 }
            if (done != null && total != null) {
                val uploaded = done.coerceAtMost(total)
                val detail = TextRef.Res(R.string.progress_detail_remote_upload_parts, listOf(uploaded, total))
                reporter.units(uploaded, total, ProgressUnit.ITEMS, detail)
                return
            }
        }
        reporter.clearUnits(TextRef.Res(when (stage) {
            "preparing_audio" -> R.string.progress_detail_remote_preparing_audio
            "allocating" -> R.string.progress_detail_remote_allocating
            "preparing_colab" -> R.string.progress_detail_remote_preparing_colab
            "uploading" -> R.string.progress_detail_remote_uploading
            "transcribing" -> R.string.progress_detail_remote_transcribing
            "downloading" -> R.string.progress_detail_remote_downloading
            else -> R.string.progress_detail_remote_processing
        }))
    }

    private suspend fun fetchQwen3Result(
        url: HttpUrl,
        durationMs: Long,
        ticket: InflightCalls.Ticket,
        token: String,
        singleQuery: Boolean,
    ): List<WhisperCue>? {
        var retries = 0
        while (true) {
            val reply = executePollGet(url, ticket, token)
            if (reply != null) {
                return when (reply.code) {
                    200 -> cuesFromQwen3(parseObject(reply.text), durationMs)
                    202 -> {
                        reportRemoteRunning(ticket.progress, null)
                        null
                    }
                    else -> throw WhisperException(readError(reply.text, reply.code, token, remoteJobQuery = true))
                }
            }
            if (singleQuery) return null
            ticket.progress?.retry()
            delay(backoffDelay(retries++))
        }
    }

    private data class PollReply(val code: Int, val text: String)

    private suspend fun executePollGet(url: HttpUrl, ticket: InflightCalls.Ticket, token: String): PollReply? = try {
        execute(qwen3PollHttp, Request.Builder().url(url).get(), ticket, token) { response ->
            PollReply(response.code, response.body?.string().orEmpty())
        }
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        null
    }

    private fun backoffDelay(retries: Int): Long =
        backoffDelaysMs.getOrElse(retries) { backoffDelaysMs.lastOrNull() ?: pollIntervalMs }

    private fun parseObject(text: String): JsonObject =
        parseJsonObjectOrNull(text) ?: throw WhisperException(TextRef.Res(R.string.whisper_error_failed))

    private fun readError(text: String, code: Int, token: String, remoteJobQuery: Boolean = false): TextRef {
        val root = parseJsonObjectOrNull(text)
        val error = root?.get("error")
        val nested = error as? JsonObject
        val detail = sequenceOf(
            errorDetail(nested?.get("detail")),
            nested?.get("message").jsonTextOrNull(),
            error.jsonTextOrNull(),
            errorDetail(root?.get("detail")),
            root?.get("message").jsonTextOrNull(),
        ).filterNotNull().map { sanitizeWhisperError(it, token) }.firstOrNull { it.isNotBlank() }
        return detail?.let(TextRef::Raw) ?: TextRef.Res(when (code) {
            401, 403 -> R.string.whisper_error_auth_failed
            404, 410 -> if (remoteJobQuery) R.string.whisper_error_remote_expired else R.string.whisper_error_failed
            413 -> R.string.whisper_error_file_too_large_remote
            503 -> R.string.whisper_error_server_busy
            504 -> R.string.whisper_error_remote_timeout
            else -> R.string.whisper_error_failed
        })
    }

    private fun errorDetail(value: JsonElement?): String? {
        if (value !is JsonArray) return value.jsonTextOrNull()
        return value.jsonObjects().asSequence().mapNotNull { item ->
            val message = item["msg"].jsonTextOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val location = item.jsonArray("loc").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (location.isEmpty()) message else "${location.joinToString(".")}: $message"
        }.take(2).joinToString("; ")
    }

    private fun sanitizeWhisperError(text: String, token: String): String {
        val withoutBearer = text.replace(BEARER_VALUE, "").replace(HTTP_URL, "")
        val withoutToken = if (token.length >= 6) {
            withoutBearer.replace(token, "")
        } else {
            withoutBearer.replace(Regex("""(?<![A-Za-z0-9_-])${Regex.escape(token)}(?![A-Za-z0-9_-])"""), "")
        }
        return withoutToken.trim().take(160)
    }

    private fun uploadName(file: File): String {
        val header = file.inputStream().use { input ->
            val buffer = ByteArray(16)
            val count = input.read(buffer)
            if (count <= 0) ByteArray(0) else buffer.copyOf(count)
        }
        return audioUploadName(file.name, header)
    }

    private companion object {
        const val AUDIO = "application/octet-stream"
        val QWEN3_TRANSIENT_STATUS_CODES = setOf(429, 502, 503, 504)
        val BEARER_VALUE = Regex("""Bearer\s+\S+""", RegexOption.IGNORE_CASE)
        val HTTP_URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    }
}

internal fun audioUploadName(fileName: String, header: ByteArray): String {
    val cleaned = fileName.replace(UNSAFE_UPLOAD_NAME_CHARS, "_").ifBlank { "audio" }
    val current = cleaned.substringAfterLast('.', "").lowercase()
    if ('.' in cleaned && current in AUDIO_EXTENSIONS) {
        val base = cleaned.substringBeforeLast('.')
        return "$base.$current"
    }
    val sniffed = sniffAudioExtension(header) ?: return cleaned
    return "${cleaned.substringBeforeLast('.').ifBlank { cleaned }}.$sniffed"
}

internal fun sniffAudioExtension(header: ByteArray): String? {
    if (header.size >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
        return "mp3"
    }
    if (header.size >= 2 && header[0] == 0xFF.toByte()) {
        val second = header[1].toInt() and 0xFF
        if (second and 0xE0 == 0xE0 && second and 0x06 == 0x02) return "mp3"
        if (second and 0xF6 == 0xF0) return "aac"
    }
    if (header.size >= 4 && header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
        header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
    ) return "webm"
    if (startsWith(header, "fLaC")) return "flac"
    if (startsWith(header, "OggS")) return "ogg"
    if (startsWith(header, "RIFF") && header.size >= 12 && header.copyOfRange(8, 12).decodeToString() == "WAVE") return "wav"
    if (header.size >= 8 && header.copyOfRange(4, 8).decodeToString() == "ftyp") return "m4a"
    return null
}

internal fun audioMimeTypeForExtension(ext: String?): String? = when (ext?.lowercase()) {
    "mp3" -> "audio/mp3"
    "m4a" -> "audio/m4a"
    "aac" -> "audio/aac"
    "wav" -> "audio/wav"
    "ogg" -> "audio/ogg"
    "opus" -> "audio/opus"
    "flac" -> "audio/flac"
    "webm" -> "audio/webm"
    else -> null
}

private fun startsWith(header: ByteArray, text: String): Boolean {
    val bytes = text.encodeToByteArray()
    return header.size >= bytes.size && header.copyOfRange(0, bytes.size).contentEquals(bytes)
}

private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac")
private val UNSAFE_UPLOAD_NAME_CHARS = Regex("""[\r\n"]""")

internal fun cuesFromQwen3(json: JsonObject, durationMs: Long): List<WhisperCue> {
    val segments = parseOnlineSegments(json)
    if (segments.isNotEmpty()) return segments
    val rawText = json.jsonStringOrEmpty("text")
    val words = parseWordPieces(json)
    if (words.isNotEmpty()) {
        val cues = groupQwen3TimedPieces(words, rawText)
        if (cues.isNotEmpty()) return cues
    }
    val timestamps = parseTimestampPieces(json)
    if (timestamps.isNotEmpty()) {
        val cues = groupQwen3TimedPieces(timestamps, rawText)
        if (cues.isNotEmpty()) return cues
    }
    return cueFromWholeTranscript(rawText, durationMs)
}

private fun parseOnlineSegments(json: JsonObject): List<WhisperCue> {
    return json.jsonArray("segments").jsonObjects().mapNotNull { item ->
        val line = item.jsonStringOrEmpty("text").trim()
        if (line.isEmpty()) return@mapNotNull null
        val start = secondsToMs(item.jsonDouble("start")) ?: return@mapNotNull null
        val end = secondsToMs(item.jsonDouble("end")) ?: return@mapNotNull null
        WhisperCue(start, if (end <= start) start + 1 else end, line)
    }.sortedBy { it.startMs }
}

private fun parseWordPieces(json: JsonObject): List<WhisperCue> =
    parseTimedPieceArray(json.jsonArray("words"), preferWordKey = true)

private fun parseTimestampPieces(json: JsonObject): List<WhisperCue> =
    parseTimedPieceArray(json.jsonArray("timestamps") ?: json.jsonArray("time_stamps"), preferWordKey = false)

private fun parseTimedPieceArray(array: JsonArray?, preferWordKey: Boolean): List<WhisperCue> {
    return array.jsonObjects().mapNotNull { item ->
        val line = if (preferWordKey) {
            item.jsonStringOrEmpty("word").ifBlank { item.jsonStringOrEmpty("text") }
        } else {
            item.jsonStringOrEmpty("text").ifBlank { item.jsonStringOrEmpty("word") }
        }
        if (line.isEmpty()) return@mapNotNull null
        val start = secondsToMs(
            if (preferWordKey) item.jsonDouble("start") ?: item.jsonDouble("start_time")
            else item.jsonDouble("start_time") ?: item.jsonDouble("start"),
        ) ?: return@mapNotNull null
        val end = secondsToMs(
            if (preferWordKey) item.jsonDouble("end") ?: item.jsonDouble("end_time")
            else item.jsonDouble("end_time") ?: item.jsonDouble("end"),
        ) ?: return@mapNotNull null
        WhisperCue(start, if (end <= start) start + 1 else end, line)
    }
}

private fun secondsToMs(seconds: Double?): Long? {
    if (seconds == null || !seconds.isFinite() || seconds < 0.0 || seconds > Long.MAX_VALUE / 1000.0) {
        return null
    }
    return (seconds * 1000.0).roundToLong()
}

