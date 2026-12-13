package com.nanahoshi.audioplayer

import android.annotation.SuppressLint
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import kotlinx.coroutines.flow.StateFlow

// 共享页挂在根图同级节点，Navigation 2.10 无公开非异常式全栈查询 API，统一在此单点读取回退栈。
@SuppressLint("RestrictedApi")
internal fun NavController.backStackEntries(): StateFlow<List<NavBackStackEntry>> = currentBackStack

internal fun NavController.popJaDownloadVerification(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry?.id == entry.id && popBackStack()

internal object Routes {
    fun offlineHub(tab: OfflineHubTab, subtitles: Boolean = false): String = when (tab) {
        OfflineHubTab.TASKS -> if (subtitles) SubtitleTasks else Downloads
        OfflineHubTab.STORED -> Stored
        OfflineHubTab.CACHE -> CacheSettings
    }

    const val Library = "library"
    const val BiliCollection = "bilibili/collection?ref={ref}"
    fun biliCollection(ref: com.nanahoshi.audioplayer.bilibili.BiliCollection): String {
        val value = com.nanahoshi.audioplayer.bilibili.biliLibraryJson.encodeToString(com.nanahoshi.audioplayer.bilibili.BiliCollection.serializer(), ref)
        return "bilibili/collection?ref=${android.net.Uri.encode(value)}"
    }
    const val BiliCollectionPlaylist = "bilibili/collection/saved/{playlistId}"
    fun biliCollectionPlaylist(playlistId: Long) = "bilibili/collection/saved/$playlistId"
    const val BiliVideo = "library/bilibili/{folderId}?trackId={trackId}"
    fun biliVideo(id: Long, trackId: Long = -1L) =
        if (trackId > 0L) "library/bilibili/$id?trackId=$trackId" else "library/bilibili/$id"
    const val LibraryWork = "library/work/{folderId}"
    fun libraryWork(folderId: Long) = "library/work/$folderId"
    const val Playlists = "playlists"
    const val Online = "online"
    const val OnlineWork = "online/work/{sourceId}?jaPost={jaPost}"
    fun onlineWork(sourceId: String, jaPost: String? = null): String =
        "online/work/${android.net.Uri.encode(sourceId)}" +
            (jaPost?.let { "?jaPost=${android.net.Uri.encode(it)}" } ?: "")
    const val JapaneseAsmrVerification = "online/japanese-asmr/verify?url={url}&rj={rj}&queueId={queueId}&mediaKey={mediaKey}&operation={operation}&token={token}"
    fun japaneseAsmrVerification(url: String = "", rj: String? = null, queueId: Long = -1L, mediaKey: String? = null,
        operation: String = "SYNC", token: String? = null): String =
        "online/japanese-asmr/verify?url=${android.net.Uri.encode(url)}" +
            "&rj=${android.net.Uri.encode(rj.orEmpty())}&queueId=$queueId&mediaKey=${android.net.Uri.encode(mediaKey.orEmpty())}" +
            "&operation=$operation&token=${token.orEmpty()}"
    const val JaDownloadVerification = "download/ja/verify/{token}"
    fun jaDownloadVerification(token: String) = "download/ja/verify/$token"
    const val YouTubeList = "youtube/list/{listId}"
    const val Mine = "mine"
    const val Settings = "settings"
    const val AccountSettings = "settings/accounts"
    const val ModelSettings = "settings/models"
    const val CacheSettings = "settings/cache"
    const val Appearance = "settings/appearance"
    const val About = "settings/about"
    const val Purchases = "purchases"
    const val NowPlaying = "now"
    const val Downloads = "downloads"
    const val SubtitleTasks = "downloads/subtitles"
    const val Stored = "stored"
    const val Preview = "preview/{fileId}"
    fun preview(fileId: Long) = "preview/$fileId"
    const val RemotePreview = "preview/remote"
    const val Favorites = "favorites?folderId={folderId}"
    fun favorites(folderId: Long?) = "favorites?folderId=${folderId ?: -1L}"
    const val Playlist = "playlist/{id}"
    fun playlist(id: Long) = "playlist/$id"
}

internal object TabGraphs {
    const val Library = "tab/library"
    const val Playlists = "tab/playlists"
    const val Online = "tab/online"
    const val Mine = "tab/mine"

    val all = setOf(Library, Playlists, Online, Mine)
}

internal fun activeTabGraph(backStackRoutes: List<String?>): String? =
    backStackRoutes.lastOrNull { it in TabGraphs.all }

internal fun isTab(route: String?) = route == Routes.Library || route == Routes.Playlists ||
    route == Routes.Online || route == Routes.Mine

internal fun showBottomDock(route: String?) = showBottomNavBar(route)

internal fun showMiniPlayer(route: String?) = showBottomNavBar(route) || when (route) {
    Routes.Stored, Routes.Downloads, Routes.SubtitleTasks, Routes.Favorites, Routes.Purchases, Routes.YouTubeList -> true
    else -> false
}

internal fun showBottomNavBar(route: String?) = isTab(route) ||
    route == Routes.OnlineWork || route == Routes.LibraryWork || route == Routes.BiliVideo ||
    route == Routes.Playlist || route == Routes.BiliCollection || route == Routes.BiliCollectionPlaylist

internal fun isEdgeToEdgeTopRoute(route: String?) =
    route == Routes.LibraryWork || route == Routes.OnlineWork || route == Routes.BiliVideo ||
        route == Routes.BiliCollection || route == Routes.BiliCollectionPlaylist || route == Routes.NowPlaying

internal fun returnsToLibraryOnBack(route: String?) = isTab(route) && route != Routes.Library

internal enum class TabNavigationAction { Stay, PopToRoot, Switch }

internal fun tabNavigationAction(
    activeGraph: String?,
    currentRoute: String?,
    targetGraph: String,
    targetRootRoute: String,
): TabNavigationAction = when {
    currentRoute == targetRootRoute -> TabNavigationAction.Stay
    activeGraph == targetGraph -> TabNavigationAction.PopToRoot
    else -> TabNavigationAction.Switch
}

internal fun isSameLibraryWork(route: String?, previousFolderId: Long?, targetFolderId: Long): Boolean =
    route == Routes.LibraryWork && previousFolderId == targetFolderId

internal fun NavController.navigateTab(targetGraph: String, targetRootRoute: String) {
    val activeGraph = activeTabGraph(backStackEntries().value.map { it.destination.route })
    when (tabNavigationAction(activeGraph, currentDestination?.route, targetGraph, targetRootRoute)) {
        TabNavigationAction.Stay -> Unit
        TabNavigationAction.PopToRoot -> popBackStack(targetRootRoute, inclusive = false)
        TabNavigationAction.Switch -> navigate(targetGraph) {
            // Keep the save-state anchor separate from every tab graph.
            popUpTo(graph.id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

internal enum class OfflineHubTab { TASKS, STORED, CACHE }

internal data class OfflineHubEntry(val tab: OfflineHubTab, val initialSubtitles: Boolean = false)

internal fun offlineHubEntry(route: String?): OfflineHubEntry? = when (route) {
    Routes.Downloads -> OfflineHubEntry(OfflineHubTab.TASKS)
    Routes.SubtitleTasks -> OfflineHubEntry(OfflineHubTab.TASKS, true)
    Routes.Stored -> OfflineHubEntry(OfflineHubTab.STORED)
    Routes.CacheSettings -> OfflineHubEntry(OfflineHubTab.CACHE)
    else -> null
}
