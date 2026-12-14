package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.FolderEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubtitleVisibilityTest {
    @Test fun cachesPerRootButRechecksVisibilityForNewTap() = runBlocking {
        val work = FolderEntity(1, name = "work", position = 0, asmrSourceId = "RJ01234567")
        val child = FolderEntity(2, parentId = 1, name = "disc", position = 0)
        val video = FolderEntity(3, name = "video", position = 0, biliBvid = "BV1")
        val folders = listOf(work, child, video).associateBy { it.id }
        val calls = mutableListOf<Long>()
        var hidden = setOf(4L)
        fun snapshot() = SubtitleVisibility { root ->
            calls += root
            if (root == 1L) hidden else setOf(6L)
        }
        val search = snapshot()
        assertFalse(search.allows(4, folders.lineage(2)))
        assertTrue(search.allows(5, folders.lineage(1)))
        assertFalse(search.allows(6, folders.lineage(3)))
        assertTrue(search.allows(7, folders.lineage(null)))
        assertEquals(listOf(1L, 3L), calls)
        hidden = setOf(5L)
        assertFalse(snapshot().allows(5, folders.lineage(2)))
        assertEquals(listOf(1L, 3L, 1L), calls)
    }
}
