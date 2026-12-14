package com.nanahoshi.audioplayer.data

import androidx.room.withTransaction
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.PlaylistEntity
import com.nanahoshi.audioplayer.data.db.PlaylistItemEntity
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.playback.queueRow
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class QueueInsertionResult(val index: Int, val queueItemIds: List<Long>)

internal fun insertionIndex(order: List<Long>, anchor: Long?, persisted: Long?): Int {
    if (order.isEmpty()) return 0
    val index = order.indexOfFirst { it == anchor }.takeIf { it >= 0 }
        ?: order.indexOfFirst { it == persisted }.takeIf { it >= 0 }
    return index?.plus(1) ?: order.size
}

/** 合并 UI 乐观排序与权威 ID 列表：忽略已删除项并保留并发新增项的尾部相对顺序。 */
internal fun reconcileReorderedIds(currentIds: List<Long>, desiredIds: List<Long>): List<Long> {
    if (currentIds.isEmpty()) return emptyList()
    val available = currentIds.toHashSet()
    val seen = HashSet<Long>(currentIds.size)
    val result = ArrayList<Long>(currentIds.size)
    for (id in desiredIds) {
        if (id in available && seen.add(id)) result.add(id)
    }
    for (id in currentIds) {
        if (seen.add(id)) result.add(id)
    }
    return result
}

/** 自建播放列表与播放队列的读写。 */
internal fun playlistAdditions(ids: List<Long>, valid: Set<Long>, existing: Set<Long>) =
    ids.distinct().filter { it > 0 && it in valid && it !in existing }

internal class LibraryPlaylistQueueOps(private val repo: LibraryRepository) {
    private val db get() = repo.db

    suspend fun createPlaylist(name: String): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        db.playlists().insert(PlaylistEntity(name = name.trim(), createdAt = now, updatedAt = now))
    }

    suspend fun createPlaylistAndAdd(name: String, trackIds: List<Long>): Long = db.withTransaction {
        require(name.isNotBlank())
        val valid = playlistAdditions(trackIds, existingTrackIds(trackIds.toSet()), emptySet())
        if (valid.isEmpty()) throw UserFacingException(TextRef.Res(R.string.library_no_audio_to_add))
        val now = System.currentTimeMillis()
        val id = db.playlists().insert(PlaylistEntity(name = name.trim(), createdAt = now, updatedAt = now))
        valid.forEachIndexed { position, trackId ->
            db.playlists().insertItem(PlaylistItemEntity(playlistId = id, trackId = trackId, position = position))
        }
        id
    }

    suspend fun publishBiliPlaylist(name: String, parts: List<BiliPart>): Long? = withContext(Dispatchers.IO) {
        db.withTransaction {
            val ids = parts.distinctBy { it.bvid to it.cid }.map { part ->
                (db.tracks().findByBvid(part.bvid, part.cid)
                    ?: throw UserFacingException(TextRef.Res(R.string.library_bili_part_track_missing))).id
            }
            if (ids.isEmpty()) return@withTransaction null
            val id = createPlaylist(name)
            addTracksToPlaylist(id, ids)
            id
        }
    }

    suspend fun renamePlaylist(id: Long, name: String) = withContext(Dispatchers.IO) {
        if (db.collections().get(id) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
        db.playlists().rename(id, name.trim(), System.currentTimeMillis())
    }

    suspend fun deletePlaylist(id: Long) = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (db.collections().get(id) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
            db.playlists().delete(id)
        }
    }

    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (db.collections().get(playlistId) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
            val existing = db.playlists().trackIds(playlistId).toSet()
            var position = db.playlists().maxPosition(playlistId)
            playlistAdditions(trackIds, existingTrackIds(trackIds.toSet()), existing).forEach { trackId ->
                position += 1
                db.playlists().insertItem(
                    PlaylistItemEntity(playlistId = playlistId, trackId = trackId, position = position),
                )
            }
            db.playlists().touch(playlistId, System.currentTimeMillis())
        }
    }

    suspend fun removePlaylistItem(playlistId: Long, itemId: Long) = withContext(Dispatchers.IO) {
        if (db.collections().get(playlistId) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
        db.withTransaction {
            db.playlists().deleteItem(itemId)
            repo.compactPlaylist(playlistId)
            db.playlists().touch(playlistId, System.currentTimeMillis())
        }
    }

    suspend fun movePlaylistItem(playlistId: Long, from: Int, to: Int) = withContext(Dispatchers.IO) {
        if (db.collections().get(playlistId) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
        db.withTransaction {
            reorder(db.playlists().items(playlistId), from, to) { id, position ->
                db.playlists().updatePosition(id, position)
            }
            db.playlists().touch(playlistId, System.currentTimeMillis())
        }
    }

    suspend fun reorderPlaylistItems(playlistId: Long, orderedItemIds: List<Long>) = withContext(Dispatchers.IO) {
        if (db.collections().get(playlistId) != null) throw UserFacingException(TextRef.Res(R.string.library_online_playlist_readonly))
        db.withTransaction {
            val currentIds = db.playlists().items(playlistId).map { it.id }
            val targetIds = reconcileReorderedIds(currentIds, orderedItemIds)
            if (targetIds == currentIds) return@withTransaction
            targetIds.forEachIndexed { index, id ->
                if (currentIds[index] != id) db.playlists().updatePosition(id, index)
            }
            db.playlists().touch(playlistId, System.currentTimeMillis())
        }
    }

    suspend fun playlistTracks(playlistId: Long): List<TrackEntity> = withContext(Dispatchers.IO) {
        db.playlists().tracks(playlistId).map { it.toTrack() }
    }

    private suspend fun insertAfter(anchor: Long?, rows: List<QueueItemEntity>) = db.withTransaction {
        val order = db.queue().items().map { it.id }
        val index = insertionIndex(order, anchor, db.queue().playbackState()?.queueItemId)
        val ids = rows.mapIndexed { offset, row -> db.queue().insert(row.copy(position = index + offset)) }
        order.drop(index).forEachIndexed { offset, id -> db.queue().updatePosition(id, index + ids.size + offset) }
        if (order.isEmpty() && ids.isNotEmpty()) db.queue().savePlayback(PlaybackStateEntity(queueItemId = ids.first()))
        QueueInsertionResult(index, ids)
    }

    suspend fun insertMixedQueueAfter(anchorQueueItemId: Long?, items: List<QueuePlayable>): QueueInsertionResult =
        insertAfter(anchorQueueItemId, items.map { it.queueRow(0) })

    suspend fun insertQueueAfter(anchorQueueItemId: Long?, trackIds: List<Long>): Pair<Int, List<Long>> {
        val result = insertAfter(anchorQueueItemId, trackIds.map { QueueItemEntity(trackId = it, position = 0) })
        return result.index to result.queueItemIds
    }

    suspend fun appendQueue(trackIds: List<Long>): List<Long> =
        writeRows(trackIds.map { QueueItemEntity(trackId = it, position = 0) }, false)

    suspend fun replaceQueue(trackIds: List<Long>): List<Long> =
        writeRows(trackIds.map { QueueItemEntity(trackId = it, position = 0) }, true)

    private suspend fun writeRows(
        rows: List<QueueItemEntity>, replace: Boolean, startIndex: Int = 0, startPositionMs: Long = 0,
    ): List<Long> = db.withTransaction {
        if (replace) db.queue().clear()
        val start = db.queue().maxPosition() + 1
        val ids = rows.mapIndexed { index, row -> db.queue().insert(row.copy(position = start + index)) }
        if (replace || start == 0) {
            val id = if (ids.isEmpty()) null else ids[startIndex.coerceIn(ids.indices)]
            db.queue().savePlayback(PlaybackStateEntity(
                queueItemId = id ?: -1, positionMs = if (id == null) 0 else startPositionMs.coerceAtLeast(0),
            ))
        }
        ids
    }

    suspend fun writeMixedQueue(
        items: List<QueuePlayable>, replace: Boolean, startIndex: Int, startPositionMs: Long,
    ) = writeRows(items.map { it.queueRow(0) }, replace, startIndex, startPositionMs)

    suspend fun replaceRemoteQueue(items: List<RemotePlayable>) =
        writeMixedQueue(items.map(QueuePlayable::Remote), true, 0, 0)

    suspend fun existingTrackIds(ids: Set<Long>): Set<Long> =
        ids.chunked(500).flatMap { db.tracks().getByIds(it) }.mapTo(mutableSetOf()) { it.id }

    suspend fun queueSnapshot(): List<com.nanahoshi.audioplayer.data.db.QueuedTrack> = withContext(Dispatchers.IO) {
        db.queue().snapshot()
    }

    suspend fun firstQueueItemId(trackId: Long): Long? = withContext(Dispatchers.IO) {
        db.queue().firstIdForTrack(trackId)
    }

    suspend fun moveQueueItem(from: Int, to: Int) = withContext(Dispatchers.IO) {
        db.withTransaction {
            reorder(db.queue().items(), from, to) { id, position ->
                db.queue().updatePosition(id, position)
            }
        }
    }

    suspend fun removeQueueItem(queueItemId: Long) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.queue().delete(queueItemId)
            repo.compactQueue()
        }
    }

    private suspend fun reorder(
        items: List<Any>,
        from: Int,
        to: Int,
        update: suspend (Long, Int) -> Unit,
    ) {
        if (from !in items.indices || to !in items.indices || from == to) return
        val ids = items.map { item ->
            when (item) {
                is QueueItemEntity -> item.id
                is PlaylistItemEntity -> item.id
                else -> throw UserFacingException(TextRef.Res(R.string.library_unknown_list_item))
            }
        }.toMutableList()
        val moved = ids.removeAt(from)
        ids.add(to, moved)
        ids.forEachIndexed { index, id -> update(id, index) }
    }
}