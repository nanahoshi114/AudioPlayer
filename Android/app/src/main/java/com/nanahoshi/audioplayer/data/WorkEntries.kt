package com.nanahoshi.audioplayer.data

import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.db.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

enum class WorkEntryKind { TRACK, FOLDER }

internal data class HiddenEntries(
    val folders: Set<Long> = emptySet(),
    val tracks: Set<Long> = emptySet(),
    val contentKeys: Set<String> = emptySet(),
    val directlyHiddenFolderIds: Set<Long> = folders,
    val directlyHiddenTrackIds: Set<Long> = tracks,
    private val folderOwners: Map<Long, Long> = emptyMap(),
    private val trackOwners: Map<Long, Long> = emptyMap(),
) {
    val inheritedHiddenFolderIds = folders - directlyHiddenFolderIds
    val inheritedHiddenTrackIds = tracks - directlyHiddenTrackIds

    fun hiddenAncestor(kind: WorkEntryKind, id: Long) =
        if (kind == WorkEntryKind.FOLDER) folderOwners[id] else trackOwners[id]

    fun directlyHidden(kind: WorkEntryKind, id: Long) =
        if (kind == WorkEntryKind.FOLDER) id in directlyHiddenFolderIds else id in directlyHiddenTrackIds

    fun excludedForClick(id: Long, showHidden: Boolean) = if (showHidden) tracks - id else tracks
}

internal data class WorkEntryIndex(
    val workKey: String,
    val paths: Map<Long, List<FolderEntity>>,
    val folders: Map<Long, FolderIdentity>,
    val tracks: Map<Long, ContentIdentity>,
    val parents: Map<Long, Long?>,
) {
    private val uniqueFolders = folders.entries.groupBy { it.value.key }
        .mapNotNull { (key, rows) -> rows.singleOrNull()?.let { key to it.key } }.toMap()
    private val uniqueTracks = tracks.entries.groupBy { it.value.contentKey }
        .mapNotNull { (key, rows) -> rows.singleOrNull()?.let { key to it.key } }.toMap()

    fun key(kind: WorkEntryKind, id: Long): String? = when (kind) {
        WorkEntryKind.FOLDER -> folders[id]?.key?.takeIf { uniqueFolders[it] == id }
        WorkEntryKind.TRACK -> tracks[id]?.contentKey?.takeIf { uniqueTracks[it] == id }
    }

    fun defaultPath(pref: WorkListeningPrefEntity?, source: TrackSource?, hidden: HiddenEntries): List<FolderEntity> {
        val root = paths.values.first { it.size == 1 }
        if (pref == null || pref.workKey != workKey) return root
        val id = pref.defaultFolderKey?.let { uniqueFolders[it] ?: return root } ?: pref.defaultFolderId
        return paths[id]?.takeIf { path ->
            val children = path.drop(1)
            path.none { it.id in hidden.folders } &&
                children.mapNotNull { it.contentSource }.distinct().size <= 1 &&
                children.all { it.isVisibleWorkChild(source, null) &&
                    (source == null || it.contentSource == null || it.contentSource == source.name) }
        } ?: root
    }

    fun hidden(rows: List<HiddenWorkEntryEntity>): HiddenEntries {
        val direct = mutableSetOf<Long>()
        val audio = mutableSetOf<Long>()
        for (row in rows) if (row.workKey == workKey) when (row.targetKind) {
            "FOLDER" -> uniqueFolders[row.targetKey]?.let(direct::add)
            "TRACK" -> uniqueTracks[row.targetKey]?.let(audio::add)
        }
        val owners = paths.mapNotNull { (id, path) ->
            path.dropLast(1).lastOrNull { it.id in direct }?.let { id to it.id }
        }.toMap()
        val trackOwners = parents.mapNotNull { (id, folder) ->
            (folder?.takeIf { it in direct } ?: owners[folder])?.let { id to it }
        }.toMap()
        val allAudio = audio + trackOwners.keys
        return HiddenEntries(direct + owners.keys, allAudio, uniqueTracks.filterValues { it in allAudio }.keys,
            direct, audio, owners, trackOwners)
    }
}

internal fun FolderEntity.entryWorkKey() = asmrSourceId?.let { "rj:${it.uppercase()}" }
    ?: biliBvid?.let { "bili:work:$it" } ?: "folder:$id"

internal fun workEntryIndex(
    root: FolderEntity, folders: List<FolderEntity>,
    tracks: List<TrackEntity> = emptyList(), identities: Map<Long, ContentIdentity> = emptyMap(),
    anchors: Map<Long, FolderIdentity> = emptyMap(),
): WorkEntryIndex {
    val work = root.entryWorkKey()
    val children = folders.groupBy { it.parentId }
    val paths = linkedMapOf(root.id to listOf(root))
    val keys = mutableMapOf<Long, FolderIdentity>()
    val pending = ArrayDeque(listOf(root))
    while (pending.isNotEmpty()) {
        val parent = pending.removeFirst()
        for (child in children[parent.id].orEmpty()) {
            if (child.id in paths || child.asmrSourceId != null || child.biliBvid != null) continue
            val path = paths.getValue(parent.id) + child
            paths[child.id] = path
            pending.addLast(child)
            val anchor = path.indexOfLast { it.id in anchors }
            val identity = if (anchor >= 0) {
                val base = anchors.getValue(path[anchor].id)
                FolderIdentity.relative(base.namespace, base.segments + path.drop(anchor + 1).map { it.name })
            } else if (work.startsWith("folder:")) FolderIdentity.local(null, child.id)
            else FolderIdentity.relative(work, path.drop(1).flatMap { listOf(it.contentSource ?: "shared", it.name) })
            if (identity != null) keys[child.id] = identity
        }
    }
    val parents = tracks.filter { it.folderId in paths }.associate { it.id to it.folderId }
    return WorkEntryIndex(work, paths, keys, identities.filterKeys { it in parents }, parents)
}

class HiddenWorkEntriesRepository(private val db: AppDatabase, private val resolver: ContentIdentityResolver) {
    internal suspend fun index(rootId: Long): WorkEntryIndex? {
        val root = db.folders().get(rootId) ?: return null
        val folders = db.folders().all()
        val anchors = mutableMapOf<Long, FolderIdentity>()
        db.japaneseAsmr().postsForRoot(rootId).forEach { post ->
            post.articleFolderId?.let { anchors[it] = FolderIdentity("ja:post:${post.postId}", emptyList()) }
        }
        root.asmrSourceId?.let { code ->
            db.jaChapterSplits().entriesForWork(code).groupBy { it.folderId }.forEach { (folder, rows) ->
                val key = rows.map { it.sourceKey }.distinct().singleOrNull()
                if (folder != null && key != null) anchors[folder] = FolderIdentity("ja_split:$code:$key", listOf("split"))
            }
        }
        val tree = workEntryIndex(root, folders, anchors = anchors)
        val tracks = tree.paths.keys.chunked(500).flatMap { db.tracks().inFolders(it) }
        return tree.copy(tracks = resolver.resolveTracks(tracks), parents = tracks.associate { it.id to it.folderId })
    }

    suspend fun setHidden(rootId: Long, kind: WorkEntryKind, id: Long, hidden: Boolean): Boolean =
        db.withTransaction {
            val tree = index(rootId) ?: return@withTransaction false
            val key = tree.key(kind, id) ?: return@withTransaction false
            if (hidden) db.history().hide(HiddenWorkEntryEntity(tree.workKey, kind.name, key, System.currentTimeMillis()))
            else {
                if (!tree.hidden(db.history().hiddenEntries(tree.workKey)).directlyHidden(kind, id)) return@withTransaction false
                db.history().unhide(tree.workKey, kind.name, key)
            }
            true
        }

    internal suspend fun snapshot(rootId: Long): HiddenEntries = withContext(Dispatchers.IO) {
        db.withTransaction {
            val root = db.folders().get(rootId) ?: return@withTransaction HiddenEntries()
            val rows = db.history().hiddenEntries(root.entryWorkKey())
            if (rows.isEmpty()) HiddenEntries() else index(rootId)?.hidden(rows) ?: HiddenEntries()
        }
    }

    internal fun observe(rootId: Long) = db.invalidationTracker.createFlow(
        "hidden_work_entries", "folders", "tracks", "japaneseasmr_posts", "japaneseasmr_chapter_splits",
        "japaneseasmr_media", "dlsite_original_entries",
    ).map { snapshot(rootId) }.flowOn(Dispatchers.IO)
}
