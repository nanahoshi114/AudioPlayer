package com.nanahoshi.audioplayer.data.split

import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

class AudioChapterSplitEngine(
    private val prober: AudioContainerProber = AudioContainerProber(),
    private val planner: ChapterSlicePlanner = ChapterSlicePlanner(),
) {
    suspend fun split(
        source: File,
        chapters: List<JaChapter>,
        outputDir: File,
        listener: SplitProgressListener? = null,
    ): List<SplitOutput> {
        val probe = prober.probe(source)
        val plan = planner.plan(chapters, probe.durationMs)
        return split(source, probe, plan.slices, outputDir, listener)
    }

    internal suspend fun plan(source: File, probe: AudioContainerProbe, chapters: List<JaChapter>): ChapterPlan =
        withContext(Dispatchers.IO) {
            val plan = planner.plan(chapters, probe.durationMs)
            if (probe.format == SplitFormat.MP3) {
                val context = currentCoroutineContext()
                readSource {
                    RandomAccessFile(source, "r").use { validateMp3Boundaries(it, plan.slices) { context.ensureActive() } }
                }
            }
            plan
        }

    internal suspend fun split(
        source: File,
        probe: AudioContainerProbe,
        slices: List<ChapterSlice>,
        outputDir: File,
        listener: SplitProgressListener? = null,
    ): List<SplitOutput> {
        val names = planner.buildChapterFileNames(slices, probe.extension)
        val splitter = when (probe.format) {
            SplitFormat.WAV -> WavChapterSplitter()
            SplitFormat.M4A -> M4aChapterSplitter()
            SplitFormat.MP3 -> Mp3ChapterSplitter()
        }
        return splitter.split(source, slices, outputDir, names, listener)
    }
}
