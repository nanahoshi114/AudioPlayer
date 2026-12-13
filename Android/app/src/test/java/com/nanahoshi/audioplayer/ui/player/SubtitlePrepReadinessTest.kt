package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.data.ConfirmedSubtitlePlan
import com.nanahoshi.audioplayer.data.SubtitlePrepTarget
import com.nanahoshi.audioplayer.data.TrackSource
import org.junit.Assert.*
import org.junit.Test

class SubtitlePrepReadinessTest {
    private val target = SubtitlePrepTarget("yt:AbC", "yt:AbC", "song", TrackSource.YOUTUBE,
        12, null, null, null, null, "AbC", null)
    private val facts = SubtitlePrepFacts(target, false, false, true, true, false, true, false, 45000)
    private val plan = ConfirmedSubtitlePlan(target, 123, false, false, "model", null, false, false, null)

    private fun decision(
        data: SubtitlePrepFacts = facts,
        request: ConfirmedSubtitlePlan = plan,
        key: String? = target.contentKey,
        confirmed: Boolean = false,
    ) = subtitleDecision(request, inspectReadiness(data), key, "model", null, confirmed)

    @Test fun inspectionIsRepeatableAndCannotSubmitOrAuthorize() {
        val first = inspectReadiness(facts)
        repeat(10) { assertEquals(first, inspectReadiness(facts)) }
        assertTrue(first.needsLibrarySave)
        assertTrue(first.needsDownload)
        assertEquals(45000L, first.estimatedDurationMs)
        assertEquals(SubtitleDecision.RECHECK, decision())
    }

    @Test fun readableDetachedAudioDoesNotNeedAnImport() {
        val local = facts.copy(readableAudio = true)
        assertFalse(inspectReadiness(local).needsLibrarySave)
        assertFalse(inspectReadiness(local).needsDownload)
        assertEquals(SubtitleDecision.LOCAL, decision(local))
    }

    @Test fun libraryAndUploadPermissionsAreIndependent() {
        val cloud = facts.copy(cloud = true)
        val save = plan.copy(saveToLibraryConfirmed = true)
        assertEquals(SubtitleDecision.RECHECK, decision(cloud, save))
        assertEquals(SubtitleDecision.RECHECK, decision(cloud, plan.copy(cloudUploadConfirmed = true)))
        assertEquals(SubtitleDecision.RECHECK, decision(cloud.copy(readableAudio = true)))
        assertEquals(SubtitleDecision.IMPORT_AND_DOWNLOAD, decision(cloud, save.copy(cloudUploadConfirmed = true)))
        assertEquals(SubtitleDecision.DOWNLOAD, decision(facts.copy(saved = true), save))
    }

    @Test fun switchingTracksRequiresConfirmationOfTheOriginalOnly() {
        val local = facts.copy(readableAudio = true)
        assertEquals(SubtitleDecision.WRONG_TARGET, decision(local, key = "yt:abc"))
        assertEquals(SubtitleDecision.WRONG_TARGET, decision(local, key = null))
        assertEquals(SubtitleDecision.LOCAL, decision(local, key = "yt:abc", confirmed = true))
        assertEquals(SubtitleDecision.RECHECK, decision(local, plan.copy(target = target.copy(contentKey = "yt:abc")), confirmed = true))
        assertEquals(SubtitleDecision.RECHECK, decision(local.copy(cloud = true), confirmed = true))
    }

    @Test fun staleEndpointMissingPermissionAndMissingFilesBlockExecution() {
        val save = plan.copy(saveToLibraryConfirmed = true, cloudUploadConfirmed = true)
        assertEquals(SubtitleDecision.RECHECK, decision(facts, save.copy(endpoint = "https://example.org")))
        assertEquals(SubtitleDecision.RECHECK, decision(facts.copy(permissionRequired = true), save))
        assertEquals(SubtitleDecision.RECHECK, decision(facts.copy(modelReady = false), save))
        assertEquals(SubtitleDecision.RECHECK, decision(facts.copy(translationReady = false), save.copy(wantTranslate = true)))
        for (reason in listOf("split", "original")) {
            val missing = facts.copy(missingJaFile = true, blockingReason = reason)
            assertEquals(reason, inspectReadiness(missing).blockingReason)
            assertFalse(inspectReadiness(missing).needsDownload)
            assertEquals(SubtitleDecision.RECHECK, decision(missing, save))
        }
    }

    @Test fun dlsiteRequiresAValidDownloadMode() {
        val dl = target.copy(source = TrackSource.DLSITE)
        val data = facts.copy(target = dl)
        val save = plan.copy(target = dl, saveToLibraryConfirmed = true)
        assertEquals(SubtitleDecision.RECHECK, decision(data, save))
        assertEquals(SubtitleDecision.RECHECK, decision(data, save.copy(dlsiteMode = "invalid")))
        assertEquals(SubtitleDecision.IMPORT_AND_DOWNLOAD, decision(data, save.copy(dlsiteMode = "ARCHIVE")))
    }
}
