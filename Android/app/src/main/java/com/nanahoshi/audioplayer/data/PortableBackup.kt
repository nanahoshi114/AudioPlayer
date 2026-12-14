package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

const val PORTABLE_BACKUP_FORMAT = "audioplayer-backup"
const val PORTABLE_BACKUP_SCHEMA_VERSION = 1
const val PORTABLE_BACKUP_MAX_BYTES = 16 * 1024 * 1024

@Serializable
data class PortableBackupBundle(
    @Required val format: String = PORTABLE_BACKUP_FORMAT,
    @Required val schemaVersion: Int = PORTABLE_BACKUP_SCHEMA_VERSION,
    val exportedAtMs: Long = -1L, // Validate the schema before rejecting an absent timestamp.
    val appPlatform: String = "android",
    val includesPrivacyHistory: Boolean = false,
    val playlists: List<PortablePlaylist> = emptyList(),
    val listeningProgress: List<PortableListeningProgress> = emptyList(),
    val bookmarks: List<PortableBookmark> = emptyList(),
    val subtitleOffsets: List<PortableSubtitleOffset> = emptyList(),
    val workPrefs: List<PortableWorkPref> = emptyList(),
    val collections: List<PortableCollection> = emptyList(),
    val hiddenEntries: List<PortableHiddenEntry> = emptyList(),
    val recentPlayback: List<PortableRecentPlayback> = emptyList(),
    val searchHistory: List<PortableSearchHistory> = emptyList(),
)

@Serializable
data class PortablePlaylist(val name: String, val createdAt: Long, val updatedAt: Long, val items: List<PortablePlaylistItem>)

@Serializable
data class PortablePlaylistItem(val contentKey: String, val workKey: String, val source: String, val titleSnapshot: String)

@Serializable
data class PortableListeningProgress(
    val contentKey: String,
    val workKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val lastPlayedAtMs: Long,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val source: String,
)

@Serializable
data class PortableWorkPref(
    val workKey: String,
    val lastContentKey: String? = null,
    val defaultFolderKey: String? = null,
    val playbackSpeed: Float? = null,
    val updatedAtMs: Long,
)

@Serializable
data class PortableSubtitleOffset(
    val contentKey: String,
    val subtitleSourceKey: String,
    val offsetMs: Long,
    val updatedAtMs: Long,
)

@Serializable
data class PortableBookmark(
    val contentKey: String,
    val workKey: String,
    val positionMs: Long,
    val endPositionMs: Long? = null,
    val note: String,
    val subtitleExcerpt: String? = null,
    val createdAtMs: Long,
)

@Serializable
data class PortableCollection(
    val collectionType: String,
    val targetKey: String,
    val targetKind: String,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val source: String,
    val addedAtMs: Long,
)

@Serializable
data class PortableHiddenEntry(
    val workKey: String,
    val targetKind: String,
    val targetKey: String,
    val hiddenAtMs: Long,
)

@Serializable
data class PortableRecentPlayback(
    val workKey: String,
    val contentKey: String,
    val playedAtMs: Long,
    val titleSnapshot: String,
    val subtitleSnapshot: String? = null,
    val artworkUrlSnapshot: String? = null,
    val source: String,
)

@Serializable
data class PortableSearchHistory(
    val sourceScope: String,
    val query: String,
    val searchedAtMs: Long,
)

data class PreparedPortableImport(val bundle: PortableBackupBundle, val preview: PortableBackupPreview)

data class PortableBackupPreview(
    val exportedAtMs: Long, val appPlatform: String, val includesPrivacyHistory: Boolean,
    val playlists: Int, val playlistItems: Int, val listeningProgress: Int, val bookmarks: Int,
    val subtitleOffsets: Int, val workPrefs: Int, val collections: Int, val hiddenEntries: Int,
    val recentPlayback: Int, val searchHistory: Int,
) {
    val hasPrivacyData get() = recentPlayback > 0 || searchHistory > 0
}

internal fun PortableBackupBundle.preview() = PortableBackupPreview(
    exportedAtMs, appPlatform, includesPrivacyHistory, playlists.size, playlists.sumOf { it.items.size },
    listeningProgress.size, bookmarks.size, subtitleOffsets.size, workPrefs.size, collections.size,
    hiddenEntries.size, recentPlayback.size, searchHistory.size,
)

data class PortableImportSummary(
    val playlists: Int, val playlistItems: Int, val skippedPlaylistItems: Int,
    val listeningProgress: Int, val bookmarks: Int, val subtitleOffsets: Int, val workPrefs: Int,
    val collections: Int, val hiddenEntries: Int, val recentPlayback: Int, val searchHistory: Int,
)

class PortableBackupException(override val userText: TextRef, cause: Throwable? = null) :
    Exception(null, cause), com.nanahoshi.audioplayer.text.UserFacingError

private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
private val unsafeArtwork = Regex("token|sign|auth|key|cookie|sessdata|sig=|expires|[?#@]", RegexOption.IGNORE_CASE)
private val sensitive = Regex(
    """(?i)://|(?<![A-Za-z0-9_])(?:file|content|local):|(?:^|\s)(?:/|[a-z]:[\\/])|sessdata|cookie|token|api[ _-]?key|""" +
        """authorization|credential|access[ _-]?key|bearer\s|password|secret|sk-[\w-]{12,}|""" +
        """(?<![A-Za-z0-9_])(?:bili_jct|dedeuserid|sapisid|__secure-3papisid|sessionid|sid)\s*[:=]|""" +
        """(?<![A-Za-z0-9_])(?:sign(?:ature)?|sig|auth|expires|key)="""
)

private const val MAX_PORTABLE_KEY_CHARS = 1_024
private const val MAX_PORTABLE_NAME_CHARS = 512
private const val MAX_PORTABLE_TEXT_CHARS = 4_096
private const val MAX_PORTABLE_URL_CHARS = 2_048

fun sanitizePortableArtworkUrl(raw: String?): String? {
    if (raw == null || raw.length > MAX_PORTABLE_URL_CHARS || !raw.startsWith("https://") || unsafeArtwork.containsMatchIn(raw)) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    return raw.takeIf { uri.host != null && !sensitive.containsMatchIn(uri.host) && !unsafeArtwork.containsMatchIn(uri.path.orEmpty()) &&
        !sensitive.containsMatchIn(uri.path.orEmpty().removePrefix("/")) }
}

private fun String.safePortableText() = !sensitive.containsMatchIn(this)
internal fun String.portableKey() = isNotBlank() && length <= MAX_PORTABLE_KEY_CHARS && safePortableText() &&
    '?' !in this && '#' !in this && !startsWith("folder:") && !contains(":/") && !contains('\\')
private const val MAX_PORTABLE_TIMESTAMP_MS = 4_102_444_800_000L
private const val MIN_PORTABLE_OFFSET_MS = -600_000L
private const val MAX_PORTABLE_OFFSET_MS = 600_000L

private fun Long.validPortableTimestamp() = this in 0L..MAX_PORTABLE_TIMESTAMP_MS

private fun validCollectionTargetKey(source: String, targetKind: String, targetKey: String): Boolean {
    if (!targetKey.portableKey() || (targetKind != "TRACK" && targetKind != "WORK")) return false
    val work = targetKind == "WORK"
    return when (source) {
        "BILIBILI" -> if (work) targetKey.startsWith("bili:work:")
            else targetKey.startsWith("bili:") && !targetKey.startsWith("bili:work:")
        "YOUTUBE" -> targetKey.startsWith("yt:")
        "ASMR" -> targetKey.startsWith(if (work) "rj:" else "asmr:")
        "DLSITE" -> targetKey.startsWith("dlsite:")
        "JAPANESE_ASMR" -> if (work) targetKey.startsWith("ja:post:") || targetKey.startsWith("ja:rj:")
            else targetKey.startsWith("ja_split:") || (targetKey.startsWith("ja:") &&
                !targetKey.startsWith("ja:post:") && !targetKey.startsWith("ja:rj:"))
        else -> false
    }
}

private fun validContentAndWorkForSource(source: String, contentKey: String, workKey: String) =
    validCollectionTargetKey(source, "TRACK", contentKey) && validCollectionTargetKey(source, "WORK", workKey)


private fun String.snapshot(maxChars: Int = MAX_PORTABLE_TEXT_CHARS) = takeIf { safePortableText() }?.take(maxChars).orEmpty()

// Apply the same boundary to hand-built bundles and to untrusted imports.
internal fun PortableBackupBundle.filtered() = copy(
    exportedAtMs = exportedAtMs.takeIf { it.validPortableTimestamp() } ?: backupError(R.string.backup_error_invalid_format),
    appPlatform = appPlatform.snapshot(64),
    playlists = playlists.filter {
        it.name.isNotBlank() && it.name.length <= MAX_PORTABLE_NAME_CHARS && it.name.safePortableText() &&
            it.createdAt.validPortableTimestamp() && it.updatedAt.validPortableTimestamp()
    }.map { list ->
        list.copy(items = list.items.filter { validContentAndWorkForSource(it.source, it.contentKey, it.workKey) }
            .map { it.copy(titleSnapshot = it.titleSnapshot.snapshot()) })
    },
    listeningProgress = listeningProgress.filter {
        validContentAndWorkForSource(it.source, it.contentKey, it.workKey) && it.lastPlayedAtMs.validPortableTimestamp() &&
            it.positionMs >= 0 && it.durationMs >= 0
    }.map { it.copy(titleSnapshot = it.titleSnapshot.snapshot(), subtitleSnapshot = it.subtitleSnapshot?.snapshot(),
        artworkUrlSnapshot = sanitizePortableArtworkUrl(it.artworkUrlSnapshot)) },
    bookmarks = bookmarks.filter { it.createdAtMs.validPortableTimestamp() && it.contentKey.portableKey() && it.workKey.portableKey() }.map {
        val start = it.positionMs.coerceAtLeast(0)
        it.copy(positionMs = start, endPositionMs = it.endPositionMs?.takeIf { end -> end >= start },
            note = it.note.snapshot(), subtitleExcerpt = it.subtitleExcerpt?.snapshot())
    },
    subtitleOffsets = subtitleOffsets.filter {
        it.updatedAtMs.validPortableTimestamp() && it.contentKey.portableKey() &&
            it.subtitleSourceKey.portableKey() && '/' !in it.subtitleSourceKey
    }.map { it.copy(offsetMs = it.offsetMs.coerceIn(MIN_PORTABLE_OFFSET_MS, MAX_PORTABLE_OFFSET_MS)) },
    workPrefs = workPrefs.filter { it.updatedAtMs.validPortableTimestamp() && it.workKey.portableKey() }.map {
        it.copy(lastContentKey = it.lastContentKey?.takeIf(String::portableKey),
            defaultFolderKey = it.defaultFolderKey?.takeIf(String::portableKey),
            playbackSpeed = it.playbackSpeed?.coerceIn(0.75f, 2f))
    },
    collections = collections.filter {
        it.collectionType in setOf("FAVORITE", "WATCH_LATER") && it.addedAtMs.validPortableTimestamp() &&
            validCollectionTargetKey(it.source, it.targetKind, it.targetKey)
    }.map { it.copy(titleSnapshot = it.titleSnapshot.snapshot(), subtitleSnapshot = it.subtitleSnapshot?.snapshot(),
        artworkUrlSnapshot = sanitizePortableArtworkUrl(it.artworkUrlSnapshot)) },
    hiddenEntries = hiddenEntries.filter {
        it.hiddenAtMs.validPortableTimestamp() && it.workKey.portableKey() && it.targetKey.portableKey() && it.targetKind in setOf("TRACK", "FOLDER")
    },
    recentPlayback = if (!includesPrivacyHistory) emptyList() else recentPlayback.filter {
        it.playedAtMs.validPortableTimestamp() && validContentAndWorkForSource(it.source, it.contentKey, it.workKey)
    }.map { it.copy(titleSnapshot = it.titleSnapshot.snapshot(), subtitleSnapshot = it.subtitleSnapshot?.snapshot(),
        artworkUrlSnapshot = sanitizePortableArtworkUrl(it.artworkUrlSnapshot)) },
    searchHistory = if (!includesPrivacyHistory) emptyList() else searchHistory.mapNotNull {
        if (!it.searchedAtMs.validPortableTimestamp() || it.query.length > MAX_PORTABLE_NAME_CHARS ||
            it.sourceScope !in setOf("all", "works", "bilibili", "youtube") || !it.query.safePortableText()) null
        else SearchHistoryAdmission.accept(it.query, SearchOrigin.MANUAL_SUBMIT)?.let { q -> it.copy(query = q) }
    },
)

internal fun PortableListeningProgress.beats(old: PortableListeningProgress?) = old == null ||
    compareValuesBy(this, old, { it.lastPlayedAtMs }, { it.completed }, { it.positionMs }) > 0

internal fun Long.newerThan(old: Long?) = old == null || this > old
internal fun PortableBookmark.dedupKey() = copy(workKey = "", subtitleExcerpt = null, createdAtMs = 0)
internal fun missingPlaylistTracks(resolved: List<Long?>, existing: Collection<Long>): List<Long> {
    val seen = existing.toMutableSet()
    return resolved.filterNotNull().filter(seen::add)
}

internal fun backupError(id: Int): Nothing = throw PortableBackupException(TextRef.Res(id))

private fun checkSize(raw: String) {
    if (raw.length > PORTABLE_BACKUP_MAX_BYTES || raw.toByteArray().size > PORTABLE_BACKUP_MAX_BYTES)
        backupError(R.string.backup_error_file_too_large)
}

private fun validateHeader(format: String, version: Int) {
    if (format != PORTABLE_BACKUP_FORMAT) backupError(R.string.backup_error_invalid_format)
    if (version != PORTABLE_BACKUP_SCHEMA_VERSION) backupError(R.string.backup_error_unsupported_version)
}

fun encodePortableBackup(bundle: PortableBackupBundle): String {
    validateHeader(bundle.format, bundle.schemaVersion)
    return codec.encodeToString(bundle.filtered()).also(::checkSize)
}

fun decodePortableBackup(rawJson: String): PortableBackupBundle {
    checkSize(rawJson)
    return try {
        val bundle = codec.decodeFromString<PortableBackupBundle>(rawJson)
        validateHeader(bundle.format, bundle.schemaVersion)
        bundle.filtered()
    } catch (_: IllegalArgumentException) {
        // Serialization exceptions can include raw input; never expose the offending payload.
        backupError(R.string.backup_error_invalid_format)
    }
}
