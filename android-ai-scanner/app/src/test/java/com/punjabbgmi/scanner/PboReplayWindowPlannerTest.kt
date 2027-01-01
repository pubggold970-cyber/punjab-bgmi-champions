package com.punjabbgmi.scanner

import org.junit.Assert.*
import org.junit.Test

class PboReplayWindowPlannerTest {
    private fun event(
        id: String,
        at: Long,
        confidence: Float = 0.95f,
        kind: PboAiDirector.EventKind = PboAiDirector.EventKind.KILL
    ) = PboAiDirector.FightEvent(
        id, "host", kind, "Team A", "Player A", confidence, at
    )

    @Test
    fun createsPreAndPostEventWindowAndReleasesOnlyAfterPostRoll() {
        val planner = PboReplayWindowPlanner(preRollMs = 8_000L, postRollMs = 3_000L)
        assertTrue(planner.onEvent(event("k1", 20_000L), 20_000L))
        val window = planner.pendingWindows().single()
        assertEquals(12_000L, window.startAtMs)
        assertEquals(23_000L, window.endAtMs)
        assertTrue(planner.takeReady(22_999L).isEmpty())
        assertEquals(listOf("k1"), planner.takeReady(23_000L).single().eventIds)
        assertTrue(planner.takeReady(30_000L).isEmpty())
    }

    @Test
    fun nearbyEventsMergeIntoOneHighlightWindow() {
        val planner = PboReplayWindowPlanner(preRollMs = 5_000L, postRollMs = 4_000L)
        assertTrue(planner.onEvent(event("k1", 20_000L), 20_000L))
        assertTrue(planner.onEvent(event("k2", 22_000L, kind = PboAiDirector.EventKind.KNOCK), 22_000L))
        val window = planner.pendingWindows().single()
        assertEquals(15_000L, window.startAtMs)
        assertEquals(26_000L, window.endAtMs)
        assertEquals(listOf("k1", "k2"), window.eventIds)
        assertEquals(2, window.labels.size)
    }

    @Test
    fun duplicateLowConfidenceFutureAndStaleEventsAreRejected() {
        val planner = PboReplayWindowPlanner(maxEventAgeMs = 6_000L)
        assertFalse(planner.onEvent(event("low", 10_000L, 0.4f), 10_000L))
        assertFalse(planner.onEvent(event("future", 10_001L), 10_000L))
        assertFalse(planner.onEvent(event("old", 1_000L), 10_000L))
        assertTrue(planner.onEvent(event("once", 10_000L), 10_000L))
        assertFalse(planner.onEvent(event("once", 10_000L), 10_001L))
        assertEquals(1, planner.pendingWindows().size)
    }

    @Test
    fun pendingQueueRemainsBounded() {
        val planner = PboReplayWindowPlanner(
            preRollMs = 0L, postRollMs = 1_000L,
            mergeGapMs = 0L, maxPendingWindows = 2
        )
        assertTrue(planner.onEvent(event("a", 10_000L), 10_000L))
        assertTrue(planner.onEvent(event("b", 20_000L), 20_000L))
        assertTrue(planner.onEvent(event("c", 30_000L), 30_000L))
        assertEquals(listOf("b", "c"), planner.pendingWindows().map { it.eventIds.single() })
    }
}
