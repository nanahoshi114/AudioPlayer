package com.nanahoshi.audioplayer.dlsite

import com.nanahoshi.audioplayer.data.CookieHeaders
import com.nanahoshi.audioplayer.data.sha256Hex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val PLAY_SIGN_HOST = "play.dl.dlsite.com"
private const val PLAY_SIGN_PATH = "/api/v3/download/sign/cookie"
internal const val DLSITE_PLAY_SIGN_URL = "https://$PLAY_SIGN_HOST$PLAY_SIGN_PATH"

internal fun HttpUrl.isDlsiteMediaPath(): Boolean =
    host == "media.dlsite.com" || (host == PLAY_SIGN_HOST && encodedPath != PLAY_SIGN_PATH)

/** Cloudflare 的验证 Cookie，只对登录页有效，不能当成 DLsite 登录凭证。 */
private val CLOUDFLARE_PREFIXES = listOf("cf_", "__cf", "_cfuvid")

internal fun isCloudflareCookie(name: String): Boolean =
    CLOUDFLARE_PREFIXES.any { name.startsWith(it, ignoreCase = true) }

/** 合并几段 Cookie 头，按名字去重；后面的值覆盖前面的，Cloudflare 项丢掉。 */
internal fun mergeDlsiteCookies(vararg headers: String?): String =
    CookieHeaders.merge(*headers, filter = { !isCloudflareCookie(it) })

@Serializable
internal data class ScopedCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val hostOnly: Boolean,
    val secure: Boolean,
    val httpOnly: Boolean,
    val expiresAt: Long?,
) {
    fun toOkHttp(): Cookie = Cookie.Builder().name(name).value(value).path(path).apply {
        if (hostOnly) hostOnlyDomain(domain) else domain(domain)
        if (secure) secure()
        if (httpOnly) httpOnly()
        expiresAt?.let(::expiresAt)
    }.build()

    companion object {
        fun from(cookie: Cookie) = ScopedCookie(
            cookie.name, cookie.value, cookie.domain, cookie.path,
            cookie.hostOnly, cookie.secure, cookie.httpOnly,
            cookie.expiresAt.takeIf { cookie.persistent },
        )
    }
}

internal class DlsiteCookieStore private constructor(private val cookies: List<ScopedCookie>) {
    @Serializable
    private data class Snapshot(val v: Int, val cookies: List<ScopedCookie>)

    private val fingerprint by lazy {
        sha256Hex(buildString {
            cookies.asSequence()
                .filterNot { isCloudflareCookie(it.name) }
                .sortedWith(compareBy(ScopedCookie::name, ScopedCookie::domain, ScopedCookie::path, ScopedCookie::value))
                .forEach { cookie ->
                    for (field in listOf(cookie.name, cookie.domain, cookie.path, cookie.value)) {
                        append(field.length).append(':').append(field)
                    }
                }
        })
    }

    fun serialize(): String = Json.encodeToString(Snapshot(1, cookies))

    fun accountFingerprint(): String = fingerprint

    fun isNotEmpty(): Boolean {
        val now = System.currentTimeMillis()
        return cookies.any { it.expiresAt == null || it.expiresAt > now }
    }

    fun normalizedSession(): Set<ScopedCookie> = cookies.toSet()

    fun toCookies(): List<Cookie> = cookies.map(ScopedCookie::toOkHttp)

    companion object {
        private val cookieName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        private val legacyHosts = listOf("play.dlsite.com", "www.dlsite.com", "login.dlsite.com")

        fun deserialize(raw: String?): DlsiteCookieStore {
            val value = raw.orEmpty().trim()
            if (value.startsWith("{")) {
                val snapshot = runCatching { Json.decodeFromString<Snapshot>(value) }.getOrNull()
                if (snapshot?.v == 1) return fromCookies(snapshot.cookies)
            }
            val fields = CookieHeaders.parse(value)
            return fromCookies(
                legacyHosts.flatMap { host -> seed(fields, host, "/") } +
                    seed(fields, PLAY_SIGN_HOST, PLAY_SIGN_PATH),
            )
        }

        fun fromWebCookies(cookiesByUrl: Map<String, String>): DlsiteCookieStore = fromCookies(
            cookiesByUrl.flatMap { (address, header) ->
                val url = address.toHttpUrlOrNull()?.takeIf { it.isTrustedDlsiteUrl() && !it.isDlsiteMediaPath() }
                    ?: return@flatMap emptyList()
                // CookieManager can return two values for one name (more specific paths first).
                val fields = linkedMapOf<String, String>()
                header.split(';').forEach { part ->
                    CookieHeaders.parse(part).forEach { (name, value) -> fields.putIfAbsent(name, value) }
                }
                seed(fields, url.host, url.encodedPath.trimEnd('/').ifEmpty { "/" })
            },
        )

        fun fromCookies(cookies: List<ScopedCookie>): DlsiteCookieStore {
            val now = System.currentTimeMillis()
            val valid = cookies.filter { cookie ->
                cookieName.matches(cookie.name) && !isCloudflareCookie(cookie.name) &&
                    cookie.value.all { it in ' '..'~' && it != ';' } &&
                    isTrustedDlsitePlayHost(cookie.domain) && cookie.path.startsWith("/") &&
                    (cookie.expiresAt == null || cookie.expiresAt > now) &&
                    runCatching { cookie.toOkHttp() }.isSuccess
            }
            return DlsiteCookieStore(valid.associateBy { Triple(it.name, it.domain, it.path) }.values.toList())
        }

        private fun seed(fields: Map<String, String>, host: String, path: String): List<ScopedCookie> =
            fields.map { (name, value) ->
                ScopedCookie(name, value, host, path, hostOnly = true, secure = true, httpOnly = false, expiresAt = null)
            }
    }
}

internal class DlsiteCookieJar(
    store: DlsiteCookieStore,
    private val allowMediaCookies: Boolean = false,
) : CookieJar {
    private val cookies = store.toCookies().toMutableList()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!url.isTrustedDlsiteUrl()) return
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            if (isCloudflareCookie(cookie.name) || !isTrustedDlsitePlayHost(cookie.domain)) continue
            // Cookie.matches also checks the request path. Set-Cookie may legitimately name a different path.
            val domainMatches = cookie.domain == url.host ||
                (!cookie.hostOnly && url.host.endsWith(".${cookie.domain}"))
            if (!domainMatches) continue
            val index = this.cookies.indexOfFirst {
                it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
            }
            if (cookie.expiresAt <= now) {
                if (index >= 0) this.cookies.removeAt(index)
            } else if (index >= 0) {
                this.cookies[index] = cookie
            } else {
                this.cookies.add(cookie)
            }
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!url.isTrustedDlsiteUrl() || (!allowMediaCookies && url.isDlsiteMediaPath())) return emptyList()
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.filter { it.matches(url) }.sortedByDescending { it.path.length }
    }

    @Synchronized
    fun snapshot(): DlsiteCookieStore = DlsiteCookieStore.fromCookies(cookies.map(ScopedCookie::from))

    fun headerFor(url: HttpUrl): String = loadForRequest(url).toDlsiteCookieHeader()
}

internal fun List<Cookie>.toDlsiteCookieHeader(): String = joinToString("; ") { "${it.name}=${it.value}" }

internal fun HttpUrl.isTrustedDlsiteUrl(): Boolean =
    isHttps && port == 443 && username.isEmpty() && password.isEmpty() && isTrustedDlsitePlayHost(host)
