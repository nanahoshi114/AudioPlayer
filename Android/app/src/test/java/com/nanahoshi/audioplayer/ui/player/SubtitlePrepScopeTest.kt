package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class SubtitlePrepScopeTest {
    private val target = SubtitlePrepTarget("yt:X", "yt:X", "song", TrackSource.YOUTUBE, 1, null,
        null, null, null, "X", null)
    private val facts = SubtitlePrepFacts(target, false, true, true, true, false, true, false, 0)
    private val legacy = ConfirmedSubtitlePlan(target, 10, false, false, "model", null, true, false, null)

    @Test fun lostCounterpartRequiresNewImportApprovalEvenWithLegacyCheckbox() {
        val saved = inspectReadiness(facts)
        val missing = inspectReadiness(facts.copy(saved = false))
        val download = legacy.pinScope(saved)
        assertEquals(SubtitleDecision.DOWNLOAD, subtitleDecision(download, saved, target.contentKey, "model", null))
        assertEquals(SubtitleDecision.RECHECK, subtitleDecision(download, missing, target.contentKey, "model", null))
        val explicit = legacy.copy(approvedOperations = setOf(SubtitlePrepOperation.DOWNLOAD_ONLY))
        assertEquals(SubtitleDecision.RECHECK, subtitleDecision(explicit, missing, target.contentKey, "model", null))
        val noSave = legacy.copy(librarySaveConfirmed = false, downloadConfirmed = true)
        assertEquals(SubtitleDecision.RECHECK, subtitleDecision(noSave, missing, target.contentKey, "model", null))
    }

    @Test fun reinspectionUsesOnlyFrozenTargetAndRejectsMismatchedPendingRequest() {
        assertSame(target, parkedTarget(target, legacy) { it.contentKey })
        assertNull(parkedTarget(target.copy(contentKey = "yt:Y"), legacy) { it.contentKey })
        assertNull(parkedTarget<SubtitlePrepTarget>(null, legacy) { it.contentKey })
        assertSame(target, parkedTarget(target, null) { it.contentKey })
    }

    @Test fun dlsiteOriginalOnlyCannotRequestPartialDownload() {
        val dl = target.copy(source = TrackSource.DLSITE)
        val ready = inspectReadiness(facts.copy(target = dl))
        assertFalse(ready.partialDownloadSupported)
        val plan = legacy.copy(target = dl, dlsiteMode = DlsiteDownloadMode.PARTIAL.name)
        assertEquals(SubtitleDecision.RECHECK, subtitleDecision(plan, ready, dl.contentKey, "model", null))
    }
}
