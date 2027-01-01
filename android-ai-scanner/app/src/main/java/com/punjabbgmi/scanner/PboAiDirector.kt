package com.punjabbgmi.scanner

/**
 * Deterministic core for PBO AI Director.
 *
 * This class deliberately does not pretend OCR can see feeds that are not connected.
 * A feed becomes eligible only after its adapter reports fresh frames.
 * Android/RootEncoder adapters are responsible for supplying real feed health and
 * for applying the returned take decision to the outgoing encoder.
 */
internal class PboAiDirector(
    private val minimumShotMs: Long = 8_000L,
    private val switchCooldownMs: Long = 4_000L,
    private val staleAfterMs: Long = 2_500L,
    private val eventWindowMs: Long = 6_000L
) {
    enum class FeedKind { HOST_SPECTATOR, REMOTE_SPECTATOR, GUEST_CAMERA }
    enum class Mode { AUTO, MANUAL }
    enum class EventKind { KILL, KNOCK, ELIMINATION, REVIVE }

    data class Feed(
        val id: String,
        val label: String,
        val kind: FeedKind,
        val connected: Boolean,
        val lastFrameAtMs: Long
    )

    data class FightEvent(
        val eventId: String,
        val feedId: String,
        val kind: EventKind,
        val teamName: String?,
        val playerName: String?,
        val confidence: Float,
        val occurredAtMs: Long
    )

    data class Decision(
        val programFeedId: String,
        val reason: String,
        val changed: Boolean,
        val event: FightEvent? = null
    )

    private val feeds = linkedMapOf<String, Feed>()
    private val recentEvents = linkedMapOf<String, FightEvent>()
    private var mode = Mode.AUTO
    private var manualFeedId: String? = null
    private var programFeedId: String? = null
    private var lastSwitchAtMs = 0L
    private var shotStartedAtMs = 0L

    @Synchronized
    fun setMode(value: Mode) {
        mode = value
        if (value == Mode.AUTO) manualFeedId = null
    }

    /** Manual take is accepted only for a connected feed with fresh frames. */
    @Synchronized
    fun manualTake(feedId: String, nowMs: Long): Decision? {
        val feed = eligibleFeed(feedId, nowMs) ?: return null
        mode = Mode.MANUAL
        manualFeedId = feed.id
        return take(feed, nowMs, "Manual director override")
    }

    @Synchronized
    fun returnToAuto() {
        mode = Mode.AUTO
        manualFeedId = null
    }

    @Synchronized
    fun updateFeed(feed: Feed) {
        if (feed.id.isBlank()) return
        feeds[feed.id] = feed
    }

    @Synchronized
    fun removeFeed(feedId: String) {
        feeds.remove(feedId)
        if (manualFeedId == feedId) {
            manualFeedId = null
            mode = Mode.AUTO
        }
    }

    /**
     * Accept only time-stamped, de-duplicated events with usable confidence.
     * The caller must pass OCR-derived events only after its own name/feed matching.
     */
    @Synchronized
    fun submitEvent(event: FightEvent, nowMs: Long): Decision? {
        if (event.eventId.isBlank() || event.confidence !in 0.70f..1.0f) return null
        if (event.occurredAtMs > nowMs || nowMs - event.occurredAtMs > eventWindowMs) return null
        if (eligibleFeed(event.feedId, nowMs) == null) return null
        if (recentEvents.containsKey(event.eventId)) return null
        recentEvents[event.eventId] = event
        pruneEvents(nowMs)

        if (mode == Mode.MANUAL) return null
        val current = programFeedId?.let { eligibleFeed(it, nowMs) }
        val candidate = eligibleFeed(event.feedId, nowMs) ?: return null
        if (current?.id == candidate.id) return null
        if (nowMs - lastSwitchAtMs < switchCooldownMs) return null
        if (current != null && nowMs - shotStartedAtMs < minimumShotMs) return null
        return take(candidate, nowMs, "Detected ${event.kind.name.lowercase()} activity", event)
    }

    /** Safe fallback if the current program feed disconnects or becomes stale. */
    @Synchronized
    fun evaluate(nowMs: Long): Decision? {
        val current = programFeedId?.let { eligibleFeed(it, nowMs) }
        if (current != null) return null
        if (mode == Mode.MANUAL) {
            mode = Mode.AUTO
            manualFeedId = null
        }
        val fallback = feeds.values
            .filter { eligibleFeed(it.id, nowMs) != null }
            .firstOrNull { it.kind == FeedKind.HOST_SPECTATOR }
            ?: feeds.values.firstOrNull { eligibleFeed(it.id, nowMs) != null }
            ?: return null
        return take(fallback, nowMs, "Fallback: previous program feed unavailable")
    }

    @Synchronized
    fun currentProgramFeedId(nowMs: Long): String? =
        programFeedId?.takeIf { eligibleFeed(it, nowMs) != null }

    @Synchronized
    fun availableFeeds(nowMs: Long): List<Feed> =
        feeds.values.filter { eligibleFeed(it.id, nowMs) != null }

    private fun eligibleFeed(id: String, nowMs: Long): Feed? {
        val feed = feeds[id] ?: return null
        if (!feed.connected || feed.lastFrameAtMs <= 0L) return null
        if (nowMs < feed.lastFrameAtMs || nowMs - feed.lastFrameAtMs > staleAfterMs) return null
        return feed
    }

    private fun take(feed: Feed, nowMs: Long, reason: String, event: FightEvent? = null): Decision {
        val changed = programFeedId != feed.id
        programFeedId = feed.id
        if (changed) {
            lastSwitchAtMs = nowMs
            shotStartedAtMs = nowMs
        }
        return Decision(feed.id, reason, changed, event)
    }

    private fun pruneEvents(nowMs: Long) {
        val iterator = recentEvents.iterator()
        while (iterator.hasNext()) {
            val event = iterator.next().value
            if (nowMs - event.occurredAtMs > eventWindowMs) iterator.remove()
        }
    }
}
