package com.punjabbgmi.scanner

import org.junit.Assert.*
import org.junit.Test

class PboAiDirectorTest {
    private fun feed(id: String, kind: PboAiDirector.FeedKind, now: Long = 10_000L) =
        PboAiDirector.Feed(id, id, kind, true, now)

    @Test
    fun manualTakeRequiresFreshConnectedFeed() {
        val director = PboAiDirector()
        director.updateFeed(feed("guest", PboAiDirector.FeedKind.GUEST_CAMERA))
        assertNull(director.manualTake("guest", 20_000L))
        assertNotNull(director.manualTake("guest", 10_000L))
    }

    @Test
    fun duplicateKillEventCannotTriggerSecondDecision() {
        val director = PboAiDirector(minimumShotMs = 0, switchCooldownMs = 0)
        director.updateFeed(feed("host", PboAiDirector.FeedKind.HOST_SPECTATOR))
        director.updateFeed(feed("remote", PboAiDirector.FeedKind.REMOTE_SPECTATOR))
        director.manualTake("host", 10_000L)
        director.returnToAuto()
        val event = PboAiDirector.FightEvent(
            "kill-1", "remote", PboAiDirector.EventKind.KILL,
            "Team B", "Player B", 0.95f, 10_100L
        )
        assertNotNull(director.submitEvent(event, 10_100L))
        assertNull(director.submitEvent(event, 10_101L))
    }

    @Test
    fun lowConfidenceOrStaleEventIsIgnored() {
        val director = PboAiDirector(minimumShotMs = 0, switchCooldownMs = 0)
        director.updateFeed(feed("host", PboAiDirector.FeedKind.HOST_SPECTATOR))
        director.updateFeed(feed("remote", PboAiDirector.FeedKind.REMOTE_SPECTATOR))
        director.manualTake("host", 10_000L)
        director.returnToAuto()
        val low = PboAiDirector.FightEvent(
            "low", "remote", PboAiDirector.EventKind.KNOCK,
            null, null, 0.4f, 10_100L
        )
        val stale = low.copy(eventId = "stale", confidence = 0.9f, occurredAtMs = 1L)
        assertNull(director.submitEvent(low, 10_100L))
        assertNull(director.submitEvent(stale, 10_100L))
    }

    @Test
    fun disconnectedProgramFallsBackToHostFeed() {
        val director = PboAiDirector()
        director.updateFeed(feed("host", PboAiDirector.FeedKind.HOST_SPECTATOR))
        director.updateFeed(feed("remote", PboAiDirector.FeedKind.REMOTE_SPECTATOR))
        assertNotNull(director.manualTake("remote", 10_000L))
        director.updateFeed(feed("remote", PboAiDirector.FeedKind.REMOTE_SPECTATOR).copy(connected = false))
        val fallback = director.evaluate(10_200L)
        assertEquals("host", fallback?.programFeedId)
    }

    @Test
    fun manualModeBlocksAutomaticSwitching() {
        val director = PboAiDirector(minimumShotMs = 0, switchCooldownMs = 0)
        director.updateFeed(feed("host", PboAiDirector.FeedKind.HOST_SPECTATOR))
        director.updateFeed(feed("remote", PboAiDirector.FeedKind.REMOTE_SPECTATOR))
        director.manualTake("host", 10_000L)
        val event = PboAiDirector.FightEvent(
            "knock-1", "remote", PboAiDirector.EventKind.KNOCK,
            null, null, 0.95f, 10_100L
        )
        assertNull(director.submitEvent(event, 10_100L))
        assertEquals("host", director.currentProgramFeedId(10_100L))
    }
}
