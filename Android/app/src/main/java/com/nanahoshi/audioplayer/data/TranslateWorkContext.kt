package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TranslationJobEntity
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient
import com.nanahoshi.audioplayer.japaneseasmr.jaAudioIdentity
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

internal const val MAX_WORK_CONTEXT_CHARS = 2000

internal data class TranslateWorkContext(
    val workTitle: String = "",
    val trackTitle: String = "",
    val tags: List<String> = emptyList(),
    val shortIntro: String = "",
    val fullIntro: String = "",
)

private val workContextDelimiter = Regex("</?work_context>", RegexOption.IGNORE_CASE)
private val audioExtension = Regex("""\.(mp3|wav|flac|m4a|aac|ogg|opus|wma|alac)$""", RegexOption.IGNORE_CASE)
private val introUrl = Regex("""(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
private const val ornaments = """★☆■□◆◇●○◎△▽▲▼━─═=\-~_*・･+|/\\"""
private val dividerLine = Regex("""[\s$ornaments]+""")
private val repeatedOrnament = Regex("""([$ornaments])\1{3,}""")
private val whitespace = Regex("""[\s\p{Z}]+""")

internal fun formatWorkContextForPrompt(
    context: TranslateWorkContext,
    maxChars: Int = MAX_WORK_CONTEXT_CHARS,
): String? {
    val limit = maxChars.coerceAtMost(MAX_WORK_CONTEXT_CHARS)
    if (limit <= 0) return null

    val workTitle = cleanHeader(context.workTitle)
    val trackTitle = cleanHeader(context.trackTitle.trim().substringAfterLast('/'))
        .replace(audioExtension, "").trimEnd().takeUnless { it == workTitle }.orEmpty()
    val tags = context.tags.asSequence().map(::cleanHeader).filter(String::isNotBlank).distinct().take(20).toList()
    val fullIntro = cleanIntro(context.fullIntro)
    val shortIntro = cleanIntro(context.shortIntro).takeUnless {
        fullIntro.isNotBlank() && normalizedIntro(fullIntro).contains(normalizedIntro(it))
    }.orEmpty()
    if (workTitle.isBlank() && tags.isEmpty() && shortIntro.isBlank() && fullIntro.isBlank()) return null

    val hasIntro = shortIntro.isNotBlank() || fullIntro.isNotBlank()
    val headerBudget = if (hasIntro) limit / 2 else limit
    val result = StringBuilder()

    fun addHeader(label: String, value: String, lineLimit: Int) {
        if (value.isBlank()) return
        val separator = if (result.isEmpty()) "" else "\n"
        val budget = minOf(lineLimit, headerBudget - result.length - separator.length) - label.length
        if (budget <= 0) return
        result.append(separator).append(label).append(truncateContext(value, budget))
    }
    addHeader("作品标题：", workTitle, 200)
    addHeader("当前音轨：", trackTitle, 200)
    addHeader("标签：", tags.joinToString("、"), 360)

    if (hasIntro) {
        val label = if (result.isEmpty()) "作品简介：\n" else "\n作品简介：\n"
        val budget = limit - result.length - label.length
        if (budget > 0) {
            result.append(label)
            if (shortIntro.isBlank()) {
                result.append(truncateContext(fullIntro, budget))
            } else {
                result.append(truncateContext(shortIntro, budget))
                val fullBudget = budget - shortIntro.length - 2
                if (fullIntro.isNotBlank() && fullBudget > 0) {
                    result.append("\n\n").append(truncateContext(fullIntro, fullBudget))
                } else if (fullIntro.isNotBlank() && shortIntro.length in 1 until budget) {
                    result.append('…')
                }
            }
        }
    }

    return result.toString().ifBlank { null }
}

private fun escapeWorkContext(value: String): String = workContextDelimiter.replace(value) {
    it.value.replace('<', '＜').replace('>', '＞')
}

private fun cleanHeader(value: String): String = escapeWorkContext(value).replace(whitespace, " ").trim()

private fun cleanIntro(value: String): String =
    escapeWorkContext(value.replace(introUrl, ""))
        .lineSequence()
        .map {
            val line = it.trim()
            if (dividerLine.matches(line)) "" else repeatedOrnament.replace(line) { run -> run.groupValues[1] }
        }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

private fun normalizedIntro(value: String): String = value.replace(whitespace, "")

private fun truncateContext(value: String, limit: Int): String {
    if (value.length <= limit) return value
    val available = limit - 1
    val end = if (available > 0 && value[available - 1].isHighSurrogate()) available - 1 else available
    val visible = value.take(end)
    val boundary = visible.lastIndexOf("\n\n").takeIf { it > 0 }
        ?: visible.lastIndexOf('\n').takeIf { it > 0 }
        ?: visible.lastIndexOfAny(charArrayOf('。', '！', '？', '!', '?')).takeIf { it >= 0 }?.plus(1)
        ?: end
    return visible.take(boundary).trimEnd() + '…'
}

internal data class JaWorkContextIdentity(val workno: String? = null, val postId: String? = null)

internal fun parseJaWorkContextIdentity(value: String): JaWorkContextIdentity? {
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.scheme != "japaneseasmr" || !uri.rawPath.isNullOrEmpty()) return null
    val key = when (uri.rawAuthority) {
        "file", "split" -> "rj"
        "audio" -> "post"
        else -> return null
    }
    val encoded = uri.rawQuery?.split('&')?.singleOrNull { it.substringBefore('=') == key }
        ?.substringAfter('=', missingDelimiterValue = "") ?: return null
    val decoded = URLDecoder.decode(encoded, Charsets.UTF_8.name())
    return when (key) {
        "rj" -> prefixedWorkno(decoded)?.let { JaWorkContextIdentity(workno = it) }
        else -> decoded.takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
            ?.let { JaWorkContextIdentity(postId = it) }
    }
}

private fun prefixedWorkno(value: String?): String? =
    value?.let(WorkIds::parts)?.let { it.prefix + it.digits }

internal class WorkContextResolver(
    private val db: AppDatabase,
    private val dlsite: DlsiteClient? = null,
    private val japaneseAsmr: JapaneseAsmrClient? = null,
    private val asmrSourceIdForWorkId: (Long) -> String? = { null },
) {
    suspend fun resolveForRow(row: QueuedTrack, job: TranslationJobEntity? = null): String? = optionalContext {
        val remoteUrl = row.remoteUrl ?: job?.remoteUrl
        val trackId = row.trackId?.takeIf { it > 0 } ?: job?.trackId
        val track = findTrack(trackId, row.localUri ?: job?.localUri, remoteUrl)
        val root = findWorkRoot(track?.folderId)
        val workno = root?.asmrSourceId ?: rowWorkno(row, track?.remoteUrl, job?.remoteUrl)
        formatContext(root, workno, row.title.ifBlank { track?.title.orEmpty() })
    }

    suspend fun resolveForWhisperJob(job: WhisperJobEntity): String? = optionalContext {
        val track = findTrack(job.trackId, job.localPath, job.awaitRemoteUrl)
        val root = findWorkRoot(track?.folderId)
        var workno = root?.asmrSourceId ?: uriWorkno(track?.remoteUrl) ?: uriWorkno(job.awaitRemoteUrl)
        val trackTitle = track?.title.orEmpty()
        if (workno == null) {
            val download = job.awaitDownloadId?.let { db.downloads().get(it) }
            workno = prefixedWorkno(download?.workKey) ?: if (download?.source == TrackSource.JAPANESE_ASMR.name) {
                postWorkno(download.workKey)
            } else null
        }
        if (workno == null) {
            val row = db.queue().snapshot().singleOrNull {
                (job.trackId != null && job.trackId > 0 && it.trackId == job.trackId) ||
                    (!job.awaitRemoteUrl.isNullOrBlank() && (it.remoteUrl == job.awaitRemoteUrl ||
                        it.jaAudioIdentity() == job.awaitRemoteUrl)) ||
                    (!job.localPath.isNullOrBlank() && it.localUri == job.localPath)
            }
            if (row != null) {
                val queuedTrack = findTrack(row.trackId, row.localUri, row.remoteUrl)
                val queuedRoot = findWorkRoot(queuedTrack?.folderId)
                workno = queuedRoot?.asmrSourceId ?: rowWorkno(row, queuedTrack?.remoteUrl)
                return@optionalContext formatContext(queuedRoot, workno, row.title.ifBlank { job.title })
            }
        }
        formatContext(root, workno, trackTitle.ifBlank { job.title })
    }

    private suspend fun findTrack(trackId: Long?, localUri: String?, remoteUrl: String?): TrackEntity? {
        val tracks = db.tracks()
        return trackId?.takeIf { it > 0 }?.let { tracks.getById(it) }
            ?: localUri?.takeIf(String::isNotBlank)?.let { tracks.findByLocalUri(it) }
            ?: remoteUrl?.takeIf(String::isNotBlank)?.let { tracks.idsForRemoteUrl(it).singleOrNull() }
                ?.let { tracks.getById(it) }
    }

    private suspend fun findWorkRoot(folderId: Long?): FolderEntity? {
        var currentId = folderId
        val visited = mutableSetOf<Long>()
        while (currentId != null && visited.add(currentId)) {
            val folder = db.folders().get(currentId) ?: return null
            if (!folder.asmrSourceId.isNullOrBlank()) return folder
            currentId = folder.parentId
        }
        return null
    }

    private suspend fun rowWorkno(row: QueuedTrack, vararg otherUrls: String?): String? {
        uriWorkno(row.remoteUrl)?.let { return it }
        for (url in otherUrls) uriWorkno(url)?.let { return it }
        prefixedWorkno(row.workno)?.let { return it }
        return when (row.source) {
            TrackSource.JAPANESE_ASMR -> postWorkno(row.workno)
            TrackSource.ASMR -> row.workno?.toLongOrNull()?.let { id ->
                prefixedWorkno(asmrSourceIdForWorkId(id))
                    ?: db.folders().all().filter { it.asmrWorkId == id && !it.asmrSourceId.isNullOrBlank() }
                        .singleOrNull()?.asmrSourceId?.let(::prefixedWorkno)
            }
            else -> null
        }
    }

    private suspend fun uriWorkno(url: String?): String? {
        if (url == null || !url.startsWith("japaneseasmr://")) return null
        val identity = parseJaWorkContextIdentity(url) ?: return null
        return identity.workno ?: postWorkno(identity.postId)
    }

    private suspend fun postWorkno(postId: String?): String? {
        if (postId.isNullOrBlank()) return null
        return prefixedWorkno(db.japaneseAsmr().post(postId)?.rj)
            ?: prefixedWorkno(japaneseAsmr?.cachedArticle(postId)?.post?.rj)
    }

    private suspend fun formatContext(root: FolderEntity?, workno: String?, trackTitle: String): String? {
        val prefixed = prefixedWorkno(workno)
        val folder = root ?: prefixed?.let { id ->
            val key = DlsiteClient.canonicalWorkno(id)
            db.folders().all().firstOrNull {
                !it.asmrSourceId.isNullOrBlank() && DlsiteClient.canonicalWorkno(it.asmrSourceId) == key
            }
        }
        val existing = WorkFacts.fromJson(folder?.workMeta)
        val fetched = if (existing?.shortIntro.isNullOrBlank() && existing?.fullIntro.isNullOrBlank() && prefixed != null) {
            optionalContext { dlsite?.fetchIntro(prefixed) }
        } else null
        if (folder != null && prefixed != null && fetched != null &&
            (fetched.shortIntro.isNotBlank() || fetched.fullIntro.isNotBlank())
        ) {
            optionalContext {
                db.backfillWorkMeta(folder.id, prefixed, fetched.facts())
            }
        }
        return formatWorkContextForPrompt(TranslateWorkContext(
            workTitle = existing?.title.orEmpty().ifBlank { fetched?.title.orEmpty() }
                .ifBlank { folder?.name.orEmpty() },
            trackTitle = trackTitle,
            tags = existing?.tags.orEmpty().ifEmpty { fetched?.tags.orEmpty() },
            shortIntro = existing?.shortIntro.orEmpty().ifBlank { fetched?.shortIntro.orEmpty() },
            fullIntro = existing?.fullIntro.orEmpty().ifBlank { fetched?.fullIntro.orEmpty() },
        ))
    }

    private suspend fun <T> optionalContext(load: suspend () -> T): T? = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
