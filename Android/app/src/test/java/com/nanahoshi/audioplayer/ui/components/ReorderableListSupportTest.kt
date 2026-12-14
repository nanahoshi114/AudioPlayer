package com.nanahoshi.audioplayer.ui.components

import org.junit.Assert.*
import org.junit.Test

class ReorderableListSupportTest {
    private data class Item(val id: Long)

    private fun items(vararg ids: Long) = ids.map(::Item)

    @Test fun normalDragCommitsAndSettlesWhenSourceMatches() {
        val commits = mutableListOf<List<Long>>()
        val initial = items(1L, 2L, 3L)
        val state = OptimisticReorderListState(initial, Item::id)
        state.updateHost(initial, enabled = true, onCommit = commits::add)

        state.onDragStarted()
        assertTrue(state.onMove(0, 1))
        state.onDragStopped()

        assertEquals(listOf(listOf(2L, 1L, 3L)), commits)
        assertEquals(listOf(2L, 1L, 3L), state.pendingOrder)
        assertEquals(listOf(2L, 1L, 3L), state.items.map(Item::id))

        val committed = items(2L, 1L, 3L)
        state.updateHost(committed, enabled = true, onCommit = commits::add)
        state.syncWithSource(committed, enabled = true)
        assertNull(state.pendingOrder)
        assertEquals(listOf(2L, 1L, 3L), state.items.map(Item::id))
    }

    @Test fun rapidReverseDragEmitsCompensatingCommitAndAvoidsFlicker() {
        val commits = mutableListOf<List<Long>>()
        val initial = items(1L, 2L, 3L)
        val state = OptimisticReorderListState(initial, Item::id)
        state.updateHost(initial, enabled = true, onCommit = commits::add)

        // First drag: A,B,C -> B,A,C.
        state.onDragStarted()
        assertTrue(state.onMove(0, 1))
        state.onDragStopped()
        assertEquals(listOf(listOf(2L, 1L, 3L)), commits)

        // Before Room emits B,A,C, drag immediately back to A,B,C.
        state.onDragStarted()
        assertTrue(state.onMove(1, 0))
        state.onDragStopped()
        assertEquals(listOf(listOf(2L, 1L, 3L), listOf(1L, 2L, 3L)), commits)
        assertEquals(listOf(1L, 2L, 3L), state.pendingOrder)
        assertEquals(listOf(1L, 2L, 3L), state.items.map(Item::id))

        // Intermediate Room emission [2, 1, 3] arrives: optimistic UI must remain at [1, 2, 3].
        val intermediate = items(2L, 1L, 3L)
        state.updateHost(intermediate, enabled = true, onCommit = commits::add)
        state.syncWithSource(intermediate, enabled = true)
        assertEquals(listOf(1L, 2L, 3L), state.pendingOrder)
        assertEquals(listOf(1L, 2L, 3L), state.items.map(Item::id))

        // Final Room emission [1, 2, 3] arrives and settles pending state.
        state.updateHost(initial, enabled = true, onCommit = commits::add)
        state.syncWithSource(initial, enabled = true)
        assertNull(state.pendingOrder)
        assertEquals(listOf(1L, 2L, 3L), state.items.map(Item::id))
    }

    @Test fun membershipChangeCancelsPendingOrder() {
        val commits = mutableListOf<List<Long>>()
        val initial = items(1L, 2L, 3L)
        val state = OptimisticReorderListState(initial, Item::id)
        state.updateHost(initial, enabled = true, onCommit = commits::add)

        state.onDragStarted()
        assertTrue(state.onMove(0, 1))
        state.onDragStopped()
        assertEquals(listOf(2L, 1L, 3L), state.pendingOrder)

        val mutated = items(1L, 2L, 3L, 4L)
        state.updateHost(mutated, enabled = true, onCommit = commits::add)
        state.syncWithSource(mutated, enabled = true)
        assertNull(state.pendingOrder)
        assertEquals(listOf(1L, 2L, 3L, 4L), state.items.map(Item::id))
    }
}
