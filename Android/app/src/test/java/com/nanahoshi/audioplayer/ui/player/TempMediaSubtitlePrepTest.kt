package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class TempMediaSubtitlePrepTest {
    private val target = SubtitlePrepTarget("yt:X", "yt:X", "song", TrackSource.YOUTUBE, 1, null,
        null, null, null, "X", null)
    private val facts = SubtitlePrepFacts(target, false, false, true, true, false, true, true, 0, supportsTempMedia = true)
    private val ready = inspectReadiness(facts)
    private val plan = ConfirmedSubtitlePlan(target, 10, true, false, "engine", "endpoint", false, true, null,
        tempMediaConfirmed = true)
    private fun decide(p: ConfirmedSubtitlePlan = plan, r: SubtitlePrepReadiness = ready, key: String = target.contentKey) =
        subtitleDecision(p, r, key, "engine", "endpoint")

    @Test fun temporaryScopeNeverGrantsImport() {
        assertTrue(ready.supportsTempMedia)
        assertEquals(SubtitleDecision.TEMP_MEDIA, decide())
        val pinned = plan.pinScope(ready)
        assertEquals(setOf(SubtitlePrepOperation.TEMP_MEDIA_ONLY), pinned.approvedOperations)
        assertEquals(SubtitleDecision.TEMP_MEDIA, decide(pinned))
        assertEquals(SubtitleDecision.RECHECK, decide(pinned, ready.copy(supportsTempMedia = false)))
        assertEquals(SubtitleDecision.RECHECK, decide(plan.copy(approvedOperations = setOf(SubtitlePrepOperation.DOWNLOAD_ONLY))))
        assertEquals(SubtitleDecision.IMPORT_AND_DOWNLOAD, decide(plan.copy(tempMediaConfirmed = false,
            librarySaveConfirmed = true, downloadConfirmed = true).pinScope(ready)))
        assertFalse(inspectReadiness(facts.copy(saved = true)).supportsTempMedia)
        assertFalse(inspectReadiness(facts.copy(readableAudio = true)).supportsTempMedia)
    }

    @Test fun permanentDownloadCannotSwitchToTempOrLocalOnRecheck() {
        val permanent = plan.copy(tempMediaConfirmed = false, librarySaveConfirmed = true,
            downloadConfirmed = true).pinScope(ready)
        assertEquals(setOf(SubtitlePrepOperation.IMPORT_AND_DOWNLOAD), permanent.approvedOperations)
        assertEquals(SubtitleDecision.IMPORT_AND_DOWNLOAD, decide(permanent))
        assertEquals(SubtitleDecision.RECHECK, decide(permanent, inspectReadiness(facts.copy(readableAudio = true))))
        assertEquals(SubtitleDecision.RECHECK, decide(permanent.copy(librarySaveConfirmed = false, tempMediaConfirmed = true)))
        assertEquals(SubtitleDecision.RECHECK, decide(plan.pinScope(ready), inspectReadiness(facts.copy(saved = true))))
    }

    @Test fun tempDoesNotBypassUploadOrReadiness() {
        assertEquals(SubtitleDecision.WRONG_TARGET, decide(key = "yt:Y"))
        for (p in listOf(plan.copy(cloudUploadConfirmed = false), plan.copy(endpoint = null),
            plan.copy(engineId = "other"), plan.copy(tempMediaConfirmed = false))) {
            assertEquals(SubtitleDecision.RECHECK, decide(p))
        }
        for (r in listOf(ready.copy(translationReady = false), ready.copy(localModelReady = false),
            ready.copy(asrEngineReady = false), ready.copy(needsLocalNetworkPermission = true))) {
            assertEquals(SubtitleDecision.RECHECK, decide(r = r))
        }
        assertEquals(SubtitleDecision.TEMP_MEDIA, decide(plan.copy(cloudUploadConfirmed = false), ready.copy(isCloudEngine = false)))
    }
}
