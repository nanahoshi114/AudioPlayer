package com.nanahoshi.audioplayer.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Migration24To25AndroidTest {
    @Test
    fun migrationPreservesV24PostsAndMatchesFreshV26Schema() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ja-chapter-v25-migration-${UUID.randomUUID()}.db"
        try {
            val seed = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
            try {
                assertEquals(27, seed.openHelper.writableDatabase.version)
            } finally {
                seed.close()
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { old ->
                old.removeV25SchemaChanges()
                old.version = 24
                old.execSQL(
                    "INSERT INTO japaneseasmr_posts(postId, rootFolderId, articleFolderId, rj, title, coverUri, publishedAt, url, refreshedAt) " +
                        "VALUES('135575', NULL, NULL, 'RJ01258546', 'Legacy JA Post', NULL, '2026-01-03', 'https://japaneseasmr.com/135575/', 500)",
                )
            }
            val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_24_25, AppDatabase.MIGRATION_25_26, AppDatabase.MIGRATION_26_27).build()
            try {
                val sql = migrated.openHelper.writableDatabase
                assertEquals(27, sql.version)

                val post = checkNotNull(migrated.japaneseAsmr().post("135575"))
                assertEquals("RJ01258546", post.rj)
                assertEquals("Legacy JA Post", post.title)
                assertEquals(500L, post.refreshedAt)
                assertNull(post.chapterState)
                assertNull(post.chapters)
                assertNull(post.chapterMediaKey)

                val postColumns = pragma(sql, "table_info", "japaneseasmr_posts").associateBy { it[1] }
                for (columnName in listOf("chapterState", "chapters", "chapterMediaKey")) {
                    val column = postColumns.getValue(columnName)
                    assertEquals("japaneseasmr_posts.$columnName must be nullable", "0", column[3])
                    assertNull("japaneseasmr_posts.$columnName must have no SQL default", column[4])
                }

                sql.query("SELECT COUNT(*) FROM japaneseasmr_chapter_splits").use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals(0, rows.getInt(0))
                }

                migrated.jaChapterSplits().saveEntries(
                    listOf(
                        JaChapterSplitEntity(
                            rj = "RJ01258546",
                            sourceKey = "source.mp3",
                            contentVersion = "v1",
                            postId = "135575",
                            sourcePath = "/source.mp3",
                            sourceSha256 = "sha256",
                            webStartMs = 0L,
                            webEndMs = 10_000L,
                            actualStartUs = 0L,
                            actualEndUs = 10_000_000L,
                            chapterIndex = 0,
                            title = "Ch1",
                            fileName = "01_Ch1.m4a",
                            localPath = "/split/01_Ch1.m4a",
                            durationMs = 10_000L,
                            size = 1024L,
                            active = true,
                            folderId = null,
                            trackId = null,
                            updatedAt = 1000L,
                        ),
                    ),
                )
                assertEquals(1, migrated.jaChapterSplits().entriesForWork("RJ01258546").size)

                val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
                try {
                    val freshSql = fresh.openHelper.writableDatabase
                    assertEquals(27, freshSql.version)
                    for (table in listOf("japaneseasmr_posts", "japaneseasmr_chapter_splits")) {
                        assertEquals(table, pragma(freshSql, "table_info", table), pragma(sql, "table_info", table))
                        assertEquals(table, pragma(freshSql, "index_list", table), pragma(sql, "index_list", table))
                    }
                    for (index in listOf(
                        "index_japaneseasmr_posts_rootFolderId",
                        "index_japaneseasmr_chapter_splits_trackId",
                        "index_japaneseasmr_chapter_splits_folderId",
                        "index_japaneseasmr_chapter_splits_localPath",
                        "index_japaneseasmr_chapter_splits_active",
                    )) {
                        assertEquals(index, pragma(freshSql, "index_info", index), pragma(sql, "index_info", index))
                    }
                } finally {
                    fresh.close()
                }
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun pragma(db: SupportSQLiteDatabase, pragma: String, name: String): Set<List<String?>> =
        db.query("PRAGMA $pragma($name)").use { rows ->
            buildSet {
                while (rows.moveToNext()) add(List(rows.columnCount) { rows.getString(it) })
            }
        }
}
