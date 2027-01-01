package com.punjabbgmi.scanner

import org.junit.Assert.*
import org.junit.Test

class PboDirectorFeedBridgeTest {
    @Test
    fun registeredFeedNeedsDecodedFrameBeforeItIsAvailable() {
        val registry = PboDirectorFeedRegistry()
        val director = PboAiDirector()
        val bridge = PboDirectorFeedBridge(registry, director)
        assertTrue(bridge.register("host", "Host spectator", PboAiDirector.FeedKind.HOST_SPECTATOR))
        assertTrue(bridge.refresh(1_000L).isEmpty())
        assertTrue(bridge.onDecodedFrame("host", 1_000L))
        assertEquals("host", bridge.refresh(1_000L).single().id)
        assertEquals("host", director.evaluate(1_000L)?.programFeedId)
    }

    @Test
    fun disconnectedFeedIsNotRefreshedAsAvailable() {
        val registry = PboDirectorFeedRegistry(staleAfterMs = 500L)
        val bridge = PboDirectorFeedBridge(registry, PboAiDirector(staleAfterMs = 500L))
        bridge.register("remote", "Remote spectator", PboAiDirector.FeedKind.REMOTE_SPECTATOR)
        bridge.onDecodedFrame("remote", 1_000L)
        assertEquals(1, bridge.refresh(1_100L).size)
        assertTrue(bridge.setConnected("remote", false))
        assertTrue(bridge.refresh(1_200L).isEmpty())
    }

    @Test
    fun removalAlsoRemovesDirectorFeed() {
        val registry = PboDirectorFeedRegistry()
        val director = PboAiDirector()
        val bridge = PboDirectorFeedBridge(registry, director)
        bridge.register("host", "Host", PboAiDirector.FeedKind.HOST_SPECTATOR)
        bridge.onDecodedFrame("host", 1_000L)
        bridge.refresh(1_000L)
        bridge.remove("host")
        assertTrue(bridge.refresh(1_100L).isEmpty())
        assertNull(director.currentProgramFeedId(1_100L))
    }
}
