package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import org.junit.Assert.*
import org.junit.Test

class MixedQueueTest {
    @Test fun mixedRowsKeepSavedReferencesAndRemoteIdentitiesInOrder() {
        val track = TrackEntity(12, TrackSource.BILIBILI, "A P1", "UP", 1000, null, null,
            "BV1234567890", 101, 1, 0)
        val items = listOf(QueuePlayable.Saved(track),
            QueuePlayable.Remote(RemotePlayable("A P2", "UP", null, "https://www.bilibili.com/video/BV1234567890",
                TrackSource.BILIBILI, "https://www.bilibili.com", 1000, "BV1234567890", "102")),
            QueuePlayable.Remote(RemotePlayable("B P1", "UP", null, "https://www.bilibili.com/video/BV1234567891",
                TrackSource.BILIBILI, "https://www.bilibili.com", 1000, "BV1234567891", "201")))
        val rows = items.mapIndexed { index, item -> item.queueRow(index) }
        assertEquals(listOf(0, 1, 2), rows.map { it.position })
        assertEquals(12L, rows[0].trackId); assertNull(rows[1].trackId)
        assertEquals("BV1234567890", rows[1].workno); assertEquals("102", rows[1].fileKey)
        assertEquals("BV1234567891", rows[2].workno)
    }

    @Test fun insertsDuplicateAfterExactOccurrenceAndRevalidatesVanishedAnchor() {
        val order = listOf(11L, 12L, 13L)
        val index = com.nanahoshi.audioplayer.data.insertionIndex(order, 12, 11)
        assertEquals(listOf(11L, 12L, 15L, 13L), order.toMutableList().apply { add(index, 15) })
        assertEquals(2, com.nanahoshi.audioplayer.data.insertionIndex(order, 99, 12))
        assertEquals(3, com.nanahoshi.audioplayer.data.insertionIndex(order, 99, 98))
        assertEquals(0, com.nanahoshi.audioplayer.data.insertionIndex(emptyList(), 99, null))
    }

    @Test fun remoteJaKeepsLocatorAndExplicitPositionWinsOverRestart() {
        val remote = QueuePlayable.Remote(RemotePlayable("ja", null, null, "https://japaneseasmr.com/123/",
            TrackSource.JAPANESE_ASMR, "", workno = "123", fileKey = "p:abc", mediaKind = "HLS"))
        val intent = PlaybackIntent.ReplaceContext(listOf(remote, remote), 1, true, 4321)
        val rows = intent.items.mapIndexed { i, item -> item.queueRow(i) }
        assertEquals(listOf("p:abc", "p:abc"), rows.map { it.fileKey })
        assertEquals("HLS", rows[intent.startIndex].mediaKind)
        assertEquals(4321L, ResumePolicy.startPositionMs(explicitMs = intent.explicitPositionMs, restart = intent.startFromZero))
    }
}
