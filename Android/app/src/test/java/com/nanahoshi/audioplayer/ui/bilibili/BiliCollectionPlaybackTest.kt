package com.nanahoshi.audioplayer.ui.bilibili

import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.playback.QueuePlayable
import org.junit.Assert.*
import org.junit.Test

class BiliCollectionPlaybackTest {
    @Test fun selectedBvidAndCidAreLocatedInVisibleOrderAfterFiltering() {
        fun part(bvid: String, cid: Long) = BiliPart(bvid, cid, 1, "part", "artist", 1, "")
        val clicked = part("BV2", 7)
        val parts = listOf(part("BV3", 7), part("BV2", 4), clicked, part("BV1", 5))
        val playable = parts.map { it to QueuePlayable.Remote(RemotePlayable(it.title, null, null,
            "https://example.invalid", TrackSource.BILIBILI, "", workno = it.bvid, fileKey = it.cid.toString())) }
        val result = checkNotNull(collectionPlaybackContext(playable, clicked))
        assertEquals(2, result.startIndex)
        assertEquals(playable.map { it.second }, result.items)
        assertEquals(1, collectionPlaybackContext(playable.drop(1), clicked)?.startIndex)
        assertNull(collectionPlaybackContext(playable.filterNot { it.first == clicked }, clicked))
    }
}
