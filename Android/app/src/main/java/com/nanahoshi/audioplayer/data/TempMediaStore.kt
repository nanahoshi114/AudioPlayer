package com.nanahoshi.audioplayer.data

import android.content.Context
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.SignedPlayFile
import com.nanahoshi.audioplayer.dlsite.dlsiteMediaClient
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.youtube.YouTubeClient
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID

const val TEMP_MEDIA_TTL_MS = 24L * 60L * 60L * 1000L
const val TEMP_MEDIA_MAX_BYTES = 150L * 1024L * 1024L

@Serializable
internal data class TempMediaMeta(
    val contentKey: String,
    val sourceKind: String,
    val createdAtMs: Long,
    val lastAccessedAtMs: Long,
    val expiresAtMs: Long,
    val sizeBytes: Long,
)

internal data class TempMediaEntrySnapshot(
    val contentKey: String, val sizeBytes: Long, val lastAccessedAtMs: Long, val expiresAtMs: Long,
)

internal fun selectTempMediaEvictions(
    entries: List<TempMediaEntrySnapshot>, nowMs: Long, maxBytes: Long, protectedKeys: Set<String>,
): Set<String> {
    var total = entries.sumOf { it.sizeBytes }
    val victims = mutableSetOf<String>()
    val candidates = entries.filterNot { it.contentKey in protectedKeys }
        .sortedWith(compareBy({ it.expiresAtMs > nowMs }, { it.lastAccessedAtMs }, { it.contentKey }))
    for (entry in candidates) {
        if (entry.expiresAtMs > nowMs && total <= maxBytes) break
        victims += entry.contentKey
        total -= entry.sizeBytes
    }
    return victims
}

private fun tempFailure(): Nothing = throw UserFacingException(TextRef.Res(R.string.temp_media_download_failed))
internal typealias TempProgress = (Long, Long?) -> Unit

class TempMediaStore internal constructor(
    cacheDir: File,
    private val limit: () -> Long,
    private val protect: suspend (File) -> Unit,
    private val release: (File) -> Unit,
    private val transfer: suspend (QueuedTrack, File, Long, TempProgress) -> Unit,
) {
    internal constructor(
        context: Context, cache: CacheStore, httpRoot: OkHttpClient, youtube: YouTubeClient,
        bilibili: BilibiliClient, asmr: AsmrClient, dlsite: DlsiteClient,
    ) : this(context.applicationContext.cacheDir, { cache.limitBytes.value }, { cache.protect(it) }, cache::release,
        TempTransfer(httpRoot, youtube, bilibili, asmr, dlsite)::download)

    private val root = File(cacheDir.canonicalFile, "temp_media")
    private val gate = Mutex()
    private val leases = mutableMapOf<File, Int>()
    private val jobs = mutableSetOf<File>()
    // Unknown-length streams can consume the full pool. Reserve it exclusively for
    // one writer; ready-file reads and lease updates never wait for network I/O.
    private val transferBudget = Mutex()
    private val directoryName = Regex("[a-f0-9]{24}")

    internal fun entryDir(key: String) = File(root, sha256Hex(key).take(24))

    private fun validDir(dir: File) = dir.parentFile == root && directoryName.matches(dir.name) &&
        root.canonicalFile == root && dir.canonicalFile == dir

    private fun pathDir(path: String?): File? {
        val file = path?.let(::File) ?: return null
        if (file.name != "audio") return null
        return file.parentFile?.takeIf { validDir(it) && file.canonicalFile == file }
    }

    fun isTempMediaPath(path: String?) = pathDir(path) != null

    private suspend fun acquire(dir: File) {
        check(validDir(dir))
        val count = leases[dir] ?: 0
        if (count == 0) protect(dir)
        leases[dir] = count + 1
    }

    private fun drop(dir: File) {
        val count = leases[dir] ?: return
        if (count > 1) leases[dir] = count - 1
        else {
            leases.remove(dir)
            release(dir)
        }
    }

    internal suspend fun acquireLease(dir: File) = gate.withLock { acquire(dir) }
    internal suspend fun releaseLease(dir: File) = withContext(NonCancellable) { gate.withLock { drop(dir) } }

    internal suspend fun <T> withLease(dir: File, block: suspend () -> T): T {
        acquireLease(dir)
        return try { block() } finally { releaseLease(dir) }
    }

    suspend fun syncActiveJobProtections(activeLocalPaths: Collection<String>) = gate.withLock {
        val active = activeLocalPaths.mapNotNullTo(mutableSetOf(), ::pathDir)
        for (dir in active - jobs) {
            acquire(dir)
            jobs += dir
        }
        for (dir in jobs - active) {
            drop(dir)
            jobs -= dir
        }
    }

    private fun read(dir: File): TempMediaMeta? {
        val file = File(dir, "meta.json")
        val audio = File(dir, "audio")
        if (!validDir(dir) || file.canonicalFile != file || audio.canonicalFile != audio ||
            !file.isFile || file.length() !in 1..65536L || !audio.isFile) return null
        val meta = runCatching { Json.decodeFromString<TempMediaMeta>(file.readText()) }.getOrNull() ?: return null
        return meta.takeIf {
            it.contentKey.portableKey() && entryDir(it.contentKey) == dir && it.sizeBytes > 0 &&
                it.sizeBytes == audio.length() && it.sourceKind in supportedSources &&
                it.createdAtMs <= it.lastAccessedAtMs && it.expiresAtMs == it.lastAccessedAtMs + TEMP_MEDIA_TTL_MS
        }
    }

    private fun publishMeta(dir: File, meta: TempMediaMeta) {
        val part = File(dir, "meta.${UUID.randomUUID()}.part")
        try {
            part.writeText(Json.encodeToString(meta))
            check(part.renameTo(File(dir, "meta.json")))
        } finally {
            part.delete()
        }
    }

    suspend fun existingReadyFile(
        contentKey: String, nowMs: Long = System.currentTimeMillis(), touch: Boolean = true,
    ): File? {
        if (!contentKey.portableKey()) return null
        val dir = entryDir(contentKey)
        if (!validDir(dir) || !dir.isDirectory) return null
        return withLease(dir) {
            gate.withLock {
                val meta = read(dir) ?: return@withLock null
                if (meta.contentKey != contentKey || meta.expiresAtMs <= nowMs) return@withLock null
                val now = maxOf(nowMs, meta.lastAccessedAtMs)
                val audio = File(dir, "audio")
                if (!touch) return@withLock audio
                runCatching {
                    publishMeta(dir, meta.copy(lastAccessedAtMs = now, expiresAtMs = now + TEMP_MEDIA_TTL_MS))
                    audio.setLastModified(now)
                    audio
                }.getOrNull()
            }
        }
    }

    fun usageBytes(): Long = if (root.canonicalFile != root) 0 else root.walkTopDown()
        .onEnter { it.canonicalFile == it }.filter { it.canonicalFile == it && it.isFile }.sumOf { it.length() }

    // Never follow a corrupt cache symlink into another storage root.
    private fun remove(file: File) {
        if (file.canonicalFile == file && file.isDirectory) file.listFiles()?.forEach(::remove)
        file.delete()
    }

    suspend fun cleanup(activePaths: Set<String> = emptySet(), nowMs: Long = System.currentTimeMillis()) {
        if (activePaths.isNotEmpty()) syncActiveJobProtections(activePaths)
        gate.withLock {
            if (root.canonicalFile != root) return
            val protected = mutableSetOf<String>()
            val entries = mutableListOf<TempMediaEntrySnapshot>()
            for (dir in root.listFiles().orEmpty()) {
                val meta = read(dir)
                if (dir in leases) {
                    if (meta == null) continue
                    protected += meta.contentKey
                } else {
                    if (meta == null) {
                        remove(dir)
                        continue
                    }
                    dir.listFiles()?.filterNot { it.name == "audio" || it.name == "meta.json" }?.forEach(::remove)
                }
                entries += TempMediaEntrySnapshot(meta.contentKey, meta.sizeBytes, meta.lastAccessedAtMs, meta.expiresAtMs)
            }
            val cap = minOf(TEMP_MEDIA_MAX_BYTES, limit())
            selectTempMediaEvictions(entries, nowMs, cap, protected).forEach { remove(entryDir(it)) }
        }
    }

    suspend fun prepareTempAudio(row: QueuedTrack, progress: TempProgress? = null): File = withContext(Dispatchers.IO) {
        val key = ContentIdentity.resolve(row)?.contentKey ?: tempFailure()
        if (!key.portableKey() || row.source.name !in supportedSources ||
            (row.source == TrackSource.DLSITE && !supportsDownloadMode(DlsiteDownloadMode.PARTIAL, row.fileKey))) tempFailure()
        val dir = entryDir(key)
        try {
            existingReadyFile(key)?.let { return@withContext it }
            transferBudget.withLock {
                withLease(dir) {
                    existingReadyFile(key)?.let { return@withLease it }
                    check(dir.mkdirs() || dir.isDirectory)
                    val partial = File(dir, "audio.${UUID.randomUUID()}.part")
                    val audio = File(dir, "audio")
                    try {
                        val maxTransferBytes = minOf(TEMP_MEDIA_MAX_BYTES, limit()).coerceAtLeast(1L)
                        // Other preparations may have published audio but still hold
                        // their outer lease while handing it off to Whisper.
                        val available = gate.withLock {
                            if (dir in jobs) tempFailure()
                            val reservedBytes = leases.keys.sumOf { entry ->
                                if (entry == dir) 0L else File(entry, "audio").length()
                            }
                            maxTransferBytes - reservedBytes
                        }
                        if (available <= 0L) tempFailure()
                        transfer(row, partial, available, progress ?: { _, _ -> })
                        currentCoroutineContext().ensureActive()
                        if (!partial.isFile || partial.length() !in 1L..available) tempFailure()
                        gate.withLock {
                            check(dir !in jobs && partial.renameTo(audio))
                            val now = System.currentTimeMillis()
                            try {
                                if (audio.length() > minOf(available, limit())) tempFailure()
                                publishMeta(dir, TempMediaMeta(key, row.source.name, now, now,
                                    now + TEMP_MEDIA_TTL_MS, audio.length()))
                            } catch (error: Exception) {
                                audio.delete()
                                throw error
                            }
                        }
                        audio
                    } finally {
                        partial.delete()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            tempFailure()
        }
    }

    private companion object {
        val supportedSources = setOf("YOUTUBE", "BILIBILI", "ASMR", "DLSITE")
    }
}

private class TempTransfer(
    httpRoot: OkHttpClient, val youtube: YouTubeClient, val bilibili: BilibiliClient,
    val asmr: AsmrClient, val dlsite: DlsiteClient,
) {
    private val media = httpRoot.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
    private val play = dlsiteMediaClient(httpRoot)

    suspend fun download(row: QueuedTrack, partial: File, maxBytes: Long, progress: TempProgress) {
        val identity = ContentIdentity.resolve(row) ?: tempFailure()
        val work = identity.workKey.substringAfterLast(':')
        if (row.source == TrackSource.YOUTUBE) {
            youtube.downloadAudio(work, partial) { done, total ->
                if (done > maxBytes || (total > 0 && total > maxBytes)) throw StreamCopyLimitExceededException()
                progress(done, total.takeIf { it > 0 })
            }
            if (partial.length() > maxBytes) tempFailure()
            return
        }
        var signed: SignedPlayFile? = null
        repeat(2) { attempt ->
            val request = Request.Builder()
            when (row.source) {
                TrackSource.BILIBILI -> {
                    val cid = row.cid ?: row.fileKey?.toLongOrNull() ?: tempFailure()
                    request.url(bilibili.resolveAudio(work, cid).url)
                        .header("Referer", "https://www.bilibili.com/video/$work")
                        .header("User-Agent", BilibiliClient.USER_AGENT)
                }
                TrackSource.ASMR -> {
                    val key = rawFileKey(row.fileKey ?: row.fileHash) ?: tempFailure()
                    val url = row.remoteUrl?.takeIf { attempt == 0 && !it.isReconnectSentinel() && it.startsWith("https://") }
                        ?: asmr.resolveStream(work, key) ?: tempFailure()
                    request.url(url).header("Referer", AsmrClient.REFERER)
                        .header("Origin", AsmrClient.ORIGIN).header("User-Agent", AsmrClient.USER_AGENT)
                }
                TrackSource.DLSITE -> {
                    val key = rawFileKey(row.fileKey) ?: tempFailure()
                    val fresh = dlsite.signedPlayFile(work, key, signed)
                    signed = fresh
                    request.url(fresh.url).tag(SignedPlayFile::class.java, fresh)
                        .header("Referer", DlsiteClient.PLAY_REFERER).header("User-Agent", DlsiteClient.USER_AGENT)
                }
                else -> tempFailure()
            }
            val http = if (signed == null) media else play
            val get = request.build()
            check(get.url.isHttps && get.url.username.isEmpty() && get.url.password.isEmpty())
            val complete = http.newCall(get).withResponse { response ->
                val refresh = if (row.source == TrackSource.BILIBILI) 401 else 404
                if (attempt == 0 && (response.code == 403 || response.code == refresh)) return@withResponse false
                if (response.code != 200) tempFailure()
                val body = response.body ?: tempFailure()
                val size = body.contentLength()
                if (size > maxBytes) tempFailure()
                try {
                    partial.outputStream().use {
                        copyStreamToFile(body.byteStream(), it, size.takeIf { n -> n >= 0 },
                            maxBytes = maxBytes, progress = progress)
                    }
                } catch (_: StreamCopyLimitExceededException) {
                    tempFailure()
                }
                true
            }
            if (complete) return
        }
    }
}
