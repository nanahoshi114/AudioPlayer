package com.nanahoshi.audioplayer.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import coil.ImageLoader
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.text.UserFacingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class TempMediaStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val cacheDir by lazy { temp.newFolder("cache").canonicalFile }
    private val row = QueuedTrack(1, 0, null, TrackSource.YOUTUBE, "title", null, 0, null,
        null, null, null, null, "https://example.org/audio?token=private", null, "abc", null)
    private val key = "yt:abc"

    // Only the Android framework boundary is a stub. CacheStore, its gate and clearAll are real.
    private class TestContext : ContextWrapper(null) {
        lateinit var dir: File
        var limit: Long? = null
        override fun getCacheDir() = dir
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                check(method.name == "getLong")
                limit ?: args[1]
            } as SharedPreferences
    }

    private var cacheLimit: Long? = null
    private val cache by lazy {
        // android.jar's throwing ContextWrapper constructor is unavailable to local JVM tests.
        val factory = sun.reflect.ReflectionFactory.getReflectionFactory()
        val ctor = factory.newConstructorForSerialization(TestContext::class.java, Any::class.java.getDeclaredConstructor())
        val context = (ctor.newInstance() as TestContext).apply { dir = this@TempMediaStoreTest.cacheDir; limit = cacheLimit }
        CacheStore(context) {
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageLoader::class.java)) { _, _, _ -> null } as ImageLoader
        }
    }

    private fun store(limit: Long = TEMP_MEDIA_MAX_BYTES, write: (File) -> Unit = { it.writeText("abc") }) =
        TempMediaStore(cacheDir, { limit }, { cache.protect(it) }, cache::release) { _, part, _, _ -> write(part) }

    @Test fun permanentLookupRejectsEvenAnExplicitTempAudioPath() = runBlocking {
        val store = store()
        val audio = store.prepareTempAudio(row)
        assertFalse(audio.allowedWhisperInput(store, includeTempMedia = false))
        assertTrue(audio.allowedWhisperInput(store, includeTempMedia = true))
        assertTrue(temp.newFile("download").allowedWhisperInput(store, includeTempMedia = false))
    }

    @Test fun readinessProbeDoesNotRefreshTtlOrAudio() = runBlocking {
        val store = store()
        val audio = store.prepareTempAudio(row)
        val modified = audio.lastModified()
        val meta = store.entryDir(key).resolve("meta.json")
        val before = Json.decodeFromString<TempMediaMeta>(meta.readText())
        assertEquals(audio, store.existingReadyFile(key, before.expiresAtMs - 1, touch = false))
        assertNull(store.existingReadyFile(key, before.expiresAtMs, touch = false))
        assertEquals(before, Json.decodeFromString<TempMediaMeta>(meta.readText()))
        assertEquals(modified, audio.lastModified())
    }

    @Test fun oversizedTransfersNeverPublishOrLeavePartials() = runBlocking {
        for (streaming in listOf(true, false)) {
            var budget = 0L
            val store = TempMediaStore(cacheDir, { 3L }, { cache.protect(it) }, cache::release) { _, file, max, progress ->
                budget = max
                if (streaming) file.outputStream().use {
                    copyStreamToFile("abcd".byteInputStream(), it, null, maxBytes = max, bufferSize = 2, progress = progress)
                } else file.writeText("abcd")
            }
            assertTrue(runCatching { store.prepareTempAudio(row) }.exceptionOrNull() is UserFacingException)
            assertEquals(3L, budget)
            assertTrue(store.entryDir(key).listFiles().orEmpty().isEmpty())
            assertNull(store.existingReadyFile(key))
        }
    }

    @Test fun leasedAudioReducesTheNextTransferBudgetUntilReleased() = runBlocking {
        val budgets = mutableListOf<Long>()
        val store = TempMediaStore(cacheDir, { 5L }, { cache.protect(it) }, cache::release) { _, file, max, _ ->
            budgets += max
            file.writeText("abc")
        }
        val other = row.copy(workno = "def")
        store.withLease(store.entryDir(key)) {
            store.prepareTempAudio(row)
            assertTrue(runCatching { store.prepareTempAudio(other) }.exceptionOrNull() is UserFacingException)
        }
        assertTrue(store.prepareTempAudio(other).exists())
        assertEquals(listOf(5L, 2L, 5L), budgets)
    }

    @Test fun trimCountsLeasesAndEvictsWholeTempEntry() = runBlocking {
        cacheLimit = 10L
        val active = cacheDir.resolve("active").apply { mkdir() }
        val protected = active.resolve("audio").apply { writeBytes(ByteArray(6)) }
        cache.protect(active)
        val entry = store().entryDir(key).apply { mkdirs() }
        entry.resolve("meta.json").apply { writeText("{}"); setLastModified(1000L) }
        val other = cacheDir.resolve("other").apply { writeBytes(ByteArray(4)); setLastModified(2000L) }
        entry.resolve("audio").apply { writeBytes(ByteArray(4)); setLastModified(3000L) }
        cache.trim()
        assertTrue(protected.exists())
        assertFalse(entry.exists())
        assertTrue(other.exists())
    }

    @Test fun metadataBoundariesTouchAndExpiry() = runBlocking {
        val sibling = temp.newFolder("files", "whisper-src").resolve("sentinel").apply { writeText("untouched") }
        var transfers = 0
        val store = store { transfers++; it.writeText("abc") }
        val audio = store.prepareTempAudio(row)
        assertEquals(cacheDir.resolve("temp_media/${sha256Hex(key).take(24)}/audio"), audio)
        assertTrue(store.isTempMediaPath(audio.path))
        assertFalse(store.isTempMediaPath(sibling.path))
        val meta = requireNotNull(audio.parentFile).resolve("meta.json")
        val raw = meta.readText()
        for (part in listOf("https", "token", "cookie", "private", "remoteUrl", "localUri")) assertFalse(part in raw)
        val created = Json.decodeFromString<TempMediaMeta>(raw)
        assertEquals(key, created.contentKey)
        assertEquals(3L, created.sizeBytes)
        assertEquals(created.createdAtMs + TEMP_MEDIA_TTL_MS, created.expiresAtMs)
        assertEquals(audio, store.prepareTempAudio(row))
        assertEquals(1, transfers)
        val touch = created.expiresAtMs - 1
        assertEquals(audio, store.existingReadyFile(key, touch))
        store.cleanup(nowMs = created.expiresAtMs)
        assertTrue(audio.exists())
        assertNull(store.existingReadyFile(key, touch + TEMP_MEDIA_TTL_MS))
        store.cleanup(nowMs = touch + TEMP_MEDIA_TTL_MS)
        assertFalse(audio.exists())
        assertEquals(0L, store.usageBytes())
        assertEquals("untouched", sibling.readText())
    }

    @Test fun overlappingLeasesAndActiveJobsSurviveActualClearAll() = runBlocking {
        val store = store()
        val file = store.prepareTempAudio(row)
        val dir = requireNotNull(file.parentFile)
        store.acquireLease(dir)
        store.acquireLease(dir)
        store.releaseLease(dir)
        store.cleanup(nowMs = Long.MAX_VALUE)
        cache.clearAll()
        assertTrue(file.exists())
        store.cleanup(setOf(file.path), Long.MAX_VALUE)
        store.releaseLease(dir)
        cache.clearAll()
        assertTrue(file.exists())
        store.syncActiveJobProtections(emptyList())
        cache.clearAll()
        assertFalse(file.exists())
    }

    @Test fun evictsExpiredFirstAndCountsProtectedBytes() {
        val entries = listOf(TempMediaEntrySnapshot("old", 5, 1, 90), TempMediaEntrySnapshot("new", 4, 2, 90),
            TempMediaEntrySnapshot("expired", 1, 4, 5), TempMediaEntrySnapshot("busy", 6, 0, 1))
        assertEquals(setOf("expired", "old"), selectTempMediaEvictions(entries, 5, 10, setOf("busy")))
        assertEquals(setOf("expired"), selectTempMediaEvictions(entries, 5, 15, setOf("busy")))
    }

    @Test fun lruAndCorruptFileCleanup() = runBlocking {
        val store = store(3)
        val first = store.prepareTempAudio(row)
        val second = store.prepareTempAudio(row.copy(workno = "def"))
        val now = System.currentTimeMillis() + 100
        store.existingReadyFile(key, now)
        val part = requireNotNull(first.parentFile).resolve("old.part").apply { writeText("unfinished") }
        store.cleanup(nowMs = now)
        assertTrue(first.exists())
        assertFalse(second.exists())
        assertFalse(part.exists())
        requireNotNull(first.parentFile).resolve("meta.json").writeText("{")
        store.cleanup()
        assertFalse(first.exists())
    }

    @Test fun failedOrCancelledTransfersAndUnsupportedSources() = runBlocking {
        for (failure in listOf(IllegalArgumentException(), CancellationException())) {
            val store = store { it.writeText("partial"); throw failure }
            val error = runCatching { store.prepareTempAudio(row) }.exceptionOrNull()
            if (failure is CancellationException) assertTrue(error is CancellationException) else assertTrue(error is UserFacingException)
            assertEquals(0L, store.usageBytes())
            cache.clearAll()
            assertFalse(store.entryDir(key).exists())
        }
        val store = store { fail("unexpected transfer") }
        for (bad in listOf(row.copy(workno = "api_key=private"), row.copy(source = TrackSource.LOCAL),
            row.copy(source = TrackSource.JAPANESE_ASMR), row.copy(source = TrackSource.DLSITE, workno = "RJ01234567"),
            row.copy(source = TrackSource.DLSITE, workno = "RJ01234567", fileKey = "original:one.wav"))) {
            assertTrue(runCatching { store.prepareTempAudio(bad) }.exceptionOrNull() is UserFacingException)
        }
    }
}
