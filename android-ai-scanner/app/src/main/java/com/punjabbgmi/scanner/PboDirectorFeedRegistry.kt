package com.punjabbgmi.scanner

/**
 * Registry of real director inputs.
 *
 * Registering a source does not make it selectable: an adapter must report
 * at least one decoded frame, and keep reporting frames while it is alive.
 * This prevents placeholder/guest metadata from masquerading as a live feed.
 */
internal class PboDirectorFeedRegistry(
    private val staleAfterMs: Long = 2_500L
) {
    data class Source(
        val id: String,
        val label: String,
        val kind: PboAiDirector.FeedKind,
        val connected: Boolean,
        val lastFrameAtMs: Long
    )

    private val sources = linkedMapOf<String, Source>()

    @Synchronized
    fun register(id: String, label: String, kind: PboAiDirector.FeedKind): Boolean {
        if (id.isBlank() || label.isBlank()) return false
        val old = sources[id]
        sources[id] = Source(
            id = id,
            label = label,
            kind = kind,
            connected = true,
            lastFrameAtMs = old?.lastFrameAtMs ?: 0L
        )
        return true
    }

    /** Returns false for unknown sources or out-of-order/invalid frame times. */
    @Synchronized
    fun reportFrame(id: String, frameAtMs: Long): Boolean {
        val old = sources[id] ?: return false
        if (!old.connected || frameAtMs <= 0L || frameAtMs <= old.lastFrameAtMs) return false
        sources[id] = old.copy(lastFrameAtMs = frameAtMs)
        return true
    }

    @Synchronized
    fun setConnected(id: String, connected: Boolean): Boolean {
        val old = sources[id] ?: return false
        sources[id] = old.copy(connected = connected)
        return true
    }

    @Synchronized
    fun remove(id: String) {
        sources.remove(id)
    }

    /** Only connected sources with a recent decoded frame are exposed to AUTO/MANUAL. */
    @Synchronized
    fun available(nowMs: Long): List<PboAiDirector.Feed> =
        sources.values.asSequence()
            .filter { source ->
                source.connected &&
                    source.lastFrameAtMs > 0L &&
                    nowMs >= source.lastFrameAtMs &&
                    nowMs - source.lastFrameAtMs <= staleAfterMs
            }
            .map { source ->
                PboAiDirector.Feed(
                    id = source.id,
                    label = source.label,
                    kind = source.kind,
                    connected = true,
                    lastFrameAtMs = source.lastFrameAtMs
                )
            }
            .toList()
}
