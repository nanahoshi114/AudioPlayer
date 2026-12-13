package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.*
import org.junit.Assert.*
import org.junit.Test

class MixedSelectionScopeTest {
    private val root = FolderEntity(1, null, "work", 0, asmrSourceId = "RJ000001")
    private val folders = listOf(root, FolderEntity(2, 1, "sub", 0), FolderEntity(3, null, "empty", 0))
    private val audio = TrackEntity(4, TrackSource.ASMR, "a", null, 0, null, null, null, null, null, 0, 2)
    private val local = audio.copy(id = 5, source = TrackSource.LOCAL, folderId = null)

    @Test fun deduplicatesOverlappingRootsAndKeepsStandaloneTrack() {
        val plan = librarySelectionPlan(folders, listOf(audio, audio, local, local.copy(id = 6)),
            setOf(1, 2, 3), setOf(4, 5), null, 1)
        assertTrue(plan.includeAudioActions)
        assertEquals(listOf(audio, local), plan.tracks)
        assertEquals(listOf(audio), plan.downloadable)
        assertEquals(2, plan.skipped)
    }

    @Test fun sourceIsolationAndMissingIds() {
        val plan = librarySelectionPlan(folders, listOf(audio, local), setOf(1, 9), setOf(5, 8), TrackSource.ASMR)
        assertEquals(listOf(audio), plan.tracks)
        assertEquals(3, plan.skipped)
    }

    @Test fun hiddenDescendantsAreCountedOnceAcrossSelections() {
        val second = audio.copy(id = 6)
        val plan = librarySelectionPlan(folders, listOf(audio, audio, second), setOf(1, 2),
            setOf(4), null, hiddenTrackIds = setOf(4))
        assertEquals(listOf(second), plan.tracks)
        assertEquals(plan.tracks, plan.downloadable)
        assertEquals(1, plan.hiddenSkipped)
        assertEquals(1, plan.skipped)
        assertFalse(librarySelectionPlan(folders, listOf(audio), setOf(1), emptySet(),
            null, hiddenTrackIds = setOf(4)).includeAudioActions)
    }

    @Test fun typedInlineRoutesDistinguishPartsAndWorkFolders() {
        val video = root.copy(asmrSourceId = null, biliBvid = "BVfixture")
        val part = audio.copy(source = TrackSource.BILIBILI, bvid = video.biliBvid, folderId = 1)
        assertEquals(InlineHitDestination.BiliVideo(1, 4), InlineTrackHit(part, 1).destination(video))
        assertNull(InlineTrackHit(part.copy(bvid = "other"), 1).destination(video))
        for (source in listOf(TrackSource.ASMR, TrackSource.DLSITE, TrackSource.JAPANESE_ASMR)) {
            assertEquals(InlineHitDestination.Work(1, 2, source, 4),
                InlineTrackHit(audio.copy(source = source), 1).destination(root))
        }
    }

    @Test fun favoriteProgressNeverInfersTotalFromSavedParts() {
        val partial = FavoriteVideoStats(2, 0, 0)
        assertEquals(2, partial.importedParts)
        assertTrue(partial.unknownTotal)
        assertFalse(partial.fullyImported)
        assertTrue(partial.copy(totalParts = 1).unknownTotal)
        assertTrue(partial.copy(totalParts = 2).fullyImported)
        assertFalse(partial.copy(totalParts = 3).fullyImported)
    }
}
