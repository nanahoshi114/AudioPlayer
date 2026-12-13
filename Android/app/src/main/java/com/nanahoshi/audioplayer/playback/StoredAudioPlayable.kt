package com.nanahoshi.audioplayer.playback

import android.content.Context
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.data.ASMR_LOOKUP
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.ContentIdentityResolver
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.isJaStoredFileIdentity
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun detachedWorkAudio(request: StoredAudioRequest, identity: ContentIdentity): RemotePlayable {
    val code = identity.workKey.substringAfterLast(':')
    val asmr = identity.source == TrackSource.ASMR
    val key = when {
        asmr -> identity.contentKey.substringAfter(":key:")
        ":orig:" in identity.contentKey -> "original:" + identity.contentKey.substringAfter(":orig:")
        else -> identity.contentKey.substringAfter(":play:")
    }
    return RemotePlayable(
        request.title, request.artist, null,
        request.remoteUrl?.takeIf { it.isNotBlank() && it != request.path }
            ?: if (asmr) ASMR_LOOKUP else DlsiteClient.PLAY_REFERER,
        identity.source, if (asmr) AsmrClient.REFERER else DlsiteClient.PLAY_REFERER,
        workno = if (asmr) request.workKey ?: code else code, workSourceId = code,
        fileKey = key, localPath = request.path,
    )
}

internal suspend fun resolveStoredAudioPlayable(
    context: Context,
    library: LibraryRepository,
    request: StoredAudioRequest,
): QueuePlayable? = withContext(Dispatchers.IO) {
    val track = library.storedAudioTrack(request.trackId, request.path)
    if (track != null) return@withContext QueuePlayable.Saved(track)
    if (!LocalAudio.hasStoredCopy(context, request.path)) return@withContext null
    if (request.source == TrackSource.ASMR || request.source == TrackSource.DLSITE || request.source == null) {
        val identity = ContentIdentityResolver(context, library.db).resolve(request)
        if (identity?.source == TrackSource.ASMR || identity?.source == TrackSource.DLSITE) {
            return@withContext QueuePlayable.Remote(detachedWorkAudio(request, identity))
        }
        if (request.source != null) return@withContext null
    }
    if (request.source == TrackSource.JAPANESE_ASMR) {
        val storedIdentity = request.remoteUrl?.takeIf { it.isJaStoredFileIdentity() }
        if (storedIdentity != null) {
            return@withContext QueuePlayable.Remote(RemotePlayable(
                title = request.title,
                artist = request.artist,
                coverUri = null,
                remoteUrl = storedIdentity,
                source = TrackSource.JAPANESE_ASMR,
                referer = "",
                workno = request.workCode ?: request.workKey,
                workSourceId = request.workKey,
                fileKey = request.fileKey,
            ))
        }
        val postId = request.workKey ?: return@withContext null
        val key = request.fileKey ?: return@withContext null
        val (post, mediaKind) = library.jaPostAndMediaKind(postId, key) ?: return@withContext null
        return@withContext QueuePlayable.Remote(RemotePlayable(
            title = request.title,
            artist = request.artist ?: post.title,
            coverUri = post.coverUri,
            remoteUrl = post.url,
            source = TrackSource.JAPANESE_ASMR,
            referer = com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient.REFERER,
            workno = postId,
            fileKey = key,
            mediaKind = mediaKind,
        ))
    }
    val file = java.io.File(request.path).canonicalFile
    val youtube = request.source == TrackSource.YOUTUBE ||
        file.startsWith(java.io.File(context.filesDir, "youtube").canonicalFile)
    val bili = request.source == TrackSource.BILIBILI ||
        file.startsWith(java.io.File(context.filesDir, "bilibili").canonicalFile)
    val id = request.workCode ?: request.workKey
    val resolvedFileKey = request.fileKey ?: when {
        youtube -> "audio"
        bili -> file.nameWithoutExtension
        else -> null
    }
    val referer = if (bili && !id.isNullOrBlank()) "https://www.bilibili.com/video/$id" else ""
    QueuePlayable.Remote(RemotePlayable(
        title = request.title,
        artist = request.artist,
        coverUri = null,
        remoteUrl = if (youtube) "https://www.youtube.com/watch?v=${id.orEmpty()}" else request.path,
        source = when {
            youtube -> TrackSource.YOUTUBE
            bili -> TrackSource.BILIBILI
            else -> TrackSource.LOCAL
        },
        referer = referer,
        workno = id?.takeIf { (youtube || bili) && it.isNotBlank() },
        fileKey = resolvedFileKey?.takeIf { youtube || bili },
    ))
}
