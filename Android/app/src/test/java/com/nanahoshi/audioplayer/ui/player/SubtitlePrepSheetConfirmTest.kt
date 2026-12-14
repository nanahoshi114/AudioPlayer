package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.data.SubtitlePrepOperation
import com.nanahoshi.audioplayer.data.SubtitlePrepTarget
import com.nanahoshi.audioplayer.data.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlePrepSheetConfirmTest {
    private val target = SubtitlePrepTarget(
        contentKey = "yt:AbC123",
        workKey = "yt:AbC123",
        title = "Sample Track",
        source = TrackSource.YOUTUBE,
        queueItemId = 7L,
        trackId = null,
        remoteUrl = null,
        bvid = null,
        cid = null,
        workno = "AbC123",
        fileKey = null,
    )

    private val baseFacts = SubtitlePrepFacts(
        target = target,
        readableAudio = false,
        saved = false,
        engineReady = true,
        modelReady = true,
        permissionRequired = false,
        translationReady = true,
        cloud = false,
        durationMs = 30_000L,
        supportsTempMedia = true,
    )

    @Test
    fun tempModeSkipsLibraryDownloadAndDlsiteModeCheckboxes() {
        val dlsiteTarget = target.copy(source = TrackSource.DLSITE, fileKey = "audio/01.mp3")
        val readiness = inspectReadiness(baseFacts.copy(target = dlsiteTarget))
        assertTrue(readiness.needsLibrarySave)
        assertTrue(readiness.supportsTempMedia)
        assertTrue(readiness.dlsiteNeedsModeChoice)

        assertTrue(
            canConfirmSubtitlePrep(
                readiness = readiness,
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )
        assertFalse(
            canConfirmSubtitlePrep(
                readiness = readiness,
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = false,
            ),
        )
        assertTrue(
            canConfirmSubtitlePrep(
                readiness = readiness,
                wantTranslate = false,
                librarySaveConfirmed = true,
                downloadConfirmed = true,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = DlsiteDownloadMode.ARCHIVE.name,
                useTempMedia = false,
            ),
        )
    }

    @Test
    fun tempModeStillRequiresCloudUploadAndReadinessChecks() {
        val cloudReadiness = inspectReadiness(baseFacts.copy(cloud = true))
        assertFalse(
            canConfirmSubtitlePrep(
                readiness = cloudReadiness,
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )
        assertTrue(
            canConfirmSubtitlePrep(
                readiness = cloudReadiness,
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = true,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )

        assertFalse(
            canConfirmSubtitlePrep(
                readiness = inspectReadiness(baseFacts.copy(permissionRequired = true)),
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )
        assertFalse(
            canConfirmSubtitlePrep(
                readiness = inspectReadiness(baseFacts.copy(translationReady = false)),
                wantTranslate = true,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )
        assertFalse(
            canConfirmSubtitlePrep(
                readiness = inspectReadiness(baseFacts.copy(supportsTempMedia = false)),
                wantTranslate = false,
                librarySaveConfirmed = false,
                downloadConfirmed = false,
                cloudUploadConfirmed = false,
                selectedDlsiteMode = null,
                useTempMedia = true,
            ),
        )
    }

    @Test
    fun buildPlanForTempMediaModeWithAndWithoutCloudUpload() {
        val localAsrReadiness = inspectReadiness(baseFacts.copy(cloud = false))
        val localPlan = buildConfirmedSubtitlePlan(
            readiness = localAsrReadiness,
            requestedAtMs = 1_000L,
            wantTranslate = false,
            forceRegenerate = false,
            engineId = "sensevoice",
            endpoint = null,
            useTempMedia = true,
            librarySaveConfirmed = true,
            downloadConfirmed = true,
            cloudUploadConfirmed = true,
            dlsiteMode = DlsiteDownloadMode.ARCHIVE.name,
        )
        assertTrue(localPlan.tempMediaConfirmed)
        assertEquals(setOf(SubtitlePrepOperation.TEMP_MEDIA_ONLY), localPlan.approvedOperations)
        assertFalse(localPlan.saveToLibraryConfirmed)
        assertFalse(localPlan.librarySaveConfirmed)
        assertFalse(localPlan.downloadConfirmed)
        assertNull(localPlan.dlsiteMode)
        assertFalse(localPlan.cloudUploadConfirmed)

        val cloudReadiness = inspectReadiness(baseFacts.copy(cloud = true))
        val cloudPlan = buildConfirmedSubtitlePlan(
            readiness = cloudReadiness,
            requestedAtMs = 2_000L,
            wantTranslate = true,
            forceRegenerate = true,
            engineId = "qwen-audio-3.1-asr",
            endpoint = "https://dashscope.aliyuncs.com",
            useTempMedia = true,
            librarySaveConfirmed = false,
            downloadConfirmed = false,
            cloudUploadConfirmed = true,
            dlsiteMode = null,
        )
        assertTrue(cloudPlan.tempMediaConfirmed)
        assertEquals(setOf(SubtitlePrepOperation.TEMP_MEDIA_ONLY), cloudPlan.approvedOperations)
        assertFalse(cloudPlan.saveToLibraryConfirmed)
        assertFalse(cloudPlan.librarySaveConfirmed)
        assertFalse(cloudPlan.downloadConfirmed)
        assertNull(cloudPlan.dlsiteMode)
        assertTrue(cloudPlan.cloudUploadConfirmed)
    }

    @Test
    fun buildPlanForPermanentImportAndDownloadWithDlsiteModes() {
        val dlsiteTarget = target.copy(source = TrackSource.DLSITE, fileKey = "audio/01.mp3")
        val readiness = inspectReadiness(baseFacts.copy(target = dlsiteTarget, cloud = true))

        val archivePlan = buildConfirmedSubtitlePlan(
            readiness = readiness,
            requestedAtMs = 3_000L,
            wantTranslate = false,
            forceRegenerate = false,
            engineId = "google-ai-studio",
            endpoint = "https://generativelanguage.googleapis.com/models/gemini-3.8-flash",
            useTempMedia = false,
            librarySaveConfirmed = true,
            downloadConfirmed = true,
            cloudUploadConfirmed = true,
            dlsiteMode = DlsiteDownloadMode.ARCHIVE.name,
        )
        assertFalse(archivePlan.tempMediaConfirmed)
        assertEquals(setOf(SubtitlePrepOperation.IMPORT_AND_DOWNLOAD), archivePlan.approvedOperations)
        assertTrue(archivePlan.saveToLibraryConfirmed)
        assertTrue(archivePlan.librarySaveConfirmed)
        assertTrue(archivePlan.downloadConfirmed)
        assertEquals(DlsiteDownloadMode.ARCHIVE.name, archivePlan.dlsiteMode)
        assertTrue(archivePlan.cloudUploadConfirmed)

        val partialPlan = buildConfirmedSubtitlePlan(
            readiness = readiness,
            requestedAtMs = 4_000L,
            wantTranslate = true,
            forceRegenerate = false,
            engineId = "sensevoice",
            endpoint = null,
            useTempMedia = false,
            librarySaveConfirmed = true,
            downloadConfirmed = true,
            cloudUploadConfirmed = false,
            dlsiteMode = DlsiteDownloadMode.PARTIAL.name,
        )
        assertFalse(partialPlan.tempMediaConfirmed)
        assertEquals(setOf(SubtitlePrepOperation.IMPORT_AND_DOWNLOAD), partialPlan.approvedOperations)
        assertTrue(partialPlan.saveToLibraryConfirmed)
        assertTrue(partialPlan.librarySaveConfirmed)
        assertTrue(partialPlan.downloadConfirmed)
        assertEquals(DlsiteDownloadMode.PARTIAL.name, partialPlan.dlsiteMode)
        assertFalse(partialPlan.cloudUploadConfirmed)
    }

    @Test
    fun buildPlanForExistingLocalAudioMode() {
        val localReadiness = inspectReadiness(baseFacts.copy(readableAudio = true, saved = true))
        val plan = buildConfirmedSubtitlePlan(
            readiness = localReadiness,
            requestedAtMs = 5_000L,
            wantTranslate = false,
            forceRegenerate = false,
            engineId = "parakeet",
            endpoint = null,
            useTempMedia = true,
            librarySaveConfirmed = true,
            downloadConfirmed = true,
            cloudUploadConfirmed = true,
            dlsiteMode = DlsiteDownloadMode.ARCHIVE.name,
        )
        assertFalse(plan.tempMediaConfirmed)
        assertEquals(setOf(SubtitlePrepOperation.LOCAL_AUDIO), plan.approvedOperations)
        assertFalse(plan.saveToLibraryConfirmed)
        assertFalse(plan.librarySaveConfirmed)
        assertFalse(plan.downloadConfirmed)
        assertNull(plan.dlsiteMode)
        assertFalse(plan.cloudUploadConfirmed)
    }
}
