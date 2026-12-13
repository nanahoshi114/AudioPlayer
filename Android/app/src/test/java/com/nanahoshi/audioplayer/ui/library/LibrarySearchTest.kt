package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkIds
import com.nanahoshi.audioplayer.data.db.FileKind
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {
    @Test fun groupedSearchNeverCallsMetadataClient() {
        class CountingClient {
            var calls = 0
            fun facts(folder: FolderEntity) { assertNull(folder.workMeta); calls++ }
        }
        val client = CountingClient()
        val listing = search("audio", listOf(root, chapter), listOf(track(3, chapter.id, "audio")))
        assertTrue(listing.workHits.containsKey(root.id))
        val key = libraryListKey(null, LibrarySourceFilter.ALL, "audio")
        LoadedLibraryListing(key, listing).prefetchMissingMeta(client::facts)
        assertEquals(0, client.calls)
        LoadedLibraryListing(key.copy(isSearching = false), listing).prefetchMissingMeta(client::facts)
        assertEquals(1, client.calls)
    }

    @Test fun groupedHitsPreviewThreeWithDirectLocation() {
        val rows = (1L..5).map { track(it, chapter.id, "audio$it") }
        val result = search("audio", listOf(root, chapter), rows + track(6, chapter.id, "other"))
        val hit = result.workHits.getValue(root.id)
        assertEquals(5, hit.totalCount)
        assertEquals(hit.matches.take(3), hit.tracks(false))
        assertEquals(3, hit.preview.size)
        assertEquals(rows.toSet(), hit.tracks(true).map { it.track }.toSet())
        assertTrue(hit.matches.all { it.folderId == chapter.id && it.workFolderId == root.id })
        assertTrue(applySearchSourceFilter(result, LibrarySourceFilter.LOCAL).workHits.isEmpty())
        assertNull(onlineLookupSuggestion("audio", null))
    }

    private val root = FolderEntity(
        id = 1L,
        parentId = null,
        name = "RJ01179806 作品一",
        position = 0,
        asmrWorkId = 1179806L,
        asmrSourceId = "RJ01179806",
    )
    private val chapter = FolderEntity(
        id = 2L,
        parentId = 1L,
        name = "第一章",
        position = 0,
        asmrWorkId = 1179806L,
        contentSource = "ASMR",
    )

    private fun track(id: Long, folderId: Long?, title: String, source: TrackSource = TrackSource.ASMR) =
        TrackEntity(
            id = id,
            source = source,
            title = title,
            artist = null,
            durationMs = 0,
            coverUri = null,
            localUri = null,
            bvid = null,
            cid = null,
            page = null,
            addedAt = 0,
            folderId = folderId,
        )

    private fun search(query: String, folders: List<FolderEntity>, tracks: List<TrackEntity> = emptyList()) =
        searchListing(
            query = query,
            sort = LibrarySort.NAME,
            folders = folders,
            tracks = tracks,
            files = emptyList(),
        )

    @Test
    fun matchingAChildTrackShowsTheWorkOnce() {
        val result = search(
            "第二首",
            listOf(root, chapter),
            listOf(track(10, 1L, "第一首"), track(11, 2L, "第二首")),
        )
        assertEquals(listOf(root.id), result.folders.map { it.id })
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun matchingAChildFolderShowsTheWorkOnce() {
        val result = search("第一章", listOf(root, chapter))
        assertEquals(listOf(root.id), result.folders.map { it.id })
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun matchingSeveralThingsStillShowsTheWorkOnce() {
        val result = search(
            "一",
            listOf(root, chapter),
            listOf(track(10, 1L, "第一首"), track(11, 2L, "第二首")),
        )
        assertEquals(listOf(root.id), result.folders.map { it.id })
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun rjNumberStillMatchesTheWork() {
        val result = search("1179806", listOf(root, chapter))
        assertEquals(listOf(root.id), result.folders.map { it.id })
    }

    @Test
    fun onlineLookupPreservesZerosAndAcceptsOnlyRj() {
        assertEquals("RJ01234567", WorkIds.onlineLookupCode(" 01234567 "))
        assertEquals("RJ001234", WorkIds.onlineLookupCode("rj001234"))
        assertEquals("RJ1234567", WorkIds.onlineLookupCode("1234567"))
        assertNull(WorkIds.onlineLookupCode("vj123456"))
        assertNull(WorkIds.onlineLookupCode("BJ001234"))
    }

    @Test
    fun onlineLookupRejectsShortLongAndEmbeddedCodes() {
        for (query in listOf("", "01", "2024", "12345", "RJ123", "123456789", "RJ 123456", "xRJ123456", "123456x")) {
            assertNull(query, WorkIds.onlineLookupCode(query))
        }
    }

    @Test
    fun onlyRootSearchSuggestsAnOnlineLookup() {
        assertEquals("RJ01234567", onlineLookupSuggestion("RJ01234567", null))
        assertNull(onlineLookupSuggestion("RJ01234567", chapter.id))
        assertNull(onlineLookupSuggestion("2024", null))
    }

    @Test
    fun localNumberMatchingDoesNotDependOnFolderNameOrOnlineLengthLimits() {
        val renamed = root.copy(name = "renamed", asmrSourceId = "RJ00002024")
        for (query in listOf("2024", "00002024", "rj00002024")) {
            assertEquals(listOf(renamed), search(query, listOf(renamed)).folders)
        }
        assertTrue(search("VJ00002024", listOf(renamed)).folders.isEmpty())
    }

    @Test
    fun fileInsideAWorkDoesNotBecomeItsOwnRow() {
        val files = listOf(
            LibraryFileEntity(
                id = 20L,
                folderId = 2L,
                name = "插图.png",
                kind = FileKind.IMAGE,
                remoteUrl = "https://example.com/插图.png",
                addedAt = 0,
                asmrWorkId = 1179806L,
                fileHash = "asmr:插图.png",
            ),
        )
        val result = searchListing(
            query = "插图",
            sort = LibrarySort.NAME,
            folders = listOf(root, chapter),
            tracks = emptyList(),
            files = files,
        )
        assertEquals(listOf(root.id), result.folders.map { it.id })
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun localTrackOutsideAWorkStaysAnEntry() {
        val local = FolderEntity(id = 3L, parentId = null, name = "本地音乐", position = 1)
        val result = search(
            "本地歌",
            listOf(root, chapter, local),
            listOf(track(12, 3L, "本地歌", TrackSource.LOCAL)),
        )
        assertTrue(result.folders.isEmpty())
        assertEquals(1, result.entries.size)
        assertEquals("本地歌", result.entries.single().name)
    }
    @Test fun scopedSearchOnlyIncludesDescendantsAndNeverTheAnchor() {
        val parent = FolderEntity(id = 30, name = "match parent", position = 0)
        val anchor = FolderEntity(id = 31, parentId = 30, name = "match anchor", position = 0)
        val child = FolderEntity(id = 32, parentId = 31, name = "match child", position = 0)
        val sibling = FolderEntity(id = 33, parentId = 30, name = "match sibling", position = 0)
        val result = searchListing("match", LibrarySort.NAME, listOf(parent, anchor, child, sibling),
            listOf(track(40, 31, "match here"), track(41, 32, "match nested"), track(42, 33, "match elsewhere"),
                track(43, null, "match root")), emptyList(), scopeFolderId = 31)
        assertEquals(listOf(32L), result.folders.map { it.id })
        assertEquals(setOf(40L, 41L), result.entries.filterIsInstance<LibraryEntry.Audio>().map { it.track.id }.toSet())
    }

    @Test fun groupedBiliPartsCollapseWithinTheScopeButNeverToAnOutsideAncestor() {
        val anchor = FolderEntity(id = 30, name = "local", position = 0)
        val group = FolderEntity(id = 31, parentId = 30, name = "video", position = 0, biliBvid = "BV1234567890")
        val deep = FolderEntity(id = 32, parentId = 31, name = "deep", position = 0)
        val tracks = listOf(track(40, 31, "match", TrackSource.BILIBILI), track(41, 32, "match", TrackSource.BILIBILI))
        val result = searchListing("match", LibrarySort.NAME, listOf(anchor, group, deep), tracks, emptyList(), scopeFolderId = 30)
        assertEquals(listOf(group.id), result.folders.map { it.id })
        assertTrue(result.entries.isEmpty())
        val inside = searchListing("match", LibrarySort.NAME, listOf(anchor, group, deep), tracks, emptyList(), scopeFolderId = 32)
        assertTrue(inside.folders.isEmpty())
        assertEquals(listOf(41L), inside.entries.filterIsInstance<LibraryEntry.Audio>().map { it.track.id })
    }

    @Test fun groupedBiliCanBeFoundByItsBvNumber() {
        val group = FolderEntity(id = 30, name = "video", position = 0, biliBvid = "BV1234567890")
        assertEquals(listOf(30L), search("BV1234567890", listOf(group)).folders.map { it.id })
    }

    @Test
    fun sourceFiltersUseWorkRootsAndDirectResultsAfterSearch() {
        val dlsite = root.copy(id = 3, name = "DLsite work", asmrSourceId = "RJ01179807")
        val japaneseAsmr = root.copy(id = 4, name = "Japanese ASMR work", asmrSourceId = "RJ01179808")
        val local = FolderEntity(id = 5, name = "match local folder", position = 0)
        val bili = FolderEntity(id = 6, name = "Grouped video", position = 0, biliBvid = "BV1234567890")
        val localFile = LibraryFileEntity(
            id = 20,
            folderId = local.id,
            name = "match cover.png",
            kind = FileKind.IMAGE,
            remoteUrl = "",
            addedAt = 0,
            asmrWorkId = 0,
            fileHash = "local:cover",
        )
        val localTrack = track(30, local.id, "match local track", TrackSource.LOCAL)
        val biliTrack = track(31, null, "match standalone video", TrackSource.BILIBILI)
        val youtubeTrack = track(32, null, "match YouTube video", TrackSource.YOUTUBE)
        val found = searchListing(
            query = "match",
            sort = LibrarySort.NAME,
            folders = listOf(root, chapter, dlsite, japaneseAsmr, local, bili),
            tracks = listOf(
                localTrack, biliTrack, youtubeTrack,
                track(33, chapter.id, "match asmr.one track"),
                track(34, dlsite.id, "match DLsite track", TrackSource.DLSITE),
                track(35, japaneseAsmr.id, "match Japanese ASMR track", TrackSource.JAPANESE_ASMR),
                track(36, bili.id, "match part 1", TrackSource.BILIBILI),
                track(37, bili.id, "match part 2", TrackSource.BILIBILI),
            ),
            files = listOf(localFile),
        )

        fun hit(work: FolderEntity, vararg tracks: TrackEntity) =
            work.id to WorkSearchHit(work, tracks.map { InlineTrackHit(it, work.id) })
        val asmrHits = mapOf(
            hit(root, track(33, chapter.id, "match asmr.one track")),
            hit(dlsite, track(34, dlsite.id, "match DLsite track", TrackSource.DLSITE)),
            hit(japaneseAsmr, track(35, japaneseAsmr.id, "match Japanese ASMR track", TrackSource.JAPANESE_ASMR)),
        )
        val biliHits = mapOf(hit(bili,
            track(36, bili.id, "match part 1", TrackSource.BILIBILI),
            track(37, bili.id, "match part 2", TrackSource.BILIBILI),
        ))
        assertEquals(
            LibraryListing(
                listOf(dlsite, bili, japaneseAsmr, local, root),
                listOf(LibraryEntry.File(localFile), LibraryEntry.Audio(localTrack),
                    LibraryEntry.Audio(biliTrack), LibraryEntry.Audio(youtubeTrack)),
                browsing = false, workHits = asmrHits + biliHits,
            ),
            applySearchSourceFilter(found, LibrarySourceFilter.ALL),
        )
        assertEquals(
            LibraryListing(listOf(dlsite, japaneseAsmr, root), emptyList(), browsing = false, workHits = asmrHits),
            applySearchSourceFilter(found, LibrarySourceFilter.ASMR),
        )
        assertEquals(
            LibraryListing(listOf(bili), listOf(LibraryEntry.Audio(biliTrack)), browsing = false, workHits = biliHits),
            applySearchSourceFilter(found, LibrarySourceFilter.BILIBILI),
        )
        assertEquals(
            LibraryListing(emptyList(), listOf(LibraryEntry.Audio(youtubeTrack)), browsing = false),
            applySearchSourceFilter(found, LibrarySourceFilter.YOUTUBE),
        )
        assertEquals(
            LibraryListing(listOf(local), listOf(LibraryEntry.File(localFile), LibraryEntry.Audio(localTrack)), browsing = false),
            applySearchSourceFilter(found, LibrarySourceFilter.LOCAL),
        )
    }

    @Test
    fun folderSearchIgnoresRootFilterAndKeepsItsOwnScrollKey() {
        val folder = FolderEntity(id = 40, name = "folder", position = 0)
        val video = track(41, folder.id, "match video", TrackSource.BILIBILI)
        val key = libraryListKey(folder.id, LibrarySourceFilter.LOCAL, "match")
        val found = searchListing("match", LibrarySort.NAME, listOf(folder), listOf(video), emptyList(), key.folderId)

        assertEquals(LibrarySourceFilter.ALL, key.filter)
        assertEquals(listOf(LibraryEntry.Audio(video)), applySearchSourceFilter(found, key.filter).entries)
        assertEquals(key, libraryListKey(folder.id, LibrarySourceFilter.ASMR, "match"))
        assertNotEquals(key, libraryListKey(folder.id, LibrarySourceFilter.LOCAL, " "))
        assertNotEquals(key, libraryListKey(42, LibrarySourceFilter.LOCAL, "match"))
        assertNotEquals(key, libraryListKey(null, LibrarySourceFilter.LOCAL, "match"))
        assertNotEquals(
            libraryListKey(null, LibrarySourceFilter.LOCAL, "match"),
            libraryListKey(null, LibrarySourceFilter.ASMR, "match"),
        )
    }

    @Test
    fun workAlwaysSortsByName() {
        assertEquals(LibrarySort.NAME, effectiveLibrarySort(LibrarySort.ADDED, 7L))
        assertEquals(LibrarySort.NAME, effectiveLibrarySort(LibrarySort.NAME, 7L))
    }

    @Test
    fun libraryKeepsGlobalSort() {
        assertEquals(LibrarySort.ADDED, effectiveLibrarySort(LibrarySort.ADDED, null))
        assertEquals(LibrarySort.NAME, effectiveLibrarySort(LibrarySort.NAME, null))
    }
}
