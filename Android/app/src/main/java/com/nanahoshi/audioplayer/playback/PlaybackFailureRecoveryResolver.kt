package com.nanahoshi.audioplayer.playback

import android.content.Context
import android.net.Uri
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.ContentIdentityResolver
import com.nanahoshi.audioplayer.data.HiddenWorkEntriesRepository
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.data.WorkReturnTarget
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.workEntryIndex
import com.nanahoshi.audioplayer.data.workReturnTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class PlaybackRecoveryPlan(
    val trackId: Long,
    val workId: Long,
    val failingUri: String?,
    val options: List<PlaybackRecoveryOption>,
    val generation: Long = 0L,
) {
    override fun toString() = "PlaybackRecoveryPlan(trackId=$trackId, workId=$workId, options=${options.size})"
}

sealed interface PlaybackRecoveryOption {
    val workId: Long
    data class LocalCopy(
        val trackId: Long, override val workId: Long, val title: String, val targetUri: String,
    ) : PlaybackRecoveryOption
    data class AltSourceTrack(
        val trackId: Long, override val workId: Long, val sourceLabel: String, val workTitle: String,
        val trackTitle: String, val sameVersion: Boolean = false, val durationDeltaMs: Long?,
    ) : PlaybackRecoveryOption
    data class OpenWorkDetails(override val workId: Long, val isBiliVideo: Boolean = false) : PlaybackRecoveryOption
}

private val audioSuffix = Regex("(?i)\\.(mp3|wav|flac|m4a|ogg|opus|aac)$")

internal data class RecoveryTrack(
    val id: Long, val workId: Long, val catalog: String?, val source: TrackSource,
    val workTitle: String, val title: String, val durationMs: Long,
    val local: String? = null, val remote: String? = null,
) {
    private fun key() = catalog?.trim()?.uppercase()?.takeIf(WorkIds::matches)
    fun matches(other: RecoveryTrack): Boolean {
        if (id == other.id) return true
        if (workId <= 0 || other.workId <= 0) return false
        if (workId != other.workId && (key() == null || key() != other.key())) return false
        fun stem(name: String) = name.trim().replace(audioSuffix, "").trim()
        return stem(title).isNotEmpty() && stem(title).equals(stem(other.title), ignoreCase = true)
    }
}

internal fun RecoveryTrack.failedLocalCopies(failingUri: String?): Set<String> {
    if (local == null || failingUri == null) return emptySet()
    return when (failingUri.substringBefore("://", "").lowercase()) {
        "asmr", "dlsite", "youtube" -> setOf(local)
        "remote" -> if (source == TrackSource.DLSITE) setOf(local) else emptySet()
        else -> emptySet()
    }
}

internal class PlaybackFailureRecoveryResolver(private val hidden: suspend (Long) -> Set<Long>) {
    suspend fun resolve(
        current: RecoveryTrack, failingUri: String?, candidates: List<RecoveryTrack>,
        additionalExcludedUris: Set<String> = emptySet(),
        isBiliVideo: Boolean = false,
    ): PlaybackRecoveryPlan {
        val local = mutableListOf<PlaybackRecoveryOption.LocalCopy>()
        val alternatives = mutableListOf<PlaybackRecoveryOption.AltSourceTrack>()
        val exclusions = mutableMapOf<Long, Set<Long>>()
        for (item in (listOf(current) + candidates).distinctBy { it.id }) {
            if (item.id <= 0 || !current.matches(item)) continue
            if (item.workId > 0 && item.id in exclusions.getOrPut(item.workId) { hidden(item.workId) }) continue
            val uri = item.local ?: item.remote ?: continue
            if (uri.isBlank() || sameLocalReference(uri, failingUri)) continue
            if (additionalExcludedUris.any { sameLocalReference(uri, it) }) continue
            if (item.source != current.source) {
                val delta = if (current.durationMs > 0 && item.durationMs > 0) abs(current.durationMs - item.durationMs) else null
                alternatives += PlaybackRecoveryOption.AltSourceTrack(
                    item.id, item.workId, item.source.name, item.workTitle, item.title, false, delta,
                )
            } else if (item.workId == current.workId && item.local != null) {
                local += PlaybackRecoveryOption.LocalCopy(item.id, item.workId, item.title, uri)
            }
        }
        val details = if (current.workId > 0) {
            listOf(PlaybackRecoveryOption.OpenWorkDetails(current.workId, isBiliVideo))
        } else emptyList()
        return PlaybackRecoveryPlan(
            current.id, current.workId, failingUri,
            local.distinctBy { normalizeLocalReference(it.targetUri) } + alternatives + details,
        )
    }
}

// Plan updates stay on Main; the Room transaction reads only the atomic generation.
internal class PlaybackFailureRecoveryState {
    private val generation = AtomicLong(0L)
    private var occurrence: String? = null
    private val mutable = MutableStateFlow<PlaybackRecoveryPlan?>(null)
    val plan = mutable.asStateFlow()

    fun currentGeneration(): Long = generation.get()
    fun matches(expected: Long): Boolean = currentGeneration() == expected

    fun reset(id: String? = null): Long {
        val next = generation.incrementAndGet()
        occurrence = id
        mutable.value = null
        return next
    }

    fun trackChanged(id: String?) {
        if (occurrence != null && occurrence != id) reset()
    }

    fun publish(request: Long, id: String?, value: PlaybackRecoveryPlan) {
        if (matches(request) && occurrence != null && occurrence == id) {
            mutable.value = value.copy(generation = request)
        }
    }
}

internal class PlaybackFailureRecoveryLibrary(
    private val context: Context,
    private val library: LibraryRepository,
    private val identities: ContentIdentityResolver,
    private val hidden: HiddenWorkEntriesRepository,
) {
    private val db = library.db
    private val resolver = PlaybackFailureRecoveryResolver { hidden.snapshot(it).tracks }

    // Called on IO. Inspect only stored bindings and MediaItemFactory descriptors; never open a stream.
    suspend fun resolve(queueId: Long, failingUri: String?): PlaybackRecoveryPlan? {
        val row = library.queueSnapshot().firstOrNull { it.queueItemId == queueId } ?: return null
        val saved = row.trackId?.let { db.tracks().getById(it) }
            ?: ContentIdentity.resolve(row)?.let { identities.savedTrack(it) }
        val rootTarget = library.workReturnTarget(row)
        val isBiliVideo = rootTarget is WorkReturnTarget.BiliVideo
        val rootId = when (rootTarget) {
            is WorkReturnTarget.Work -> rootTarget.folderId
            is WorkReturnTarget.BiliVideo -> rootTarget.folderId
            else -> 0L
        }
        val root = db.folders().get(rootId)
        val current = RecoveryTrack(
            saved?.id ?: 0L, rootId, root?.asmrSourceId, row.source, root?.name.orEmpty(),
            saved?.title ?: row.title, saved?.durationMs ?: row.durationMs,
        )
        val candidates = mutableListOf<RecoveryTrack>()
        if (root != null) {
            val folders = db.folders().all()
            val code = root.asmrSourceId?.uppercase()?.takeIf(WorkIds::matches)
            for (work in folders.filter { it.id == rootId || (code != null && it.asmrSourceId.equals(code, true)) }) {
                val hiddenTracks = hidden.snapshot(work.id).tracks
                val ids = workEntryIndex(work, folders).paths.keys
                for (track in ids.chunked(500).flatMap { db.tracks().inFolders(it) }) {
                    if (track.id == current.id || track.id in hiddenTracks) continue
                    val item = RecoveryTrack(
                        track.id, work.id, work.asmrSourceId, track.source, work.name, track.title, track.durationMs,
                    )
                    if (current.matches(item)) candidates += item.probe(track)
                }
            }
        }
        val probedCurrent = if (saved == null) current else current.probe(saved)
        return resolver.resolve(
            probedCurrent, failingUri, candidates,
            additionalExcludedUris = probedCurrent.failedLocalCopies(failingUri),
            isBiliVideo = isBiliVideo,
        )
    }

    private suspend fun RecoveryTrack.probe(track: TrackEntity): RecoveryTrack {
        val target = track.playbackTarget(context)
        val local = target.local ?: track.localUri?.takeIf { LocalAudio.hasStoredCopy(context, it) }?.let {
            if (it.startsWith("/")) Uri.fromFile(File(it)) else Uri.parse(it)
        }
        if (local != null) return copy(local = local.toString())
        val valid = when (track.source) {
            TrackSource.LOCAL -> false
            TrackSource.BILIBILI -> !track.bvid.isNullOrBlank() && (track.cid ?: 0) > 0
            TrackSource.YOUTUBE -> !track.youtubeVideoId.isNullOrBlank()
            TrackSource.ASMR -> track.remoteUrl?.startsWith("https://") == true || (track.asmrWorkId ?: 0) > 0
            TrackSource.DLSITE -> !track.remoteUrl.isNullOrBlank() && !track.fileHash.isNullOrBlank()
            TrackSource.JAPANESE_ASMR -> target.jaUri?.scheme == "japaneseasmr" && target.jaKind != null
        }
        if (!valid || !track.readableForSelection(context)) return this
        return copy(remote = track.toPlayableItem(0, target).localConfiguration?.uri?.toString())
    }
}
