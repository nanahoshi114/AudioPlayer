package com.nanahoshi.audioplayer.dlsite

import com.nanahoshi.audioplayer.data.RemoteTextPreview
import com.nanahoshi.audioplayer.data.ExternalFileDownloader
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.jsonArray
import com.nanahoshi.audioplayer.data.jsonBool
import com.nanahoshi.audioplayer.data.jsonDouble
import com.nanahoshi.audioplayer.data.jsonInt
import com.nanahoshi.audioplayer.data.jsonLong
import com.nanahoshi.audioplayer.data.jsonObject
import com.nanahoshi.audioplayer.data.jsonObjects
import com.nanahoshi.audioplayer.data.jsonString
import com.nanahoshi.audioplayer.data.jsonStringOrEmpty
import com.nanahoshi.audioplayer.data.jsonStrings
import com.nanahoshi.audioplayer.data.jsonTextOrNull
import com.nanahoshi.audioplayer.data.parseJsonArrayOrNull
import com.nanahoshi.audioplayer.data.parseJsonObjectOrNull
import com.nanahoshi.audioplayer.data.withResponse
import com.nanahoshi.audioplayer.data.HttpRedirect
import com.nanahoshi.audioplayer.data.HttpRoots

import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.CredentialStore
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.data.db.FileKind
import com.nanahoshi.audioplayer.data.fileExtension
import com.nanahoshi.audioplayer.data.isAsmrAudio
import com.nanahoshi.audioplayer.data.previewKind
import com.nanahoshi.audioplayer.data.toHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingError
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray

enum class DlsiteFailureKind { AUTH, OTHER }

enum class DlsiteOperation { SEARCH, PRODUCT, WORK_PAGE, TRIAL, LOGIN, AUTHORIZE, COUNT, SALES, PURCHASES, SIGN, PLAY_TREE, AJAX_INFO }

enum class DlsiteSearchSite(val pathSegment: String, val referer: String) {
    MANIAX("maniax", "https://www.dlsite.com/maniax/"),
    GIRLS("girls", "https://www.dlsite.com/girls/"),
}

enum class DlsiteHostBucket { STORE, LOGIN, PLAY, PLAY_MEDIA, DLSITE_OTHER, CHOBIT, OTHER }

enum class DlsiteChallengeKind { NONE, CLOUDFLARE }

data class DlsiteDiagnosticEvent(
    val operation: DlsiteOperation,
    val hostBucket: DlsiteHostBucket,
    val statusCode: Int?,
    val challengeKind: DlsiteChallengeKind,
    val errorType: String,
    val elapsedMs: Long,
)

class DlsiteException(
    override val userText: TextRef,
    internal val statusCode: Int? = null,
    internal val kind: DlsiteFailureKind = if (statusCode == 401) DlsiteFailureKind.AUTH else DlsiteFailureKind.OTHER,
    cause: Throwable? = null,
) : Exception(userText.debugString(), cause), UserFacingError

data class DlsiteHit(
    val workno: String,
    val title: String,
    val circle: String,
    val coverUrl: String?,
    val vas: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val release: String = "",
    val workType: String = "",
)

data class DlsitePage(
    val works: List<DlsiteHit>,
    val total: Int,
    val fetched: Int = works.size,
)

data class DlsiteLanguageEdition(
    val workno: String,
    val lang: String,
    val label: String,
    val dlCount: Int? = null,
)

data class DlsiteTranslatorEdition(
    val workno: String,
    val makerName: String,
    val lang: String,
    val dlCount: Int? = null,
)

data class DlsiteTranslationInfo(
    val isOriginal: Boolean = false,
    val isParent: Boolean = false,
    val isChild: Boolean = false,
    val originalWorkno: String? = null,
    val parentWorkno: String? = null,
    val childWorknos: List<String> = emptyList(),
    val lang: String? = null,
)

data class DlsiteShowcase(
    val workno: String,
    val title: String,
    val circle: String,
    val vas: List<String>,
    val tags: List<String>,
    val release: String,
    val coverUrl: String?,
    val siteId: String,
    val gallery: List<String>,
    val trials: List<RemotePlayable>,
    val fileType: String = "",
    val fileTypeSpecial: String = "",
    val contentsFileSizeBytes: Long = 0L,
    val shortIntro: String = "",
    val fullIntro: String = "",
    val isAnnounce: Boolean = false,
    val languageEditions: List<DlsiteLanguageEdition> = emptyList(),
    val translators: List<DlsiteTranslatorEdition> = emptyList(),
    val translationInfo: DlsiteTranslationInfo? = null,
) {
    fun facts() = WorkFacts(title, circle, vas, tags, release, workno, shortIntro = shortIntro, fullIntro = fullIntro)
}

data class DlsiteWorkIntro(
    val workno: String,
    val title: String = "",
    val tags: List<String> = emptyList(),
    val shortIntro: String = "",
    val fullIntro: String = "",
) {
    internal fun facts() = WorkFacts(title, "", emptyList(), tags, "", workno, shortIntro = shortIntro, fullIntro = fullIntro)
}

data class SignedPlayFile(
    val url: String,
    val cookie: String,
    internal val sessionGeneration: Long = 0L,
    internal val signId: Long = 0L,
) {
    private var scopes: List<Cookie>? = null

    internal constructor(url: HttpUrl, cookies: List<Cookie>, sessionGeneration: Long = 0L, signId: Long = 0L) :
        this(url.toString(), cookies.filter { it.matches(url) }.sortedByDescending { it.path.length }.toDlsiteCookieHeader(), sessionGeneration, signId) {
        scopes = cookies.sortedByDescending { it.path.length }
    }

    internal fun cookieAt(target: HttpUrl): String? {
        val original = url.toHttpUrlOrNull() ?: return null
        if (!target.isTrustedDlsiteUrl() || target.host != original.host) return null
        val now = System.currentTimeMillis()
        return scopes?.filter { it.expiresAt > now && it.matches(target) }?.toDlsiteCookieHeader()
            ?: cookie.takeIf { target.encodedPath == original.encodedPath }
    }
}

internal fun isTrustedDlsitePlayHost(host: String): Boolean {
    val h = host.lowercase()
    return h == "dlsite.com" || h.endsWith(".dlsite.com")
}

@Serializable
data class DlsitePurchase(
    val workno: String,
    val title: String,
    val circle: String,
    val vas: List<String>,
    val coverUrl: String?,
    val release: String,
    val workType: String = "",
    val salesDate: String = "",
    val upgradeDate: String = "",
    val ageCategory: String = "",
)

class DlsiteClient internal constructor(
    private val readStoredSession: () -> String?,
    private val saveStoredSession: (String) -> Unit,
    private val clearStoredSession: () -> Unit,
    root: OkHttpClient = HttpRoots.shared,
    private val diagnostics: (DlsiteDiagnosticEvent) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val purchaseCache: DlsitePurchaseCache? = null,
) {
    constructor(
        credentials: CredentialStore,
        root: OkHttpClient = HttpRoots.shared,
        diagnostics: (DlsiteDiagnosticEvent) -> Unit = {},
    ) : this(credentials::dlsiteCookie, credentials::saveDlsiteCookie, credentials::clearDlsiteCookie, root, diagnostics)

    internal constructor(
        credentials: CredentialStore,
        root: OkHttpClient,
        purchaseCache: DlsitePurchaseCache,
        diagnostics: (DlsiteDiagnosticEvent) -> Unit = {},
    ) : this(
        credentials::dlsiteCookie, credentials::saveDlsiteCookie, credentials::clearDlsiteCookie,
        root, diagnostics, purchaseCache = purchaseCache,
    )

    private val client = root.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    private val introCache = object : LinkedHashMap<String, DlsiteWorkIntro>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DlsiteWorkIntro>?): Boolean = size > 128
    }

    private fun strictWorkno(input: String): String? =
        WorkIds.parts(input)?.let { it.prefix + it.digits }

    fun cachedIntro(input: String): DlsiteWorkIntro? {
        val workno = strictWorkno(input) ?: return null
        return synchronized(introCache) { introCache[canonicalWorkno(workno)] }
    }

    private fun putIntroCache(intro: DlsiteWorkIntro) {
        synchronized(introCache) { introCache[canonicalWorkno(intro.workno)] = intro }
    }

    internal val sessionExpired = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val accountRevision = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private val sessionGeneration = AtomicLong(0)
    private val sessionLock = Any()
    private var loginAttempt = 0L

    val committedSessionGeneration: Long
        get() = synchronized(sessionLock) { sessionGeneration.get() }

    private val purchaseSyncMutex = Mutex()
    private var nextSignId = 0L
    private val signCache = mutableMapOf<Pair<Long, String>, CachedPlaySign>()
    private val inFlightSigns = mutableMapOf<Pair<Long, String>, CompletableDeferred<DownloadToken>>()
    private var storedSnapshot: Pair<String, DlsiteCookieStore>? = null
    private var activeJar: DlsiteCookieJar? = null
    private var owned: Set<String>? = null

    fun hasSession(): Boolean = archiveSession() != null

    internal fun archiveSession(): String? = synchronized(sessionLock) {
        val raw = readStoredSession() ?: return@synchronized null
        val snapshot = storedSnapshot?.takeIf { it.first == raw }?.second
            ?: DlsiteCookieStore.deserialize(raw).also { storedSnapshot = raw to it }
        raw.takeIf { snapshot.isNotEmpty() }
    }

    suspend fun search(
        keyword: String,
        creator: String,
        genreIds: List<String>,
        allAges: Boolean,
        order: String,
        page: Int,
        site: DlsiteSearchSite = DlsiteSearchSite.MANIAX,
        options: List<String> = emptyList(),
        excludeOptions: List<String> = emptyList(),
    ): DlsitePage = withContext(Dispatchers.IO) {
        val parts = mutableListOf("language" to "jp")
        if (keyword.isNotBlank()) parts += "keyword" to keyword.trim()
        if (creator.isNotBlank()) parts += "keyword_creator" to creator.trim()
        if (allAges) parts += "age_category[0]" to "general"
        genreIds.forEachIndexed { index, id -> parts += "genre[$index]" to id }
        options.forEachIndexed { index, option -> parts += "options[$index]" to option }
        excludeOptions.forEachIndexed { index, option -> parts += "options_not[$index]" to option }
        parts += "order" to order
        parts += "work_type" to "SOU"
        parts += "per_page" to PAGE_SIZE.toString()
        parts += "page" to page.toString()
        val path = parts.joinToString("/") { (key, value) -> "$key/${encode(value)}" }
        val root = storeGet(
            DlsiteOperation.SEARCH, "https://www.dlsite.com/${site.pathSegment}/fsr/ajax/=/$path",
            acceptJson = true, referer = site.referer,
        ) {
            parseJsonObjectOrNull(it) ?: connectionError()
        }
        val html = root.jsonStringOrEmpty("search_result")
        val total = root.jsonObject("page_info")?.jsonInt("count") ?: 0
        val parsed = parseHits(html)
        val works = fillFromProducts(parsed.works, site)
        DlsitePage(works, total, parsed.fetched)
    }

    private suspend fun fillFromProducts(hits: List<DlsiteHit>, site: DlsiteSearchSite): List<DlsiteHit> {
        if (hits.isEmpty()) return hits
        val details = resolveProductCards(hits.map { it.workno }, { resolveCard(it, site) }, budgetMs = 8_000)
        if (details.isEmpty()) return hits
        val byId = details.associateBy { canonicalWorkno(it.workno) }
        return hits.mapNotNull { hit ->
            val detail = byId[canonicalWorkno(hit.workno)] ?: return@mapNotNull hit
            if (detail.workType.isNotBlank() && detail.workType != "SOU") return@mapNotNull null
            detail.copy(
                workno = hit.workno,
                title = detail.title.ifBlank { hit.title },
                circle = detail.circle.ifBlank { hit.circle },
                coverUrl = detail.coverUrl ?: hit.coverUrl,
                vas = detail.vas.ifEmpty { hit.vas },
                tags = detail.tags.ifEmpty { hit.tags },
                release = detail.release.ifBlank { hit.release },
            )
        }
    }

    private suspend fun resolveCard(workno: String, site: DlsiteSearchSite): DlsiteHit? {
        var blank: DlsiteHit? = null
        for (id in worknoCandidates(workno)) {
            val hit = try {
                parseProductCards(loadProduct(id, site)).firstOrNull {
                    canonicalWorkno(it.workno) == canonicalWorkno(id)
                }
            } catch (_: DlsiteException) {
                null
            } ?: continue
            if (hit.workType.isNotBlank() && hit.workType != "SOU") return hit
            if (readable(hit)) return hit
            if (blank == null) blank = hit
        }
        return pageCard(workno, site) ?: blank
    }

    private fun readable(hit: DlsiteHit): Boolean {
        val titleIsId = hit.title.isBlank() || canonicalWorkno(hit.title) == canonicalWorkno(hit.workno)
        return !titleIsId || hit.circle.isNotBlank()
    }

    private suspend fun pageCard(workno: String, site: DlsiteSearchSite): DlsiteHit? {
        for (id in worknoCandidates(workno)) {
            val page = workHtml(site.pathSegment, id, listOf(site.pathSegment, "maniax", "home").distinct())
            if (page.failure != null) break
            val html = page.html
            if (html.isBlank()) continue
            val title = titleOf(html)
            val circle = circleOf(html)
            val cover = galleryOf(html).firstOrNull()
            if (title.isBlank() && circle.isBlank() && cover == null) continue
            return DlsiteHit(
                workno = workno.uppercase(),
                title = title.ifBlank { workno.uppercase() },
                circle = circle,
                coverUrl = cover,
            )
        }
        return null
    }

    private suspend fun loadProduct(workno: String, site: DlsiteSearchSite = DlsiteSearchSite.MANIAX): JsonArray {
        val result = loadSiteProduct(workno, site)
        return if (result.isEmpty() && site != DlsiteSearchSite.MANIAX) loadSiteProduct(workno, DlsiteSearchSite.MANIAX)
        else result
    }

    private suspend fun loadSiteProduct(workno: String, site: DlsiteSearchSite): JsonArray = storeGet(
        DlsiteOperation.PRODUCT,
        "https://www.dlsite.com/${site.pathSegment}/api/=/product.json?workno=${encode(workno)}&locale=zh_CN",
        acceptJson = true, referer = site.referer,
    ) { body -> parseJsonArrayOrNull(body) ?: connectionError() }

    internal suspend fun lookupProduct(input: String): DlsiteShowcase? = withContext(Dispatchers.IO) {
        try {
            product(worknoOf(input))
        } catch (error: DlsiteException) {
            if (error.statusCode == 404) null else throw error
        }
    }

    suspend fun showcase(input: String): DlsiteShowcase = withContext(Dispatchers.IO) {
        val workno = worknoOf(input)
        val product = try {
            product(workno)
        } catch (_: DlsiteException) {
            null
        }
        val site = product?.siteId?.ifBlank { null } ?: "maniax"
        val lookup = product?.workno?.ifBlank { null } ?: workno
        coroutineScope {
            val htmlTask = async { workHtml(site, workno) }
            val ajaxTask = async {
                withTimeoutOrNull(4_000L) {
                    val primary = productInfoAjax(site, lookup)
                    val info = primary?.translationInfo ?: product?.translationInfo
                    val parentAjax = if (primary?.translators.isNullOrEmpty() && info?.isChild == true) {
                        info.parentWorkno
                            ?.takeIf { canonicalWorkno(it) != canonicalWorkno(lookup) }
                            ?.let { parentId -> productInfoAjax(site, parentId) }
                    } else {
                        null
                    }
                    when {
                        primary == null && parentAjax == null -> null
                        parentAjax == null -> primary
                        else -> ProductInfoAjax(
                            languageEditions = primary?.languageEditions.orEmpty().ifEmpty { parentAjax.languageEditions },
                            translators = parentAjax.translators,
                            translationInfo = info,
                        )
                    }
                }
            }
            val chobitTask = async { chobitEmbeds(lookup) }
            val page = htmlTask.await()
            val html = page.html
            if (product == null && html.isBlank()) {
                throw page.failure ?: DlsiteException(TextRef.Res(R.string.dlsite_error_work_missing))
            }
            val document = Jsoup.parse(html)
            val nuxt = NuxtDataDecoder.from(document)
            val gallery = galleryOf(html).ifEmpty { product?.gallery.orEmpty() }
            val base = product ?: DlsiteShowcase(
                workno = workno,
                title = extractTitle(document, nuxt).ifBlank { workno },
                circle = circleOf(html).ifBlank {
                    nuxtText(nuxt, "maker_name", "makerName", "circle_name", "circleName", "circle", "maker")
                },
                vas = emptyList(),
                tags = emptyList(),
                release = "",
                coverUrl = gallery.firstOrNull(),
                siteId = page.siteId,
                gallery = gallery,
                trials = emptyList(),
            )
            val (shortIntro, fullIntro) = extractIntro(product, document, nuxt)
            if (shortIntro.isNotBlank() || fullIntro.isNotBlank()) {
                putIntroCache(DlsiteWorkIntro(base.workno, base.title, base.tags, shortIntro, fullIntro))
            }
            val coverUrl = base.coverUrl ?: gallery.firstOrNull()
            val trials = (chobitOf(chobitTask.await(), html, coverUrl) +
                trialsOf(html, base.title, coverUrl, "https://www.dlsite.com/${page.siteId}/"))
                .distinctBy { it.remoteUrl }
                .map { it.copy(workno = base.workno, fileKey = null) }
            val ajax = ajaxTask.await()
            base.copy(
                coverUrl = coverUrl,
                siteId = page.siteId,
                gallery = gallery,
                trials = trials,
                shortIntro = shortIntro,
                fullIntro = fullIntro,
                isAnnounce = page.isAnnounce,
                languageEditions = ajax?.languageEditions.orEmpty().ifEmpty { parseWebLanguageEditions(document, nuxt) },
                translators = ajax?.translators.orEmpty(),
                translationInfo = ajax?.translationInfo ?: base.translationInfo,
            )
        }
    }

    suspend fun fetchIntro(input: String): DlsiteWorkIntro? {
        val workno = strictWorkno(input) ?: return null
        cachedIntro(workno)?.let { return it }
        return withContext(Dispatchers.IO) {
            val product = withTimeoutOrNull(4_000L) {
                try {
                    product(workno)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            val site = product?.siteId?.ifBlank { null } ?: "maniax"
            val page = withTimeoutOrNull(4_000L) {
                try {
                    workHtml(site, workno)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            val document = page?.html?.takeIf(String::isNotBlank)?.let { Jsoup.parse(it) }
            val nuxt = document?.let(NuxtDataDecoder::from)
            val (shortIntro, fullIntro) = if (document != null) {
                extractIntro(product, document, nuxt)
            } else {
                product?.shortIntro.orEmpty() to product?.fullIntro.orEmpty()
            }
            val title = product?.title.orEmpty()
                .takeUnless { strictWorkno(it)?.let(::canonicalWorkno) == canonicalWorkno(workno) }.orEmpty()
                .ifBlank { document?.let { extractTitle(it, nuxt) }.orEmpty() }
            val tags = product?.tags.orEmpty()
            if (shortIntro.isBlank() && fullIntro.isBlank() && title.isBlank() && tags.isEmpty()) {
                return@withContext null
            }
            val result = DlsiteWorkIntro(
                product?.workno?.ifBlank { null } ?: workno, title, tags, shortIntro, fullIntro,
            )
            if (shortIntro.isNotBlank() || fullIntro.isNotBlank()) putIntroCache(result)
            result
        }
    }

    private fun extractIntro(product: DlsiteShowcase?, document: Element, nuxt: NuxtDataDecoder?): Pair<String, String> {
        val shortIntro = product?.shortIntro.orEmpty().ifBlank { parseMetaDescription(document) }
            .ifBlank { if (product == null) nuxtText(nuxt, "intro_s", "description") else "" }
        val fullIntro = parseFullIntro(document, nuxt).ifBlank { product?.fullIntro.orEmpty() }
        return shortIntro to fullIntro.takeUnless { it == shortIntro }.orEmpty()
    }

    private fun extractTitle(document: Element, nuxt: NuxtDataDecoder?): String =
        titleOf(document).ifBlank { nuxtText(nuxt, "work_name", "workName") }
            .ifBlank { document.selectFirst("meta[property=og:title]")?.attr("content").orEmpty().trim() }
            .ifBlank { nuxtText(nuxt, "title") }

    private data class ProductInfoAjax(
        val languageEditions: List<DlsiteLanguageEdition>,
        val translators: List<DlsiteTranslatorEdition>,
        val translationInfo: DlsiteTranslationInfo?,
    )

    private suspend fun productInfoAjax(site: String, workno: String): ProductInfoAjax? {
        val root = try {
            storeGet(
                DlsiteOperation.AJAX_INFO,
                "https://www.dlsite.com/$site/product/info/ajax?product_id=${encode(workno)}&locale=zh_CN",
                acceptJson = true, referer = "https://www.dlsite.com/$site/",
            ) { body -> parseJsonObjectOrNull(body) ?: connectionError() }
        } catch (_: DlsiteException) {
            return null
        }
        val item = root.jsonObject(workno) ?: root.entries.firstOrNull { it.key.equals(workno, ignoreCase = true) }
            ?.value as? JsonObject ?: return null
        val languageEditions = item.jsonObjects("dl_count_items")
            .sortedBy { it.jsonInt("display_order") ?: Int.MAX_VALUE }
            .mapNotNull(::languageEdition)
            .distinctBy { canonicalWorkno(it.workno) }
        val translators = item.jsonObjects("translators").mapNotNull { translator ->
            if (translator.jsonInt("on_sale") != 1 && translator.jsonBool("is_sale") != true) return@mapNotNull null
            val id = editionWorkno(translator) ?: return@mapNotNull null
            DlsiteTranslatorEdition(
                workno = id,
                makerName = localized(translator["maker_name"]),
                lang = translator.jsonObject("translation_info")?.let(::editionLang).orEmpty(),
                dlCount = translator.jsonInt("dl_count"),
            )
        }.distinctBy { canonicalWorkno(it.workno) }
        return ProductInfoAjax(languageEditions, translators, item.jsonObject("translation_info")?.let(::translationInfo))
    }

    suspend fun loginWithCookie(raw: String, loadPurchases: Boolean = true) =
        verifyLogin(DlsiteCookieStore.deserialize(raw), loadPurchases)

    suspend fun loginWithWebCookies(
        cookiesByUrl: Map<String, String>,
        loadPurchases: Boolean = false,
    ) = verifyLogin(DlsiteCookieStore.fromWebCookies(cookiesByUrl), loadPurchases)

    private suspend fun verifyLogin(store: DlsiteCookieStore, loadPurchases: Boolean) {
        if (!store.isNotEmpty()) throw DlsiteException(TextRef.Res(R.string.dlsite_error_cookie_required))
        val (session, attempt) = synchronized(sessionLock) {
            Session(sessionGeneration.get(), DlsiteCookieJar(store)) to ++loginAttempt
        }
        withContext(Dispatchers.IO) {
            playRequest(DlsiteOperation.LOGIN, "${PLAY_REFERER}login/", session, acceptJson = false) { _, _ -> Unit }
            playRequest(DlsiteOperation.AUTHORIZE, "${PLAY_REFERER}api/authorize", session) { _, _ -> Unit }
            val count = purchaseCount(session)
            val ids = when {
                loadPurchases -> sales(session).map { canonicalWorkno(it.workno) }.toSet()
                count.user == 0L -> emptySet()
                else -> null
            }
            val context = currentCoroutineContext()
            synchronized(sessionLock) {
                context.ensureActive()
                checkGeneration(session.generation)
                if (loginAttempt != attempt) throw loginExpired()
                val verified = session.jar.snapshot()
                if (!verified.isNotEmpty()) throw loginExpired()
                val serialized = verified.serialize()
                saveStoredSession(serialized)
                storedSnapshot = serialized to verified
                activeJar = session.jar
                owned = ids
                sessionExpired.value = false
                accountRevision.value = sessionGeneration.incrementAndGet()
                clearSessionCaches()
            }
        }
    }

    fun logout() = synchronized(sessionLock) {
        clearStoredSession()
        storedSnapshot = null
        activeJar = null
        owned = null
        sessionExpired.value = false
        accountRevision.value = sessionGeneration.incrementAndGet()
        clearSessionCaches()
    }

    private fun clearSessionCaches() {
        signCache.clear()
        inFlightSigns.values.forEach { it.completeExceptionally(loginExpired()) }
        inFlightSigns.clear()
        purchaseCache?.clear()
    }

    private data class Session(
        val generation: Long,
        val jar: DlsiteCookieJar,
        val accountHash: String = "",
        val signingCookies: DlsiteCookieJar? = null,
    )

    private fun sessionOrNull(): Session? = synchronized(sessionLock) {
        val jar = activeJar ?: run {
            archiveSession() ?: return@synchronized null
            val store = storedSnapshot?.second ?: return@synchronized null
            DlsiteCookieJar(store).also { activeJar = it }
        }
        if (!jar.snapshot().isNotEmpty()) return@synchronized null
        // Authentication responses can rotate cookies in the active jar during a sync.
        val account = storedSnapshot?.second ?: return@synchronized null
        Session(sessionGeneration.get(), jar, account.accountFingerprint())
    }

    private fun requireSession(): Session = sessionOrNull()
        ?: throw DlsiteException(TextRef.Res(R.string.dlsite_error_login_required), statusCode = 401)

    private fun checkGeneration(generation: Long) {
        if (sessionGeneration.get() != generation) throw loginExpired()
    }

    private fun loginExpired() = DlsiteException(TextRef.Res(R.string.dlsite_error_login_expired), statusCode = 401)

    private data class PurchaseCount(
        val user: Long,
        val pageLimit: Int?,
        val concurrency: Int?,
        val dateMs: Long?,
    )

    private data class SaleRecord(val workno: String, val salesDate: String)

    private suspend fun purchaseCount(session: Session, last: Long = 0L): PurchaseCount = playRequest(
        DlsiteOperation.COUNT, "${PLAY_REFERER}api/v3/content/count?last=$last", session,
    ) { response, body ->
        val root = parseJsonObjectOrNull(body) ?: connectionError(response.code)
        val user = (root["user"] as? JsonPrimitive)?.takeUnless { it.isString }
            ?.longOrNull?.takeIf { response.code == 200 && it >= 0 }
            ?: connectionError(response.code)
        PurchaseCount(
            user, root.jsonInt("page_limit"), root.jsonInt("concurrency"),
            response.headers.getInstant("Date")?.toEpochMilli(),
        )
    }

    private suspend fun sales(session: Session, last: Long = 0L): List<SaleRecord> = playRequest(
        DlsiteOperation.SALES, "${PLAY_REFERER}api/v3/content/sales?last=$last", session,
    ) { response, body ->
        val records = parseJsonArrayOrNull(body) ?: connectionError(response.code)
        records.jsonObjects().mapNotNull { item ->
            val workno = item.jsonString("workno")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            SaleRecord(workno, item.jsonStringOrEmpty("sales_date"))
        }
    }

    internal suspend fun cachedPurchasesSnapshot(): DlsitePurchaseSnapshot? = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            val session = sessionOrNull() ?: return@synchronized null
            purchaseCache?.read(session.accountHash)
        }
    }

    suspend fun purchases(forceFull: Boolean = false): List<DlsitePurchase> = withContext(Dispatchers.IO) {
        val session = sessionOrNull() ?: return@withContext emptyList()
        purchaseSyncMutex.withLock {
            syncPurchases(session, forceFull)
        }
    }

    private suspend fun syncPurchases(session: Session, forceFull: Boolean): List<DlsitePurchase> {
        val previous = synchronized(sessionLock) {
            checkGeneration(session.generation)
            if (forceFull) null else purchaseCache?.read(session.accountHash)?.takeIf { it.lastSyncSec > 0L }
        }
        val last = previous?.lastSyncSec ?: 0L
        val count = purchaseCount(session, last)
        val nextSyncSec = ((count.dateMs ?: clockMs()) / 1000L - 60L).coerceAtLeast(0L)
        val next = if (count.user == 0L) {
            previous?.copy(lastSyncSec = nextSyncSec)
                ?: DlsitePurchaseSnapshot(accountHash = session.accountHash, lastSyncSec = nextSyncSec, items = emptyList())
        } else {
            val records = sales(session, last)
            if (records.isEmpty()) connectionError()
            val updated = purchaseDetails(session, records, count.concurrency)
            val ownedWorknos = previous?.ownedWorknos.orEmpty() + records.map { it.workno }
            val items = previous?.items.orEmpty().associateByTo(linkedMapOf()) { canonicalWorkno(it.workno) }
            for (purchase in updated) {
                val key = canonicalWorkno(purchase.workno)
                val oldWorkno = items[key]?.workno.orEmpty()
                items[key] = if (oldWorkno.length > purchase.workno.length) purchase.copy(workno = oldWorkno) else purchase
            }
            // Older snapshots may contain display items without a complete ownership list.
            val authoritativeWorknos = if (previous != null && previous.ownedWorknos.isEmpty() && previous.items.isNotEmpty()) {
                val allSales = sales(session)
                if (allSales.isEmpty()) connectionError()
                allSales.map { it.workno } + records.map { it.workno }
            } else ownedWorknos
            DlsitePurchaseSnapshot(
                accountHash = session.accountHash,
                lastSyncSec = nextSyncSec,
                items = items.values.toList(),
                ownedWorknos = authoritativeWorknos.distinctBy(::canonicalWorkno),
            )
        }
        val context = currentCoroutineContext()
        synchronized(sessionLock) {
            context.ensureActive()
            checkGeneration(session.generation)
            purchaseCache?.write(next)
            if (next.ownedWorknos.isNotEmpty() || next.items.isEmpty()) {
                owned = next.ownedWorknos.map(::canonicalWorkno).toSet()
            }
        }
        return next.items
    }

    private suspend fun purchaseDetails(session: Session, records: List<SaleRecord>, concurrency: Int?): List<DlsitePurchase> =
        coroutineScope {
            val permits = Semaphore((concurrency ?: 2).coerceIn(1, 4))
            records.distinctBy { canonicalWorkno(it.workno) }.chunked(100).map { batch ->
                async {
                    permits.withPermit {
                        val byWorkno = batch.associateBy { canonicalWorkno(it.workno) }
                        val body = JsonArray(batch.map { JsonPrimitive(it.workno) }).toString()
                        playRequest(DlsiteOperation.PURCHASES, "${PLAY_REFERER}api/v3/content/works", session, post = body) { response, json ->
                            val works = parseJsonObjectOrNull(json)?.jsonArray("works") ?: connectionError(response.code)
                            works.jsonObjects().mapNotNull { item ->
                                val key = canonicalWorkno(item.jsonStringOrEmpty("workno"))
                                byWorkno[key]?.let { parsePurchase(item, it) }
                            }
                        }
                    }
                }
            }.awaitAll().flatten()
        }

    suspend fun isPurchased(input: String): Boolean = withContext(Dispatchers.IO) {
        val session = sessionOrNull() ?: return@withContext false
        val key = canonicalWorkno(worknoOf(input))
        key in salesIds(session)
    }

    /** 已购列表还没读过时返回 null，不发起请求。 */
    fun cachedPurchased(input: String): Boolean? = synchronized(sessionLock) {
        if (sessionOrNull() == null) return@synchronized false
        val known = owned ?: return@synchronized null
        val key = try {
            canonicalWorkno(worknoOf(input))
        } catch (_: DlsiteException) {
            return@synchronized false
        }
        key in known
    }

    suspend fun playTree(input: String, artist: String?, coverUrl: String?): List<PlayEntry> =
        withContext(Dispatchers.IO) {
            val workno = worknoOf(input)
            var token = sign(workno)
            val tree = try {
                zipTree(token)
            } catch (error: DlsiteException) {
                if (error.kind == DlsiteFailureKind.AUTH || error.statusCode !in setOf(403, 404)) throw error
                token = sign(workno, token.signedFile(token.directory.mediaPath("ziptree.json")))
                zipTree(token)
            }
            val files = tree.jsonObject("playfile") ?: JsonObject(emptyMap())
            val nodes = tree.jsonArray("tree") ?: JsonArray(emptyList())
            val entries = nodes.jsonObjects().mapNotNull { parsePlayNode(it, files, token.directory, workno, artist, coverUrl) }
            checkGeneration(token.sessionGeneration)
            entries
        }

    private suspend fun zipTree(token: DownloadToken): JsonObject = playRequest(
        DlsiteOperation.PLAY_TREE, token.directory.mediaPath("ziptree.json").toString(),
        Session(token.sessionGeneration, DlsiteCookieJar(token.jarSnapshot, allowMediaCookies = true)),
    ) { response, body -> parseJsonObjectOrNull(body) ?: connectionError(response.code) }

    fun signedPlayFileBlocking(workno: String, optimizedName: String, failedSign: SignedPlayFile? = null): SignedPlayFile =
        kotlinx.coroutines.runBlocking { signedPlayFile(workno, optimizedName, failedSign) }

    internal suspend fun signedPlayFile(
        workno: String,
        optimizedName: String,
        failedSign: SignedPlayFile? = null,
    ): SignedPlayFile = withContext(Dispatchers.IO) {
        val name = optimizedName.removePrefix("dlsite:")
        if (name.isBlank() || name == "." || name == "..") {
            throw DlsiteException(TextRef.Res(R.string.dlsite_error_no_play_url))
        }
        val token = sign(worknoOf(workno), failedSign)
        val url = token.directory.mediaPath("optimized", name)
        synchronized(sessionLock) {
            checkGeneration(token.sessionGeneration)
            token.signedFile(url)
        }
    }

    private val externalFiles by lazy {
        ExternalFileDownloader(sign = { workno, fileKey, failedSign -> signedPlayFile(workno, fileKey, failedSign) })
    }

    internal suspend fun readText(preview: RemotePreview, limit: Int = TEXT_LIMIT): RemoteTextPreview =
        withContext(Dispatchers.IO) { externalFiles.readText(preview, limit) }

    internal suspend fun readFullText(
        preview: RemotePreview,
        maxBytes: Int = com.nanahoshi.audioplayer.data.MAX_SUBTITLE_TEXT_BYTES,
    ): String = withContext(Dispatchers.IO) { externalFiles.readFullText(preview, maxBytes) }

    private suspend fun salesIds(session: Session): Set<String> {
        synchronized(sessionLock) {
            checkGeneration(session.generation)
            owned?.let { return it }
        }
        val ids = sales(session).map { canonicalWorkno(it.workno) }.toSet()
        return synchronized(sessionLock) {
            checkGeneration(session.generation)
            owned ?: ids.also { owned = it }
        }
    }

    private suspend fun sign(workno: String, failedSign: SignedPlayFile? = null): DownloadToken {
        val session = requireSession()
        if (failedSign != null && failedSign.sessionGeneration != session.generation) throw loginExpired()
        val key = session.generation to canonicalWorkno(workno)
        while (true) {
            currentCoroutineContext().ensureActive()
            val (deferred, producer) = synchronized(sessionLock) {
                checkGeneration(session.generation)
                signCache[key]?.let { cached ->
                    if (cached.signId != failedSign?.signId && cached.expiresAtMs > clockMs()) return cached.token()
                    signCache.remove(key)
                }
                val pending = inFlightSigns[key]
                if (pending != null) pending to false
                else CompletableDeferred<DownloadToken>().also { inFlightSigns[key] = it } to true
            }
            if (!producer) {
                try {
                    return deferred.await().also { checkGeneration(session.generation) }
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancelled
                    continue
                }
            }

            val context = currentCoroutineContext()
            val result = runCatching { requestSign(workno, session) }
            return synchronized(sessionLock) {
                try {
                    context.ensureActive()
                    val signed = result.getOrThrow()
                    checkGeneration(session.generation)
                    val token = signed.copy(signId = ++nextSignId)
                    token.expiresAtMs?.let { expires ->
                        signCache[key] = CachedPlaySign(key.first, token.signId, key.second, token.directory, token.jarSnapshot, expires)
                        if (signCache.size > SIGN_CACHE_CAPACITY) {
                            val evicted = signCache.values.minWith(compareBy(CachedPlaySign::expiresAtMs, CachedPlaySign::signId))
                            signCache.remove(evicted.generation to evicted.worknoKey)
                        }
                    }
                    deferred.complete(token)
                    token
                } catch (cancelled: CancellationException) {
                    deferred.cancel(cancelled)
                    throw cancelled
                } catch (error: Throwable) {
                    deferred.completeExceptionally(error)
                    throw error
                } finally {
                    if (inFlightSigns[key] === deferred) inFlightSigns.remove(key)
                }
            }
        }
    }

    private suspend fun requestSign(workno: String, session: Session): DownloadToken {
        var last: DlsiteException? = null
        for (id in worknoCandidates(workno)) {
            try {
                // Media requests use only cookies issued during signing, including redirect responses.
                val signingSession = Session(
                    session.generation,
                    DlsiteCookieJar(session.jar.snapshot()),
                    signingCookies = DlsiteCookieJar(DlsiteCookieStore.fromCookies(emptyList()), allowMediaCookies = true),
                )
                return signOnce(id, signingSession)
            } catch (error: DlsiteException) {
                if (error.kind == DlsiteFailureKind.AUTH) throw error
                last = error
            }
        }
        throw last ?: DlsiteException(TextRef.Res(R.string.dlsite_error_no_play_url))
    }

    private suspend fun signOnce(workno: String, session: Session): DownloadToken = playRequest(
        DlsiteOperation.SIGN, "$DLSITE_PLAY_SIGN_URL?workno=$workno", session,
    ) { response, body ->
        val root = parseJsonObjectOrNull(body) ?: connectionError(response.code)
        val directory = root.jsonStringOrEmpty("url").toHttpUrlOrNull()?.takeIf(HttpUrl::isTrustedDlsiteUrl)
            ?: throw DlsiteException(TextRef.Res(R.string.dlsite_error_no_play_url), response.code)
        val path = directory.encodedPath.trimEnd('/') + "/"
        val signedCookies = root.jsonObject("cookies")?.entries.orEmpty().mapNotNull { (name, element) ->
            val value = element.jsonTextOrNull()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            ScopedCookie(name, value, directory.host, path, hostOnly = true, secure = true, httpOnly = false, expiresAt = null)
        }
        val signingCookies = checkNotNull(session.signingCookies)
        synchronized(sessionLock) {
            checkGeneration(session.generation)
            signingCookies.saveFromResponse(directory, DlsiteCookieStore.fromCookies(signedCookies).toCookies())
        }
        DownloadToken(
            directory, signingCookies.snapshot(), sessionGeneration = session.generation,
            expiresAtMs = parseSignExpiresAtMs(root["expires"], clockMs()),
        )
    }

    private suspend fun product(workno: String): DlsiteShowcase? {
        val fields = loadProduct(workno).jsonObjects().map(::productFields)
            .firstOrNull { canonicalWorkno(it.workno) == canonicalWorkno(workno) } ?: return null
        return DlsiteShowcase(
            workno = workno,
            title = fields.title.ifBlank { workno },
            circle = fields.circle,
            vas = fields.vas,
            tags = fields.tags,
            release = fields.release,
            coverUrl = fields.gallery.firstOrNull(),
            siteId = fields.siteId.ifBlank { "maniax" },
            gallery = fields.gallery,
            trials = emptyList(),
            fileType = fields.fileType,
            fileTypeSpecial = fields.fileTypeSpecial,
            contentsFileSizeBytes = fields.contentsFileSizeBytes,
            shortIntro = fields.shortIntro,
            fullIntro = fields.fullIntro,
            translationInfo = fields.translationInfo,
        )
    }

    private data class WorkHtmlPage(
        val html: String,
        val siteId: String,
        val isAnnounce: Boolean,
        val failure: DlsiteException? = null,
    )

    private suspend fun workHtml(
        site: String,
        workno: String,
        sites: List<String> = listOf(site, "maniax", "home", "girls").distinct(),
    ): WorkHtmlPage {
        for (route in listOf("work", "announce")) {
            for (name in sites) {
                val url = "https://www.dlsite.com/$name/$route/=/product_id/$workno.html/?locale=zh_CN"
                try {
                    val html = storeGet(DlsiteOperation.WORK_PAGE, url, acceptJson = false, referer = "https://www.dlsite.com/$name/") { it }
                    return WorkHtmlPage(html, name, isAnnounce = route == "announce")
                } catch (error: DlsiteException) {
                    if (error.statusCode != 404) return WorkHtmlPage("", site, isAnnounce = false, failure = error)
                }
            }
        }
        return WorkHtmlPage("", site, isAnnounce = false)
    }

    private suspend fun chobitOf(discovered: List<String>, html: String, coverUrl: String?): List<RemotePlayable> {
        val embeds = (discovered.distinct().take(4) +
            CHOBIT_EMBED.findAll(html).map { it.value.toHttps() }.distinct().take(4)).distinct()
        return embeds.flatMap { embed ->
            val referer = embed.substringBefore('?')
            val page = try {
                trialGet(embed, acceptJson = false)
            } catch (_: DlsiteException) {
                return@flatMap emptyList()
            }
            parseChobit(page, referer, coverUrl)
        }.toList()
    }

    private suspend fun chobitEmbeds(workno: String): List<String> {
        for (id in worknoCandidates(workno)) {
            val body = try {
                trialGet("https://chobit.cc/api/v1/dlsite/embed?workno=$id", acceptJson = true)
            } catch (_: DlsiteException) {
                continue
            }
            val urls = try {
                embedUrls(body)
            } catch (_: Exception) {
                emptyList()
            }
            if (urls.isNotEmpty()) return urls
        }
        return emptyList()
    }

    private suspend fun <T : Any> storeGet(
        operation: DlsiteOperation,
        url: String,
        acceptJson: Boolean,
        referer: String = STORE_REFERER,
        parse: (String) -> T,
    ): T = execute(operation, request(url, referer, acceptJson)) { response ->
        parse(response.body?.string().orEmpty())
    }

    private suspend fun trialGet(url: String, acceptJson: Boolean): String =
        execute(DlsiteOperation.TRIAL, request(url, "https://chobit.cc/", acceptJson)) { response ->
            response.body?.string().orEmpty()
        }

    private suspend fun <T : Any> playRequest(
        operation: DlsiteOperation,
        url: String,
        session: Session,
        acceptJson: Boolean = true,
        post: String? = null,
        parse: (Response, String) -> T,
    ): T {
        val request = request(url, PLAY_REFERER, acceptJson).newBuilder().apply {
            if (post != null) post(post.toRequestBody(JSON_MEDIA))
        }.build()
        return execute(operation, request, session) { response ->
            parse(response, response.body?.string().orEmpty())
        }
    }

    private fun request(url: String, referer: String, acceptJson: Boolean): Request =
        Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Referer", referer).apply {
            if (acceptJson) header("Accept", "application/json")
        }.build()

    private suspend fun <T : Any> execute(
        operation: DlsiteOperation,
        request: Request,
        session: Session? = null,
        parse: (Response) -> T,
    ): T {
        val started = System.nanoTime()
        var hop = request
        var status: Int? = null
        var challenge = DlsiteChallengeKind.NONE
        try {
            for (redirects in 0..HttpRedirect.MAX_HOPS) {
                val url = hop.url
                val trialHost = operation == DlsiteOperation.TRIAL && session == null &&
                    url.isHttps && url.port == 443 && url.host == "chobit.cc" &&
                    url.username.isEmpty() && url.password.isEmpty()
                if (!url.isTrustedDlsiteUrl() && !trialHost) connectionError(status)
                val cookie = if (session != null) synchronized(sessionLock) {
                    checkGeneration(session.generation)
                    val signingCookies = session.signingCookies
                    if (signingCookies != null && url.isDlsiteMediaPath()) signingCookies.headerFor(url)
                    else session.jar.headerFor(url)
                } else if (operation != DlsiteOperation.TRIAL && url.host == "www.dlsite.com") {
                    ADULT_ONLY_COOKIE
                } else ""
                val outgoing = hop.newBuilder().removeHeader("Cookie").apply {
                    if (cookie.isNotEmpty()) header("Cookie", cookie)
                }.build()
                status = null
                val result = client.newCall(outgoing).withResponse { response ->
                    status = response.code
                    if (response.isDlsiteCloudflareChallenge()) {
                        challenge = DlsiteChallengeKind.CLOUDFLARE
                        throw DlsiteException(TextRef.Res(R.string.dlsite_archive_error_verify), response.code)
                    }
                    if (session != null) synchronized(sessionLock) {
                        checkGeneration(session.generation)
                        val cookies = Cookie.parseAll(url, response.headers)
                        session.jar.saveFromResponse(url, cookies)
                        session.signingCookies?.saveFromResponse(url, cookies)
                    }
                    if (HttpRedirect.isRedirect(response.code)) {
                        if (redirects == HttpRedirect.MAX_HOPS) connectionError(response.code)
                        val target = HttpRedirect.resolve(url, response) ?: connectionError(response.code)
                        hop = hop.newBuilder().url(target).apply {
                            if (response.code == 303 || (response.code in 301..302 && hop.method == "POST")) {
                                get()
                                removeHeader("Content-Type")
                            }
                        }.build()
                        null
                    } else {
                        if (response.code == 401 || (session != null && url.host == "login.dlsite.com")) {
                            synchronized(sessionLock) {
                                if (session != null && session.jar === activeJar) sessionExpired.value = true
                            }
                            throw loginExpired()
                        }
                        if (!response.isSuccessful) connectionError(response.code)
                        parse(response).also { if (session != null) checkGeneration(session.generation) }
                    }
                }
                if (result != null) return result
            }
            connectionError(status)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val event = DlsiteDiagnosticEvent(
                operation, hop.url.dlsiteHostBucket(), status, challenge, error.javaClass.simpleName,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
            )
            runCatching { diagnostics(event) }
            if (error is DlsiteException) throw error
            connectionError(status)
        }
    }

    private fun connectionError(status: Int? = null): Nothing =
        throw DlsiteException(TextRef.Res(R.string.dlsite_error_connection), statusCode = status)

    private data class DownloadToken(
        val directory: HttpUrl,
        val jarSnapshot: DlsiteCookieStore,
        internal val sessionGeneration: Long = 0L,
        internal val signId: Long = 0L,
        val expiresAtMs: Long? = null,
    ) {
        fun signedFile(url: HttpUrl) = SignedPlayFile(url, jarSnapshot.toCookies(), sessionGeneration, signId)
    }

    private data class CachedPlaySign(
        val generation: Long,
        val signId: Long,
        val worknoKey: String,
        val directory: HttpUrl,
        val jarSnapshot: DlsiteCookieStore,
        val expiresAtMs: Long,
    ) {
        fun token() = DownloadToken(directory, jarSnapshot, generation, signId, expiresAtMs)
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        const val STORE_REFERER = "https://www.dlsite.com/maniax/"
        const val PLAY_REFERER = "https://play.dlsite.com/"
        private const val PAGE_SIZE = 20
        private const val TEXT_LIMIT = 512 * 1024
        private const val SIGN_CACHE_CAPACITY = 32
        private const val SIGN_EXPIRY_SAFETY_MARGIN_MS = 60_000L
        private const val SIGN_MAX_TTL_MS = 15 * 60_000L
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val WORK_TYPE = Regex("""\btype_([A-Z]{2,4})\b""")
        private val MEDIA = Regex("""(?i)(?:https?:)?//[^"'\\\s>]+\.(?:mp3|m4a|aac|wav|ogg)(?:\?[^"'\\\s]*)?""")
        private val CHOBIT_EMBED = Regex("""(?i)(?:https?:)?//chobit\.cc/embed/[0-9A-Za-z]+/[0-9A-Za-z]+""")
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg")

        internal fun parseSignExpiresAtMs(element: JsonElement?, nowMs: Long): Long? {
            val raw = (element as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return null
            val number = raw.toLongOrNull()
            val expires = when {
                number != null -> {
                    if (number <= 0L) return null
                    if (number >= 1_000_000_000_000L) number else number * 1000L
                }
                else -> runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
                    ?: parseLocalSignExpiry(raw, nowMs)
                    ?: return null
            }
            if (expires < Long.MIN_VALUE + SIGN_EXPIRY_SAFETY_MARGIN_MS) return null
            val safeExpiry = expires - SIGN_EXPIRY_SAFETY_MARGIN_MS
            if (safeExpiry <= nowMs) return null
            val ttlCap = nowMs.coerceAtMost(Long.MAX_VALUE - SIGN_MAX_TTL_MS) + SIGN_MAX_TTL_MS
            return minOf(safeExpiry, ttlCap)
        }

        private fun parseLocalSignExpiry(raw: String, nowMs: Long): Long? {
            val local = runCatching { LocalDateTime.parse(raw.replace(' ', 'T')) }.getOrNull() ?: return null
            val utc = runCatching { local.toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() ?: return null
            val jst = runCatching { local.toInstant(ZoneOffset.ofHours(9)).toEpochMilli() }.getOrNull() ?: return utc
            // A nearby JST time distinguishes a JST response from dates well beyond the cache horizon.
            val horizon = SIGN_MAX_TTL_MS + SIGN_EXPIRY_SAFETY_MARGIN_MS
            return if (nowMs in jst.saturatedMinus(horizon)..jst.saturatedPlus(horizon)) jst else utc
        }

        private fun Long.saturatedMinus(delta: Long): Long = coerceAtLeast(Long.MIN_VALUE + delta) - delta
        private fun Long.saturatedPlus(delta: Long): Long = coerceAtMost(Long.MAX_VALUE - delta) + delta

        fun worknoOf(input: String): String =
            com.nanahoshi.audioplayer.data.WorkIds.fromInput(input)
                ?: throw DlsiteException(TextRef.Res(R.string.dlsite_error_work_id_missing))

        internal fun worknoCandidates(workno: String): List<String> =
            com.nanahoshi.audioplayer.data.WorkIds.candidates(workno)

        internal fun embedUrls(json: String): List<String> {
            val works = parseJsonObjectOrNull(json)?.jsonArray("works") ?: return emptyList()
            return works.jsonObjects()
                .map { it.jsonStringOrEmpty("embed_url").toHttps() }
                .filter { it.startsWith("https://") }
        }

        fun canonicalWorkno(raw: String): String = com.nanahoshi.audioplayer.data.WorkIds.canonical(raw)

        private fun encode(value: String): String =
            URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        private const val ADULT_ONLY_COOKIE = "adultchecked=1"

        // Kept for the legacy parser test. The network paths use scoped Cookie jars.
        internal fun playAccessCookie(session: String?, extras: List<String>): String =
            mergeDlsiteCookies(session, *extras.toTypedArray())

        internal fun parseSearchCards(html: String): List<DlsiteHit> = parseHits(html).works

        private data class ProductFields(
            val workno: String,
            val title: String,
            val circle: String,
            val gallery: List<String>,
            val vas: List<String>,
            val tags: List<String>,
            val release: String,
            val workType: String,
            val siteId: String,
            val fileType: String,
            val fileTypeSpecial: String,
            val contentsFileSizeBytes: Long,
            val shortIntro: String,
            val fullIntro: String,
            val translationInfo: DlsiteTranslationInfo? = null,
        )

        /** 商品详情和搜索补充资料共用字段解析。 */
        private fun productFields(item: JsonObject): ProductFields {
            val makers = item.jsonObject("creaters")
            return ProductFields(
                workno = item.jsonStringOrEmpty("workno").ifBlank { item.jsonStringOrEmpty("product_id") }.uppercase(),
                title = localized(item["work_name"]),
                circle = localized(item["maker_name"]),
                gallery = sampleImages(item),
                vas = makers?.jsonObjects("voice_by").orEmpty().mapNotNull { localized(it["name"]).ifBlank { null } },
                tags = item.jsonObjects("genres").mapNotNull { localized(it["name"]).ifBlank { null } },
                release = item.jsonStringOrEmpty("regist_date").substringBefore('T').substringBefore(' '),
                workType = item.jsonStringOrEmpty("work_type"),
                siteId = item.jsonStringOrEmpty("site_id"),
                fileType = item.jsonStringOrEmpty("file_type"),
                fileTypeSpecial = item.jsonStringOrEmpty("file_type_special"),
                contentsFileSizeBytes = (item.jsonLong("contents_file_size") ?: 0L).coerceAtLeast(0L),
                shortIntro = introText(localized(item["intro_s"])),
                fullIntro = introText(localized(item["intro"])),
                translationInfo = item.jsonObject("translation_info")?.let(::translationInfo),
            )
        }

        private fun editionWorkno(item: JsonObject): String? =
            editionWorkno(item.jsonString("workno")) ?: editionWorkno(item.jsonString("product_id"))

        private fun editionWorkno(raw: String?): String? =
            raw?.trim()?.uppercase()?.takeIf(WorkIds::matches)

        private val EDITION_HREF = Regex(
            """(?:^|/)product_id/((?:RJ|VJ|BJ)\d+)(?=\.html(?:[/?#]|$)|[/?#]|$)""",
            RegexOption.IGNORE_CASE,
        )

        private fun editionLang(item: JsonObject): String =
            item.jsonStringOrEmpty("lang").ifBlank { item.jsonStrings("lang").firstOrNull().orEmpty() }

        private fun languageEdition(item: JsonObject): DlsiteLanguageEdition? {
            val workno = editionWorkno(item) ?: return null
            return DlsiteLanguageEdition(
                workno, editionLang(item),
                localized(item["display_label"]).ifBlank { localized(item["label"]) },
                item.jsonInt("dl_count"),
            )
        }

        private fun translationInfo(item: JsonObject): DlsiteTranslationInfo = DlsiteTranslationInfo(
            isOriginal = item.jsonFlag("is_original"),
            isParent = item.jsonFlag("is_parent"),
            isChild = item.jsonFlag("is_child"),
            originalWorkno = editionWorkno(item.jsonString("original_workno")),
            parentWorkno = editionWorkno(item.jsonString("parent_workno")),
            childWorknos = item.jsonStrings("child_worknos").mapNotNull(::editionWorkno).distinctBy(::canonicalWorkno),
            lang = editionLang(item).ifBlank { null },
        )

        private fun JsonObject.jsonFlag(key: String): Boolean = jsonBool(key) == true || jsonInt(key) == 1

        internal fun parseWebLanguageEditions(html: String): List<DlsiteLanguageEdition> {
            val document = Jsoup.parse(html)
            return parseWebLanguageEditions(document, NuxtDataDecoder.from(document))
        }

        private fun parseWebLanguageEditions(document: Element, nuxt: NuxtDataDecoder?): List<DlsiteLanguageEdition> {
            val links = document.select(".c-workEdition .c-workEdition__list a.c-workEdition__item--language")
                .mapNotNull { link ->
                    val workno = editionWorkno(EDITION_HREF.find(link.attr("href"))?.groupValues?.get(1))
                        ?: return@mapNotNull null
                    val label = link.selectFirst(".c-workEdition__itemLabel")?.text().orEmpty().ifBlank { link.text() }
                    val lang = link.attr("data-lang").ifBlank { link.attr("lang") }
                    DlsiteLanguageEdition(workno, lang, label)
                }
            return links.ifEmpty {
                (nuxt?.field("language_editions") as? JsonArray).jsonObjects().mapNotNull(::languageEdition)
            }.distinctBy { canonicalWorkno(it.workno) }
        }

        internal fun parseMetaDescription(html: String): String = parseMetaDescription(Jsoup.parse(html))

        private fun parseMetaDescription(document: Element): String =
            introText(document.selectFirst("meta[name=description]")?.attr("content").orEmpty().substringBefore("「DLsite"))

        internal fun parseFullIntro(html: String): String {
            val document = Jsoup.parse(html)
            return parseFullIntro(document, NuxtDataDecoder.from(document))
                .takeUnless { it == parseMetaDescription(document) }.orEmpty()
        }

        private fun parseFullIntro(document: Element, nuxt: NuxtDataDecoder?): String {
            val introductions = (nuxt?.field("introductions") as? JsonArray).jsonObjects().mapNotNull { part ->
                val title = introText(localized(part["title"]))
                val body = part.jsonObjects("body").mapNotNull { row ->
                    introText(localized(row["intro"])).ifBlank { null }
                }
                // Headings alone are not a description.
                if (body.isEmpty()) null else (listOf(title).filter(String::isNotBlank) + body).joinToString("\n")
            }
            return introductions.joinToString("\n\n").ifBlank {
                document.select(".work_parts_container").map(::introText).filter(String::isNotBlank).joinToString("\n\n")
            }
        }

        private fun nuxtText(nuxt: NuxtDataDecoder?, vararg keys: String): String =
            keys.firstNotNullOfOrNull { key ->
                val field = nuxt?.field(key)
                val value = if (field is JsonObject && "name" in field) field["name"] else field
                introText(localized(value)).ifBlank { null }
            }.orEmpty()

        private fun introText(html: String): String {
            if (html.isBlank()) return ""
            return introText(Jsoup.parseBodyFragment(html).body())
        }

        private fun introText(element: Element): String {
            val body = element.clone()
            body.select("br").forEach { it.replaceWith(TextNode("\n")) }
            body.select("p, div, li, h1, h2, h3, h4, h5, h6").forEach { it.appendChild(TextNode("\n")) }
            return body.wholeText().lines().joinToString("\n") { it.replace(' ', ' ').trim() }.trim()
        }

        internal fun parseProductCards(body: String): List<DlsiteHit> {
            val trimmed = body.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
            val array = parseJsonArrayOrNull(trimmed)
                ?: throw DlsiteException(TextRef.Res(R.string.dlsite_error_connection))
            return parseProductCards(array)
        }

        private fun parseProductCards(array: JsonArray): List<DlsiteHit> =
            array.jsonObjects().mapNotNull { item ->
                val fields = productFields(item)
                if (fields.workno.isBlank()) return@mapNotNull null
                DlsiteHit(
                    workno = fields.workno,
                    title = fields.title.ifBlank { fields.workno },
                    circle = fields.circle,
                    coverUrl = fields.gallery.firstOrNull(),
                    vas = fields.vas,
                    tags = fields.tags,
                    release = fields.release,
                    workType = fields.workType,
                )
            }

        private data class ParsedSearch(val works: List<DlsiteHit>, val fetched: Int)

        private fun parseHits(html: String): ParsedSearch {
            val cards = Jsoup.parse(html).select("[data-list_item_product_id], [data-product_id]")
            val works = cards.mapNotNull { card ->
                val workno = card.attr("data-list_item_product_id")
                    .ifBlank { card.attr("data-product_id") }
                    .trim()
                    .uppercase()
                if (workno.isEmpty() || !isVoiceCard(card)) return@mapNotNull null
                DlsiteHit(
                    workno = workno,
                    title = cardTitle(card).ifBlank { workno },
                    circle = cardText(card, "maker_name"),
                    coverUrl = cardCover(card),
                    vas = cardTexts(card, "author"),
                )
            }
            return ParsedSearch(works, cards.size)
        }

        private fun isVoiceCard(card: Element): Boolean {
            val types = card.allElements.flatMap { element ->
                element.classNames().mapNotNull { name -> WORK_TYPE.find(name)?.groupValues?.get(1) }
            }.toSet()
            return types.isEmpty() || "SOU" in types
        }

        private fun cardTitle(card: Element): String {
            card.selectFirst(".work_name")?.let { name ->
                anchorTitle(name).takeIf { it.isNotBlank() }?.let { return it }
            }
            return card.selectFirst("img[alt]")?.attr("alt").orEmpty().replace(' ', ' ').trim()
        }

        private fun cardText(card: Element, className: String): String =
            card.selectFirst(".$className")?.let(::anchorTitle).orEmpty()

        private fun cardTexts(card: Element, className: String): List<String> =
            card.selectFirst(".$className")?.let(::anchors).orEmpty()

        private fun anchorTitle(scope: Element): String = anchors(scope).maxByOrNull(String::length).orEmpty()

        private fun anchors(scope: Element): List<String> = scope.select("a").map { anchor ->
            anchor.attr("title").ifBlank { anchor.text() }.replace(' ', ' ').trim()
        }.filter(String::isNotBlank).distinct()

        private fun cardCover(card: Element): String? {
            val image = card.selectFirst("[class*=work_thumb] img")
                ?: card.selectFirst("img[data-src], img[src]")
                ?: return null
            val raw = image.attr("data-src").ifBlank { image.attr("src") }.trim()
            return raw.toHttps().ifBlank { null }
        }

        private fun sampleImages(item: JsonObject): List<String> {
            val urls = mutableListOf<String>()
            fun add(raw: String) {
                val url = raw.toHttps()
                if (url.startsWith("https://")) urls += url
            }
            item.jsonObject("image_main")?.jsonString("url")?.let(::add)
            item.jsonArray("image_samples")?.forEach { value ->
                when (value) {
                    is JsonPrimitive -> if (value.isString) add(value.content)
                    is JsonObject -> add(value.jsonStringOrEmpty("url"))
                    else -> Unit
                }
            }
            return urls.distinct()
        }

        internal fun parseChobit(html: String, referer: String, coverUrl: String?): List<RemotePlayable> {
            return Jsoup.parse(html).select("li[data-src]").mapNotNull { item ->
                val src = item.attr("data-src").trim().toHttps()
                if (src.isBlank()) return@mapNotNull null
                val extension = src.substringBefore('?').substringAfterLast('.').lowercase()
                if (extension !in AUDIO_EXT) return@mapNotNull null
                RemotePlayable(
                    title = item.attr("data-title").trim().ifBlank { "试听" },
                    artist = null,
                    coverUri = coverUrl,
                    remoteUrl = src,
                    source = TrackSource.DLSITE,
                    referer = referer,
                    durationMs = playtimeMs(item.attr("data-playtime")),
                )
            }.distinctBy { it.remoteUrl }.toList()
        }

        private fun playtimeMs(raw: String): Long {
            val parts = raw.trim().split(":").mapNotNull { it.toLongOrNull() }
            return when (parts.size) {
                3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000
                2 -> (parts[0] * 60 + parts[1]) * 1000
                1 -> parts[0] * 1000
                else -> 0
            }
        }

        internal fun galleryOf(html: String): List<String> {
            val document = Jsoup.parse(html)
            val scope = document.selectFirst(".product-slider-data, [class*=product-slider-data], [id*=product-slider-data]")
                ?: document.selectFirst("[class*=work_slider]")
                ?: return emptyList()
            return scope.allElements.mapNotNull { element ->
                element.attr("data-src").trim().takeIf(String::isNotBlank)?.toHttps()
            }.distinct()
        }

        private fun trialsOf(html: String, title: String, coverUrl: String?, referer: String): List<RemotePlayable> {
            val document = Jsoup.parse(html)
            val scope = document.selectFirst("[class*=trial_download], [id*=trial_download]") ?: document
            val urls = linkedSetOf<String>()
            fun absorb(raw: String) {
                if (raw.isBlank()) return
                MEDIA.findAll(raw).forEach { urls += it.value.toHttps() }
            }
            scope.allElements.forEach { element ->
                element.attributes().forEach { absorb(it.value) }
                if (element.tagName() == "script" || element.tagName() == "style") absorb(element.data())
            }
            return urls.mapIndexed { index, url ->
                val name = url.substringBefore('?').substringAfterLast('/').substringBefore('.')
                RemotePlayable(
                    title = name.ifBlank { if (urls.size == 1) title.ifBlank { "试听" } else "试听 ${index + 1}" },
                    artist = null,
                    coverUri = coverUrl,
                    remoteUrl = url,
                    source = TrackSource.DLSITE,
                    referer = referer,
                )
            }
        }

        internal fun titleOf(html: String): String = titleOf(Jsoup.parse(html))

        private fun titleOf(document: Element): String =
            document.getElementById("work_name")?.text()?.replace(' ', ' ')?.trim().orEmpty()

        internal fun circleOf(html: String): String =
            Jsoup.parse(html).getElementById("work_maker")?.selectFirst(".maker_name a")?.text()
                ?.replace(' ', ' ')?.trim().orEmpty()

        private fun parsePurchase(item: JsonObject, sale: SaleRecord): DlsitePurchase {
            val workno = item.jsonStringOrEmpty("workno").takeIf { it.length > sale.workno.length } ?: sale.workno
            val maker = item.jsonObject("maker")
            val files = item.jsonObject("work_files")
            val cover = files?.get("main").asUrl()
            val vas = item.jsonObjects("tags").mapNotNull { tag ->
                if (tag.jsonString("class") == "voice_by") localized(tag["name"]).ifBlank { null } else null
            }
            return DlsitePurchase(
                workno = workno,
                title = localized(item["name"]).ifBlank { workno },
                circle = localized(maker?.get("name")),
                vas = vas,
                coverUrl = cover,
                release = item.jsonStringOrEmpty("regist_date").substringBefore('T').substringBefore(' '),
                workType = item.jsonStringOrEmpty("work_type"),
                salesDate = item.jsonStringOrEmpty("sales_date").ifBlank { sale.salesDate },
                upgradeDate = item.jsonStringOrEmpty("upgrade_date"),
                ageCategory = item.jsonStringOrEmpty("age_category"),
            )
        }

        private fun localized(value: JsonElement?): String = when (value) {
            is JsonPrimitive -> value.takeIf { it.isString }?.content.orEmpty()
            is JsonObject -> value.jsonString("zh_CN").orEmpty().ifBlank {
                value.jsonString("ja_JP").orEmpty().ifBlank {
                    value.entries.mapNotNull { it.value.jsonTextOrNull()?.takeIf(String::isNotBlank) }.firstOrNull().orEmpty()
                }
            }
            else -> ""
        }

        private fun JsonElement?.asUrl(): String? = when (this) {
            is JsonPrimitive -> takeIf { it.isString }?.content?.toHttps()?.ifBlank { null }
            is JsonObject -> jsonString("url").orEmpty().ifBlank { jsonString("path").orEmpty() }.toHttps().ifBlank { null }
            else -> null
        }

        private fun parsePlayNode(
            node: JsonObject?,
            files: JsonObject,
            directory: HttpUrl,
            workno: String,
            artist: String?,
            coverUrl: String?,
        ): PlayEntry? {
            if (node == null) return null
            when (node.jsonStringOrEmpty("type")) {
                "hidden" -> return null
                "folder" -> {
                    val children = node.jsonArray("children") ?: JsonArray(emptyList())
                    val nested = children.jsonObjects()
                        .mapNotNull { parsePlayNode(it, files, directory, workno, artist, coverUrl) }
                    if (nested.isEmpty()) return null
                    return PlayEntry(node.jsonStringOrEmpty("name").ifBlank { "文件夹" }, nested, null, null)
                }
                "file" -> {
                    val hash = node.jsonStringOrEmpty("hashname")
                    val info = files.jsonObject(hash) ?: return null
                    val type = info.jsonStringOrEmpty("type")
                    val optimized = info.jsonObject(type)?.jsonObject("optimized")
                        ?: info.jsonObject("optimized")
                        ?: return null
                    if (optimized.jsonBool("crypt") == true) return null
                    val fileName = optimized.jsonStringOrEmpty("name")
                    if (fileName.isBlank() || fileName.endsWith(".m3u8", ignoreCase = true)) return null
                    if (fileName == "." || fileName == "..") return null
                    val url = directory.mediaPath("optimized", fileName).toString()
                    val title = node.jsonStringOrEmpty("name").ifBlank { fileName }
                    val duration = ((optimized.jsonDouble("duration") ?: 0.0) * 1000).toLong().coerceAtLeast(0)
                    val audio = isAsmrAudio(type, title) || isAsmrAudio(type, fileName)
                    return if (audio) {
                        PlayEntry(
                            title = title,
                            children = emptyList(),
                            audio = RemotePlayable(
                                title = title,
                                artist = artist,
                                coverUri = coverUrl,
                                remoteUrl = url,
                                source = TrackSource.DLSITE,
                                referer = PLAY_REFERER,
                                durationMs = duration,
                                workno = workno,
                                fileKey = fileName,
                            ),
                            preview = null,
                        )
                    } else {
                        val kind = when {
                            type.equals("image", ignoreCase = true) -> FileKind.IMAGE
                            type.equals("text", ignoreCase = true) -> FileKind.TEXT
                            else -> previewKind(title.ifBlank { fileName })
                        }
                        PlayEntry(
                            title = title,
                            children = emptyList(),
                            audio = null,
                            preview = RemotePreview(title, url, kind, PLAY_REFERER, authed = true, workno = workno, fileKey = fileName),
                        )
                    }
                }
                else -> return null
            }
        }
    }
}

/** Nuxt's devalue payload stores child values as indices into a shared array. */
private class NuxtDataDecoder(private val root: JsonElement, private val table: JsonArray?) {
    private val maxDepth = 8

    fun field(key: String): JsonElement? = find(root, key, depth = 0, visited = mutableMapOf())

    private fun find(value: JsonElement, key: String, depth: Int, visited: MutableMap<Int, Int>): JsonElement? {
        if (depth > maxDepth) return null
        return when (value) {
            is JsonObject -> value[key]?.let { decode(it, depth = 0, path = mutableSetOf()) }
                ?: value.values.firstNotNullOfOrNull { findChild(it, key, depth + 1, visited) }
            is JsonArray -> (wrappedValue(value)?.let(::listOf) ?: value).firstNotNullOfOrNull {
                findChild(it, key, depth + 1, visited)
            }
            else -> null
        }
    }

    private fun findChild(value: JsonElement, key: String, depth: Int, visited: MutableMap<Int, Int>): JsonElement? {
        val index = referenceIndex(value) ?: return find(value, key, depth, visited)
        if (depth >= (visited[index] ?: Int.MAX_VALUE)) return null
        visited[index] = depth
        return table?.getOrNull(index)?.let { find(it, key, depth, visited) }
    }

    private fun decode(value: JsonElement, depth: Int, path: MutableSet<Int>, resolveReference: Boolean = true): JsonElement? {
        if (depth > maxDepth) return null
        val index = if (resolveReference) referenceIndex(value) else null
        if (index != null) {
            if (!path.add(index)) return null
            return try {
                table?.getOrNull(index)?.let { decode(it, depth, path, resolveReference = false) }
            } finally {
                path.remove(index)
            }
        }
        return when (value) {
            is JsonObject -> JsonObject(value.entries.mapNotNull { (key, child) ->
                decode(child, depth + 1, path)?.let { key to it }
            }.toMap())
            is JsonArray -> {
                val wrapped = wrappedValue(value)
                if (wrapped != null) decode(wrapped, depth + 1, path)
                else JsonArray(value.mapNotNull { decode(it, depth + 1, path) })
            }
            else -> value
        }
    }

    private fun referenceIndex(value: JsonElement): Int? =
        if (table == null) null else (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun wrappedValue(value: JsonArray): JsonElement? = value.getOrNull(1)?.takeIf {
        table != null && value.size == 2 && value.first().jsonTextOrNull() in WRAPPERS
    }

    companion object {
        private val WRAPPERS = setOf("Reactive", "ShallowReactive", "Ref", "ShallowRef", "Readonly", "ShallowReadonly")

        fun from(document: Element): NuxtDataDecoder? {
            val script = document.selectFirst("script#__NUXT_DATA__")?.data() ?: return null
            val table = parseJsonArrayOrNull(script)
            val root = table?.firstOrNull() ?: parseJsonObjectOrNull(script) ?: return null
            return NuxtDataDecoder(root, table)
        }
    }
}

private fun HttpUrl.mediaPath(vararg segments: String): HttpUrl =
    newBuilder().encodedPath(encodedPath.trimEnd('/') + "/").apply {
        segments.forEach { addPathSegment(it) }
    }.build()

private fun HttpUrl.dlsiteHostBucket(): DlsiteHostBucket = when (host) {
    "www.dlsite.com" -> DlsiteHostBucket.STORE
    "login.dlsite.com" -> DlsiteHostBucket.LOGIN
    "play.dlsite.com" -> DlsiteHostBucket.PLAY
    "chobit.cc" -> DlsiteHostBucket.CHOBIT
    else -> when {
        host == "dl.dlsite.com" || host.endsWith(".dl.dlsite.com") -> DlsiteHostBucket.PLAY_MEDIA
        isTrustedDlsitePlayHost(host) -> DlsiteHostBucket.DLSITE_OTHER
        else -> DlsiteHostBucket.OTHER
    }
}

internal fun Response.isDlsiteCloudflareChallenge(): Boolean {
    if (code != 403) return false
    if (header("Cf-Mitigated").equals("challenge", ignoreCase = true)) return true
    val prefix = try {
        peekBody(8192).string().lowercase()
    } catch (_: IOException) {
        return false
    }
    return "challenge-platform" in prefix || "cf-chl" in prefix ||
        "<title>just a moment" in prefix || "<title>attention required" in prefix
}

/** Each completed lookup remains available when the page's enrichment budget expires. */
internal suspend fun resolveProductCards(
    worknos: List<String>,
    fetchSingle: suspend (String) -> DlsiteHit?,
    budgetMs: Long,
): List<DlsiteHit> {
    val ids = worknos.map(String::trim).filter(String::isNotEmpty).distinct()
    val resolved = AtomicReferenceArray<DlsiteHit>(ids.size)
    val permits = Semaphore(4)
    withTimeoutOrNull(budgetMs) {
        coroutineScope {
            ids.mapIndexed { index, id ->
                async {
                    permits.withPermit {
                        val hit = try {
                            fetchSingle(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (hit != null && DlsiteClient.canonicalWorkno(hit.workno) == DlsiteClient.canonicalWorkno(id)) {
                            resolved[index] = hit.copy(workno = id)
                        }
                    }
                }
            }.awaitAll()
        }
    }
    return ids.indices.mapNotNull(resolved::get)
}


/** Builds a transport for signed media. Each redirect is checked before making another request. */
internal fun dlsiteMediaClient(root: OkHttpClient): OkHttpClient = root.newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .cookieJar(CookieJar.NO_COOKIES)
    .apply { interceptors().add(0, DlsiteMediaRedirects) }
    .build()

private object DlsiteMediaRedirects : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        var url = original.url
        for (redirects in 0..HttpRedirect.MAX_HOPS) {
            if (!url.isTrustedDlsiteUrl()) throw IOException("DLsite media redirect rejected")
            val signed = original.tag(SignedPlayFile::class.java)
            val outgoing = original.newBuilder().url(url).removeHeader("Cookie").apply {
                signed?.cookieAt(url)?.takeIf(String::isNotEmpty)?.let { header("Cookie", it) }
            }.build()
            val response = chain.proceed(outgoing)
            if (!HttpRedirect.isRedirect(response.code)) return response
            url = response.use {
                if (redirects == HttpRedirect.MAX_HOPS) throw IOException("DLsite media redirect limit")
                HttpRedirect.resolve(url, it) ?: throw IOException("DLsite media redirect missing")
            }
        }
        throw IOException("DLsite media redirect limit")
    }
}
