package com.nanahoshi.audioplayer.dlsite

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlsiteCookieTest {
    @Test
    fun dropsCloudflareCookies() {
        val merged = mergeDlsiteCookies(
            "session=abc; __cf_bm=bm; cf_clearance=clear; _cfuvid=uvid; cf_chl_2=challenge; adultchecked=1",
        )
        assertEquals("session=abc; adultchecked=1", merged)
    }

    @Test
    fun keepsDlsiteLookalikes() {
        val merged = mergeDlsiteCookies("__sess=one; cfx=two; cf=three")
        assertEquals("__sess=one; cfx=two; cf=three", merged)
        assertFalse(isCloudflareCookie("__sess"))
        assertTrue(isCloudflareCookie("__cf_bm"))
        assertTrue(isCloudflareCookie("CF_CLEARANCE"))
    }

    @Test
    fun laterHeadersReplaceSameName() {
        val merged = mergeDlsiteCookies("session=old; a=1", "session=new; b=2")
        assertEquals("session=new; a=1; b=2", merged)
    }

    @Test
    fun keepsEqualsInsideValue() {
        val merged = mergeDlsiteCookies("token=abc==; empty=; plain")
        assertEquals("token=abc==; empty=", merged)
    }

    @Test
    fun blankHeadersGiveEmpty() {
        assertEquals("", mergeDlsiteCookies(null, "", "   "))
        assertEquals("", mergeDlsiteCookies("__cf_bm=only"))
    }

    @Test
    fun webScopesSurviveSerializationAndLongestPathWins() {
        val store = DlsiteCookieStore.fromWebCookies(linkedMapOf(
            "https://www.dlsite.com/" to "session=store; cf_clearance=ignored",
            "https://www.dlsite.com/maniax/" to "session=section; session=store",
            "https://login.dlsite.com/" to "session=login",
            "https://play.dlsite.com/" to "session=play",
            DLSITE_PLAY_SIGN_URL to "session=sign; session=less-specific",
            "https://play.dl.dlsite.com/" to "session=unscoped",
            "https://media.dlsite.com/" to "session=unscoped",
            "http://www.dlsite.com/" to "insecure=ignored",
            "https://www.dlsite.com:8443/" to "port=ignored",
            "https://user@play.dlsite.com/" to "userinfo=ignored",
            "https://www.dlsite.com.evil.example/" to "outside=ignored",
        ))
        assertTrue(store.serialize().startsWith("""{"v":1,"cookies":["""))
        val restored = DlsiteCookieStore.deserialize(store.serialize())
        assertEquals(store.normalizedSession(), restored.normalizedSession())
        val jar = DlsiteCookieJar(restored)
        assertEquals("session=section; session=store", jar.headerFor("https://www.dlsite.com/maniax/work".toHttpUrl()))
        assertEquals("session=store", jar.headerFor("https://www.dlsite.com/maniaxx".toHttpUrl()))
        assertEquals("session=login", jar.headerFor("https://login.dlsite.com/".toHttpUrl()))
        assertEquals("session=play", jar.headerFor("https://play.dlsite.com/".toHttpUrl()))
        assertSigningScope(jar, "session=sign")
    }

    @Test
    fun legacyHeadersSeedLoginHostsAndOnlyTheSigningEndpointOnTheMediaHosts() {
        val store = DlsiteCookieStore.deserialize("fixture=local-only; __cf_bm=ignored")
        val jar = DlsiteCookieJar(DlsiteCookieStore.deserialize(store.serialize()))
        for (host in listOf("play.dlsite.com", "www.dlsite.com", "login.dlsite.com")) {
            assertEquals("fixture=local-only", jar.headerFor("https://$host/".toHttpUrl()))
            assertEquals("", jar.headerFor("http://$host/".toHttpUrl()))
        }
        assertSigningScope(jar, "fixture=local-only")
    }

    @Test
    fun malformedSnapshotsAreEmpty() {
        assertFalse(DlsiteCookieStore.deserialize("""{"v":1,"cookies":null}""").isNotEmpty())
        assertFalse(DlsiteCookieStore.deserialize("""{"v":2,"cookies":[]}""").isNotEmpty())
    }

    @Test
    fun jarReplacesByDomainAndPathAndHonorsDeletionAndFlags() {
        val jar = DlsiteCookieJar(DlsiteCookieStore.deserialize("session=legacy"))
        val url = "https://play.dlsite.com/api/auth".toHttpUrl()
        fun save(vararg headers: String) = jar.saveFromResponse(url, headers.map { Cookie.parse(url, it)!! })
        save("session=api; Path=/api; HttpOnly; Secure; Max-Age=3600",
            "session=domain; Domain=dlsite.com; Path=/",
            "session=replaced; Path=/",
            "cf_clearance=ignored; Path=/",
            "old=expired; Expires=Thu, 01 Jan 1970 00:00:01 GMT")
        assertEquals("session=api; session=replaced; session=domain", jar.headerFor(url))
        val scoped = jar.snapshot().normalizedSession().single { it.path == "/api" }
        assertTrue(scoped.secure && scoped.httpOnly && scoped.hostOnly)
        assertTrue(scoped.expiresAt!! > System.currentTimeMillis())
        assertEquals("session=legacy; session=domain", jar.headerFor("https://www.dlsite.com/api".toHttpUrl()))
        assertSigningScope(jar, "session=legacy; session=domain")
        assertEquals("", jar.headerFor("https://play.dlsite.com:8443/api/".toHttpUrl()))
        save("session=gone; Path=/api; Max-Age=0")
        assertEquals("session=replaced; session=domain", jar.headerFor(url))
    }

    private fun assertSigningScope(jar: DlsiteCookieJar, expected: String) {
        assertEquals(expected, jar.headerFor("$DLSITE_PLAY_SIGN_URL?workno=RJ123".toHttpUrl()))
        for (url in listOf(
            "https://play.dl.dlsite.com/",
            "https://play.dl.dlsite.com/signed/optimized/track.mp3",
            "$DLSITE_PLAY_SIGN_URL/extra",
            "https://media.dlsite.com/signed/optimized/track.mp3",
        )) {
            assertEquals("", jar.headerFor(url.toHttpUrl()))
        }
    }
}
