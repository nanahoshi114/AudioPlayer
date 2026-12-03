package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.split.AudioChapterSplitEngine
import com.nanahoshi.audioplayer.data.split.AudioContainerProber
import com.nanahoshi.audioplayer.data.split.SplitFailureReason
import com.nanahoshi.audioplayer.data.split.SplitFormat
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class JaChapterSplitsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun previewProbesContentsAndPlansChaptersWithoutWritingFiles() = runBlocking {
        val file = temporary.newFile("audio.bin").apply { writeBytes(wav()) }
        val result = preview(file) { duration ->
            assertEquals(6_000L, duration)
            listOf(JaChapter(2_000, "First"), JaChapter(2_100, "Duplicate"), JaChapter(4_000, "Second"))
        }

        assertEquals(SplitFormat.WAV, result.format)
        assertEquals(file.length(), result.sourceSizeBytes)
        assertTrue(result.estimatedOutputBytes >= file.length())
        assertEquals(2_000L, result.excludedIntroMs)
        assertEquals(listOf(2_000L, 4_000L), result.slices.map { it.webStartMs })
        assertEquals(listOf(4_000L, 6_000L), result.slices.map { it.webEndMs })
        assertTrue(result.hasExistingSplits)
        assertNull(result.unsupportedReason)
        assertEquals(listOf(file.name), temporary.root.list()?.toList())
    }

    @Test fun previewReturnsSpecificFormatAndChapterFailures() = runBlocking {
        val file = temporary.newFile()
        file.writeBytes(wav(signature = "RF64"))
        val unsupported = preview(file) { error("RF64 should fail before chapter resolution") }
        assertNull(unsupported.format)
        assertEquals(TextRef.Res(R.string.ja_split_rf64_unsupported), unsupported.unsupportedReason)

        file.writeBytes(wav())
        val tooFew = preview(file) { listOf(JaChapter(1000, "Only chapter")) }
        assertEquals(SplitFormat.WAV, tooFew.format)
        assertEquals(TextRef.Res(R.string.ja_split_too_few_chapters), tooFew.unsupportedReason)
        assertTrue(tooFew.slices.isEmpty())
        assertEquals(SplitFailureReason.entries.size, SplitFailureReason.entries.map { it.splitText() }.toSet().size)
    }

    @Test fun publishedPathRejectsStagingAndOtherRootsAndCanonicalizesAliases() {
        val filesDir = temporary.newFolder()
        val root = jaSplitRoot(filesDir)
        val generation = "${UUID.randomUUID()}"
        val published = File(root, "RJ01234567/0123456789abcdef/$generation/A.wav")
        val alias = File(published.parentFile, "./A.wav")
        assertEquals(published.canonicalFile, jaPublishedSplitFile(filesDir, alias.path))
        assertNull(jaPublishedSplitFile(filesDir, File(root, "RJ01234567/staging/$generation/A.wav").path))
        assertNull(jaPublishedSplitFile(filesDir, File(filesDir, "japaneseasmr-downloads/RJ01234567/A.wav").path))
    }

    @Test fun retiredGenerationSweepKeepsFilesStillUsedByActiveJobs() {
        val filesDir = temporary.newFolder()
        val retired = File(jaSplitRoot(filesDir), "RJ01234567/0123456789abcdef/${UUID.randomUUID()}")
            .apply { mkdirs() }
        val done = File(retired, "completed.wav").apply { writeBytes(wav()) }
        val queued = File(retired, "queued.wav").apply { writeBytes(wav()) }
        val running = File(retired, "running.wav").apply { writeBytes(wav()) }

        deleteRetiredSplitFiles(
            filesDir,
            setOf(done.path, queued.path, running.path),
            setOf(queued.canonicalPath, running.canonicalPath),
        )

        assertFalse(done.exists())
        assertTrue(queued.isFile)
        assertTrue(running.isFile)
    }

    @Test fun splitTracksSortByActiveStateThenChapterThenNewestInactiveVersion() {
        val entry = JaChapterSplitEntity(
            rj = "RJ01234567", sourceKey = "source", contentVersion = "active-2", postId = "7291",
            sourcePath = "source.wav", sourceSha256 = "hash", webStartMs = 1000, webEndMs = 2000,
            actualStartUs = 1_000_000, actualEndUs = 2_000_000, chapterIndex = 2, title = "Active second",
            fileName = "second.wav", durationMs = 1000, size = 1, trackId = 1, updatedAt = 1,
        )
        val splits = listOf(
            entry.copy(chapterIndex = 1, active = false, trackId = 4, updatedAt = 10),
            entry,
            entry.copy(chapterIndex = 2, active = false, trackId = 5, updatedAt = 30),
            entry.copy(chapterIndex = 1, active = false, trackId = 3, updatedAt = 20),
            entry.copy(chapterIndex = 1, trackId = 2),
        ).map { it.copy(contentVersion = "version-${it.trackId}") }
        val tracks = (1L..6L).reversed().map { id ->
            TrackEntity(
                id = id, source = TrackSource.JAPANESE_ASMR, title = "Track $id", artist = null,
                durationMs = 1000, coverUri = null, localUri = null, bvid = null, cid = null, page = null, addedAt = 0,
            )
        }
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L), orderSplitTracks(tracks, splits).map { it.id })
    }

    private suspend fun preview(file: File, resolve: suspend (Long) -> List<JaChapter>): SplitPreview {
        val probe = AudioContainerProber()
        val preview = SplitPreview(1, "RJ01234567", "audio.bin", "Audio", null, 0, 0, emptyList(), 0, true, null)
        return preview.planFor(file, probe, AudioChapterSplitEngine(probe), resolve)
    }

    private fun wav(signature: String = "RIFF"): ByteArray {
        val dataSize = 6 * 8_000 * 2
        return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(signature.toByteArray())
            putInt(36 + dataSize)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8_000)
            putInt(16_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
        }.array()
    }
}
