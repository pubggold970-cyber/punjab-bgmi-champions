package com.punjabbgmi.scanner

import org.junit.Assert.*
import org.junit.Test

class PboDirectorFeedRegistryTest {
    @Test
    fun registeredSourceIsNotAvailableUntilARealFrameArrives() {
        val registry = PboDirectorFeedRegistry()
        assertTrue(registry.register("host", "Host screen", PboAiDirector.FeedKind.HOST_SPECTATOR))
        assertTrue(registry.available(1_000L).isEmpty())
        assertTrue(registry.reportFrame("host", 1_000L))
        assertEquals("host", registry.available(1_000L).single().id)
    }

    @Test
    fun staleOrFutureFramesAreNotAvailable() {
        val registry = PboDirectorFeedRegistry(staleAfterMs = 500L)
        registry.register("remote", "Remote observer", PboAiDirector.FeedKind.REMOTE_SPECTATOR)
        registry.reportFrame("remote", 1_000L)
        assertTrue(registry.available(1_501L).isEmpty())
        assertTrue(registry.available(999L).isEmpty())
    }

    @Test
    fun disconnectedSourceIsHiddenAndCanRecover() {
        val registry = PboDirectorFeedRegistry()
        registry.register("host", "Host screen", PboAiDirector.FeedKind.HOST_SPECTATOR)
        registry.reportFrame("host", 1_000L)
        assertTrue(registry.setConnected("host", false))
        assertTrue(registry.available(1_100L).isEmpty())
        assertTrue(registry.setConnected("host", true))
        assertEquals("host", registry.available(1_100L).single().id)
    }

    @Test
    fun outOfOrderFrameDoesNotReplaceLatestFrameTime() {
        val registry = PboDirectorFeedRegistry()
        registry.register("remote", "Remote observer", PboAiDirector.FeedKind.REMOTE_SPECTATOR)
        assertTrue(registry.reportFrame("remote", 2_000L))
        assertFalse(registry.reportFrame("remote", 1_900L))
        assertEquals(2_000L, registry.available(2_100L).single().lastFrameAtMs)
    }

    @Test
    fun unknownAndRemovedSourcesCannotReportFrames() {
        val registry = PboDirectorFeedRegistry()
        assertFalse(registry.reportFrame("missing", 1_000L))
        registry.register("remote", "Remote observer", PboAiDirector.FeedKind.REMOTE_SPECTATOR)
        registry.remove("remote")
        assertFalse(registry.reportFrame("remote", 2_000L))
    }
}
