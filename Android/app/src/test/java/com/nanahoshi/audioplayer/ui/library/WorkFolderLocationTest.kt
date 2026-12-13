package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.data.HiddenEntries
import com.nanahoshi.audioplayer.data.workEntryIndex
import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.validWorkPath
import com.nanahoshi.audioplayer.data.db.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkFolderLocationTest {
    private val root = folder(1, null)
    private val a = folder(2, root.id)
    private val b = folder(3, a.id)
    private val c = folder(4, b.id)

    @Test
    fun jumpsToAnAncestorByIdEvenWhenFolderNamesMatch() {
        val deep = WorkFolderLocation(listOf(root)).enter(a).enter(b).enter(c)

        assertEquals(listOf(root, a), deep.ancestor(a.id).path)
        assertEquals(listOf(root), deep.ancestor(root.id).path)
        assertSame(deep, deep.ancestor(99))
        assertSame(deep, deep.enter(folder(5, a.id)))
    }

    @Test
    fun revisitingTheSameDirectoryAndChangingSourceCreateNewRequests() {
        val initial = WorkFolderLocation(listOf(root))
        val reopened = initial.enter(a).ancestor(root.id)
        val switched = reopened.move(listOf(root), TrackSource.DLSITE)

        assertEquals(root.id, reopened.request.folderId)
        assertNotSame(initial.request, reopened.request)
        assertEquals(TrackSource.DLSITE, switched.request.source)
        assertNotSame(reopened.request, switched.request)
        assertSame(switched.request, switched.move(listOf(root.copy(name = "新名称"))).request)
    }

    @Test
    fun removedOrMovedDirectoriesFallBackToTheNearestValidAncestor() {
        val ids = listOf(root.id, a.id, b.id, c.id)
        val remaining = listOf(root, a, c).associateBy { it.id }
        val moved = listOf(root, a, b.copy(parentId = root.id), c).associateBy { it.id }

        assertEquals(listOf(root, a), validWorkPath(ids, remaining))
        assertEquals(listOf(root, a), validWorkPath(ids, moved))
        assertTrue(validWorkPath(ids, remaining - root.id).isEmpty())
    }

    @Test
    fun aDirectoryHiddenByTheActiveSourceOrOriginalManifestIsNotAValidPath() {
        val parent = a.copy(contentSource = TrackSource.DLSITE.name, asmrWorkId = 1)
        val child = b.copy(contentSource = TrackSource.DLSITE.name, asmrWorkId = 1)
        val folders = listOf(root, parent, child).associateBy { it.id }
        val ids = listOf(root.id, parent.id, child.id)
        val originals = mapOf(root.id to setOf(parent.id), parent.id to setOf(parent.id))

        assertEquals(listOf(root, parent), validWorkPath(ids, folders, TrackSource.DLSITE, originals))
        assertEquals(listOf(root), validWorkPath(ids, folders, TrackSource.ASMR, originals))
        assertEquals(listOf(root, parent, child), validWorkPath(ids, folders, TrackSource.DLSITE))
    }

    @Test fun forwardOnlyPreservesAncestorsAndConsumesBack() {
        val start = WorkFolderLocation(listOf(root)).enter(a)
        val one = LibraryListing(listOf(b), emptyList())
        val deep = start.passThroughSingleChild(one, true)
            .passThroughSingleChild(one.copy(folders = listOf(c)), true)
        assertEquals(listOf(root, a, b, c), deep.path)
        val back = deep.ancestor(b.id)
        assertSame(back, back.passThroughSingleChild(one.copy(folders = listOf(c)), true))
        val crumb = deep.ancestor(a.id)
        assertSame(crumb, crumb.passThroughSingleChild(one, true))
        assertEquals(deep.path, crumb.enter(b).enter(c).path)
    }

    @Test fun rejectsUnloadedSiblingsFilesHiddenSubtitlesAudioCyclesAndSourceChanges() {
        val start = WorkFolderLocation(listOf(root)).move(listOf(root), TrackSource.ASMR).enter(a)
        val one = LibraryListing(listOf(b), emptyList())
        val audio = TrackEntity(6, TrackSource.ASMR, "a", null, 0, null, null, null, null, null, 0)
        val file = LibraryFileEntity(5, a.id, "f", FileKind.TEXT, "", 0, 1, "k")
        assertSame(start, start.passThroughSingleChild(one, false))
        assertSame(start, start.passThroughSingleChild(one, true, setOf(b.id)))
        for (blocked in listOf(
            one.copy(folders = emptyList()), one.copy(folders = listOf(b, c)),
            one.copy(hiddenSubtitleCount = 1), one.copy(entries = listOf(LibraryEntry.Audio(audio))),
            one.copy(entries = listOf(LibraryEntry.File(file))),
            one.copy(folders = listOf(root.copy(parentId = a.id))),
            one.copy(folders = listOf(b.copy(contentSource = "DLSITE"))),
            one.copy(folders = listOf(b.copy(parentId = root.id))),
        )) assertSame(start, start.passThroughSingleChild(blocked, true))
    }

    @Test fun defaultRebindsByKeyButRejectsMovedAmbiguousHiddenOrCrossSource() {
        val work = root.copy(asmrSourceId = "RJ000001")
        val child = a.copy(contentSource = "ASMR")
        val tree = workEntryIndex(work, listOf(child))
        val pref = WorkListeningPrefEntity(tree.workKey, defaultFolderId = a.id,
            defaultFolderKey = tree.folders.getValue(a.id).key, updatedAtMs = 1)
        val replacement = child.copy(id = 9)
        fun resolve(vararg folders: FolderEntity) = workEntryIndex(work, folders.toList())
            .defaultPath(pref, TrackSource.ASMR, HiddenEntries())
        assertEquals(listOf(work, replacement), resolve(replacement))
        assertEquals(listOf(work), resolve(child, replacement))
        assertEquals(listOf(work), resolve())
        assertEquals(listOf(work), resolve(child.copy(parentId = 8)))
        assertEquals(listOf(work), tree.defaultPath(pref, TrackSource.DLSITE, HiddenEntries()))
        assertEquals(listOf(work), tree.defaultPath(pref, null, HiddenEntries(folders = setOf(a.id))))
    }

    private fun folder(id: Long, parent: Long?) = FolderEntity(
        id = id,
        parentId = parent,
        name = "同名目录",
        position = 0,
        addedAt = 0,
    )
}
