package com.nanahoshi.audioplayer.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.playback.LoadedSubtitles
import com.nanahoshi.audioplayer.playback.SubtitleCue
import com.nanahoshi.audioplayer.playback.SubtitleDisplayMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubtitleTranslationActionAndroidTest {
    @get:Rule val compose = createComposeRule()

    @Test fun nativeSimplifiedGeneratedSimplifiedAndOtherLanguagesUpdateTheAction() {
        val subtitles = mutableStateOf(LoadedSubtitles(listOf(SubtitleCue(0, 1000, "你好")), false, false, language = "zh-CN"))
        val translating = mutableStateOf(false)
        compose.setContent {
            val loaded = subtitles.value
            MaterialTheme {
                SubtitleReader(
                    mediaId = 1, cues = loaded.cues, positionMs = 0, displayMode = SubtitleDisplayMode.TRANSLATED,
                    translating = translating.value, canDelete = loaded.generated,
                    onDisplayMode = {}, onTranslate = {}, onStop = {},
                    polishing = false, onPolish = {}, onStopPolish = {}, onDelete = {},
                    onSeek = {}, onBack = {}, canTranslate = loaded.canTranslate,
                )
            }
        }
        compose.onNodeWithText("生成翻译").assertDoesNotExist()
        compose.runOnIdle {
            subtitles.value = LoadedSubtitles(listOf(SubtitleCue(0, 1000, "ありがとう")), false, false, language = "ja")
        }
        compose.onNodeWithText("生成翻译").assertIsDisplayed()
        compose.runOnIdle {
            subtitles.value = LoadedSubtitles(listOf(SubtitleCue(0, 1000,
                "这是我们为你准备的简体中文字幕，希望你听完以后能够轻松地入睡。")), false, true)
        }
        compose.onNodeWithText("生成翻译").assertDoesNotExist()
        compose.runOnIdle {
            subtitles.value = LoadedSubtitles(listOf(SubtitleCue(0, 1000, "大家晚上好")), false, false)
        }
        compose.onNodeWithText("生成翻译").assertIsDisplayed()
        compose.runOnIdle {
            subtitles.value = LoadedSubtitles(listOf(SubtitleCue(0, 1000, "おやすみ", "晚安")), false, true)
        }
        compose.onNodeWithText("生成翻译").assertDoesNotExist()
        compose.onNodeWithText("润色").assertIsDisplayed()
        compose.onNodeWithText("中文").assertIsDisplayed()
        compose.onNodeWithText("原文").assertIsDisplayed()
        compose.runOnIdle { translating.value = true }
        compose.onNodeWithText("中止").assertIsDisplayed()
    }

    @Test fun originalLanguageLabelAndEmptyStateActionsRenderCorrectly() {
        val cues = mutableStateOf(emptyList<SubtitleCue>())
        val disabledByUser = mutableStateOf(false)
        val whisperJob = mutableStateOf<WhisperJobEntity?>(null)
        val subtitleLoading = mutableStateOf(false)
        val generatedEmpty = mutableStateOf(false)
        fun assertInlineActionsAbsent() {
            compose.onNodeWithText("生成字幕和翻译").assertDoesNotExist()
            compose.onNodeWithText("生成字幕").assertDoesNotExist()
            compose.onNodeWithText("选择字幕").assertDoesNotExist()
        }
        compose.setContent {
            MaterialTheme {
                SubtitleReader(
                    mediaId = 2,
                    cues = cues.value,
                    positionMs = 0,
                    displayMode = SubtitleDisplayMode.ORIGINAL,
                    translating = false,
                    canDelete = false,
                    onDisplayMode = {},
                    onTranslate = {},
                    onStop = {},
                    polishing = false,
                    onPolish = {},
                    onStopPolish = {},
                    onDelete = {},
                    onSeek = {},
                    onBack = {},
                    canTranslate = false,
                    whisperJob = whisperJob.value,
                    canSelectSubtitle = true,
                    disabledByUser = disabledByUser.value,
                    originalLanguageLabel = "日语",
                    subtitleLoading = subtitleLoading.value,
                    generatedEmpty = generatedEmpty.value,
                    canGenerate = true,
                )
            }
        }
        compose.onNodeWithText("生成字幕和翻译").assertIsDisplayed()
        compose.onNodeWithText("生成字幕").assertIsDisplayed()
        compose.onNodeWithText("选择字幕").assertIsDisplayed()

        compose.runOnIdle { disabledByUser.value = true }
        assertInlineActionsAbsent()

        compose.runOnIdle {
            disabledByUser.value = false
            whisperJob.value = WhisperJobEntity(
                id = 1L,
                title = "track.mp3",
                fingerprint = "fp",
                trackId = null,
                localPath = null,
                remoteJobId = null,
                status = DownloadStatus.RUNNING,
                progress = 0.5f,
                error = null,
                awaitRemoteUrl = null,
            )
        }
        assertInlineActionsAbsent()

        compose.runOnIdle {
            whisperJob.value = null
            subtitleLoading.value = true
        }
        assertInlineActionsAbsent()

        compose.runOnIdle {
            subtitleLoading.value = false
            generatedEmpty.value = true
        }
        assertInlineActionsAbsent()

        compose.runOnIdle {
            generatedEmpty.value = false
            cues.value = listOf(SubtitleCue(0, 1000, "おやすみ", "晚安"))
        }
        compose.onNodeWithText("原文 · 日语").assertIsDisplayed()
    }
}
