package com.nanahoshi.audioplayer.data

import android.content.Context
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.asmr.AsmrNode
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.playback.StoredAudioRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.net.URI

/** Length framing keeps e.g. a single "a/b" node distinct from two nested nodes. */
data class FolderIdentity(val namespace: String, val segments: List<String>) {
    val key: String = (listOf(namespace) + segments).joinToString("") { "${it.length}:$it" }

    companion object {
        fun jaArticle(postId: String, segments: List<String>) = relative("ja:post:$postId", segments)

        fun jaSplit(source: ContentIdentity, role: String) = FolderIdentity(source.contentKey, listOf("split", role))

        fun relative(workKey: String, segments: List<String>): FolderIdentity? {
            val path = segments.filterNot { it.isEmpty() || it == "." }
            if (workKey.isBlank() || ".." in path) return null
            return FolderIdentity(workKey, path)
        }

        fun local(location: String?, folderId: Long) =
            FolderIdentity(location?.let(::localLocator)?.let { "local:$it" } ?: "folder:$folderId", emptyList())

        fun match(key: String, candidates: Map<Long, FolderIdentity>): Long? =
            candidates.entries.singleOrNull { it.value.key == key }?.key
    }
}

private fun localLocator(raw: String): String? {
    if (raw.startsWith('/')) return File(raw).normalize().path
    val uri = runCatching { URI(raw).normalize() }.getOrNull() ?: return null
    if (uri.scheme.equals("file", true)) return uri.path?.takeIf { it.startsWith('/') }?.let { File(it).normalize().path }
    if (!uri.scheme.equals("content", true)) return null
    val authority = uri.rawAuthority ?: return null
    val path = uri.rawPath ?: return null
    // A SAF document opened directly and via a tree grant has the same document ID.
    val document = if (path.startsWith("/tree/") && "/document/" in path) {
        "/document/" + path.substringAfter("/document/")
    } else path
    return "content://$authority" + document.replace(Regex("%[a-fA-F0-9]{2}")) { it.value.uppercase() }
}

private fun String.relativeKey(): String? {
    if ("://" in this || startsWith('/') || '?' in this) return null
    val parts = replace('\\', '/').split('/').filterNot { it.isEmpty() || it == "." }
    return parts.takeIf { it.isNotEmpty() && ".." !in it }?.joinToString("/")
}

private val simpleId = Regex("[A-Za-z0-9_-]+")

data class ContentIdentity(val contentKey: String, val workKey: String, val source: TrackSource) {
    companion object {
        fun resolve(track: TrackEntity, folderWorkSourceId: String? = null, mappedFileKey: String? = null) =
            identify(track.source, track.bvid ?: track.youtubeVideoId ?: folderWorkSourceId,
                track.cid?.toString() ?: mappedFileKey ?: track.fileHash, track.localUri, track.remoteUrl)

        fun resolve(remote: RemotePlayable) = identify(
            remote.source, remote.workSourceId ?: remote.workno, remote.fileKey, remote.remoteUrl, remote.remoteUrl,
        )

        fun resolve(queued: QueuedTrack) = identify(
            queued.source, queued.bvid ?: queued.youtubeVideoId ?: queued.workSourceId ?: queued.workno,
            queued.cid?.toString() ?: queued.fileKey ?: queued.fileHash,
            queued.localUri ?: queued.remoteUrl, queued.remoteUrl,
        )

        internal fun resolve(stored: StoredAudioRequest): ContentIdentity? {
            val source = stored.source ?: TrackSource.LOCAL
            val work = when (source) {
                TrackSource.JAPANESE_ASMR, TrackSource.YOUTUBE -> stored.workKey ?: stored.workCode
                else -> stored.workCode ?: stored.workKey
            }
            return identify(source, work, stored.fileKey, stored.path, stored.remoteUrl)
        }

        private fun identify(
            source: TrackSource, work: String?, file: String?, local: String?, remote: String?,
        ): ContentIdentity? {
            fun identity(key: String, group: String) = ContentIdentity(key, group, source)
            val id = work?.takeIf(simpleId::matches)
            return when (source) {
                TrackSource.LOCAL -> {
                    val path = local?.let(::localLocator) ?: return null
                    val parent = if (path.startsWith("content:") && "/document/" in path) {
                        path.substringBeforeLast("%2F", path)
                    } else path.substringBeforeLast('/')
                    identity("local:$path", if (parent.isBlank()) "local:$path" else "local:$parent")
                }
                TrackSource.BILIBILI -> {
                    val cid = file?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                    if (id == null) return null
                    identity("bili:$id:cid:$cid", "bili:work:$id")
                }
                TrackSource.YOUTUBE -> if (id == null) null else identity("yt:$id", "yt:$id")
                TrackSource.ASMR, TrackSource.DLSITE -> {
                    val parts = WorkIds.parts(work ?: return null) ?: return null
                    val code = parts.prefix + parts.digits
                    val raw = rawFileKey(file)?.relativeKey() ?: return null
                    when {
                        source == TrackSource.ASMR -> identity("asmr:$code:key:$raw", "rj:$code")
                        raw.startsWith("original:") -> {
                            val path = raw.removePrefix("original:").relativeKey() ?: return null
                            identity("dlsite:$code:orig:$path", "dlsite:${parts.prefix}:$code")
                        }
                        else -> identity("dlsite:$code:play:$raw", "dlsite:${parts.prefix}:$code")
                    }
                }
                TrackSource.JAPANESE_ASMR -> {
                    val query = remote?.takeIf { it.isJaStoredFileIdentity() }
                        ?.let { ("https://identity.invalid/?" + it.substringAfter('?')).toHttpUrlOrNull() }
                    val post = id?.takeIf { it.all(Char::isDigit) }
                    if (remote.isJaSplitIdentity()) {
                        val rj = query?.queryParameter("rj")?.takeIf(WorkIds::matches) ?: return null
                        val key = query.queryParameter("source")?.takeIf { it.isNotBlank() } ?: return null
                        val version = query.queryParameter("version")?.takeIf { it.isNotBlank() } ?: return null
                        identity("ja_split:$rj:$key:$version", post?.let { "ja:post:$it" } ?: "ja:rj:$rj")
                    } else {
                        val key = (query?.queryParameter("path") ?: file)?.relativeKey() ?: return null
                        if (post == null) return null
                        identity("ja:$post:$key", "ja:post:$post")
                    }
                }
            }
        }
    }

    // Only a stripped legacy key may match a different spelling. Never emit it as a new ID.
    internal fun acceptsLegacy(other: ContentIdentity): Boolean {
        if (source != other.source || source !in setOf(TrackSource.ASMR, TrackSource.DLSITE)) return false
        val code = workKey.substringAfterLast(':')
        val old = other.workKey.substringAfterLast(':')
        return old == WorkIds.canonical(code) && other.contentKey == contentKey.replaceFirst(":$code:", ":$old:")
    }
}

sealed interface PlayableResolution {
    data class Saved(val track: TrackEntity) : PlayableResolution
    data class Offline(val uri: String) : PlayableResolution
    data class Remote(val item: RemotePlayable) : PlayableResolution
    data object Unavailable : PlayableResolution
}

class ContentIdentityResolver(private val context: Context, private val db: AppDatabase) {
    /** Batch at list/queue boundaries. Playback ticks use the resulting immutable identities. */
    suspend fun resolveTracks(tracks: List<TrackEntity>): Map<Long, ContentIdentity> {
        val hints = tracks.filter { it.source == TrackSource.ASMR || it.source == TrackSource.DLSITE ||
            it.source == TrackSource.JAPANESE_ASMR }
            .map { it.id }.distinct().chunked(500).flatMap { db.queue().identityHints(it) }
            .groupBy { it.id }
        return tracks.mapNotNull { track ->
            val hint = hints[track.id]?.singleOrNull()
            ContentIdentity.resolve(track, hint?.workSourceId, hint?.fileKey)?.let { track.id to it }
        }.toMap()
    }

    internal suspend fun resolve(stored: StoredAudioRequest): ContentIdentity? {
        val track = stored.trackId?.let { db.tracks().getById(it) } ?: db.tracks().findByLocalUri(stored.path)
        if (track != null && filesTouch(track.localUri, File(stored.path))) {
            resolveTracks(listOf(track))[track.id]?.let { return it }
        }
        if (stored.source == null || stored.source == TrackSource.DLSITE) {
            val entry = db.dlsiteOriginals().entryForPath(stored.path)
            if (entry != null) {
                val alias = entry.playFileKey?.takeIf {
                    db.dlsiteOriginals().entryForPlay(entry.workno, it)?.relativePath == entry.relativePath
                }
                return ContentIdentity.resolve(stored.copy(
                    source = TrackSource.DLSITE, workCode = entry.workno, fileKey = alias ?: "original:${entry.relativePath}",
                ))
            }
        }
        if (stored.source == null || stored.fileKey == null) {
            val job = db.queue().storedIdentity(stored.path)
            val source = TrackSource.entries.firstOrNull { it.name == job?.source }
            if (job != null && source != null) {
                return ContentIdentity.resolve(stored.copy(
                    source = source, workKey = job.workKey, fileKey = job.fileKey,
                ))
            }
        }
        return ContentIdentity.resolve(stored)
    }

    private suspend fun savedCandidates(identity: ContentIdentity): List<TrackEntity> {
        val code = identity.workKey.substringAfterLast(':')
        val key = identity.contentKey
        return when (identity.source) {
            TrackSource.YOUTUBE -> listOfNotNull(db.tracks().findYouTube(code))
            TrackSource.BILIBILI -> listOfNotNull(key.substringAfter(":cid:").toLongOrNull()?.let {
                db.tracks().findByBvid(code, it)
            })
            TrackSource.LOCAL -> db.queue().localCandidates()
            TrackSource.ASMR, TrackSource.DLSITE -> db.queue().identityCandidates(
                identity.source.name, listOf(code, WorkIds.canonical(code)).distinct(),
            )
            TrackSource.JAPANESE_ASMR -> if (key.startsWith("ja_split:")) {
                val rj = key.substringAfter(':').substringBefore(':')
                val split = db.jaChapterSplits().entriesForWork(rj).singleOrNull {
                    key == "ja_split:$rj:${it.sourceKey}:${it.contentVersion}"
                }
                listOfNotNull(split?.trackId?.let { db.tracks().getById(it) })
            } else {
                listOfNotNull(db.japaneseAsmr().track(code, key.removePrefix("ja:$code:"))) +
                    db.queue().identityCandidates(identity.source.name, listOf(code))
            }
        }
    }

    internal suspend fun savedTrack(identity: ContentIdentity): TrackEntity? {
        val candidates = savedCandidates(identity).distinctBy { it.id }
        val ids = resolveTracks(candidates)
        return candidates.singleOrNull { ids[it.id]?.contentKey == identity.contentKey }
            ?: candidates.singleOrNull { ids[it.id]?.let(identity::acceptsLegacy) == true }
    }

    suspend fun resolvePlayable(identity: ContentIdentity): PlayableResolution = withContext(Dispatchers.IO) {
        resolvePlayable(identity, savedTrack(identity))
    }

    internal suspend fun resolveLibraryPlayable(track: TrackEntity, identity: ContentIdentity) =
        when (val result = resolvePlayable(identity, track)) {
            is PlayableResolution.Saved -> com.nanahoshi.audioplayer.playback.QueuePlayable.Saved(result.track)
            is PlayableResolution.Remote -> com.nanahoshi.audioplayer.playback.QueuePlayable.Remote(result.item)
            is PlayableResolution.Offline -> offlineTarget(identity, result.uri)
            PlayableResolution.Unavailable -> null
        }

    private suspend fun resolvePlayable(
        identity: ContentIdentity, track: TrackEntity?,
    ): PlayableResolution = withContext(Dispatchers.IO) {
        if (track != null && !localResumeAllowed(track.source, track.localUri) { LocalAudio.hasStoredCopy(context, it) }) {
            return@withContext PlayableResolution.Unavailable
        }
        if (track != null && (LocalAudio.hasStoredCopy(context, track.localUri) ||
                (track.source != TrackSource.LOCAL && !track.remoteUrl.isJaStoredFileIdentity() &&
                    !identity.contentKey.startsWith("dlsite:${identity.workKey.substringAfterLast(':')}:orig:")))) {
            return@withContext PlayableResolution.Saved(track)
        }

        val source = identity.source
        val key = identity.contentKey
        val location = when {
            source == TrackSource.LOCAL -> key.removePrefix("local:")
            key.startsWith("ja_split:") -> db.jaChapterSplits().storedEntries().firstOrNull {
                key == "ja_split:${it.rj}:${it.sourceKey}:${it.contentVersion}"
            }?.localPath
            source == TrackSource.JAPANESE_ASMR -> db.jaDownloads().storedEntries().singleOrNull {
                key == "ja:${it.postId}:${it.relativePath}"
            }?.localPath
            source == TrackSource.DLSITE -> {
                val code = identity.workKey.substringAfterLast(':')
                val entries = db.dlsiteOriginals().entries(code)
                entries.singleOrNull {
                    it.kind == "AUDIO" && (key == "dlsite:$code:orig:${it.relativePath}" ||
                        (it.playFileKey != null && key == "dlsite:$code:play:${it.playFileKey}"))
                }?.localPath
            }
            else -> null
        }
        if (location != null && LocalAudio.hasStoredCopy(context, location)) {
            return@withContext PlayableResolution.Offline(location)
        }
        val work = identity.workKey.substringAfterLast(':')
        val lookup = when (source) {
            TrackSource.LOCAL -> emptyList()
            TrackSource.ASMR, TrackSource.DLSITE -> listOf(work, WorkIds.canonical(work)).distinct()
            else -> listOf(work)
        }
        for (code in lookup) for (job in db.downloads().finishedForWork(source.name, code)) {
            val path = job.localPath ?: continue
            val stored = StoredAudioRequest(path, job.title, source = source, workKey = job.workKey, fileKey = job.fileKey)
            val candidate = ContentIdentity.resolve(stored) ?: continue
            if ((candidate == identity || identity.acceptsLegacy(candidate)) && LocalAudio.hasStoredCopy(context, path)) {
                return@withContext PlayableResolution.Offline(path)
            }
        }
        val descriptor = identity.descriptor()?.takeIf { ContentIdentity.resolve(it) == identity }
        descriptor?.let { PlayableResolution.Remote(it) } ?: PlayableResolution.Unavailable
    }

    internal suspend fun offlineTarget(identity: ContentIdentity, path: String): com.nanahoshi.audioplayer.playback.QueuePlayable.Remote? {
        val code = identity.workKey.substringAfterLast(':')
        val key = identity.contentKey
        val playable = when {
            identity.source == TrackSource.LOCAL -> RemotePlayable(File(path).name, null, null, path, identity.source, "")
            key.startsWith("dlsite:$code:orig:") -> RemotePlayable(
                File(path).name, null, null, DlsiteClient.PLAY_REFERER, identity.source, DlsiteClient.PLAY_REFERER,
                workno = code, fileKey = "original:" + key.substringAfter(":orig:"),
            )
            key.startsWith("ja_split:") -> {
                val split = db.jaChapterSplits().entryForPath(path) ?: return null
                val url = com.nanahoshi.audioplayer.japaneseasmr.jaSplitChapterIdentity(split.rj, split.sourceKey, split.contentVersion)
                RemotePlayable(split.title, null, null, url, identity.source, "", workno = split.postId)
            }
            identity.source == TrackSource.JAPANESE_ASMR -> {
                val entry = db.jaDownloads().storedEntries().singleOrNull { it.localPath == path }
                if (entry == null) identity.descriptor() else RemotePlayable(
                    File(path).name, null, null, jaWorkFileIdentity(entry.rj, entry.relativePath), identity.source,
                    "", workno = entry.rj, workSourceId = entry.postId, fileKey = entry.relativePath,
                )
            }
            else -> identity.descriptor()
        } ?: return null
        if (ContentIdentity.resolve(playable)?.contentKey != key) return null
        return com.nanahoshi.audioplayer.playback.QueuePlayable.Remote(playable.copy(localPath = path))
    }

    private suspend fun ContentIdentity.descriptor(): RemotePlayable? {
        val id = workKey.substringAfterLast(':').takeIf(simpleId::matches) ?: return null
        fun remote(url: String, file: String, referer: String = url) =
            RemotePlayable(id, null, null, url, source, referer, workno = id, fileKey = file)
        return when (source) {
            TrackSource.BILIBILI -> remote("https://www.bilibili.com/video/$id", contentKey.substringAfter(":cid:"))
            TrackSource.YOUTUBE -> remote("https://www.youtube.com/watch?v=$id", "audio", "https://www.youtube.com/")
            TrackSource.DLSITE -> if (contentKey.startsWith("dlsite:$id:play:")) {
                remote(DlsiteClient.PLAY_REFERER, contentKey.substringAfter(":play:"))
            } else null
            TrackSource.JAPANESE_ASMR -> if (contentKey.startsWith("ja:$id:")) {
                val key = contentKey.removePrefix("ja:$id:")
                val media = db.japaneseAsmr().media(id, key)
                if (media == null && !key.startsWith("t:") && !key.startsWith("p:")) return null
                remote("https://japaneseasmr.com/$id/", key, "https://japaneseasmr.com/").copy(
                    mediaKind = media?.kind, mediaPathHash = media?.pathHash,
                )
            } else null
            TrackSource.ASMR -> remote(ASMR_LOOKUP, contentKey.substringAfter(":key:"), AsmrClient.REFERER)
                .copy(workSourceId = id)
            TrackSource.LOCAL -> null
        }
    }
}

// A reconstructed queue stores the source locator only. Resolve a fresh stream at open time.
internal const val ASMR_LOOKUP = "asmr://lookup"

internal suspend fun AsmrClient.resolveStream(code: String, fileKey: String): String? {
    if (!WorkIds.matches(code) || fileKey.isBlank()) return null
    val work = try {
        loadWork(code)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    }
    if (WorkIds.canonical(work.sourceId) != WorkIds.canonical(code)) return null
    val matches = mutableListOf<String>()
    fun visit(nodes: List<AsmrNode>, parent: String) {
        for (node in nodes) {
            if (node.isContainer()) {
                val name = sanitizeEntryName(node.title)
                visit(node.children, if (parent.isEmpty()) name else "$parent/$name")
            } else if (node.storageKey(parent) == fileKey) {
                node.streamUrl?.let(matches::add)
            }
        }
    }
    visit(work.nodes, "")
    return matches.singleOrNull()
}

/** The numeric queue workno is an internal ASMR id, unrelated to the digits of a product code. */
data class LegacyAsmrHint(val asmrWorkId: Long, val code: String, val fileKey: String)

internal class LegacyAsmrIndex(hints: List<LegacyAsmrHint>) {
    private val codes = buildMap<Pair<Long, String>, String?> {
        for (hint in hints) {
            val file = rawFileKey(hint.fileKey)?.relativeKey() ?: continue
            val parts = WorkIds.parts(hint.code) ?: continue
            val key = hint.asmrWorkId to file
            val code = parts.prefix + parts.digits
            // Conflicting roots must remain unresolved, irrespective of query order.
            put(key, if (containsKey(key) && get(key) != code) null else code)
        }
    }

    fun code(workno: String?, fileKey: String?): String? {
        val work = workno ?: return null
        val file = rawFileKey(fileKey)?.relativeKey() ?: return null
        WorkIds.parts(work)?.let { return it.prefix + it.digits }
        val internalId = work.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return codes[internalId to file]
    }

    fun resolve(row: QueuedTrack): QueuedTrack {
        if (!row.hasUnresolvedAsmrIdentity()) return row
        val code = code(row.workno, row.fileKey) ?: return row
        return row.copy(workSourceId = code)
    }
}

internal fun QueuedTrack.hasUnresolvedAsmrIdentity() =
    source == TrackSource.ASMR && trackId == null && ContentIdentity.resolve(this) == null

internal fun localResumeAllowed(source: TrackSource, uri: String?, readable: (String) -> Boolean): Boolean =
    source != TrackSource.LOCAL || (!uri.isNullOrBlank() && readable(uri))
