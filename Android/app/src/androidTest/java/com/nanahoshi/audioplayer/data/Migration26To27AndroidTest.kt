package com.nanahoshi.audioplayer.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import kotlinx.coroutines.flow.first
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.assertSchemaMatchesFresh
import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.withIsolatedApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration26To27AndroidTest {
    @Test fun realAdoptionPreservesBothNamespacesAndPreferenceGroups() = runBlocking {
        withIsolatedApp { app ->
            for (source in listOf(TrackSource.ASMR, TrackSource.DLSITE)) app.inMemoryDatabase().use { db ->
                val credentials = CredentialStore(app)
                val repo = LibraryRepository(app, db, BilibiliClient(credentials), AsmrClient(), DlsiteClient(credentials))
                val matcher = LibraryLocalTreeMatcher(repo)
                val hidden = HiddenWorkEntriesRepository(db, ContentIdentityResolver(app, db))
                val rootId = db.folders().insert(FolderEntity(name = "root", position = 0))
                val root = requireNotNull(db.folders().get(rootId))
                val child = db.folders().insert(FolderEntity(parentId = rootId, name = "wav", position = 0))
                val id = db.tracks().insert(TrackEntity(0, TrackSource.LOCAL, "a.wav", null, 0, null,
                    "file:///fixture/wav/a.wav", null, null, null, 0, child))
                val oldTree = requireNotNull(hidden.index(rootId))
                val old = oldTree.tracks.getValue(id)
                val code = "RJ01234567"
                val work = LibraryLocalTreeMatcher.AdoptedWork(source, code, "work", "artist", null, 1234567, "{}")
                val expected = matcher.localLevel(rootId)
                val file = WorkFile("a.wav", "key", null, true)
                val remote = WorkLevel(emptyList(), listOf(WorkFolder("wav", WorkLevel(listOf(file), emptyList()))))
                val assignment = (fitLocalFolder(expected, remote) as FolderFit.Ready).assignment
                val contentWork = if (source == TrackSource.ASMR) "rj:$code" else "dlsite:RJ:$code"
                val target = if (source == TrackSource.ASMR) "asmr:$code:key:key" else "dlsite:$code:play:key"
                val dao = db.history()
                dao.saveWorkPref(WorkListeningPrefEntity(old.workKey, old.contentKey, child, id,
                    child, oldTree.folders.getValue(child).key, updatedAtMs = 1))
                dao.saveWorkPref(WorkListeningPrefEntity(contentWork, playbackSpeed = 1.5f, updatedAtMs = 2))
                dao.addBookmark(UserBookmarkEntity(contentKey = old.contentKey, workKey = old.workKey,
                    positionMs = 1234, note = "note", createdAtMs = 1))
                for ((kind, key) in listOf("TRACK" to old.contentKey, "WORK" to old.workKey, "TRACK" to target)) {
                    dao.saveCollection(SystemCollectionEntity("FAVORITE", key, kind, "title",
                        sourceKind = if (key == target) source.name else "LOCAL", addedAtMs = 1))
                }
                assertTrue(hidden.setHidden(rootId, WorkEntryKind.FOLDER, child, true))
                assertFalse(hidden.setHidden(rootId, WorkEntryKind.TRACK, id, false))
                assertTrue(hidden.setHidden(rootId, WorkEntryKind.TRACK, id, true))
                dao.hide(HiddenWorkEntryEntity("rj:$code", "TRACK", target, 2))
                // A changed URI with the same basename must invalidate the remote match.
                val original = requireNotNull(db.tracks().getById(id))
                db.tracks().update(original.copy(localUri = "file:///other/a.wav"))
                val failure = runCatching { matcher.adoptLocalWork(root, work, assignment, expected) }.exceptionOrNull()
                assertTrue(failure is com.nanahoshi.audioplayer.text.UserFacingException)
                assertEquals(root, db.folders().get(rootId))
                db.tracks().update(original)
                matcher.adoptLocalWork(root, work, assignment, expected)
                val after = requireNotNull(hidden.index(rootId))
                assertEquals("rj:$code", after.workKey)
                assertEquals(listOf(source.name, "wav"), after.folders.getValue(child).segments)
                assertEquals(target, after.tracks.getValue(id).contentKey)
                assertTrue(dao.hiddenEntries(oldTree.workKey).isEmpty())
                val state = hidden.snapshot(rootId)
                assertEquals(setOf(child), state.directlyHiddenFolderIds)
                assertEquals(setOf(id), state.directlyHiddenTrackIds)
                assertEquals(contentWork, dao.bookmarksFor(target).single().workKey)
                assertEquals(setOf(target, contentWork), dao.collections("FAVORITE").first().map { it.targetKey }.toSet())
                assertNull(dao.workPref(old.workKey))
                for (key in setOf(contentWork)) {
                    val pref = requireNotNull(dao.workPref(key))
                    assertEquals(target, pref.lastContentKey)
                    assertEquals(id, pref.lastTrackId)
                    assertEquals(child, pref.lastFolderId)
                    assertEquals(child, pref.defaultFolderId)
                    assertEquals(after.folders.getValue(child).key, pref.defaultFolderKey)
                    assertEquals(1.5f, pref.playbackSpeed)
                }
            }
        }
    }

    @Test fun partialDlsiteAdoptionDoesNotStealSiblingOrRjPreferences() = runBlocking {
        withIsolatedApp { app ->
            app.inMemoryDatabase().use { db ->
                val credentials = CredentialStore(app)
                val matcher = LibraryLocalTreeMatcher(LibraryRepository(app, db,
                    BilibiliClient(credentials), AsmrClient(), DlsiteClient(credentials)))
                val root = db.folders().insert(FolderEntity(name = "picked", position = 0))
                val other = db.folders().insert(FolderEntity(name = "other", position = 1))
                suspend fun local(folder: Long, name: String) = db.tracks().insert(TrackEntity(
                    0, TrackSource.LOCAL, name, null, 0, null, "file:///shared/$name", null, null, null, 0, folder))
                val picked = local(root, "one.wav")
                val sibling = local(other, "two.wav")
                val localPref = WorkListeningPrefEntity("local:/shared", "local:/shared/two.wav",
                    other, sibling, playbackSpeed = 1.9f, updatedAtMs = 99)
                val rj = WorkListeningPrefEntity("rj:RJ01234567", playbackSpeed = 1.25f, updatedAtMs = 21)
                val dl = WorkListeningPrefEntity("dlsite:RJ:RJ01234567", playbackSpeed = 1.5f, updatedAtMs = 10)
                for (pref in listOf(localPref, rj, dl)) db.history().saveWorkPref(pref)
                val expected = matcher.localLevel(root)
                val fit = fitLocalFolder(expected, WorkLevel(listOf(WorkFile("one.wav", "key", null, true)), emptyList()))
                matcher.adoptLocalWork(requireNotNull(db.folders().get(root)),
                    LibraryLocalTreeMatcher.AdoptedWork(TrackSource.DLSITE, "RJ01234567", "work", "artist", null, 1234567, "{}"),
                    (fit as FolderFit.Ready).assignment, expected)
                for (pref in listOf(localPref, rj, dl)) assertEquals(pref, db.history().workPref(pref.workKey))
                assertEquals(TrackSource.DLSITE, db.tracks().getById(picked)?.source)
                assertEquals(TrackSource.LOCAL, db.tracks().getById(sibling)?.source)
            }
        }
    }

    @Test fun upgradeFromBothVersions() = runBlocking {
        withIsolatedApp { app ->
            for (version in 25..26) {
                val name = "upgrade-$version.db"
                Room.databaseBuilder(app, AppDatabase::class.java, name).build().use {
                    assertEquals(27, it.openHelper.writableDatabase.version)
                }
                SQLiteDatabase.openDatabase(app.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                    if (version == 26) it.removeV27SchemaChanges() else it.removeV26SchemaChanges()
                    it.execSQL("INSERT INTO folders(id,name,position) VALUES(1,'kept',0)")
                    if (version == 26) it.execSQL("INSERT INTO work_listening_prefs(workKey,updatedAtMs) VALUES('old',42)")
                    it.version = version
                }
                Room.databaseBuilder(app, AppDatabase::class.java, name).addMigrations(*DB_MIGRATIONS).build().use { db ->
                    val sql = db.openHelper.writableDatabase
                    assertEquals(27, sql.version)
                    assertSchemaMatchesFresh(db, app)
                    assertEquals("kept", db.folders().get(1)?.name)
                    if (version == 26) assertEquals(42L, db.history().workPref("old")?.updatedAtMs)
                    sql.query("SELECT count(*) FROM sqlite_master WHERE type='index' AND tbl_name IN ('search_history','system_collections','user_bookmarks') AND name LIKE 'index_%'").use {
                        assertTrue(it.moveToFirst())
                        assertEquals(5, it.getInt(0))
                    }
                }
            }
        }
    }

    @Test fun adoptionMovesAssetsAndPreservesSearch() = runBlocking {
        withIsolatedApp { app ->
            app.inMemoryDatabase().use { db ->
                val dao = db.history()
                val old = ContentIdentity("local:/a/b", "local:/a", TrackSource.LOCAL)
                val new = ContentIdentity("asmr:RJ01234567:key:b", "rj:RJ01234567", TrackSource.ASMR)
                dao.addBookmark(UserBookmarkEntity(contentKey = old.contentKey, workKey = old.workKey,
                    positionMs = 42, note = "note", createdAtMs = 2))
                dao.saveWorkPref(WorkListeningPrefEntity(old.workKey, old.contentKey, playbackSpeed = 1.5f, updatedAtMs = 1))
                dao.hide(HiddenWorkEntryEntity(old.workKey, "TRACK", old.contentKey, 2))
                val folder = FolderIdentity(old.workKey, listOf("A/B", "C"))
                dao.hide(HiddenWorkEntryEntity(old.workKey, "FOLDER", folder.key, 3))
                dao.saveCollection(SystemCollectionEntity("FAVORITE", new.contentKey, "TRACK", "prior",
                    sourceKind = "ASMR", addedAtMs = 3))
                for ((kind, key) in listOf("TRACK" to old.contentKey, "WORK" to old.workKey)) {
                    dao.saveCollection(SystemCollectionEntity("FAVORITE", key, kind, "title", sourceKind = "LOCAL", addedAtMs = 2))
                }
                val privacy = PrivacyPreferences(app)
                val history = SearchHistoryRepository(dao, privacy)
                history.record("all", "disabled", SearchOrigin.MANUAL_SUBMIT)
                privacy.setSearchHistoryEnabled(true)
                history.record("all", "clipboard", SearchOrigin.CLIPBOARD)
                history.record("all", "example.invalid", SearchOrigin.MANUAL_SUBMIT)
                repeat(2) { history.record("all", "music", SearchOrigin.MANUAL_SUBMIT) }
                db.withTransaction { dao.adoptIdentity(old, new, 7) }
                assertEquals(new.workKey, dao.bookmarksFor(new.contentKey).single().workKey)
                assertEquals(new.contentKey, dao.workPref(new.workKey)?.lastContentKey)
                assertNull(dao.workPref(old.workKey))
                assertEquals("music", history.recent("all").single().query)
                val sql = db.openHelper.writableDatabase
                sql.query("SELECT targetKey FROM system_collections").use {
                    assertEquals(setOf(new.contentKey, new.workKey), buildSet { while (it.moveToNext()) add(it.getString(0)) })
                }
                assertEquals(folder.copy(namespace = new.workKey).key, dao.hiddenFolders(new.workKey).single().targetKey)
                sql.query("SELECT workKey,targetKey FROM hidden_work_entries WHERE targetKind='TRACK'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(new.workKey, it.getString(0))
                    assertEquals(new.contentKey, it.getString(1))
                }
            }
        }
    }
}

private inline fun AppDatabase.use(block: (AppDatabase) -> Unit) {
    try { block(this) } finally { close() }
}
