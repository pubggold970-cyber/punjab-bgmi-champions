package com.punjabbgmi.scanner

/**
 * Adapter-facing bridge between real decoded video callbacks and the director.
 * Concrete ingest adapters must call onDecodedFrame only after a decoded frame.
 * Use SystemClock.elapsedRealtime() for all frame timestamps.
 */
internal class PboDirectorFeedBridge(
    private val registry: PboDirectorFeedRegistry,
    private val director: PboAiDirector
) {
    @Synchronized
    fun register(id: String, label: String, kind: PboAiDirector.FeedKind): Boolean =
        registry.register(id, label, kind)

    @Synchronized
    fun onDecodedFrame(id: String, frameAtMs: Long): Boolean =
        registry.reportFrame(id, frameAtMs)

    @Synchronized
    fun setConnected(id: String, connected: Boolean): Boolean =
        registry.setConnected(id, connected)

    @Synchronized
    fun remove(id: String) {
        registry.remove(id)
        director.removeFeed(id)
    }

    @Synchronized
    fun refresh(nowMs: Long): List<PboAiDirector.Feed> {
        val available = registry.available(nowMs)
        available.forEach(director::updateFeed)
        return available
    }
}
