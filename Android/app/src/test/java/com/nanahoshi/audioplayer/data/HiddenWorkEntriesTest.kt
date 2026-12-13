package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.*
import org.junit.Assert.*
import org.junit.Test

class HiddenWorkEntriesTest {
    private val root = FolderEntity(1, null, "root", 0, asmrSourceId = "RJ000123")
    private val folder = FolderEntity(2, 1, "A/B", 0, contentSource = "ASMR")
    private val child = folder.copy(id = 3, parentId = 2, name = "Case")
    private val track = TrackEntity(4, TrackSource.ASMR, "a", null, 0, null, null, null, null, null, 0, 3)
    private val identity = ContentIdentity("asmr:RJ000123:key:a", "rj:RJ000123", TrackSource.ASMR)
    private val tree = workEntryIndex(root, listOf(folder, child), listOf(track), mapOf(4L to identity))
    private val hide = HiddenWorkEntryEntity(tree.workKey, "FOLDER", tree.key(WorkEntryKind.FOLDER, 2)!!, 0)

    @Test fun hidesSubtreeAndMatchesAfterReimport() {
        val hidden = tree.hidden(listOf(hide))
        assertEquals(setOf(2L, 3L), hidden.folders)
        assertEquals(setOf(4L), hidden.tracks)
        assertEquals(setOf(identity.contentKey), hidden.contentKeys)
        val replacement = workEntryIndex(root.copy(id = 9), listOf(folder.copy(id = 10, parentId = 9)))
        assertEquals(setOf(10L), replacement.hidden(listOf(hide)).folders)
        assertEquals(HiddenEntries(), tree.hidden(emptyList()))
        assertEquals(HiddenEntries(), tree.hidden(listOf(hide.copy(workKey = "rj:RJ123"))))
    }

    @Test fun ambiguousKeysAreNeverApplied() {
        val duplicate = workEntryIndex(root, listOf(folder, folder.copy(id = 6), child),
            listOf(track, track.copy(id = 7)), mapOf(4L to identity, 7L to identity))
        val audio = hide.copy(targetKind = "TRACK", targetKey = identity.contentKey)
        assertEquals(setOf(4L), tree.hidden(listOf(audio)).tracks)
        assertNull(duplicate.key(WorkEntryKind.FOLDER, 2))
        assertNull(duplicate.key(WorkEntryKind.TRACK, 4))
        assertEquals(HiddenEntries(), duplicate.hidden(listOf(hide, audio)))
    }

    @Test fun pathSourceAndCaseAreSignificant() {
        for (other in listOf(folder.copy(name = "a/b"), folder.copy(contentSource = "DLSITE"),
            folder.copy(name = "A"))) {
            assertEquals(HiddenEntries(), workEntryIndex(root, listOf(other, child.copy(name = "B"))).hidden(listOf(hide)))
        }
    }

    @Test fun inheritedHideCannotBeRemovedAndOnlyExplicitClickBypassesIt() {
        val hidden = tree.hidden(listOf(hide))
        assertEquals(setOf(2L), hidden.directlyHiddenFolderIds)
        assertEquals(setOf(3L), hidden.inheritedHiddenFolderIds)
        assertEquals(setOf(4L), hidden.inheritedHiddenTrackIds)
        assertFalse(hidden.directlyHidden(WorkEntryKind.TRACK, 4))
        assertEquals(2L, hidden.hiddenAncestor(WorkEntryKind.TRACK, 4))
        assertEquals(2L, hidden.hiddenAncestor(WorkEntryKind.FOLDER, 3))
        val both = tree.hidden(listOf(hide, hide.copy(targetKind = "TRACK", targetKey = identity.contentKey)))
        assertEquals(setOf(4L), both.directlyHiddenTrackIds)
        val siblings = listOf(track, track.copy(id = 5))
        val builder = com.nanahoshi.audioplayer.playback.PlaybackContextBuilder
        val excluded = HiddenEntries(tracks = setOf(4L, 5L))
        assertNull(builder.tracks(siblings, 0, hiddenTrackIds = excluded.excludedForClick(4, false)))
        val context = builder.tracks(siblings, 0, hiddenTrackIds = excluded.excludedForClick(4, true))
        assertEquals(1, context?.items?.size)
    }

    @Test fun workQueueFiltersBeforeSelectingAndNeverSeeksToStaleHint() = kotlinx.coroutines.runBlocking {
        val tracks = (4L..7).map { track.copy(id = it) }
        val ids = tracks.associate { it.id to identity.copy(contentKey = "key:${it.id}") }
        val hidden = tree.hidden(listOf(hide))
        suspend fun context(hint: String?) = requireNotNull(workContext(
            tracks, ids, identity.workKey, hidden, hint, 18_000L,
        ) { row, _ ->
            assertNotEquals(4L, row.id)
            if (row.id == 6L) null else com.nanahoshi.audioplayer.playback.QueuePlayable.Saved(row)
        })
        val chosen = context("key:7")
        assertEquals(2, chosen.items.size)
        assertEquals(1, chosen.startIndex)
        assertEquals(18_000L, chosen.explicitPositionMs)
        for (stale in listOf(null, "key:4", "key:6", "missing")) {
            val fallback = context(stale)
            assertEquals(0, fallback.startIndex)
            assertNull(fallback.explicitPositionMs)
        }
    }

    @Test fun preferenceMigrationRejectsForeignTrackAndIsolatesSharedLocalNamespace() {
        val local = ContentIdentity("local:/shared/a", "local:/shared", TrackSource.LOCAL)
        val before = workEntryIndex(root.copy(asmrSourceId = null), listOf(folder, child), listOf(track), mapOf(4L to local))
        val incoming = WorkListeningPrefEntity(local.workKey, local.contentKey, child.id, 999,
            playbackSpeed = 1.75f, updatedAtMs = 10)
        val current = WorkListeningPrefEntity(tree.workKey, playbackSpeed = 1.25f, updatedAtMs = 1)
        assertNull(mergeAdoptedPrefs(tree.workKey, listOf(incoming), current, before, tree, setOf(local.workKey)))
        val invalid = requireNotNull(mergeAdoptedPrefs(tree.workKey, listOf(incoming), current, before, tree, emptySet()))
        assertNull(invalid.lastTrackId)
        assertNull(invalid.lastContentKey)
        val valid = requireNotNull(mergeAdoptedPrefs(tree.workKey, listOf(incoming.copy(lastTrackId = 4)),
            current, before, tree, setOf(local.workKey)))
        assertEquals(identity.contentKey, valid.lastContentKey)
        assertEquals(1.25f, valid.playbackSpeed)
    }

    @Test fun explicitSubmissionStillRejectsClipboardCandidates() {
        for (value in listOf("RJ01234567", "BV1abcdefghj", "123456", "01234567", "12345678")) {
            assertNull(SearchHistoryAdmission.accept(value, SearchOrigin.MANUAL_SUBMIT))
        }
        assertEquals("ambient", SearchHistoryAdmission.accept("ambient", SearchOrigin.MANUAL_SUBMIT))
    }
}
