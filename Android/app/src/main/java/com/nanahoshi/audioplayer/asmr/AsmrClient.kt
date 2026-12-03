package com.nanahoshi.audioplayer.asmr

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.MAX_SUBTITLE_TEXT_BYTES
import com.nanahoshi.audioplayer.data.RemoteTextPreview
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.data.jsonArray
import com.nanahoshi.audioplayer.data.jsonBool
import com.nanahoshi.audioplayer.data.jsonDouble
import com.nanahoshi.audioplayer.data.jsonInt
import com.nanahoshi.audioplayer.data.jsonLong
import com.nanahoshi.audioplayer.data.jsonNames
import com.nanahoshi.audioplayer.data.jsonObject
import com.nanahoshi.audioplayer.data.jsonObjects
import com.nanahoshi.audioplayer.data.jsonString
import com.nanahoshi.audioplayer.data.jsonStringOrEmpty
import com.nanahoshi.audioplayer.data.jsonStrings
import com.nanahoshi.audioplayer.data.parseJsonArrayOrNull
import com.nanahoshi.audioplayer.data.parseJsonObjectOrNull
import com.nanahoshi.audioplayer.data.readFullText
import com.nanahoshi.audioplayer.data.readRemoteTextPreview
import com.nanahoshi.audioplayer.data.withResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingError
import java.util.concurrent.TimeUnit


enum class AsmrErrorKind { NOT_FOUND, INVALID_RJ, OTHER }

class AsmrException(
    override val userText: TextRef,
    val kind: AsmrErrorKind = AsmrErrorKind.OTHER,
    cause: Throwable? = null,
) : Exception(userText.debugString(), cause), UserFacingError

sealed class CatalogLookup {
    data class Found(val item: AsmrCatalogItem) : CatalogLookup()
    data object Missing : CatalogLookup()
    data object Unknown : CatalogLookup()
}

data class AsmrPreview(
    val sourceId: String,
    val title: String,
    val coverUrl: String?,
)

data class AsmrCatalogItem(
    val id: Long,
    val sourceId: String,
    val title: String,
    val circle: String,
    val vas: List<String>,
    val tags: List<String>,
    val release: String,
    val coverUrl: String?,
)

data class AsmrPage(
    val works: List<AsmrCatalogItem>,
    val page: Int,
    val total: Int,
)

data class AsmrLanguageEdition(val workno: String, val lang: String, val label: String, val inDb: Boolean)

data class AsmrWork(
    val id: Long,
    val sourceId: String,
    val title: String,
    val circle: String,
    val vas: List<String>,
    val tags: List<String>,
    val release: String,
    val coverUrl: String?,
    val nodes: List<AsmrNode>,
    val languageEditions: List<AsmrLanguageEdition> = emptyList(),
    val originalWorkno: String? = null,
    val translationLang: String? = null,
) {
    fun facts() = WorkFacts(title, circle, vas, tags, release, sourceId)
}

data class WorkFacts(
    val title: String,
    val circle: String,
    val vas: List<String>,
    val tags: List<String>,
    val release: String,
    val sourceId: String,
    val asmrAvailable: Boolean = false,
    val shortIntro: String = "",
    val fullIntro: String = "",
) {
    fun toJson(): String = buildJsonObject {
        put("title", title)
        put("circle", circle)
        putJsonArray("vas") { vas.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("tags") { tags.forEach { add(JsonPrimitive(it)) } }
        put("release", release)
        put("sourceId", sourceId)
        if (asmrAvailable) put("asmrAvailable", true)
        if (shortIntro.isNotBlank()) put("shortIntro", shortIntro)
        if (fullIntro.isNotBlank()) put("fullIntro", fullIntro)
    }.toString()

    fun fillMissingFrom(fallback: WorkFacts?): WorkFacts {
        if (fallback == null) return this
        return copy(
            title = title.ifBlank { fallback.title },
            circle = circle.ifBlank { fallback.circle },
            vas = vas.ifEmpty { fallback.vas },
            tags = tags.ifEmpty { fallback.tags },
            release = release.ifBlank { fallback.release },
            sourceId = sourceId.ifBlank { fallback.sourceId },
            asmrAvailable = asmrAvailable || fallback.asmrAvailable,
            shortIntro = shortIntro.ifBlank { fallback.shortIntro },
            fullIntro = fullIntro.ifBlank { fallback.fullIntro },
        )
    }

    companion object {
        fun fromJson(raw: String?): WorkFacts? {
            val obj = parseJsonObjectOrNull(raw) ?: return null
            return WorkFacts(
                title = obj.jsonStringOrEmpty("title"),
                circle = obj.jsonStringOrEmpty("circle"),
                vas = obj.jsonArray("vas").jsonStrings(),
                tags = obj.jsonArray("tags").jsonStrings(),
                release = obj.jsonStringOrEmpty("release"),
                sourceId = obj.jsonStringOrEmpty("sourceId"),
                asmrAvailable = obj.jsonBool("asmrAvailable") ?: false,
                shortIntro = obj.jsonStringOrEmpty("shortIntro"),
                fullIntro = obj.jsonStringOrEmpty("fullIntro"),
            )
        }
    }
}

data class AsmrNode(
    val title: String,
    val type: String,
    val children: List<AsmrNode>,
    val streamUrl: String?,
    val durationMs: Long,
    val hash: String,
)

class AsmrClient internal constructor(
    root: OkHttpClient = com.nanahoshi.audioplayer.data.HttpRoots.shared,
    private val mirrors: List<String> = MIRRORS,
    apiConnectTimeoutMs: Long = API_CONNECT_TIMEOUT_MS,
    apiReadTimeoutMs: Long = API_READ_TIMEOUT_MS,
    apiCallTimeoutMs: Long = API_CALL_TIMEOUT_MS,
    private val operationDeadlineMs: Long = API_OPERATION_DEADLINE_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    @JvmOverloads
    constructor(
        root: OkHttpClient = com.nanahoshi.audioplayer.data.HttpRoots.shared,
    ) : this(root = root, mirrors = MIRRORS)

    private val apiCallTimeoutMs = apiCallTimeoutMs.coerceAtLeast(1L)

    private val client = root.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    private val apiClient = root.newBuilder()
        .connectTimeout(apiConnectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(apiReadTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(this.apiCallTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    private val sourceIds = object : LinkedHashMap<Long, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean = size > 256
    }

    internal fun cachedSourceId(workId: Long): String? = synchronized(sourceIds) { sourceIds[workId] }

    suspend fun preview(input: String): AsmrPreview = withContext(Dispatchers.IO) {
        val info = workInfo(input)
        AsmrPreview(
            sourceId = info.sourceId,
            title = info.title,
            coverUrl = info.coverUrl,
        )
    }

    suspend fun loadWork(input: String): AsmrWork = withContext(Dispatchers.IO) {
        val info = workInfo(input)
        val nodes = parseNodes(trackArray("/api/tracks/${info.id}?v=2"))
        info.toWork(nodes)
    }

    suspend fun facts(input: String): WorkFacts = withContext(Dispatchers.IO) {
        workInfo(input).toWork(emptyList()).facts()
    }

    suspend fun popular(page: Int, subtitleOnly: Boolean): AsmrPage = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("keyword", " ")
            put("page", page)
            put("pageSize", PAGE_SIZE)
            put("subtitle", if (subtitleOnly) 1 else 0)
            putJsonArray("localSubtitledWorks") { }
            putJsonArray("withPlaylistStatus") { }
        }
        parsePage(postJsonObject("/api/recommender/popular", body.toString()))
    }

    suspend fun search(
        keyword: String,
        order: String,
        sort: String,
        page: Int,
        subtitleOnly: Boolean,
    ): AsmrPage = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(keyword.ifBlank { " " }, Charsets.UTF_8.name()).replace("+", "%20")
        val subtitle = if (subtitleOnly) 1 else 0
        val path = "/api/search/$encoded?order=$order&sort=$sort&page=$page&pageSize=$PAGE_SIZE" +
            "&subtitle=$subtitle&includeTranslationWorks=true"
        parsePage(getJsonObject(path))
    }

    suspend fun lookupCatalog(input: String): CatalogLookup = withContext(Dispatchers.IO) {
        try {
            CatalogLookup.Found(workInfo(input).toCatalog())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: AsmrException) {
            when (error.kind) {
                AsmrErrorKind.NOT_FOUND, AsmrErrorKind.INVALID_RJ -> CatalogLookup.Missing
                else -> CatalogLookup.Unknown
            }
        } catch (_: Exception) {
            CatalogLookup.Unknown
        }
    }

    private suspend fun workInfo(input: String): WorkInfo {
        val code = extractCode(input)
        val info = getJsonObject("/api/workInfo/$code")
        val id = info.jsonLong("id") ?: 0L
        if (id <= 0L) throw AsmrException(TextRef.Res(R.string.asmr_error_work_id_missing))
        val sourceId = info.jsonStringOrEmpty("source_id").ifBlank { code }.uppercase()
        if (WorkIds.parts(sourceId) != null) synchronized(sourceIds) { sourceIds[id] = sourceId }
        val circle = info.jsonObject("circle")?.jsonString("name").orEmpty()
            .ifBlank { info.jsonStringOrEmpty("name") }
        val release = info.jsonStringOrEmpty("release").substringBefore('T').substringBefore(' ')
        val languageEditions = info.jsonObjects("other_language_editions_in_db").mapNotNull { edition ->
            val workno = edition.jsonStringOrEmpty("source_id")
                .ifBlank { edition.jsonStringOrEmpty("workno") }
                .trim()
                .uppercase()
                .takeIf(WorkIds::matches)
                ?: return@mapNotNull null
            val rawLang = edition.jsonStringOrEmpty("lang")
                .ifBlank { edition.jsonStrings("lang").firstOrNull().orEmpty() }
                .trim()
            val label = edition.jsonStringOrEmpty("label").trim().ifBlank { rawLang }
            AsmrLanguageEdition(workno, normalizeEditionLang(rawLang), label, inDb = true)
        }.distinctBy { WorkIds.canonical(it.workno) }
        val translation = info.jsonObject("translation_info")
        return WorkInfo(
            id = id,
            sourceId = sourceId,
            title = info.jsonStringOrEmpty("title").ifBlank { sourceId },
            circle = circle,
            vas = info.jsonNames("vas"),
            tags = info.jsonNames("tags"),
            release = release,
            coverUrl = info.jsonStringOrEmpty("mainCoverUrl").ifBlank { null },
            thumbUrl = info.jsonStringOrEmpty("thumbnailCoverUrl").ifBlank { null },
            languageEditions = languageEditions,
            originalWorkno = info.jsonStringOrEmpty("original_workno").trim().uppercase().takeIf(WorkIds::matches),
            translationLang = translation?.jsonStringOrEmpty("lang")
                ?.ifBlank { translation.jsonStrings("lang").firstOrNull().orEmpty() }
                ?.takeIf(String::isNotBlank),
        )
    }

    private data class WorkInfo(
        val id: Long,
        val sourceId: String,
        val title: String,
        val circle: String,
        val vas: List<String>,
        val tags: List<String>,
        val release: String,
        val coverUrl: String?,
        val thumbUrl: String?,
        val languageEditions: List<AsmrLanguageEdition>,
        val originalWorkno: String?,
        val translationLang: String?,
    ) {
        fun toWork(nodes: List<AsmrNode>) = AsmrWork(
            id = id,
            sourceId = sourceId,
            title = title,
            circle = circle,
            vas = vas,
            tags = tags,
            release = release,
            coverUrl = coverUrl,
            nodes = nodes,
            languageEditions = languageEditions,
            originalWorkno = originalWorkno,
            translationLang = translationLang,
        )

        fun toCatalog() = AsmrCatalogItem(
            id = id,
            sourceId = sourceId,
            title = title,
            circle = circle,
            vas = vas,
            tags = tags,
            release = release,
            coverUrl = thumbUrl ?: coverUrl,
        )
    }

    suspend fun trackTree(workId: Long): List<AsmrNode> = withContext(Dispatchers.IO) {
        parseNodes(trackArray("/api/tracks/$workId?v=2"))
    }

    private suspend fun trackArray(path: String): JsonArray =
        call(path, null, ::parseJsonArrayOrNull)

    internal suspend fun readText(url: String, limit: Int = TEXT_LIMIT): RemoteTextPreview = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .header("Origin", ORIGIN)
            .build()
        client.newCall(request).withResponse { response ->
            if (!response.isSuccessful) throw AsmrException(TextRef.Res(R.string.dlsite_error_file_open))
            response.body?.byteStream()?.readRemoteTextPreview(limit) ?: RemoteTextPreview("")
        }
    }

    internal suspend fun readFullText(
        url: String,
        maxBytes: Int = MAX_SUBTITLE_TEXT_BYTES,
    ): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .header("Origin", ORIGIN)
            .build()
        client.newCall(request).withResponse { response ->
            if (!response.isSuccessful) throw AsmrException(TextRef.Res(R.string.dlsite_error_file_open))
            response.body?.byteStream()?.readFullText(maxBytes).orEmpty()
        }
    }

    fun httpClient(): OkHttpClient = client

    internal fun apiHttpClient(): OkHttpClient = apiClient

    private suspend fun getJsonObject(path: String): JsonObject =
        call(path, null, ::parseJsonObjectOrNull)

    private suspend fun postJsonObject(path: String, json: String): JsonObject =
        call(path, json, ::parseJsonObjectOrNull)

    private suspend fun <T> call(
        path: String,
        json: String?,
        parse: (String) -> T?,
    ): T {
        val startedAt = clockMs()
        var last: TextRef? = null
        for (base in mirrors) {
            val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
            val remaining = operationDeadlineMs - elapsed
            if (remaining <= 0L) break
            val attemptTimeoutMs = minOf(apiCallTimeoutMs, remaining).coerceAtLeast(1L)
            try {
                val builder = Request.Builder()
                    .url(base + path)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", REFERER)
                    .header("Origin", ORIGIN)
                    .header("Accept", "application/json")
                val request = if (json == null) {
                    builder.get().build()
                } else {
                    builder.post(json.toRequestBody(JSON_MEDIA)).build()
                }
                val okCall = apiClient.newCall(request)
                okCall.timeout().timeout(attemptTimeoutMs, TimeUnit.MILLISECONDS)
                val result = withTimeout(attemptTimeoutMs) {
                    okCall.withResponse { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            val server = parseJsonObjectOrNull(body)?.jsonString("error").orEmpty()
                            val fallback = TextRef.Res(R.string.asmr_error_connection)
                            val serverError = server.takeIf(String::isNotBlank)?.let(TextRef::Raw) ?: fallback
                            when {
                                response.code == 404 -> throw AsmrException(
                                    TextRef.Res(R.string.asmr_error_work_missing), AsmrErrorKind.NOT_FOUND,
                                )
                                response.code == 400 && "workInfo" in path -> throw AsmrException(
                                    TextRef.Res(R.string.asmr_error_invalid_rj), AsmrErrorKind.INVALID_RJ,
                                )
                                response.code == 400 -> throw AsmrException(serverError)
                                else -> last = serverError
                            }
                            return@withResponse null
                        }
                        val parsed = parse(body)
                        if (parsed == null) {
                            last = TextRef.Res(R.string.asmr_error_connection)
                            return@withResponse null
                        }
                        parsed
                    }
                }
                if (result != null) return result
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                last = TextRef.Res(R.string.asmr_error_connection)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: AsmrException) {
                throw error
            } catch (_: Exception) {
                last = TextRef.Res(R.string.asmr_error_connection)
            }
        }
        throw AsmrException(last ?: TextRef.Res(R.string.asmr_error_connection))
    }

    private fun parsePage(root: JsonObject): AsmrPage {
        val pagination = root.jsonObject("pagination")
        return AsmrPage(
            works = root.jsonArray("works").toCatalog(),
            page = pagination?.jsonInt("currentPage") ?: 1,
            total = pagination?.jsonInt("totalCount") ?: 0,
        )
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        const val REFERER = "https://asmr.one/"
        const val ORIGIN = "https://asmr.one"
        private const val API_CONNECT_TIMEOUT_MS = 6_000L
        private const val API_READ_TIMEOUT_MS = 8_000L
        private const val API_CALL_TIMEOUT_MS = 8_000L
        private const val API_OPERATION_DEADLINE_MS = 20_000L
        private const val TEXT_LIMIT = 512 * 1024
        private const val PAGE_SIZE = 20
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val MIRRORS = listOf(
            "https://api.asmr-200.com",
            "https://api.asmr.one",
            "https://api.asmr-100.com",
            "https://api.asmr-300.com",
        )

        fun extractCode(input: String): String =
            com.nanahoshi.audioplayer.data.WorkIds.fromInput(input)
                ?: throw AsmrException(TextRef.Res(R.string.asmr_error_enter_rj))

        internal fun normalizeEditionLang(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            if (',' in trimmed) return trimmed.uppercase()
            return when (trimmed.uppercase()) {
                "JPN", "JA", "JA_JP", "JA-JP", "日本語", "日语", "日語", "JAPANESE" -> "JPN"
                "CHI_HANS", "ZH_CN", "ZH-CN", "简体中文", "簡体中文", "简中", "SIMPLIFIED CHINESE" -> "CHI_HANS"
                "CHI_HANT", "ZH_TW", "ZH-TW", "ZH_HK", "ZH-HK", "繁體中文", "繁体中文", "繁中", "TRADITIONAL CHINESE" -> "CHI_HANT"
                "ENG", "EN", "EN_US", "EN-US", "英语", "英語", "ENGLISH" -> "ENG"
                "KO_KR", "KO", "KR", "韩语", "韓語", "韓国語", "한국어", "KOREAN" -> "KO_KR"
                "SPA", "西班牙语", "スペイン語", "ESPAÑOL", "SPANISH" -> "SPA"
                "GER", "德语", "ドイツ語", "DEUTSCH", "GERMAN" -> "GER"
                "FRE", "法语", "フランス語", "FRANÇAIS", "FRENCH" -> "FRE"
                "THA", "泰语", "タイ語", "ไทย", "THAI" -> "THA"
                "VIE", "越南语", "ベトナム語", "TIẾNG VIỆT", "VIETNAMESE" -> "VIE"
                "IND", "印度尼西亚语", "インドネシア語", "BAHASA INDONESIA", "INDONESIAN" -> "IND"
                "ITA", "意大利语", "イタリア語", "ITALIANO", "ITALIAN" -> "ITA"
                "POR", "葡萄牙语", "ポルトガル語", "PORTUGUÊS", "PORTUGUESE" -> "POR"
                "SWE", "瑞典语", "スウェーデン語", "SVENSKA", "SWEDISH" -> "SWE"
                "NM" -> "NM"
                else -> trimmed
            }
        }

        fun findStream(nodes: List<AsmrNode>, hash: String?, title: String): String? {
            val raw = com.nanahoshi.audioplayer.data.rawFileKey(hash)
            val byHash = if (raw.isNullOrBlank()) {
                null
            } else {
                walk(nodes) { it.hash == raw || it.hash == hash }?.streamUrl
            }
            if (!byHash.isNullOrBlank()) return byHash
            return walk(nodes) { it.title == title }?.streamUrl
        }

        private fun walk(nodes: List<AsmrNode>, match: (AsmrNode) -> Boolean): AsmrNode? {
            for (node in nodes) {
                if (node.children.isNotEmpty()) {
                    walk(node.children, match)?.let { return it }
                }
                if (node.streamUrl != null && match(node)) return node
            }
            return null
        }
    }
}

private fun parseNodes(array: JsonArray): List<AsmrNode> = array.jsonObjects().map(::parseNode)

private fun parseNode(obj: JsonObject): AsmrNode {
    val children = obj.jsonArray("children")?.let(::parseNodes).orEmpty()
    val stream = obj.jsonStringOrEmpty("mediaStreamUrl").ifBlank { obj.jsonStringOrEmpty("mediaDownloadUrl") }.ifBlank { null }
    return AsmrNode(
        title = obj.jsonStringOrEmpty("title").ifBlank { "未命名" },
        type = obj.jsonStringOrEmpty("type"),
        children = children,
        streamUrl = stream,
        durationMs = ((obj.jsonDouble("duration") ?: 0.0) * 1000).toLong().coerceAtLeast(0),
        hash = obj.jsonStringOrEmpty("hash"),
    )
}

private fun JsonArray?.toCatalog(): List<AsmrCatalogItem> = jsonObjects().mapNotNull { item ->
    val id = item.jsonLong("id") ?: 0L
    if (id <= 0L) return@mapNotNull null
    val sourceId = item.jsonStringOrEmpty("source_id").uppercase()
    val circle = item.jsonObject("circle")?.jsonString("name").orEmpty()
        .ifBlank { item.jsonStringOrEmpty("name") }
    val cover = item.jsonStringOrEmpty("thumbnailCoverUrl")
        .ifBlank { item.jsonStringOrEmpty("mainCoverUrl") }
        .ifBlank { null }
    AsmrCatalogItem(
        id = id,
        sourceId = sourceId,
        title = item.jsonStringOrEmpty("title").ifBlank { sourceId },
        circle = circle,
        vas = item.jsonNames("vas"),
        tags = item.jsonNames("tags"),
        release = item.jsonStringOrEmpty("release").substringBefore('T').substringBefore(' '),
        coverUrl = cover,
    )
}
