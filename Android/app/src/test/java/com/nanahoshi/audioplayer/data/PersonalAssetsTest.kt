package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.UserBookmarkEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.QueuePlayable
import org.junit.Assert.*
import org.junit.Test

class PersonalAssetsTest {
    @Test fun generatedOffsetRequiresMatchingSource() {
        val binding = com.nanahoshi.audioplayer.data.db.TrackSubtitleBindingEntity(
            trackId = 7, kind = "GENERATED", offsetMs = 700, updatedAt = 1,
        )
        val fallback = com.nanahoshi.audioplayer.playback.SubtitleSourceKind.LIBRARY_FILE
        assertEquals(0L, com.nanahoshi.audioplayer.playback.resolvedOffset(null, fallback, binding))
        assertEquals(-200L, com.nanahoshi.audioplayer.playback.resolvedOffset(-200, fallback, binding))
        assertEquals(700L, com.nanahoshi.audioplayer.playback.resolvedOffset(null,
            com.nanahoshi.audioplayer.playback.SubtitleSourceKind.GENERATED, binding))
    }

    @Test fun explicitSearchOnly() {
        assertEquals("music", SearchHistoryAdmission.accept(" music ", SearchOrigin.MANUAL_SUBMIT))
        for (text in listOf("", "https://example.invalid", "example.org", "content://fixture", "Bearer value",
            "cookie: a", "token=x", "a".repeat(40), "abc?key=test", "sEsSdAtA")) {
            assertNull(SearchHistoryAdmission.accept(text, SearchOrigin.MANUAL_SUBMIT))
        }
        assertNull(SearchHistoryAdmission.accept("music", SearchOrigin.CLIPBOARD))
        assertNull(SearchHistoryAdmission.accept("music", SearchOrigin.AUTOMATIC))
    }

    @Test fun bookmarkPreservesIdentityAndExplicitPosition() {
        val row = UserBookmarkEntity(contentKey = "yt:abc", workKey = "yt:abc", positionMs = 777, note = "", createdAtMs = 1)
        val target = QueuePlayable.Remote(RemotePlayable("abc", null, null, "https://example.invalid",
            TrackSource.YOUTUBE, "", workno = "abc", fileKey = "audio"))
        assertEquals(ContentIdentity.resolve(target.item), row.identity())
        assertEquals(PlaybackIntent.PlayAtPosition(target, 777), row.playIntent(target))
        assertNull(row.copy(contentKey = "unsupported").identity())
    }
}
