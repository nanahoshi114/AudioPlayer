package com.nanahoshi.audioplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigationTest {
    @Test fun secondaryPlaybackRoutesKeepOnlyMiniPlayer() {
        listOf(Routes.Stored, Routes.Downloads, Routes.SubtitleTasks, Routes.Favorites, Routes.Purchases, Routes.YouTubeList).forEach {
            assertTrue(showMiniPlayer(it))
            assertFalse(showBottomNavBar(it))
            assertFalse(showBottomDock(it))
        }
        assertTrue(showMiniPlayer(Routes.Library))
        assertFalse(showMiniPlayer(Routes.NowPlaying))
        assertFalse(showMiniPlayer(null))
    }

    @Test
    fun sharedPagesKeepTheTabFoundOnTheBackStack() {
        val routesByTab = mapOf(
            TabGraphs.Library to listOf(Routes.Library, Routes.NowPlaying, Routes.BiliCollection),
            TabGraphs.Playlists to listOf(Routes.Playlists, Routes.Playlist),
            TabGraphs.Online to listOf(Routes.Online, Routes.BiliCollection),
            TabGraphs.Mine to listOf(Routes.Mine, Routes.Purchases, Routes.OnlineWork, Routes.Settings, Routes.Stored),
        )
        routesByTab.forEach { (tab, pages) ->
            assertEquals(tab, activeTabGraph(listOf(null, tab) + pages))
        }
        assertEquals(
            TabGraphs.Online,
            activeTabGraph(listOf(null, TabGraphs.Library, Routes.Library, TabGraphs.Online, Routes.Online, Routes.OnlineWork)),
        )
        assertNull(activeTabGraph(emptyList()))
        assertNull(activeTabGraph(listOf(null, Routes.LibraryWork)))
        assertNull(activeTabGraph(listOf(null, "tab/settings", Routes.Settings)))
    }

    @Test
    fun selectingATabEitherStaysPopsToItsRootOrSwitchesStacks() {
        assertEquals(
            TabNavigationAction.Stay,
            tabNavigationAction(TabGraphs.Online, Routes.Online, TabGraphs.Online, Routes.Online),
        )
        assertEquals(
            TabNavigationAction.PopToRoot,
            tabNavigationAction(TabGraphs.Online, Routes.BiliCollection, TabGraphs.Online, Routes.Online),
        )
        assertEquals(
            TabNavigationAction.PopToRoot,
            tabNavigationAction(TabGraphs.Playlists, Routes.Playlist, TabGraphs.Playlists, Routes.Playlists),
        )
        assertEquals(
            TabNavigationAction.PopToRoot,
            tabNavigationAction(TabGraphs.Library, Routes.BiliCollection, TabGraphs.Library, Routes.Library),
        )
        assertEquals(
            TabNavigationAction.Switch,
            tabNavigationAction(TabGraphs.Online, Routes.BiliCollection, TabGraphs.Library, Routes.Library),
        )
    }

    @Test
    fun dockIncludesPlaylistAndCollectionAndExcludesStandalonePages() {
        val navAndMiniVisible = listOf(
            Routes.Library, Routes.Playlists, Routes.Online, Routes.Mine,
            Routes.OnlineWork, Routes.LibraryWork, Routes.BiliVideo, Routes.Playlist,
            Routes.BiliCollection, Routes.BiliCollectionPlaylist,
        )
        val miniOnlyVisible = listOf(
            Routes.Downloads, Routes.SubtitleTasks, Routes.Stored, Routes.YouTubeList, Routes.Favorites,
            Routes.Purchases,
        )
        val bothHidden = listOf(
            Routes.Settings, Routes.AccountSettings, Routes.ModelSettings, Routes.CacheSettings, Routes.Appearance, Routes.About,
            Routes.Preview, Routes.RemotePreview, Routes.JapaneseAsmrVerification, Routes.JaDownloadVerification,
            Routes.NowPlaying, null,
        )
        navAndMiniVisible.forEach {
            assertTrue(it, showBottomNavBar(it))
            assertTrue(it, showMiniPlayer(it))
            assertTrue(it, showBottomDock(it))
        }
        miniOnlyVisible.forEach {
            assertFalse(it, showBottomNavBar(it))
            assertTrue(it, showMiniPlayer(it))
            assertFalse(it, showBottomDock(it))
        }
        bothHidden.forEach {
            assertFalse(it.orEmpty(), showBottomNavBar(it))
            assertFalse(it.orEmpty(), showMiniPlayer(it))
            assertFalse(it.orEmpty(), showBottomDock(it))
        }
    }

    @Test
    fun systemBackSwitchesToLibraryOnlyFromOtherTabRoots() {
        listOf(Routes.Playlists, Routes.Online, Routes.Mine).forEach {
            assertTrue(it, returnsToLibraryOnBack(it))
        }
        val otherRoutes = listOf(
            Routes.Library, Routes.LibraryWork, Routes.Playlist, Routes.BiliCollection, Routes.OnlineWork,
            Routes.NowPlaying, Routes.Downloads, Routes.Settings, Routes.AccountSettings, null,
        )
        otherRoutes.forEach { assertFalse(it, returnsToLibraryOnBack(it)) }
    }

    @Test
    fun openLibraryWorkReturnsToPreviousEntryOnlyForTheSameFolder() {
        assertTrue(isSameLibraryWork(Routes.LibraryWork, 42L, 42L))
        assertFalse(isSameLibraryWork(Routes.LibraryWork, 43L, 42L))
        assertFalse(isSameLibraryWork(Routes.BiliVideo, 42L, 42L))
        assertFalse(isSameLibraryWork(null, null, 42L))
        assertEquals("library/work/42", Routes.libraryWork(42L))
        assertEquals("library/bilibili/9", Routes.biliVideo(9L))
        assertEquals("library/bilibili/9?trackId=77", Routes.biliVideo(9L, 77L))
    }

    @Test
    fun onlineWorkReplacementGuardsAgainstStaleEntryAndKeepsBackStackFlat() {
        data class FakeEntry(val entryId: String, val destinationId: Int, val workId: String)

        val onlineWorkDestinationId = 700
        var nextEntryNum = 1
        val stack = mutableListOf(
            FakeEntry("list-1", 100, "list"),
            FakeEntry("work-${nextEntryNum++}", onlineWorkDestinationId, "RJ01626280"),
        )

        // 过期 entryId 或空白目标编号不会重复触发跳转
        assertNull(resolveOnlineWorkSwitch("work-1", "stale-entry", onlineWorkDestinationId, "RJ01701070"))
        assertNull(resolveOnlineWorkSwitch("work-1", "work-1", onlineWorkDestinationId, "   "))

        fun switchTo(targetId: String) {
            val current = stack.last()
            val spec = resolveOnlineWorkSwitch(current.entryId, current.entryId, current.destinationId, targetId)!!
            assertTrue(spec.inclusive)
            assertTrue(spec.launchSingleTop)
            assertEquals(onlineWorkDestinationId, spec.popUpToDestinationId)
            val idx = stack.indexOfLast { it.destinationId == spec.popUpToDestinationId }
            stack.subList(idx, stack.size).clear()
            stack.add(FakeEntry("work-${nextEntryNum++}", onlineWorkDestinationId, spec.targetId))
        }

        // list -> A -> B -> A -> Back
        val entryA1 = stack.last().entryId
        switchTo("RJ01701070")
        assertEquals(listOf("list", "RJ01701070"), stack.map { it.workId })
        val entryB = stack.last().entryId
        assertFalse(entryB == entryA1)

        switchTo("RJ01626280")
        assertEquals(listOf("list", "RJ01626280"), stack.map { it.workId })
        val entryA2 = stack.last().entryId
        assertFalse(entryA2 == entryA1)
        assertFalse(entryA2 == entryB)

        // 一次 Back 直接回到列表
        stack.removeAt(stack.lastIndex)
        assertEquals(listOf("list"), stack.map { it.workId })
    }
}
