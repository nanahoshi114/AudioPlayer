package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.playback.PlaybackRecoveryOption.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackFailureRecoveryResolverTest {
    private val current = RecoveryTrack(1, 9, "RJ01234567", TrackSource.ASMR, "Work", "Intro.wav", 5000, "file:///a")
    private val alt = current.copy(
        id = 2, workId = 10, catalog = "rj01234567", source = TrackSource.DLSITE,
        title = "Intro.mp3", durationMs = 4500, local = null, remote = "dlsite://audio?trackId=2",
    )
    private val resolver = PlaybackFailureRecoveryResolver { emptySet() }

    @Test fun localFirstAndNeverFailingFileOrAlias() = runBlocking {
        val sibling = current.copy(id = 3, local = "file:///b")
        val plan = resolver.resolve(current, "/a", listOf(alt, sibling))
        assertEquals(LocalCopy(3, 9, "Intro.wav", "file:///b"), plan.options.first())
        assertEquals(3, plan.options.size)
        assertEquals(1L, (resolver.resolve(current, null, listOf(alt)).options.first() as LocalCopy).trackId)
    }

    @Test fun equivalentLocalCopiesKeepOnlyTheFirstTarget() = runBlocking {
        val first = current.copy(id = 3, local = "/audio/dir/../a.mp3")
        val alias = current.copy(id = 4, local = "file:///audio/a.mp3")
        val plan = resolver.resolve(current, current.local, listOf(first, alias))
        assertEquals(
            listOf(LocalCopy(3, 9, first.title, "/audio/dir/../a.mp3")),
            plan.options.filterIsInstance<LocalCopy>(),
        )
    }

    @Test fun publishingSamePlanAfterResetAdvancesGeneration() {
        val gate = PlaybackFailureRecoveryState()
        val plan = PlaybackRecoveryPlan(1, 9, null, listOf(OpenWorkDetails(9)))
        fun publish(): Long {
            val request = gate.reset("1")
            gate.publish(request, "1", plan)
            val generation = checkNotNull(gate.plan.value).generation
            assertEquals(request, generation)
            return generation
        }
        val first = publish()
        assertTrue(publish() > first)
    }

    @Test fun remoteFailureExcludesLocalCopyOnlyForDlsite() {
        val failing = "remote://audio/1"
        val dlsite = current.copy(source = TrackSource.DLSITE)
        assertEquals(setOf(dlsite.local), dlsite.failedLocalCopies(failing))
        assertTrue(current.failedLocalCopies(failing).isEmpty())
    }

    @Test fun hiddenSnapshotsExcludeBothLocalAndAlternativeTracks() = runBlocking {
        val filtered = PlaybackFailureRecoveryResolver { if (it == 10L) setOf(2L) else setOf(1L) }
        assertEquals(listOf(OpenWorkDetails(9)), filtered.resolve(current, null, listOf(alt)).options)
    }

    @Test fun crossSourceIsExplicitAndDeltaRequiresBothDurations() = runBlocking {
        val option = resolver.resolve(current, current.local, listOf(alt)).options.first() as AltSourceTrack
        assertFalse(option.sameVersion)
        assertEquals(500L, option.durationDeltaMs)
        assertEquals(10L, option.workId)
        val unknown = resolver.resolve(current, current.local, listOf(alt.copy(durationMs = 0)))
        assertNull((unknown.options.first() as AltSourceTrack).durationDeltaMs)
    }

    @Test fun detailsOnlyForUntrustedOrMissingTargets() = runBlocking {
        val invalid = listOf(
            alt.copy(catalog = "RJ1234567"), alt.copy(id = 3, remote = null), alt.copy(id = 4, title = "Outro"),
        )
        assertEquals(listOf(OpenWorkDetails(9)), resolver.resolve(current, current.local, invalid).options)
        assertEquals(listOf(OpenWorkDetails(9)), resolver.resolve(current.copy(local = null), alt.remote, listOf(alt)).options)
        assertTrue(resolver.resolve(current.copy(workId = 0), current.local, emptyList()).options.isEmpty())
    }

    @Test fun resetTrackChangeAndNewFailureDropLateResults() {
        val gate = PlaybackFailureRecoveryState()
        val plan = PlaybackRecoveryPlan(1, 9, null, listOf(OpenWorkDetails(9)))
        val first = gate.reset("1")
        gate.publish(first, "1", plan)
        assertEquals(plan.copy(generation = first), gate.plan.value)
        gate.trackChanged("2")
        gate.publish(first, "1", plan)
        assertNull(gate.plan.value)
        val second = gate.reset("1")
        gate.publish(first, "1", plan)
        gate.publish(second, "2", plan)
        assertNull(gate.plan.value)
        gate.publish(second, "1", plan)
        gate.reset()
        gate.publish(second, "1", plan)
        assertNull(gate.plan.value)
    }

    @Test fun logicalFailureExcludesCachedCopyAndAliases() = runBlocking {
        val alias = current.copy(id = 3, local = "/dir/../a")
        val other = current.copy(id = 4, local = "/b")
        for (scheme in listOf("asmr", "dlsite", "youtube")) {
            val failing = "$scheme://audio/1"
            val plan = resolver.resolve(
                current, failing, listOf(alias, other),
                additionalExcludedUris = current.failedLocalCopies(failing),
            )
            assertEquals(listOf(4L), plan.options.filterIsInstance<LocalCopy>().map { it.trackId })
        }
        assertTrue(current.failedLocalCopies("https://example.org/audio").isEmpty())
    }

    @Test fun localReferencesNormalizeParentSegmentsAndFileUris() {
        assertTrue(sameLocalReference("/music/tmp/../a b", "file:///music/a%20b"))
        assertTrue(sameLocalReference("file:///music/tmp/../a", "/music/a"))
        assertFalse(sameLocalReference("file:///music/tmp/../a", "/music/tmp/a"))
    }

    @Test fun detailsPreserveBiliVideoTarget() = runBlocking {
        val plan = resolver.resolve(current, current.local, emptyList(), isBiliVideo = true)
        assertEquals(listOf(OpenWorkDetails(9, isBiliVideo = true)), plan.options)
    }

    @Test fun resetInvalidatesCapturedGeneration() {
        val gate = PlaybackFailureRecoveryState()
        val first = gate.reset("1")
        assertEquals(first, gate.currentGeneration())
        assertTrue(gate.matches(first))
        val next = gate.reset()
        assertFalse(gate.matches(first))
        assertTrue(gate.matches(next))
    }
}
