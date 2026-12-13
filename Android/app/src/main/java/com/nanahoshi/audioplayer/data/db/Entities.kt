package com.nanahoshi.audioplayer.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nanahoshi.audioplayer.data.TrackSource

enum class FileKind {
    IMAGE,
    TEXT,
    OTHER,
}

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    DONE,
    FAILED,
}

object TranslateMark {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val FAILED = "FAILED"
    const val DONE = "DONE"
    fun isActive(status: String?): Boolean = status == QUEUED || status == RUNNING
}

@Entity(
    tableName = "folders",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("parentId"),
        Index(value = ["asmrSourceId"], unique = true),
        Index(value = ["biliBvid"], unique = true),
    ],
)
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val parentId: Long? = null,
    val name: String,
    val position: Int,
    @ColumnInfo(defaultValue = "0") val addedAt: Long = 0,
    val asmrWorkId: Long? = null,
    val asmrSourceId: String? = null,
    val coverUri: String? = null,
    val workMeta: String? = null,
    val contentSource: String? = null,
    val biliBvid: String? = null,
)

@Entity(
    tableName = "tracks",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["localUri"], unique = true),
        Index(value = ["bvid", "cid"], unique = true),
        Index(value = ["youtubeVideoId"], unique = true),
        Index("folderId"),
        Index(value = ["asmrWorkId", "fileHash"], unique = true),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: TrackSource,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val coverUri: String?,
    val localUri: String?,
    val bvid: String?,
    val cid: Long?,
    val page: Int?,
    val addedAt: Long,
    val folderId: Long? = null,
    val remoteUrl: String? = null,
    val asmrWorkId: Long? = null,
    val fileHash: String? = null,
    val youtubeVideoId: String? = null,
)

@Entity(
    tableName = "library_files",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("folderId"),
        Index(value = ["asmrWorkId", "fileHash"], unique = true),
    ],
)
data class LibraryFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long?,
    val name: String,
    val kind: FileKind,
    val remoteUrl: String,
    val addedAt: Long,
    val asmrWorkId: Long,
    val fileHash: String,
    val localUri: String? = null,
)

object TrackSubtitleKind {
    const val LIBRARY_FILE = "LIBRARY_FILE"
    const val EXTERNAL_URI = "EXTERNAL_URI"
    const val APP_FILE = "APP_FILE"
    const val GENERATED = "GENERATED"
    const val NONE = "NONE"
}

@Entity(
    tableName = "track_subtitles",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LibraryFileEntity::class,
            parentColumns = ["id"],
            childColumns = ["fileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["trackId"], unique = true), Index("fileId")],
)
data class TrackSubtitleBindingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: Long,
    val kind: String,
    val fileId: Long? = null,
    val uri: String? = null,
    val treeUri: String? = null,
    val displayName: String? = null,
    val offsetMs: Long? = null,
    val updatedAt: Long,
)

@Entity(
    tableName = "downloads",
    indices = [Index("trackId")],
)
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: Long,
    val title: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val status: DownloadStatus,
    val error: String?,
    val remoteUrl: String? = null,
    val referer: String? = null,
    val source: String? = null,
    val workKey: String? = null,
    val localPath: String? = null,
    val fileKey: String? = null,
    val biliImportPart: String? = null,
    val kind: String? = null,
    val phase: String? = null,
    val workFolderId: Long? = null,
    val pendingBiliSubtitle: Boolean? = null,
    val progressSummary: String? = null,
    val jaEntryKey: String? = null,
    val jaReplace: Boolean? = null,
    val jaForce: Boolean? = null,
    val dismissedAt: Long? = null,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "playlist_items",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("playlistId"), Index("trackId")],
)
data class PlaylistItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val trackId: Long,
    val position: Int,
)

@Entity(
    tableName = "queue_items",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trackId")],
)
data class QueueItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: Long? = null,
    val position: Int,
    val title: String? = null,
    val artist: String? = null,
    val coverUri: String? = null,
    val remoteUrl: String? = null,
    val source: String? = null,
    val referer: String? = null,
    val workno: String? = null,
    val fileKey: String? = null,
    val mediaKind: String? = null,
    val mediaPathHash: String? = null,
    val workSourceId: String? = null,
)

@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @PrimaryKey val id: Int = 0,
    val queueItemId: Long = -1,
    val positionMs: Long = 0,
)

data class QueuedTrack(
    val queueItemId: Long,
    val position: Int,
    val trackId: Long?,
    val source: TrackSource,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val coverUri: String?,
    val localUri: String?,
    val bvid: String?,
    val cid: Long?,
    val page: Int?,
    val remoteUrl: String?,
    val referer: String?,
    val workno: String?,
    val fileKey: String?,
    val youtubeVideoId: String? = null,
    val mediaKind: String? = null,
    val mediaPathHash: String? = null,
    val workSourceId: String? = null,
    val folderId: Long? = null,
    val fileHash: String? = null,
    val asmrWorkId: Long? = null,
) {
    fun toTrack() = TrackEntity(
        id = trackId ?: 0L,
        source = source,
        title = title,
        artist = artist,
        durationMs = durationMs,
        coverUri = coverUri,
        localUri = localUri,
        bvid = bvid,
        cid = cid,
        page = page,
        addedAt = 0,
        folderId = folderId,
        fileHash = fileHash,
        asmrWorkId = asmrWorkId,
        remoteUrl = remoteUrl,
        youtubeVideoId = youtubeVideoId,
    )
}

data class PlaylistTrack(
    val itemId: Long,
    val position: Int,
    val trackId: Long,
    val source: TrackSource,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val coverUri: String?,
    val localUri: String?,
    val bvid: String?,
    val cid: Long?,
    val page: Int?,
    val youtubeVideoId: String? = null,
    val folderId: Long? = null,
    val remoteUrl: String? = null,
    val fileHash: String? = null,
    val asmrWorkId: Long? = null,
) {
    fun toTrack() = TrackEntity(
        id = trackId,
        source = source,
        title = title,
        artist = artist,
        durationMs = durationMs,
        coverUri = coverUri,
        localUri = localUri,
        bvid = bvid,
        cid = cid,
        page = page,
        addedAt = 0,
        folderId = folderId,
        fileHash = fileHash,
        asmrWorkId = asmrWorkId,
        remoteUrl = remoteUrl,
        youtubeVideoId = youtubeVideoId,
    )
}

@Entity(tableName = "whisper_jobs")
data class WhisperJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val fingerprint: String,
    val trackId: Long?,
    val localPath: String?,
    val remoteJobId: String?,
    val status: DownloadStatus,
    val progress: Float,
    val error: String?,
    val awaitRemoteUrl: String?,
    val endpoint: String? = null,
    val translatedAt: Long? = null,
    val translateStatus: String? = null,
    val skipTranslate: Boolean? = null,
    val model: String? = null,
    val awaitDownloadId: Long? = null,
    val awaitFileKey: String? = null,
    val remoteSubmittedAt: Long? = null,
    val progressSummary: String? = null,
    val createdAt: Long? = null,
    val dismissedAt: Long? = null,
    val forceRegenerate: Boolean? = null,
)

@Entity(tableName = "translation_jobs")
data class TranslationJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val trackId: Long?,
    val remoteUrl: String?,
    val queueItemId: Long?,
    val status: DownloadStatus,
    val error: String?,
    val kind: String? = null,
    val generatedFingerprint: String? = null,
    val sourceFingerprint: String? = null,
    val bvid: String? = null,
    val cid: Long? = null,
    val localUri: String? = null,
    val progressSummary: String? = null,
    val createdAt: Long? = null,
    val dismissedAt: Long? = null,
    val targetKind: String? = null,
    val outputFilename: String? = null,
)

@Entity(tableName = "subtitle_publications")
data class SubtitlePublicationEntity(
    @PrimaryKey val filename: String,
    val payload: String,
    val whisperJobId: Long?,
    val translationJobId: Long?,
    val translatedAt: Long,
)



/** 原始文件清单独立于音频库，移除作品后仍能管理下载。 */
@Entity(tableName = "dlsite_original_works")
data class DlsiteOriginalWorkEntity(
    @PrimaryKey val workno: String,
    val rootFolderId: Long?,
    val directory: String,
    val generation: String,
)

@Entity(
    tableName = "dlsite_original_entries",
    primaryKeys = ["workno", "relativePath"],
    indices = [Index("trackId"), Index("fileId"), Index("folderId"), Index(value = ["workno", "playFileKey"])],
)
data class DlsiteOriginalEntryEntity(
    val workno: String,
    val relativePath: String,
    val kind: String,
    val size: Long,
    val localPath: String,
    val playFileKey: String? = null,
    val trackId: Long? = null,
    val fileId: Long? = null,
    val folderId: Long? = null,
)


@Entity(
    tableName = "listening_progress",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index(value = ["workKey", "lastPlayedAtMs"]), Index(value = ["trackId"])],
)
data class ListeningProgressEntity(
    @PrimaryKey val contentKey: String,
    val workKey: String,
    val trackId: Long? = null,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val lastPlayedAtMs: Long,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val sourceKind: String,
)

@Entity(
    tableName = "recent_playback",
    indices = [Index(value = ["playedAtMs"])],
)
data class RecentPlaybackEntity(
    @PrimaryKey val workKey: String,
    val contentKey: String,
    val playedAtMs: Long,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val sourceKind: String,
)

@Entity(
    tableName = "work_listening_prefs",
)
data class WorkListeningPrefEntity(
    @PrimaryKey val workKey: String,
    val lastContentKey: String? = null,
    val lastFolderId: Long? = null,
    val lastTrackId: Long? = null,
    val defaultFolderId: Long? = null,
    val defaultFolderKey: String? = null,
    val playbackSpeed: Float? = null,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "subtitle_offset_prefs",
    primaryKeys = ["contentKey", "subtitleSourceKey"],
)
data class SubtitleOffsetPrefEntity(
    val contentKey: String,
    val subtitleSourceKey: String,
    val offsetMs: Long,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "user_bookmarks",
    indices = [Index(value = ["contentKey", "positionMs"]), Index(value = ["workKey", "createdAtMs"])],
)
data class UserBookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contentKey: String,
    val workKey: String,
    val positionMs: Long,
    val endPositionMs: Long? = null,
    val note: String,
    val subtitleExcerpt: String? = null,
    val createdAtMs: Long,
)

@Entity(
    tableName = "system_collections",
    primaryKeys = ["collectionType", "targetKey", "targetKind"],
    indices = [Index(value = ["collectionType", "addedAtMs"])],
)
data class SystemCollectionEntity(
    val collectionType: String,
    val targetKey: String,
    val targetKind: String,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val sourceKind: String,
    val addedAtMs: Long,
)

@Entity(
    tableName = "hidden_work_entries",
    primaryKeys = ["workKey", "targetKind", "targetKey"],
)
data class HiddenWorkEntryEntity(
    val workKey: String,
    val targetKind: String,
    val targetKey: String,
    val hiddenAtMs: Long,
)

@Entity(
    tableName = "search_history",
    indices = [Index(value = ["sourceScope", "query"], unique = true), Index(value = ["sourceScope", "searchedAtMs"])],
)
data class SearchHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceScope: String,
    val query: String,
    val searchedAtMs: Long,
)
