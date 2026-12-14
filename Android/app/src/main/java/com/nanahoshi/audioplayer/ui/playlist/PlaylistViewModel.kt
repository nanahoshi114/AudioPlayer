package com.nanahoshi.audioplayer.ui.playlist

import com.nanahoshi.audioplayer.data.db.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.playback.PlaybackContextBuilder
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

data class SystemTabs(
    val favorites: List<SystemCollectionEntity> = emptyList(),
    val watchLater: List<SystemCollectionEntity> = emptyList(),
    val recentPlayback: List<RecentPlaybackEntity> = emptyList(),
    val bookmarks: List<UserBookmarkEntity> = emptyList(),
)

class PlaylistViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    private val assets = graph.collectionsRepository
    val systemTabs = combine(assets.favorites, assets.watchLater, assets.recentPlayback, assets.bookmarks, ::SystemTabs)
    val recentHistoryEnabled = graph.privacyPreferences.recentHistoryEnabled
    val editablePlaylists = graph.library.observePlaylists()

    private fun unavailable() = graph.show(R.string.player_error_missing_audio_address)
    fun showTargetNotFound() = graph.show(R.string.playlist_target_not_in_library)
    fun play(row: SystemCollectionEntity) = edit { assets.play(row, ::unavailable) }
    fun play(row: RecentPlaybackEntity) = edit { assets.play(row, ::unavailable) }
    fun play(row: UserBookmarkEntity) = edit { if (!graph.bookmarks.jump(row)) unavailable() }
    fun remove(row: SystemCollectionEntity) = edit { assets.remove(row) }
    fun editBookmark(id: Long, note: String) = edit {
        graph.bookmarks.edit(id, note)
        graph.show(R.string.player_bookmark_updated)
    }

    suspend fun exportAllBookmarksText(headerTitle: String? = null): String =
        graph.bookmarks.exportPlainText(graph.bookmarks.bookmarks.first(), headerTitle)

    fun deleteBookmark(id: Long) = edit { graph.bookmarks.delete(id) }
    fun clearRecentHistory() = edit { assets.clearRecentHistory() }
    suspend fun openWork(workKey: String) = assets.openWork(workKey)
    suspend fun open(row: SystemCollectionEntity) = assets.open(row)

    fun createPlaylistAndAdd(name: String, trackIds: List<Long>) = edit {
        graph.library.createPlaylistAndAdd(name, trackIds)
    }

    fun addToPlaylist(playlistId: Long, trackIds: List<Long>) = edit {
        graph.library.addToPlaylist(playlistId, trackIds)
    }

    val playlists = graph.db.playlists().observeAll()
    internal val coverFolders = graph.library.observeAllFolders().map { folders -> folders.associateBy { it.id } }
    val collectionSources = graph.biliCollections.sources.shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)
    fun collection(row: com.nanahoshi.audioplayer.data.db.BiliCollectionEntity) = graph.biliCollections.decode(row)
    fun playlist(id: Long) = graph.library.observePlaylist(id)

    fun playlistTracks(id: Long) = graph.library.observePlaylistTracks(id)

    fun create(name: String) {
        if (name.isBlank()) return
        edit { graph.library.createPlaylist(name) }
    }

    fun rename(id: Long, name: String) {
        if (name.isBlank()) return
        edit { graph.library.renamePlaylist(id, name) }
    }

    fun delete(id: Long) = edit { graph.library.deletePlaylist(id) }

    fun removeItem(playlistId: Long, itemId: Long) = edit {
        graph.library.removePlaylistItem(playlistId, itemId)
    }

    fun move(playlistId: Long, from: Int, to: Int) = edit {
        graph.library.movePlaylistItem(playlistId, from, to)
    }

    fun reorder(playlistId: Long, orderedItemIds: List<Long>) = edit {
        graph.library.reorderPlaylistItems(playlistId, orderedItemIds)
    }

    /** 在线列表的编辑限制由仓储层抛出，这里转成提示而不是崩溃。 */
    private fun edit(block: suspend () -> Unit) {
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed, block = block)
    }

    fun playReplacing(playlistId: Long) = playFrom(playlistId, 0)

    fun playFrom(playlistId: Long, index: Int) {
        val revision = graph.player.reserveSelectionRevision()
        viewModelScope.launch {
            val tracks = graph.library.playlistTracks(playlistId)
            if (tracks.isEmpty()) return@launch
            PlaybackContextBuilder.tracks(tracks, index)?.let {
                graph.player.dispatch(it, selectionRevision = revision)
            }
        }
    }

    fun playFromItem(playlistId: Long, itemId: Long) {
        val revision = graph.player.reserveSelectionRevision()
        viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) {
                graph.db.playlists().tracks(playlistId)
            }
            val index = rows.indexOfFirst { it.itemId == itemId }
            if (index < 0) return@launch
            PlaybackContextBuilder.tracks(rows.map { it.toTrack() }, index)?.let {
                graph.player.dispatch(it, selectionRevision = revision)
            }
        }
    }

    fun appendToQueue(playlistId: Long) {
        viewModelScope.launch {
            val items = graph.library.playlistTracks(playlistId).map(QueuePlayable::Saved)
            if (items.isNotEmpty()) graph.player.dispatch(PlaybackIntent.AppendToQueue(items))
        }
    }
}
