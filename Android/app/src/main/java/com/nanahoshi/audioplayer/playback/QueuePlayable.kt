package com.nanahoshi.audioplayer.playback

import android.content.Context
import com.nanahoshi.audioplayer.data.ASMR_LOOKUP
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable

sealed interface QueuePlayable {
    data class Saved(val track: TrackEntity) : QueuePlayable
    data class Remote(val item: RemotePlayable) : QueuePlayable
}

// Signed addresses can be used in memory, but never as persistent reconnect descriptors.
private fun RemotePlayable.queueAddress(): String? {
    // Transport-only descriptors; associations always use ContentIdentity, never this URL.
    if (localPath != null && source == TrackSource.ASMR) return ASMR_LOOKUP
    if (localPath != null && source == TrackSource.DLSITE) return DlsiteClient.PLAY_REFERER
    if (!remoteUrl.startsWith("https:", true) && !remoteUrl.startsWith("http:", true)) return remoteUrl
    val id = workno?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
    return when (source) {
        TrackSource.YOUTUBE -> id?.let { "https://www.youtube.com/watch?v=$it" }
        TrackSource.BILIBILI -> id?.let { "https://www.bilibili.com/video/$it" }
        TrackSource.JAPANESE_ASMR -> id?.let { "https://japaneseasmr.com/$it/" }
        TrackSource.DLSITE -> if (!fileKey.isNullOrBlank() && '?' in remoteUrl) DlsiteClient.PLAY_REFERER
            else remoteUrl.takeUnless { '?' in it }
        TrackSource.ASMR -> if ('?' !in remoteUrl) remoteUrl
            else workSourceId?.takeIf(WorkIds::matches)?.let { ASMR_LOOKUP }
        TrackSource.LOCAL -> null
    }
}

internal fun QueuePlayable.queueRow(position: Int): QueueItemEntity = when (this) {
    is QueuePlayable.Saved -> {
        require(track.id > 0) { "曲目尚未入库" }
        QueueItemEntity(trackId = track.id, position = position)
    }
    is QueuePlayable.Remote -> QueueItemEntity(position = position, title = item.title, artist = item.artist,
        coverUri = item.coverUri, remoteUrl = item.queueAddress(), source = item.source.name,
        referer = item.referer, workno = item.workno, fileKey = item.fileKey, mediaKind = item.mediaKind, mediaPathHash = item.mediaPathHash,
        workSourceId = item.workSourceId)
}

internal suspend fun QueuePlayable.playbackTarget(context: Context): PlaybackTarget = when (this) {
    is QueuePlayable.Saved -> track.playbackTarget(context)
    is QueuePlayable.Remote -> item.playbackTarget(context)
}

internal fun QueuePlayable.mediaItem(id: Long, cached: PlaybackTarget) = when (this) {
    is QueuePlayable.Saved -> track.toPlayableItem(id, cached)
    is QueuePlayable.Remote -> item.toMediaItem(id, cached)
}
