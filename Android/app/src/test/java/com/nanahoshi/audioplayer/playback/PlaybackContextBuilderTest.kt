package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackContextBuilderTest {
    @Test fun hiddenIdsAreRemovedBeforeSelectingSortedOccurrence() {
        val rows = listOf(track(1, "A"), track(2, "Z"), track(3, "B"), track(2, "Z"))
        val result = checkNotNull(PlaybackContextBuilder.tracks(rows, 3, LibrarySort.NAME, hiddenTrackIds = setOf(1)))
        assertEquals(2, result.startIndex)
        assertEquals(QueuePlayable.Saved(rows.last()), result.items[result.startIndex])
        assertNull(PlaybackContextBuilder.tracks(rows, 0, hiddenTrackIds = setOf(1)))
    }

    private fun track(id: Long, title: String, source: TrackSource = TrackSource.JAPANESE_ASMR) =
        TrackEntity(id, source, title, null, 0, null, null, null, null, null, id)

    private fun split(id: Long, index: Int) = JaChapterSplitEntity(
        "RJ00123", "source$id", "v1", "42", "audio", "hash", 0, 100, 0, 100000, index,
        "part", "part.mp3", durationMs = 100, size = 1, trackId = id, updatedAt = 1,
    )

    @Test fun mixedContextFiltersBeforeRecalculatingIndex() {
        val remote = QueuePlayable.Remote(RemotePlayable("a", null, null, "https://example.org/",
            TrackSource.JAPANESE_ASMR, "https://example.org", 0, "42", "part"))
        val hidden = QueuePlayable.Saved(track(1, "b"))
        val selected = QueuePlayable.Saved(track(2, "Z"))
        val other = QueuePlayable.Saved(track(3, "c", TrackSource.LOCAL))
        val items = listOf(hidden, other, selected, remote)
        val context = checkNotNull(PlaybackContextBuilder.build(items, 2, LibrarySort.NAME,
            TrackSource.JAPANESE_ASMR) { it != hidden })
        assertEquals(listOf(remote, selected), context.items)
        assertEquals(1, context.startIndex)
        assertNull(PlaybackContextBuilder.build(items, 0) { it != hidden })
        assertNull(PlaybackContextBuilder.build(items, 1, source = TrackSource.JAPANESE_ASMR))
    }

    @Test fun duplicateOccurrenceIsNotCollapsedOrRetargeted() {
        val a = track(1, "A")
        val b = track(2, "B")
        val rows = listOf(a, b, a)
        assertEquals(2, PlaybackContextBuilder.tracks(rows, 2)?.startIndex)
        assertEquals(1, PlaybackContextBuilder.tracks(rows, 2, LibrarySort.NAME)?.startIndex)
        assertEquals(1, PlaybackContextBuilder.tracks(rows, 0, LibrarySort.ADDED)?.startIndex)
        assertNull(PlaybackContextBuilder.tracks(rows, -1))
    }

    @Test fun splitChapterIndexTakesPrecedenceOverName() {
        val tracks = listOf(track(1, "A"), track(2, "Z"), track(3, "B"))
        val result = checkNotNull(PlaybackContextBuilder.tracks(tracks, 0, LibrarySort.NAME,
            splits = listOf(split(1, 2), split(2, 1))))
        assertEquals(listOf(2L, 1L, 3L), result.items.map { (it as QueuePlayable.Saved).track.id })
        assertEquals(1, result.startIndex)
    }
}
