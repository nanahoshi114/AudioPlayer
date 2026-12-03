package com.nanahoshi.audioplayer.dlsite

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.HttpRedirect
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DlsiteClientTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun webLoginFollowsOAuthAndCommitsScopedCookiesForZeroPurchases() = runBlocking {
        val fixture = Fixture("session=previous") { request ->
            when (request.url.encodedPath) {
                "/login/" -> {
                    assertEquals("session=play", request.header("Cookie"))
                    reply(request, 302, headers = arrayOf("Location" to "https://www.dlsite.com/maniax/oauth"))
                }
                "/maniax/oauth" -> {
                    assertEquals("session=section; session=store", request.header("Cookie"))
                    reply(request, 302, headers = arrayOf("Location" to "https://login.dlsite.com/oauth2/authorize"))
                }
                "/oauth2/authorize" -> {
                    assertEquals("session=login", request.header("Cookie"))
                    reply(request, 302, headers = arrayOf("Location" to "https://play.dlsite.com/complete"))
                }
                "/complete" -> reply(request, 200, headers = arrayOf("Set-Cookie" to "grant=ready; Path=/api; Secure; HttpOnly"))
                "/api/authorize" -> {
                    assertEquals("grant=ready; session=play", request.header("Cookie"))
                    reply(request, 204, headers = arrayOf("Set-Cookie" to "grant=authorized; Path=/api; Secure",
                        "Set-Cookie" to "cf_clearance=discarded; Path=/"))
                }
                "/api/v3/content/count" -> {
                    assertEquals("grant=authorized; session=play", request.header("Cookie"))
                    reply(request, 200, """{"user":0}""",
                        arrayOf("Set-Cookie" to "account=domain; Domain=dlsite.com; Path=/; Secure"))
                }
                SIGN_PATH -> {
                    if (request.header("Cookie") != "session=sign; account=domain") reply(request, 401)
                    else reply(request, 200, """{"url":"https://play.dl.dlsite.com/signed/","cookies":{"media":"grant"}}""")
                }
                "/signed/ziptree.json" -> {
                    assertEquals("play.dl.dlsite.com", request.url.host)
                    assertEquals("media=grant", request.header("Cookie"))
                    reply(request, 200, """{"tree":[]}""")
                }
                else -> failRequest(request)
            }
        }
        fixture.client.loginWithWebCookies(mapOf(
            "https://play.dlsite.com/" to "session=play",
            "https://www.dlsite.com/" to "session=store",
            "https://www.dlsite.com/maniax/" to "session=section",
            "https://login.dlsite.com/" to "session=login",
            DLSITE_PLAY_SIGN_URL to "session=sign",
        ))
        assertEquals(1, fixture.saves.size)
        assertTrue(fixture.client.hasSession())
        assertEquals(fixture.saves.single(), fixture.client.archiveSession())
        assertFalse(fixture.stored!!.contains("cf_clearance"))
        assertEquals(false, fixture.client.cachedPurchased("RJ123"))
        assertTrue(fixture.client.playTree("RJ123", null, null).isEmpty())
        assertEquals("media=grant", fixture.client.signedPlayFile("RJ123", "track.mp3").cookie)
        assertTrue(fixture.events.isEmpty())
    }

    @Test fun pastedLoginLoadsSalesByDefaultAndLeavesPriorSessionOnFailure() = runBlocking {
        var authorizeStatus = 200
        val fixture = Fixture { request ->
            when (request.url.encodedPath) {
                "/login/" -> reply(request, 200)
                "/api/authorize" -> reply(request, authorizeStatus)
                "/api/v3/content/count" -> reply(request, 200, """{"user":1}""")
                "/api/v3/content/sales" -> reply(request, 200, """[{"workno":"RJ01234567"}]""")
                SIGN_PATH -> if (request.header("Cookie") == "session=first") signReply(request) else reply(request, 401)
                else -> failRequest(request)
            }
        }
        val initialGeneration = fixture.client.committedSessionGeneration
        fixture.client.loginWithCookie("session=first")
        val firstGeneration = fixture.client.committedSessionGeneration
        assertTrue(firstGeneration > initialGeneration)
        val original = fixture.stored
        assertEquals(true, fixture.client.cachedPurchased("RJ1234567"))
        assertEquals("media=1", fixture.client.signedPlayFile("RJ01234567", "track.mp3").cookie)
        authorizeStatus = 401
        val failure = runCatching { fixture.client.loginWithCookie("session=second") }.exceptionOrNull() as DlsiteException
        assertEquals(DlsiteFailureKind.AUTH, failure.kind)
        assertEquals(original, fixture.stored)
        assertEquals(firstGeneration, fixture.client.committedSessionGeneration)
        assertEquals(true, fixture.client.cachedPurchased("RJ01234567"))
        assertEquals(DlsiteOperation.AUTHORIZE, fixture.events.single().operation)

        authorizeStatus = 200
        fixture.client.loginWithCookie("session=third")
        val switchedGeneration = fixture.client.committedSessionGeneration
        assertTrue(switchedGeneration > firstGeneration)
        fixture.client.logout()
        assertTrue(fixture.client.committedSessionGeneration > switchedGeneration)
    }

    @Test fun failedOrCancelledLoginPreservesInFlightPlayTreeAndItsForbiddenOrMissingRetry() = runBlocking {
        for (cancelLogin in listOf(false, true)) {
            for (status in listOf(403, 404)) {
                val treeStarted = CountDownLatch(1)
                val releaseTree = CountDownLatch(1)
                val loginStarted = CountDownLatch(1)
                val releaseLogin = CountDownLatch(1)
                val signs = AtomicInteger()
                val trees = AtomicInteger()
                val fixture = Fixture(ACCOUNT, clockMs = { NOW_MS }) { request ->
                    when (request.url.encodedPath) {
                        SIGN_PATH -> {
                            assertEquals(ACCOUNT, request.header("Cookie"))
                            signReply(request, signs.incrementAndGet())
                        }
                        "/signed/ziptree.json" -> {
                            val attempt = trees.incrementAndGet()
                            assertEquals("media=$attempt", request.header("Cookie"))
                            if (attempt == 1) {
                                treeStarted.countDown()
                                check(releaseTree.await(5, TimeUnit.SECONDS))
                            }
                            reply(request, if (attempt == 1) status else 200, """{"tree":[]}""")
                        }
                        "/login/", "/api/authorize" -> reply(request, 200)
                        "/api/v3/content/count" -> {
                            loginStarted.countDown()
                            if (cancelLogin) check(releaseLogin.await(5, TimeUnit.SECONDS))
                            reply(request, if (cancelLogin) 200 else 401, """{"user":0}""")
                        }
                        else -> failRequest(request)
                    }
                }
                val client = fixture.client
                val original = client.signedPlayFile("RJ123", "track.mp3")
                val generation = client.committedSessionGeneration
                val tree = async { client.playTree("RJ123", null, null) }
                try {
                    assertTrue(treeStarted.awaitOnIo())
                    val login = async { runCatching { client.loginWithCookie("session=replacement", loadPurchases = false) } }
                    assertTrue(loginStarted.awaitOnIo())
                    if (cancelLogin) {
                        login.cancelAndJoin()
                        releaseLogin.countDown()
                    } else {
                        val failure = login.await().exceptionOrNull() as DlsiteException
                        assertEquals(DlsiteFailureKind.AUTH, failure.kind)
                    }
                    assertEquals(generation, client.committedSessionGeneration)
                    assertEquals(ACCOUNT, fixture.stored)
                    assertTrue(fixture.saves.isEmpty())
                    assertEquals(original.signId, client.signedPlayFile("RJ123", "track.mp3").signId)
                } finally {
                    releaseLogin.countDown()
                    releaseTree.countDown()
                }
                assertTrue(withTimeout(5_000) { tree.await() }.isEmpty())
                assertEquals(2, signs.get())
                assertEquals(2, trees.get())
            }
        }
    }

    @Test fun signingWithoutAnEndpointCookieReturnsUnauthorized() = runBlocking {
        val store = DlsiteCookieStore.fromWebCookies(mapOf("https://play.dlsite.com/" to "session=play"))
        val fixture = Fixture(store.serialize()) { request ->
            assertEquals(SIGN_PATH, request.url.encodedPath)
            assertNull(request.header("Cookie"))
            reply(request, 401)
        }
        val error = runCatching { fixture.client.signedPlayFile("RJ123", "track.mp3") }
            .exceptionOrNull() as DlsiteException
        assertEquals(401, error.statusCode)
        assertEquals(1, fixture.signCalls())
    }

    @Test fun rejectsMissingCookiesAndInvalidPurchaseCountWithoutStoringAnything() = runBlocking {
        var status = 200
        var payload = ""
        val fixture = Fixture { request ->
            if (request.url.encodedPath.endsWith("/count")) reply(request, status, payload) else reply(request, 200)
        }
        val empty = runCatching { fixture.client.loginWithCookie("cf_clearance=only") }.exceptionOrNull() as DlsiteException
        assertEquals(TextRef.Res(R.string.dlsite_error_cookie_required), empty.userText)
        assertTrue(fixture.requests.isEmpty())
        for ((code, body) in listOf(
            200 to "", 200 to "<html>login</html>", 200 to """{"user":-1}""",
            200 to """{"user":"0"}""", 200 to """{"user":0.5}""", 201 to """{"user":0}""",
            401 to """{"user":0}""",
        )) {
            status = code
            payload = body
            val failure = runCatching { fixture.client.loginWithCookie("session=unverified") }.exceptionOrNull() as DlsiteException
            assertEquals(if (code == 401) DlsiteFailureKind.AUTH else DlsiteFailureKind.OTHER, failure.kind)
        }
        assertFalse(fixture.client.hasSession())
        assertTrue(fixture.saves.isEmpty())
        assertTrue(fixture.events.all { it.operation == DlsiteOperation.COUNT })
    }

    @Test fun terminalLoginAndCloudflareChallengesHaveDifferentFailuresAndSafeDiagnostics() = runBlocking {
        for ((code, headers, body) in listOf(
            Triple(200, emptyArray(), "<html>secretBody</html>"),
            Triple(403, arrayOf("Cf-Mitigated" to "challenge"), "secretBody"),
            Triple(403, emptyArray(), "<script src='/cdn-cgi/challenge-platform/secretBody'></script>"),
        )) {
            val fixture = Fixture("session=previous") { request ->
                if (request.url.host == "play.dlsite.com") reply(request, 302,
                    headers = arrayOf("Location" to "https://login.dlsite.com/login?user=secretQuery"))
                else reply(request, code, body, headers)
            }
            val failure = runCatching { fixture.client.loginWithCookie("session=secretCookie") }
                .exceptionOrNull() as DlsiteException
            assertEquals(if (code == 403) DlsiteFailureKind.OTHER else DlsiteFailureKind.AUTH, failure.kind)
            assertEquals(if (code == 403) 403 else 401, failure.statusCode)
            assertEquals(TextRef.Res(if (code == 403) R.string.dlsite_archive_error_verify
                else R.string.dlsite_error_login_expired), failure.userText)
            val event = fixture.events.single()
            assertEquals(DlsiteOperation.LOGIN, event.operation)
            assertEquals(DlsiteHostBucket.LOGIN, event.hostBucket)
            assertEquals(code, event.statusCode)
            assertEquals(if (code == 403) DlsiteChallengeKind.CLOUDFLARE else DlsiteChallengeKind.NONE, event.challengeKind)
            assertEquals("DlsiteException", event.errorType)
            assertTrue(event.elapsedMs >= 0)
            assertFalse(event.toString().contains("secret"))
            assertEquals("session=previous", fixture.stored)
        }
    }

    @Test fun rejectsUnsafeRedirectTargetsAndEnforcesHopLimit() = runBlocking {
        for (target in listOf("http://play.dlsite.com/", "https://play.dlsite.com:444/",
            "https://user@play.dlsite.com/", "https://play.dlsite.com.evil.example/", "https://chobit.cc/")) {
            val fixture = Fixture { request -> reply(request, 302, headers = arrayOf("Location" to target)) }
            assertTrue(runCatching { fixture.client.loginWithCookie("session=secret") }.exceptionOrNull() is DlsiteException)
            assertEquals(1, fixture.requests.size)
            assertEquals(302, fixture.events.single().statusCode)
        }
        val looping = Fixture { request -> reply(request, 302, headers = arrayOf("Location" to "/login/")) }
        assertTrue(runCatching { looping.client.loginWithCookie("session=secret") }.exceptionOrNull() is DlsiteException)
        assertEquals(HttpRedirect.MAX_HOPS + 1, looping.requests.size)
    }

    @Test fun storefrontSearchAndShowcaseUseSingleIdGuestLookupsAndCookieFreeTrials() = runBlocking {
        val fixture = Fixture("session=secret") { request ->
            val url = request.url
            when (url.host) {
                "www.dlsite.com" -> {
                    assertEquals("adultchecked=1", request.header("Cookie"))
                    when {
                        "/fsr/" in url.encodedPath -> reply(request, 200, """
                            {"search_result":"<li data-product_id='RJ000123'><span class='work_name'>Base</span></li><li data-product_id='RJ000124'></li>","page_info":{"count":90}}
                        """.trimIndent())
                        url.encodedPath.endsWith("product.json") -> {
                            val workno = url.queryParameter("workno")
                            assertFalse(workno.orEmpty().contains(','))
                            when (workno) {
                                "RJ000123" -> reply(request, 200,
                                    """[{"workno":"RJ999","work_name":"Wrong"},{"workno":"RJ123","work_name":"Correct","work_type":"SOU"}]""")
                                "RJ000124" -> reply(request, 200, """[{"workno":"RJ124","work_name":"Non-audio","work_type":"GAM"}]""")
                                else -> failRequest(request)
                            }
                        }
                        else -> failRequest(request)
                    }
                }
                else -> failRequest(request)
            }
        }
        val page = fixture.client.search("audio", "", emptyList(), false, "trend", 1)
        assertEquals(90, page.total)
        assertEquals(2, page.fetched)
        assertEquals(listOf("RJ000123"), page.works.map { it.workno })
        assertEquals(listOf("Correct"), page.works.map { it.title })

        val showcase = Fixture("session=secret") { request ->
            val url = request.url
            if (url.host == "chobit.cc" || url.encodedPath == "/trial") assertNull(request.header("Cookie"))
            else assertEquals("adultchecked=1", request.header("Cookie"))
            when {
                url.encodedPath.endsWith("product.json") -> reply(request, 200, """[{"workno":"RJ123","work_name":"Correct"}]""")
                url.encodedPath.startsWith("/work/") || "/work/" in url.encodedPath -> reply(request, 200, "<html></html>")
                url.encodedPath.startsWith("/api/") -> reply(request, 200, """{"works":[{"embed_url":"//chobit.cc/embed/abc/def"}]}""")
                url.host == "chobit.cc" -> reply(request, 302, headers = arrayOf("Location" to "https://www.dlsite.com/trial"))
                else -> reply(request, 200, "<li data-src='https://file.chobit.cc/t.mp3' data-title='Sample'></li>")
            }
        }
        val details = showcase.client.showcase("RJ000123")
        assertEquals("RJ000123", details.workno)
        assertEquals(listOf("Sample"), details.trials.map { it.title })
        assertEquals("RJ000123", details.trials.single().workno)
        assertNull(details.trials.single().fileKey)
        assertNull(showcase.client.cachedIntro("RJ000123"))
    }

    @Test fun signingScopesCookiesToTheMediaUrlAndEncodesTheFileName() = runBlocking {
        val fixture = Fixture("session=previous", clockMs = { NOW_MS }) { request ->
            when (request.url.host) {
                "play.dl.dlsite.com" -> {
                    assertEquals(SIGN_PATH, request.url.encodedPath)
                    if (request.header("Cookie") != "session=previous") return@Fixture reply(request, 401)
                    reply(request, 200, """
                        {"url":"https://media.dlsite.com/signed?token=fixture","expires":${NOW_MS + 180_000},"cookies":{"CloudFront-Policy":"policy","cf_clearance":"drop"}}
                    """.trimIndent(), arrayOf(
                        "Set-Cookie" to "signer=host-only; Path=/; Secure",
                        "Set-Cookie" to "media=optimized; Domain=dlsite.com; Path=/signed/optimized/; Secure",
                        "Set-Cookie" to "media=elsewhere; Domain=dlsite.com; Path=/elsewhere/; Secure",
                    ))
                }
                "media.dlsite.com" -> {
                    assertEquals("/signed/ziptree.json", request.url.encodedPath)
                    assertEquals("CloudFront-Policy=policy", request.header("Cookie"))
                    reply(request, 200, """{"tree":[]}""")
                }
                else -> failRequest(request)
            }
        }
        val file = fixture.client.signedPlayFile("RJ000123", "dlsite:folder/sub #?%.mp3")
        assertEquals("https://media.dlsite.com/signed/optimized/folder%2Fsub%20%23%3F%25.mp3?token=fixture", file.url)
        assertEquals("media=optimized; CloudFront-Policy=policy", file.cookie)
        val cached = fixture.client.signedPlayFile("RJ123", "next.mp3")
        assertEquals(file.signId, cached.signId)
        assertEquals(file.cookie, cached.cookie)
        assertEquals("media=elsewhere", cached.cookieAt("https://media.dlsite.com/elsewhere/test".toHttpUrl()))
        assertTrue(fixture.client.playTree("RJ000123", null, null).isEmpty())
        assertEquals(1, fixture.signCalls())
        assertEquals("session=previous", fixture.stored)
    }

    @Test fun signatureCacheUsesExpiryMarginTtlCapAndBoundedCapacity() = runBlocking {
        val now = AtomicLong(NOW_MS)
        val fixture = Fixture("session=old", clockMs = now::get) { request ->
            val workno = request.url.queryParameter("workno")
            val expires = when (workno) {
                "RJ001" -> now.get() + 120_000L
                "RJ003" -> null
                else -> now.get() + 86_400_000L
            }
            signReply(request, expires = expires)
        }
        suspend fun get(workno: String) = fixture.client.signedPlayFile(workno, "track.mp3").signId
        val first = get("RJ001")
        now.addAndGet(59_999L)
        assertEquals(first, get("RJ001"))
        now.incrementAndGet()
        assertNotEquals(first, get("RJ001"))
        val capped = get("RJ002")
        now.addAndGet(899_999L)
        assertEquals(capped, get("RJ002"))
        now.incrementAndGet()
        assertNotEquals(capped, get("RJ002"))
        assertNotEquals(get("RJ003"), get("RJ003"))
        val oldest = get("RJ1000")
        for (id in 1001..1032) get("RJ$id")
        assertNotEquals(oldest, get("RJ1000"))
    }

    @Test fun signaturesCoalesceAndWaitersRecoverWhenProducerIsCancelled() = runBlocking {
        for (cancelProducer in listOf(false, true)) {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val secondRequest = CountDownLatch(1)
            val signs = AtomicInteger()
            val fixture = Fixture("session=old", clockMs = { NOW_MS }) { request ->
                val issued = signs.incrementAndGet()
                if (issued == 1) {
                    started.countDown()
                    check(release.await(8, TimeUnit.SECONDS))
                } else secondRequest.countDown()
                signReply(request, issued)
            }
            val producer = async { fixture.client.signedPlayFile("RJ000123", "first.mp3") }
            try {
                assertTrue(started.awaitOnIo())
                val waiter = async { fixture.client.signedPlayFile("RJ123", "second.mp3") }
                assertFalse(secondRequest.awaitOnIo(150, TimeUnit.MILLISECONDS))
                if (cancelProducer) {
                    producer.cancelAndJoin()
                    assertTrue(secondRequest.awaitOnIo())
                    assertEquals(2, signs.get())
                    assertEquals("media=2", withTimeout(5_000) { waiter.await() }.cookie)
                } else {
                    release.countDown()
                    assertEquals(producer.await().signId, waiter.await().signId)
                    assertEquals(1, signs.get())
                }
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun activeSignWaiterRetriesWhenCancelledProducerFailsReadingBody() = runBlocking {
        val reading = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val signs = AtomicInteger()
        val fixture = Fixture(ACCOUNT, clockMs = { NOW_MS }) { request ->
            val issued = signs.incrementAndGet()
            val response = signReply(request, issued)
            if (issued != 1) return@Fixture response
            response.close()
            response.newBuilder().body(object : ResponseBody() {
                private val body = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.countDown()
                        check(releaseRead.await(5, TimeUnit.SECONDS))
                        throw IOException("Fixture read failure")
                    }

                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()

                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = body
            }).build()
        }
        val producer = async { fixture.client.signedPlayFile("RJ12345678", "first.mp3") }
        try {
            assertTrue(reading.awaitOnIo())
            val waiter = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                fixture.client.signedPlayFile("RJ12345678", "second.mp3")
            }
            producer.cancel()
            releaseRead.countDown()
            assertEquals("media=2", withTimeout(5_000) { waiter.await() }.cookie)
            producer.join()
            assertTrue(producer.isCancelled)
            assertEquals(2, signs.get())
            assertTrue(fixture.events.any { it.operation == DlsiteOperation.SIGN && it.errorType == "IOException" })
        } finally {
            releaseRead.countDown()
        }
    }

    @Test fun failedSignRefreshReusesNewerIdentityAndRejectsOldSessions() = runBlocking {
        val signs = AtomicInteger()
        val fixture = Fixture("session=old", clockMs = { NOW_MS }) { request ->
            when (request.url.encodedPath) {
                SIGN_PATH -> signReply(request, signs.incrementAndGet())
                "/api/v3/content/count" -> reply(request, 200, """{"user":0}""")
                "/login/", "/api/authorize" -> reply(request, 200)
                else -> failRequest(request)
            }
        }
        val client = fixture.client
        val original = client.signedPlayFile("RJ000123", "a.mp3")
        val refreshes = listOf(
            async { client.signedPlayFile("RJ123", "a.mp3", original) },
            async { client.signedPlayFile("RJ000123", "b.mp3", original) },
        ).map { it.await() }
        val refreshed = refreshes.first()
        assertTrue(refreshed.signId > original.signId)
        assertTrue(refreshes.all { it.signId == refreshed.signId })
        assertEquals(2, signs.get())
        assertEquals(refreshed.signId, client.signedPlayFile("RJ123", "c.mp3", original).signId)
        client.loginWithCookie("session=new", loadPurchases = false)
        val error = runCatching { client.signedPlayFile("RJ123", "a.mp3", refreshed) }.exceptionOrNull() as DlsiteException
        assertEquals(TextRef.Res(R.string.dlsite_error_login_expired), error.userText)
        assertEquals(2, signs.get())
        val current = client.signedPlayFile("RJ123", "a.mp3")
        assertNotEquals(refreshed.sessionGeneration, current.sessionGeneration)
        assertEquals(3, signs.get())
        client.logout()
        assertFalse(client.hasSession())
        client.loginWithCookie("session=again", loadPurchases = false)
        assertNotEquals(current.signId, client.signedPlayFile("RJ123", "a.mp3").signId)
        assertEquals(4, signs.get())
    }

    @Test fun treeRefreshesOnceForForbiddenOrMissingButNeverForAuthentication() = runBlocking {
        for ((firstStatus, secondStatus) in listOf(403 to 200, 404 to 200, 404 to 404, 401 to 200)) {
            val signs = AtomicInteger()
            val trees = AtomicInteger()
            val fixture = Fixture("session=old", clockMs = { NOW_MS }) { request ->
                when (request.url.encodedPath) {
                    SIGN_PATH -> signReply(request, signs.incrementAndGet())
                    "/signed/ziptree.json" -> {
                        val tree = trees.incrementAndGet()
                        assertEquals("media=$tree", request.header("Cookie"))
                        reply(request, if (tree == 1) firstStatus else secondStatus, """{"tree":[]}""")
                    }
                    else -> failRequest(request)
                }
            }
            val result = runCatching { fixture.client.playTree("RJ000123", null, null) }
            val expectedCalls = if (firstStatus == 401) 1 else 2
            assertEquals(firstStatus != 401 && secondStatus == 200, result.isSuccess)
            assertEquals(expectedCalls, trees.get())
            assertEquals(expectedCalls, signs.get())
        }
    }

    @Test fun girlsSearchEncodesOptionsAndUsesSiteFirstForProductAndPageCards() = runBlocking {
        val fixture = Fixture { request ->
            val url = request.url
            val site = url.pathSegments.first()
            assertEquals("https://www.dlsite.com/$site/", request.header("Referer"))
            when {
                "/fsr/" in url.encodedPath -> {
                    assertEquals("girls", site)
                    val filters = url.pathSegments.drop(4).chunked(2).associate { it[0] to it[1] }
                    assertEquals("audio & voice", filters["keyword"])
                    assertEquals("CHI_HANT", filters["options[0]"])
                    assertEquals("JPN / ENG", filters["options[1]"])
                    assertEquals("AIG", filters["options_not[0]"])
                    assertEquals("AIP", filters["options_not[1]"])
                    assertTrue("audio%20%26%20voice" in url.encodedPath)
                    assertTrue("JPN%20%2F%20ENG" in url.encodedPath)
                    reply(request, 200, """{"search_result":"<li data-product_id='RJ000123'></li><li data-product_id='RJ000124'></li>"}""")
                }
                url.encodedPath.endsWith("product.json") -> {
                    if (site == "maniax" && url.queryParameter("workno") == "RJ000123") {
                        reply(request, 200, """[{"workno":"RJ123","work_name":"Maniax title"}]""")
                    } else reply(request, 200, "[]")
                }
                "/work/" in url.encodedPath -> {
                    if (site == "home") reply(request, 200, """<h1 id="work_name">Home title</h1>""")
                    else reply(request, 404)
                }
                else -> failRequest(request)
            }
        }
        val result = fixture.client.search(
            "audio & voice", "", emptyList(), false, "trend", 1,
            site = DlsiteSearchSite.GIRLS, options = listOf("CHI_HANT", "JPN / ENG"), excludeOptions = listOf("AIG", "AIP"),
        )
        assertEquals(listOf("Maniax title", "Home title"), result.works.map { it.title })
        assertEquals(listOf("girls", "maniax"), fixture.requests.filter {
            it.url.queryParameter("workno") == "RJ000123"
        }.map { it.url.pathSegments.first() })
        assertEquals(listOf("girls", "maniax", "home"), fixture.requests.filter {
            "/work/" in it.url.encodedPath
        }.map { it.url.pathSegments.first() })
    }

    @Test fun zeroDeltaUsesServerDateEvenWhenEarlierAndOnlyThenPublishesAuthoritativeOwnership() = runBlocking {
        val cache = DlsitePurchaseCache(temp.newFolder())
        val initial = snapshot(NOW_MS / 1000 + 300_000, listOf(purchase("RJ000123")), listOf("RJ000123", "RJ000124"))
        cache.write(initial)
        val fixture = Fixture(ACCOUNT, clockMs = { NOW_MS + 900_000L }, cache = cache) { request ->
            assertEquals("/api/v3/content/count", request.url.encodedPath)
            assertEquals(initial.lastSyncSec.toString(), request.url.queryParameter("last"))
            reply(request, 200, """{"user":0,"page_limit":100,"concurrency":4}""", arrayOf("Date" to SERVER_DATE))
        }
        val client = fixture.client
        assertEquals(initial, client.cachedPurchasesSnapshot())
        assertNull(client.cachedPurchased("RJ000123"))
        assertEquals(initial.items, client.purchases())
        assertEquals(initial.copy(lastSyncSec = NOW_MS / 1000 - 60L), client.cachedPurchasesSnapshot())
        assertEquals(true, client.cachedPurchased("RJ124"))
        assertEquals(false, client.cachedPurchased("RJ000125"))
        assertEquals(1, fixture.requests.size)
    }

    @Test fun zeroDeltaOfLegacySnapshotDoesNotInferOwnershipFromDisplayItems() = runBlocking {
        val cache = DlsitePurchaseCache(temp.newFolder())
        val initial = snapshot(300, listOf(purchase("RJ000123")), emptyList())
        cache.write(initial)
        val fixture = Fixture(ACCOUNT, clockMs = { NOW_MS }, cache = cache) { request ->
            assertTrue(request.url.encodedPath.endsWith("/count"))
            reply(request, 200, """{"user":0}""")
        }
        assertEquals(initial.items, fixture.client.purchases())
        assertEquals(NOW_MS / 1000 - 60L, fixture.client.cachedPurchasesSnapshot()?.lastSyncSec)
        assertNull(fixture.client.cachedPurchased("RJ000123"))
    }

    @Test fun deltaMergesByCanonicalIdAndFullSyncReplacesAllOwnershipAndDisplayItems() = runBlocking {
        val cache = DlsitePurchaseCache(temp.newFolder())
        cache.write(snapshot(300, listOf(purchase("RJ000123"), purchase("RJ000999")), listOf("RJ000123", "RJ000999")))
        val cursors = CopyOnWriteArrayList<String?>()
        val now = AtomicLong(NOW_MS)
        val fixture = Fixture(ACCOUNT, clockMs = now::get, cache = cache) { request ->
            val last = request.url.queryParameter("last")
            when (request.url.encodedPath) {
                "/api/v3/content/count" -> {
                    cursors += last
                    reply(request, 200, """{"user":2,"page_limit":100,"concurrency":8}""")
                }
                "/api/v3/content/sales" -> {
                    cursors += last
                    if (last == "0") reply(request, 200, """[{"workno":"RJ000444"}]""")
                    else reply(request, 200, """[{"workno":"RJ000123"},{"workno":"RJ000124","sales_date":"2026-11-26T00:00:00"}]""")
                }
                "/api/v3/content/works" -> when (request.bodyText()) {
                    """["RJ000123","RJ000124"]""" -> reply(request, 200, """
                        {"works":[{"workno":"RJ123","name":"Updated","sales_date":"2026-11-24","work_type":"SOU"},
                        {"workno":"RJ000124","name":"New","work_type":"MNG","upgrade_date":"2026-11-27","age_category":"adult"}]}
                    """.trimIndent())
                    """["RJ000444"]""" -> reply(request, 200, """{"works":[]}""")
                    else -> failRequest(request)
                }
                else -> failRequest(request)
            }
        }
        val client = fixture.client
        val delta = client.purchases()
        assertEquals(listOf("RJ000123", "RJ000999", "RJ000124"), delta.map { it.workno })
        assertEquals("Updated", delta.first().title)
        assertEquals("2026-11-24", delta.first().salesDate)
        assertEquals("SOU", delta.first().workType)
        assertEquals("2026-11-26T00:00:00", delta.last().salesDate)
        assertEquals("2026-11-27", delta.last().upgradeDate)
        assertEquals("adult", delta.last().ageCategory)
        assertEquals(true, client.cachedPurchased("RJ000999"))
        assertEquals(listOf("RJ000123", "RJ000999", "RJ000124"), client.cachedPurchasesSnapshot()?.ownedWorknos)
        now.addAndGet(100_000)
        assertEquals(emptyList<DlsitePurchase>(), client.purchases(forceFull = true))
        assertEquals(listOf("300", "300", "0", "0"), cursors)
        assertEquals(true, client.cachedPurchased("RJ000444"))
        assertEquals(false, client.cachedPurchased("RJ000999"))
        assertEquals(snapshot(now.get() / 1000 - 60, emptyList(), listOf("RJ000444")), client.cachedPurchasesSnapshot())
    }

    @Test fun emptySalesAndFailedWorksBatchesDoNotCommitEitherSyncMode() = runBlocking {
        for (forceFull in listOf(false, true)) {
            val cache = DlsitePurchaseCache(temp.newFolder())
            val before = snapshot(300, listOf(purchase("RJ000999")), listOf("RJ000999"))
            cache.write(before)
            var emptySales = true
            val worksCalls = AtomicInteger()
            val fixture = Fixture(ACCOUNT, cache = cache) { request ->
                when (request.url.encodedPath) {
                    "/api/v3/content/count" -> reply(request, 200, """{"user":101,"concurrency":1}""")
                    "/api/v3/content/sales" -> reply(request, 200, if (emptySales) "[]" else {
                        (1..101).joinToString(",", "[", "]") { """{"workno":"RJ000$it"}""" }
                    })
                    "/api/v3/content/works" -> {
                        val first = Json.parseToJsonElement(request.bodyText()).jsonArray.first()
                        if (worksCalls.incrementAndGet() == 2) reply(request, 503)
                        else reply(request, 200, """{"works":[{"workno":$first,"name":"Partial"}]}""")
                    }
                    else -> failRequest(request)
                }
            }
            repeat(2) {
                assertTrue(runCatching { fixture.client.purchases(forceFull) }.exceptionOrNull() is DlsiteException)
                assertEquals(before, fixture.client.cachedPurchasesSnapshot())
                assertNull(fixture.client.cachedPurchased("RJ0001"))
                emptySales = false
            }
            assertEquals(listOf(1, 100), fixture.requests.filter {
                it.url.encodedPath.endsWith("/works")
            }.map { it.bodyText().count { char -> char == ',' } + 1 }.sorted())
        }
    }

    @Test fun overlappingPurchasesRereadSnapshotAndLogoutPreventsAnOldSyncFromRecreatingIt() = runBlocking {
        val cache = DlsitePurchaseCache(temp.newFolder())
        val start = CountDownLatch(1)
        val release = CountDownLatch(1)
        val startedWorks = CountDownLatch(1)
        val releaseWorks = CountDownLatch(1)
        val countCalls = AtomicInteger()
        val cursors = CopyOnWriteArrayList<String?>()
        val fixture = Fixture(ACCOUNT, clockMs = { NOW_MS }, cache = cache) { request ->
            when (request.url.encodedPath) {
                "/api/v3/content/count" -> {
                    cursors += request.url.queryParameter("last")
                    val call = countCalls.incrementAndGet()
                    if (call == 1) {
                        start.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                    reply(request, 200, """{"user":${if (call < 3) 0 else 1}}""")
                }
                "/api/v3/content/sales" -> reply(request, 200, """[{"workno":"RJ000123"}]""")
                "/api/v3/content/works" -> {
                    startedWorks.countDown()
                    check(releaseWorks.await(5, TimeUnit.SECONDS))
                    reply(request, 200, """{"works":[{"workno":"RJ000123"}]}""")
                }
                else -> failRequest(request)
            }
        }
        val client = fixture.client
        val full = async { client.purchases(forceFull = true) }
        try {
            assertTrue(start.awaitOnIo())
            val incremental = async { client.purchases() }
            release.countDown()
            full.await()
            incremental.await()
            assertEquals(listOf("0", (NOW_MS / 1000 - 60L).toString()), cursors)
            val obsolete = async { runCatching { client.purchases() } }
            assertTrue(startedWorks.awaitOnIo())
            client.logout()
            releaseWorks.countDown()
            assertEquals(DlsiteFailureKind.AUTH, (obsolete.await().exceptionOrNull() as DlsiteException).kind)
            assertNull(cache.read(ACCOUNT_HASH))
            assertFalse(client.hasSession())
        } finally {
            release.countDown()
            releaseWorks.countDown()
        }
    }

    @Test fun showcaseUsesSingleAjaxItemFiltersTranslatorsAndMergesTrialSources() = runBlocking {
        val fixture = Fixture(ACCOUNT) { request ->
            val url = request.url
            when {
                url.encodedPath.endsWith("product.json") -> reply(request, 200, """
                    [{"workno":"RJ000123","work_name":"Product","site_id":"girls","file_type":"WAV",
                    "file_type_special":"FLAC","contents_file_size":"5555555555","intro_s":"<b>Product short</b>",
                    "intro":"Product long","language_editions":[{"workno":"RJ000666"}]}]
                """.trimIndent())
                url.encodedPath.endsWith("/product/info/ajax") -> {
                    assertEquals("/girls/product/info/ajax", url.encodedPath)
                    assertEquals(listOf("RJ000123"), url.queryParameterValues("product_id"))
                    assertEquals("zh_CN", url.queryParameter("locale"))
                    assertEquals("https://www.dlsite.com/girls/", request.header("Referer"))
                    reply(request, 200, """
                        {"rj000123":{
                          "dl_count_items":[
                            {"workno":"RJ000124","lang":"ENG","label":"English","display_label":"","display_order":2},
                            {"workno":"rj000123","lang":"CHI_HANT","label":"Label","display_label":"Traditional","dl_count":31,"display_order":1}],
                          "translation_info":{"is_parent":true,"is_child":0,"is_original":false,"lang":"CHI_HANT",
                             "original_workno":"RJ000122","parent_workno":null,"child_worknos":["RJ000125","RJ000126"]},
                          "translators":[
                             {"workno":"RJ000125","product_id":"RJ000901","maker_name":"One","dl_count":42,"on_sale":1,"translation_info":{"lang":"CHI_HANT"}},
                             {"product_id":"RJ000126","maker_name":{"zh_CN":"Two"},"dl_count":"100","is_sale":true,"translation_info":{"lang":"CHI_HANT"}},
                             {"product_id":"RJ000127","maker_name":"Hidden","on_sale":0,"is_sale":false}]}}
                    """.trimIndent())
                }
                "/work/" in url.encodedPath -> reply(request, 200, """
                    <meta name="description" content="HTML short">
                    <div class="work_parts_container">HTML long<br>Line two</div>
                    <iframe src="//chobit.cc/embed/web/clip"></iframe>
                    <div class="trial_download"><a href="https://voice.dlsite.com/direct.mp3">Trial</a></div>
                """.trimIndent())
                url.encodedPath == "/api/v1/dlsite/embed" -> {
                    assertNull(request.header("Cookie"))
                    reply(request, 200, """{"works":[{"embed_url":"//chobit.cc/embed/api/clip"}]}""")
                }
                url.host == "chobit.cc" && url.encodedPath.startsWith("/embed/") -> {
                    assertNull(request.header("Cookie"))
                    val source = url.pathSegments[1]
                    reply(request, 200, """<li data-src="https://file.chobit.cc/$source.mp3" data-title="$source"></li>""")
                }
                else -> failRequest(request)
            }
        }
        val result = fixture.client.showcase("RJ000123")
        assertEquals("girls", result.siteId)
        assertEquals("WAV", result.fileType)
        assertEquals("FLAC", result.fileTypeSpecial)
        assertEquals(5_555_555_555L, result.contentsFileSizeBytes)
        assertEquals("Product short", result.shortIntro)
        assertEquals("HTML long\nLine two", result.fullIntro)
        assertEquals(listOf("api", "web", "direct"), result.trials.map { it.title })
        assertTrue(result.trials.all { it.workno == result.workno && it.fileKey == null })
        assertEquals("Product short", result.facts().shortIntro)
        assertEquals("HTML long\nLine two", result.facts().fullIntro)
        assertEquals(
            DlsiteWorkIntro(result.workno, result.title, result.tags, result.shortIntro, result.fullIntro),
            fixture.client.cachedIntro("RJ123"),
        )
        assertEquals(listOf(
            DlsiteLanguageEdition("RJ000123", "CHI_HANT", "Traditional", 31),
            DlsiteLanguageEdition("RJ000124", "ENG", "English"),
        ), result.languageEditions)
        assertEquals(listOf(
            DlsiteTranslatorEdition("RJ000125", "One", "CHI_HANT", 42),
            DlsiteTranslatorEdition("RJ000126", "Two", "CHI_HANT", 100),
        ), result.translators)
        assertEquals(DlsiteTranslationInfo(
            isParent = true, originalWorkno = "RJ000122",
            childWorknos = listOf("RJ000125", "RJ000126"), lang = "CHI_HANT",
        ), result.translationInfo)
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/product/info/ajax") })
    }

    @Test fun showcaseChildFetchesSiblingTranslatorsFromParentAndFallsBackToProductTranslationInfo() = runBlocking {
        val fixture = Fixture(ACCOUNT) { request ->
            val url = request.url
            when {
                url.encodedPath.endsWith("product.json") -> reply(request, 200, """
                    [{"workno":"RJ01094726","work_name":"Child","site_id":"girls",
                      "translation_info":{"is_child":true,"parent_workno":"RJ01089295","original_workno":"RJ01076373","lang":"CHI_HANS"}}]
                """.trimIndent())
                url.encodedPath.endsWith("/product/info/ajax") -> when (url.queryParameter("product_id")) {
                    "RJ01094726" -> reply(request, 200, """
                        {"RJ01094726":{
                          "dl_count_items":[{"workno":"RJ01076373","lang":"JPN","display_label":"日语","display_order":1},
                                            {"workno":"RJ01089295","lang":"CHI_HANS","display_label":"简体中文","display_order":2}],
                          "translators":null,
                          "translation_info":{"is_child":true,"parent_workno":"RJ01089295","original_workno":"RJ01076373","lang":"CHI_HANS"}}}
                    """.trimIndent())
                    "RJ01089295" -> reply(request, 200, """
                        {"RJ01089295":{
                          "translators":[
                            {"product_id":"RJ01089296","maker_name":"T1","dl_count":346,"on_sale":1,"translation_info":{"lang":"CHI_HANS"}},
                            {"product_id":"RJ01094726","maker_name":"T2","dl_count":24831,"on_sale":1,"translation_info":{"lang":"CHI_HANS"}}]}}
                    """.trimIndent())
                    else -> failRequest(request)
                }
                "/work/" in url.encodedPath -> reply(request, 200, "<html></html>")
                url.host == "chobit.cc" -> reply(request, 200, """{"works":[]}""")
                else -> failRequest(request)
            }
        }
        val childResult = fixture.client.showcase("RJ01094726")
        assertEquals(listOf(
            DlsiteTranslatorEdition("RJ01089296", "T1", "CHI_HANS", 346),
            DlsiteTranslatorEdition("RJ01094726", "T2", "CHI_HANS", 24831),
        ), childResult.translators)
        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/product/info/ajax") })

        val timeoutFallback = Fixture(ACCOUNT) { request ->
            val url = request.url
            when {
                url.encodedPath.endsWith("product.json") -> reply(request, 200, """
                    [{"workno":"RJ01094726","work_name":"Child","site_id":"girls",
                      "translation_info":{"is_child":true,"parent_workno":"RJ01089295","original_workno":"RJ01076373","lang":"CHI_HANS"}}]
                """.trimIndent())
                url.encodedPath.endsWith("/product/info/ajax") -> reply(request, 500)
                "/work/" in url.encodedPath -> reply(request, 200, "<html></html>")
                url.host == "chobit.cc" -> reply(request, 200, """{"works":[]}""")
                else -> failRequest(request)
            }
        }
        val fallbackResult = timeoutFallback.client.showcase("RJ01094726")
        assertEquals(
            DlsiteTranslationInfo(isChild = true, parentWorkno = "RJ01089295", originalWorkno = "RJ01076373", lang = "CHI_HANS"),
            fallbackResult.translationInfo,
        )
        assertTrue(fallbackResult.translators.isEmpty())
    }

    @Test fun showcaseSurvivesTimedOutAjaxAndUsesHtmlWhileBothOtherRequestsRun() = runBlocking {
        val ajaxStarted = CountDownLatch(1)
        val htmlStarted = CountDownLatch(1)
        val chobitStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fixture = Fixture { request ->
            val url = request.url
            when {
                url.encodedPath.endsWith("product.json") -> reply(request, 200, """
                    [{"workno":"RJ000123","work_name":"Product","intro":"Product long","contents_file_size":-1,
                      "language_editions":[{"workno":"RJ000666"}]}]
                """.trimIndent())
                url.encodedPath.endsWith("/product/info/ajax") -> {
                    ajaxStarted.countDown()
                    check(release.await(8, TimeUnit.SECONDS))
                    reply(request, 200, """{"RJ000123":{"dl_count_items":[{"workno":"RJ000999"}]}}""")
                }
                "/work/" in url.encodedPath -> {
                    htmlStarted.countDown()
                    reply(request, 200, """
                        <meta name="description" content="Site short 「DLsite promotion">
                        <div class="c-workEdition"><div class="c-workEdition__list">
                        <a class="c-workEdition__item--language" href="/maniax/work/=/product_id/RJ000124.html">
                          <span class="c-workEdition__itemLabel">English</span>
                        </a></div></div>
                    """.trimIndent())
                }
                url.host == "chobit.cc" -> {
                    chobitStarted.countDown()
                    reply(request, 200, """{"works":[]}""")
                }
                else -> failRequest(request)
            }
        }
        try {
            val task = async { fixture.client.showcase("RJ000123") }
            assertTrue(ajaxStarted.awaitOnIo())
            assertTrue(htmlStarted.awaitOnIo())
            assertTrue(chobitStarted.awaitOnIo())
            val result = withTimeout(6_000) { task.await() }
            assertEquals("Site short", result.shortIntro)
            assertEquals("Product long", result.fullIntro)
            assertEquals(0L, result.contentsFileSizeBytes)
            assertEquals(listOf("RJ000124"), result.languageEditions.map { it.workno })
            assertTrue(result.translators.isEmpty())
            assertNull(result.translationInfo)
        } finally {
            release.countDown()
        }
    }

    @Test fun announceFallbackTriesAllWorkSitesBeforeUsingHtmlMetadata() = runBlocking {
        val fixture = Fixture { request ->
            when {
                request.url.encodedPath.endsWith("product.json") -> reply(request, 404)
                request.url.encodedPath.startsWith("/home/announce/") -> reply(request, 200, """
                    <meta property="og:title" content="Announced &amp; upcoming">
                    <script id="__NUXT_DATA__">[{"data":1},{"maker_name":2,"intro_s":3},"Nuxt Circle","Coming soon"]</script>
                    <div class="work_parts_container">Coming soon</div>
                """.trimIndent())
                request.url.host == "chobit.cc" -> reply(request, 200, """{"works":[]}""")
                else -> reply(request, 404)
            }
        }
        val result = fixture.client.showcase("RJ000123")
        assertEquals("Announced & upcoming", result.title)
        assertEquals("Nuxt Circle", result.circle)
        assertEquals("Coming soon", result.shortIntro)
        assertEquals("", result.fullIntro)
        assertEquals("home", result.siteId)
        assertTrue(result.isAnnounce)
        val pageRoutes = fixture.requests.map { it.url.pathSegments.take(2) }.filter {
            it.getOrNull(1) in listOf("work", "announce")
        }
        assertEquals(listOf(
            listOf("maniax", "work"), listOf("home", "work"), listOf("girls", "work"),
            listOf("maniax", "announce"), listOf("home", "announce"),
        ), pageRoutes)
    }

    @Test fun workPageStopsOnCloudflareAndOnlyThrowsWhenNoProductExists() = runBlocking {
        for (hasProduct in listOf(true, false)) {
            val fixture = Fixture { request ->
                when {
                    request.url.encodedPath.endsWith("product.json") -> reply(request, 200, if (hasProduct) {
                        """[{"workno":"RJ000123","work_name":"Product","site_id":"girls"}]"""
                    } else "[]")
                    "/work/" in request.url.encodedPath -> reply(
                        request, 403, headers = arrayOf("Cf-Mitigated" to "challenge"),
                    )
                    request.url.host == "chobit.cc" -> reply(request, 200, """{"works":[]}""")
                    else -> reply(request, 404)
                }
            }
            val result = runCatching { fixture.client.showcase("RJ000123") }
            if (hasProduct) assertEquals("Product", result.getOrThrow().title)
            else assertEquals(TextRef.Res(R.string.dlsite_archive_error_verify), (result.exceptionOrNull() as DlsiteException).userText)
            assertEquals(1, fixture.requests.count { "/work/" in it.url.encodedPath })
            assertTrue(fixture.requests.none { "/announce/" in it.url.encodedPath })
        }
    }

    @Test fun mediaRedirectsKeepRangeAndOnlySendCookiesInScope() {
        val seen = mutableListOf<Request>()
        val root = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request
            when (seen.size) {
                1 -> reply(request, 302, headers = arrayOf("Location" to "?step=2"))
                2 -> reply(request, 302, headers = arrayOf("Location" to "/another-path"))
                3 -> reply(request, 302, headers = arrayOf("Location" to "https://other.dlsite.com/signed/file"))
                else -> reply(request, 206, "x")
            }
        }.build()
        val client = dlsiteMediaClient(root)
        val url = "https://media.dlsite.com/signed/file".toHttpUrl()
        val signed = SignedPlayFile(url, listOf(
            Cookie.parse(url, "media=secret; Domain=dlsite.com; Path=/signed/")!!,
            Cookie.parse(url, "session=valid; Path=/")!!,
        ))
        val request = Request.Builder().url(url).tag(SignedPlayFile::class.java, signed)
            .header("Range", "bytes=1-").build()
        client.newCall(request).execute().use { assertEquals(206, it.code) }
        assertEquals(listOf("media=secret; session=valid", "media=secret; session=valid", "session=valid", null),
            seen.map { it.header("Cookie") })
        assertTrue(seen.all { it.header("Range") == "bytes=1-" })

        for (target in listOf("http://media.dlsite.com/file", "https://media.dlsite.com:8443/file", "https://example.com/file")) {
            val fixture = Fixture { incoming ->
                reply(incoming, 302, headers = arrayOf("Location" to target))
            }
            val failure = runCatching { dlsiteMediaClient(fixture.root).newCall(request).execute().close() }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun logoutInvalidatesInFlightLoginSalesPurchasesAndSigning() = runBlocking {
        for ((blockedPath, run) in listOf<Pair<String, suspend (DlsiteClient) -> Any>>(
            "/api/v3/content/count" to { it.loginWithCookie("session=new", loadPurchases = false) },
            "/api/v3/content/sales" to { it.isPurchased("RJ123") },
            "/api/v3/content/works" to { it.purchases() },
            "/api/v3/download/sign/cookie" to { it.signedPlayFile("RJ123", "a.mp3") },
            "/ziptree.json" to { it.playTree("RJ123", null, null) },
        )) {
            val blocked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val fixture = Fixture("session=old") { request ->
                val path = request.url.encodedPath
                if (path == blockedPath) {
                    blocked.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                when (path) {
                    "/api/v3/content/count" -> reply(request, 200, """{"user":1}""")
                    "/api/v3/content/sales" -> reply(request, 200, """[{"workno":"RJ123"}]""")
                    "/api/v3/content/works" -> reply(request, 200, """{"works":[]}""")
                    "/api/v3/download/sign/cookie" -> reply(request, 200, """{"url":"https://media.dlsite.com/","cookies":{"media":"auth"}}""")
                    "/ziptree.json" -> reply(request, 200, """{"tree":[]}""")
                    else -> reply(request, 200)
                }
            }
            val pending = async { runCatching { run(fixture.client) } }
            try {
                assertTrue(withContext(Dispatchers.IO) { blocked.await(5, TimeUnit.SECONDS) })
                fixture.client.logout()
            } finally {
                release.countDown()
            }
            val failure = pending.await().exceptionOrNull() as DlsiteException
            assertEquals(DlsiteFailureKind.AUTH, failure.kind)
            assertFalse(fixture.client.hasSession())
            assertEquals(false, fixture.client.cachedPurchased("RJ123"))
            assertTrue(fixture.saves.isEmpty())
        }
    }

    @Test fun newerLoginPreemptsAnOlderPendingVerificationEvenWhenRejected() = runBlocking {
        for (newStatus in listOf(200, 401)) {
            val blocked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val fixture = Fixture(ACCOUNT) { request ->
                if (request.url.encodedPath.endsWith("/count")) {
                    val first = request.header("Cookie") == "session=old"
                    if (first) {
                        blocked.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                    reply(request, if (first) 200 else newStatus, """{"user":0}""")
                } else reply(request, 200)
            }
            val first = async { runCatching { fixture.client.loginWithCookie("session=old", loadPurchases = false) } }
            try {
                assertTrue(blocked.awaitOnIo())
                val newer = runCatching { fixture.client.loginWithCookie("session=new", loadPurchases = false) }
                assertEquals(newStatus == 200, newer.isSuccess)
            } finally {
                release.countDown()
            }
            assertTrue(first.await().exceptionOrNull() is DlsiteException)
            if (newStatus == 200) {
                assertEquals(1, fixture.saves.size)
                assertTrue(fixture.stored!!.contains("new"))
            } else {
                assertTrue(fixture.saves.isEmpty())
                assertEquals(ACCOUNT, fixture.stored)
            }
        }
    }

    @Test fun transportFailureIsDiagnosedBeforeOptionalProductLookupDropsIt() = runBlocking {
        val fixture = Fixture { request ->
            when {
                "/fsr/" in request.url.encodedPath -> reply(request, 200, """{"search_result":"<li data-product_id='RJ000123'></li>"}""")
                request.url.encodedPath.endsWith("product.json") -> throw IOException("https://secret.example/?token=secret")
                else -> reply(request, 404)
            }
        }
        assertEquals("RJ000123", fixture.client.search("", "", emptyList(), false, "trend", 1).works.single().workno)
        val productFailures = fixture.events.filter { it.operation == DlsiteOperation.PRODUCT }
        assertTrue(productFailures.isNotEmpty())
        assertTrue(productFailures.all {
            it.errorType == "IOException" && it.statusCode == null && it.hostBucket == DlsiteHostBucket.STORE
        })
        assertFalse(fixture.events.toString().contains("secret"))
    }

    private class Fixture(
        initial: String? = null,
        clockMs: () -> Long = System::currentTimeMillis,
        cache: DlsitePurchaseCache? = null,
        handle: (Request) -> Response,
    ) {
        @Volatile var stored: String? = initial
        val saves = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<DlsiteDiagnosticEvent>()
        val requests = CopyOnWriteArrayList<Request>()
        val root = OkHttpClient.Builder().cookieJar(object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> = error("Inherited cookie jar was used")
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = error("Inherited cookie jar was used")
        }).addInterceptor { chain ->
            requests += chain.request()
            handle(chain.request())
        }.build()
        val client = DlsiteClient({ stored }, { stored = it; saves += it }, { stored = null }, root, events::add, clockMs, cache)

        fun signCalls() = requests.count { it.url.encodedPath == SIGN_PATH }
    }

    private companion object {
        const val ACCOUNT = "session=fixture"
        const val SERVER_DATE = "Mon, 30 Nov 2026 00:00:00 GMT"
        const val SIGN_PATH = "/api/v3/download/sign/cookie"
        val NOW_MS = Instant.parse("2026-11-30T00:00:00Z").toEpochMilli()
        val ACCOUNT_HASH = DlsiteCookieStore.deserialize(ACCOUNT).accountFingerprint()

        suspend fun CountDownLatch.awaitOnIo(timeout: Long = 5, unit: TimeUnit = TimeUnit.SECONDS): Boolean =
            withContext(Dispatchers.IO) { await(timeout, unit) }

        fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()

        fun signReply(request: Request, signId: Int = 1, expires: Long? = NOW_MS + 180_000L): Response = reply(
            request, 200, """{"url":"https://media.dlsite.com/signed/","expires":$expires,"cookies":{"media":"$signId"}}""",
        )

        fun purchase(workno: String) = DlsitePurchase(workno, workno, "", emptyList(), null, "")

        fun snapshot(lastSyncSec: Long, items: List<DlsitePurchase>, owned: List<String>) =
            DlsitePurchaseSnapshot(accountHash = ACCOUNT_HASH, lastSyncSec = lastSyncSec, items = items, ownedWorknos = owned)

        fun reply(
            request: Request, code: Int, body: String = "", headers: Array<Pair<String, String>> = emptyArray(),
        ): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("fixture").body(body.toResponseBody()).apply {
                for ((name, value) in headers) addHeader(name, value)
            }.build()

        fun failRequest(request: Request): Nothing = error("Unexpected fixture request ${request.url.encodedPath}")
    }
}
