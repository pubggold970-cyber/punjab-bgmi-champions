package com.punjabbgmi.scanner

/**
 * Plans bounded replay windows around confirmed OCR fight events.
 *
 * This class stores timeline metadata only. It does NOT capture, encode, or play video.
 * A real frame-buffer/encoder adapter must later turn a ready window into a replay clip.
 */
internal class PboReplayWindowPlanner(
    private val preRollMs: Long = 10_000L,
    private val postRollMs: Long = 4_000L,
    private val mergeGapMs: Long = 2_000L,
    private val maxEventAgeMs: Long = 6_000L,
    private val maxPendingWindows: Int = 4,
    private val maxRememberedEventIds: Int = 512
) {
    data class ReplayWindow(
        val startAtMs: Long,
        val endAtMs: Long,
        val eventIds: List<String>,
        val labels: List<String>
    )

    private val pending = mutableListOf<ReplayWindow>()
    private val seenEventIds = linkedSetOf<String>()

    init {
        require(preRollMs >= 0L)
        require(postRollMs > 0L)
        require(mergeGapMs >= 0L)
        require(maxEventAgeMs > 0L)
        require(maxPendingWindows > 0)
        require(maxRememberedEventIds > 0)
    }

    /** Accepts only recent, high-confidence events; duplicate IDs are ignored. */
    @Synchronized
    fun onEvent(event: PboAiDirector.FightEvent, nowMs: Long): Boolean {
        if (event.eventId.isBlank() || event.confidence !in 0.70f..1.0f) return false
        if (event.occurredAtMs <= 0L || event.occurredAtMs > nowMs) return false
        if (nowMs - event.occurredAtMs > maxEventAgeMs) return false
        if (!seenEventIds.add(event.eventId)) return false
        while (seenEventIds.size > maxRememberedEventIds) {
            seenEventIds.remove(seenEventIds.first())
        }

        val label = buildString {
            append(event.kind.name.lowercase())
            event.playerName?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            event.teamName?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }
        val incoming = ReplayWindow(
            startAtMs = (event.occurredAtMs - preRollMs).coerceAtLeast(0L),
            endAtMs = event.occurredAtMs + postRollMs,
            eventIds = listOf(event.eventId),
            labels = listOf(label)
        )

        var merged = incoming
        var didMerge: Boolean
        do {
            didMerge = false
            val matchIndex = pending.indexOfFirst { existing ->
                merged.startAtMs <= existing.endAtMs + mergeGapMs &&
                    merged.endAtMs >= existing.startAtMs - mergeGapMs
            }
            if (matchIndex >= 0) {
                val existing = pending.removeAt(matchIndex)
                merged = merged.copy(
                    startAtMs = minOf(merged.startAtMs, existing.startAtMs),
                    endAtMs = maxOf(merged.endAtMs, existing.endAtMs),
                    eventIds = existing.eventIds + merged.eventIds,
                    labels = existing.labels + merged.labels
                )
                didMerge = true
            }
        } while (didMerge)

        if (pending.size >= maxPendingWindows) pending.removeAt(0)
        pending += merged
        pending.sortBy { it.startAtMs }
        return true
    }

    /** Returns each completed window once; windows are not video clips until an adapter exists. */
    @Synchronized
    fun takeReady(nowMs: Long): List<ReplayWindow> {
        val ready = pending.filter { it.endAtMs <= nowMs }
        pending.removeAll(ready.toSet())
        return ready
    }

    @Synchronized
    fun pendingWindows(): List<ReplayWindow> = pending.toList()
}
