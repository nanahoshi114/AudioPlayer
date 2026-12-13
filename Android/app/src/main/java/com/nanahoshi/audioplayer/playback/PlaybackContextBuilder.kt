package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.orderBySplitChapters

object PlaybackContextBuilder {
    fun tracks(
        tracks: List<TrackEntity>,
        selectedIndex: Int,
        sort: LibrarySort? = null,
        source: TrackSource? = null,
        splits: List<JaChapterSplitEntity> = emptyList(),
        hiddenTrackIds: Set<Long> = emptySet(),
    ) = build(tracks.map(QueuePlayable::Saved), selectedIndex, sort, source, splits) {
        it !is QueuePlayable.Saved || it.track.id !in hiddenTrackIds
    }

    // Keep the original occurrence, not a track/content ID: playlists can repeat a song.
    fun build(
        items: List<QueuePlayable>,
        selectedIndex: Int,
        sort: LibrarySort? = null,
        source: TrackSource? = null,
        splits: List<JaChapterSplitEntity> = emptyList(),
        include: (QueuePlayable) -> Boolean = { true },
    ): PlaybackIntent.ReplaceContext? {
        val visible = items.withIndex().filter { (_, item) ->
            val kind = when (item) {
                is QueuePlayable.Saved -> item.track.source
                is QueuePlayable.Remote -> item.item.source
            }
            (source == null || source == kind) && include(item)
        }
        val sorted = when (sort) {
            null -> visible
            LibrarySort.ADDED -> visible.sortedByDescending { (it.value as? QueuePlayable.Saved)?.track?.addedAt }
            LibrarySort.NAME -> visible.sortedBy { (_, item) ->
                when (item) {
                    is QueuePlayable.Saved -> item.track.title
                    is QueuePlayable.Remote -> item.item.title
                }.lowercase()
            }
        }
        val ordered = orderBySplitChapters(sorted, splits) { (it.value as? QueuePlayable.Saved)?.track }
        val index = ordered.indexOfFirst { it.index == selectedIndex }
        if (index < 0) return null
        return PlaybackIntent.ReplaceContext(ordered.map { it.value }, index)
    }
}
