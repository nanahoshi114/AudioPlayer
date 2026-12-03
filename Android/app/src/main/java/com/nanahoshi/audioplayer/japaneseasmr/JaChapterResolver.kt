package com.nanahoshi.audioplayer.japaneseasmr

import android.content.Context
import androidx.core.net.toUri
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.JaDownloadDao
import com.nanahoshi.audioplayer.data.db.JaDownloadEntryEntity
import com.nanahoshi.audioplayer.data.db.JapaneseAsmrDao
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackDao
import com.nanahoshi.audioplayer.data.db.TrackEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs

internal class JaChapterResolver(
    private val japaneseAsmrDao: JapaneseAsmrDao,
    private val jaDownloadDao: JaDownloadDao,
    private val trackDao: TrackDao,
    private val fetchArticle: (suspend (postId: String) -> JaArticle)? = null,
    private val readDurationMs: (String) -> Long? = { path ->
        if (File(path).isFile) LocalAudio.readDurationMs(path) else null
    },
) {
    constructor(
        db: AppDatabase,
        japaneseAsmr: JapaneseAsmrClient? = null,
        context: Context? = null,
    ) : this(
        japaneseAsmrDao = db.japaneseAsmr(),
        jaDownloadDao = db.jaDownloads(),
        trackDao = db.tracks(),
        fetchArticle = japaneseAsmr?.let { client -> { postId -> client.article(postId) } },
        readDurationMs = defaultDurationReader(context),
    )

    suspend fun resolve(row: QueuedTrack?): List<JaChapter> {
        if (row == null || row.source != TrackSource.JAPANESE_ASMR) return emptyList()
        val remote = row.remoteUrl
        if (remote?.startsWith("japaneseasmr://split?") == true) return emptyList()
        val track = row.trackId?.takeIf { it > 0L }?.let { trackDao.getById(it) }
        if (track?.remoteUrl?.startsWith("japaneseasmr://split?") == true) return emptyList()

        val fileUri = remote?.takeIf { it.startsWith("japaneseasmr://file?") }
            ?: track?.remoteUrl?.takeIf { it.startsWith("japaneseasmr://file?") }
        val entryByTrack = row.trackId?.takeIf { it > 0L }?.let { jaDownloadDao.entryForTrack(it) }
        if (fileUri != null || entryByTrack != null) {
            val entry = entryByTrack ?: fileUri?.let(::parseJaFileIdentity)?.let { (rj, path) ->
                jaDownloadDao.entry(rj, path)
            }
            val knownDurationMs = row.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L
            return resolveWholeWorkFile(entry, knownDurationMs, row.localUri ?: track?.localUri)
        }

        val audioParams = remote?.takeIf { it.startsWith("japaneseasmr://audio?") }?.let(::parseQueryParams)
        val post = row.workno ?: audioParams?.get("post") ?: return emptyList()
        val key = row.fileKey ?: audioParams?.get("media") ?: return emptyList()
        return resolveOnlineAudio(post, key)
    }

    suspend fun resolve(track: TrackEntity?): List<JaChapter> {
        if (track == null || track.source != TrackSource.JAPANESE_ASMR) return emptyList()
        val remote = track.remoteUrl
        if (remote?.startsWith("japaneseasmr://split?") == true) return emptyList()
        val fileUri = remote?.takeIf { it.startsWith("japaneseasmr://file?") }
        val entryByTrack = track.id.takeIf { it > 0L }?.let { jaDownloadDao.entryForTrack(it) }
        if (fileUri != null || entryByTrack != null) {
            val entry = entryByTrack ?: fileUri?.let(::parseJaFileIdentity)?.let { (rj, path) ->
                jaDownloadDao.entry(rj, path)
            }
            return resolveWholeWorkFile(entry, track.durationMs, track.localUri)
        }
        val media = track.id.takeIf { it > 0L }?.let { japaneseAsmrDao.mediaForTrack(it) } ?: return emptyList()
        return decodeChapters(media.chapters)
    }

    private suspend fun resolveOnlineAudio(postId: String, mediaKey: String): List<JaChapter> {
        val saved = japaneseAsmrDao.media(postId, mediaKey)
        if (saved?.chapters != null) return decodeChapters(saved.chapters)
        if (saved != null) return emptyList()
        val fetcher = fetchArticle ?: return emptyList()
        return try {
            fetcher(postId).media.firstOrNull { it.key == mediaKey }?.chapters.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun resolveWholeWorkFile(
        entry: JaDownloadEntryEntity?,
        knownDurationMs: Long,
        localUri: String?,
    ): List<JaChapter> {
        if (entry == null || entry.kind != "AUDIO") return emptyList()
        val post = japaneseAsmrDao.post(entry.postId) ?: return emptyList()
        if (!post.rj.equals(entry.rj, ignoreCase = true)) return emptyList()

        val rawChapters: List<JaChapter>
        val refMs: Long
        when (post.chapterState) {
            JaChapterState.EMPTY -> return emptyList()
            JaChapterState.READY -> {
                rawChapters = decodeChapters(post.chapters)
                if (rawChapters.isEmpty()) return emptyList()
                val postMedia = japaneseAsmrDao.mediaForPost(entry.postId)
                refMs = post.chapterMediaKey?.let { key ->
                    postMedia.firstOrNull { it.mediaKey == key }?.durationMs
                } ?: postMedia.singleOrNull()?.durationMs ?: 0L
            }
            null -> {
                val single = japaneseAsmrDao.mediaForPost(entry.postId).singleOrNull() ?: return emptyList()
                rawChapters = decodeChapters(single.chapters)
                if (rawChapters.isEmpty()) return emptyList()
                refMs = single.durationMs
            }
            else -> return emptyList()
        }

        val durationMs = resolveDuration(knownDurationMs, localUri, entry.localPath, entry.trackId)
        if (durationMs <= 0L) return emptyList()
        if (rawChapters.last().startMs >= durationMs) return emptyList()

        val batch = jaDownloadDao.entries(entry.rj).filter { it.kind == "AUDIO" && it.postId == entry.postId }
        val audioEntries = if (batch.any { it.relativePath == entry.relativePath }) batch else batch + entry
        if (audioEntries.size == 1) {
            if (refMs > 0L && abs(durationMs - refMs) > DURATION_TOLERANCE_MS) return emptyList()
            return rawChapters
        }

        if (normalizedStem(entry.relativePath) != normalizeToken(entry.rj)) return emptyList()
        val otherDurations = ArrayList<Long>(audioEntries.size - 1)
        for (other in audioEntries) {
            if (other.relativePath == entry.relativePath) continue
            val otherDuration = resolveDuration(0L, null, other.localPath, other.trackId)
            if (otherDuration <= 0L) return emptyList()
            otherDurations += otherDuration
        }
        val secondLongestMs = otherDurations.max()
        if (durationMs <= secondLongestMs) return emptyList()
        val dominates = durationMs * 10L >= secondLongestMs * 13L
        val matchesRef = refMs > 0L && abs(durationMs - refMs) <= DURATION_TOLERANCE_MS
        return if (dominates || matchesRef) rawChapters else emptyList()
    }

    private suspend fun resolveDuration(
        knownDurationMs: Long,
        localUri: String?,
        entryLocalPath: String?,
        trackId: Long?,
    ): Long {
        if (knownDurationMs > 0L) return knownDurationMs
        val track = trackId?.takeIf { it > 0L }?.let { trackDao.getById(it) }
        if (track != null && track.durationMs > 0L) return track.durationMs
        val candidates = listOfNotNull(localUri, track?.localUri, entryLocalPath).distinct()
        for (path in candidates) {
            val probed = readDurationMs(path)
            if (probed != null && probed > 0L) return probed
        }
        return 0L
    }

    private fun decodeChapters(raw: String?): List<JaChapter> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<JaChapter>>(raw) }
            .getOrDefault(emptyList())
            .filter { it.startMs >= 0L && it.title.isNotBlank() }
            .distinctBy { it.startMs }
            .sortedBy { it.startMs }
    }

    private companion object {
        private const val DURATION_TOLERANCE_MS = 30_000L
        private val json = Json { ignoreUnknownKeys = true }

        private fun defaultDurationReader(context: Context?): (String) -> Long? = { path ->
            when {
                path.startsWith("/") -> if (File(path).isFile) LocalAudio.readDurationMs(path) else null
                path.startsWith("file:", ignoreCase = true) -> {
                    val filePath = runCatching { java.net.URI(path).path }.getOrNull()
                    if (filePath != null && File(filePath).isFile) LocalAudio.readDurationMs(filePath) else null
                }
                path.startsWith("content:", ignoreCase = true) && context != null ->
                    LocalAudio.readDurationMs(context, path.toUri())
                else -> null
            }
        }

        private fun normalizedStem(relativePath: String): String {
            val name = relativePath.substringAfterLast('/')
            val stem = name.substringBeforeLast('.', name)
            return normalizeToken(stem)
        }

        private fun normalizeToken(value: String): String =
            value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        private fun parseJaFileIdentity(uri: String): Pair<String, String>? {
            val params = parseQueryParams(uri)
            val rj = params["rj"]?.takeIf { it.isNotEmpty() } ?: return null
            val path = params["path"]?.takeIf { it.isNotEmpty() } ?: return null
            return rj to path
        }

        private fun parseQueryParams(uri: String): Map<String, String> {
            val query = uri.substringAfter('?', "").substringBefore('#')
            if (query.isEmpty()) return emptyMap()
            val result = linkedMapOf<String, String>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                result[decodePercent(pair.substring(0, eq))] = decodePercent(pair.substring(eq + 1))
            }
            return result
        }

        private fun decodePercent(input: String): String {
            if ('%' !in input) return input
            val out = ByteArrayOutputStream(input.length)
            var index = 0
            while (index < input.length) {
                val ch = input[index]
                if (ch == '%' && index + 2 < input.length) {
                    val byteValue = input.substring(index + 1, index + 3).toIntOrNull(16)
                    if (byteValue != null) {
                        out.write(byteValue)
                        index += 3
                        continue
                    }
                }
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                index++
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}
