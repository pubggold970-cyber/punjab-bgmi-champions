package com.punjabbgmi.scanner

import com.pedro.encoder.input.gl.render.filters.ViewFilterRender
import com.pedro.library.generic.GenericStream
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.track.RemoteVideoTrack
import kotlin.math.roundToInt

/**
 * Adds the already-visible guest TextureView to the encoder's OpenGL output.
 *
 * The guest window remains the touch/control surface. Only its video renderer is
 * supplied to ViewFilterRender, so the window title and buttons are not drawn by
 * this filter. The filter is attached to the outgoing encoder pipeline, not to
 * Android's display capture.
 */
internal object PboGuestVideoEncoderLayer {
    private var stream: GenericStream? = null
    private var activeTrack: RemoteVideoTrack? = null
    private var renderer: TextureViewRenderer? = null
    private var filter: ViewFilterRender? = null
    private var filterIndex = -1
    private var geometry = Geometry()
    @Volatile private var statusListener: ((String) -> Unit)? = null

    @Synchronized
    fun setStatusListener(listener: ((String) -> Unit)?) {
        statusListener = listener
    }

    private data class Geometry(
        val screenWidth: Int = 0,
        val screenHeight: Int = 0,
        val x: Int = 0,
        val y: Int = 0,
        val width: Int = 220,
        val height: Int = 150,
        val rotation: Float = 0f
    )

    @Synchronized
    fun attach(track: RemoteVideoTrack, videoRenderer: TextureViewRenderer) {
        if (activeTrack === track && renderer === videoRenderer) return
        detachInternal()
        activeTrack = track
        renderer = videoRenderer
        installFilterIfReady()
    }

    @Synchronized
    fun setStream(value: GenericStream?) {
        if (stream === value) return
        removeFilter()
        stream = value
        installFilterIfReady()
    }

    @Synchronized
    fun updateGeometry(
        screenWidth: Int,
        screenHeight: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        rotation: Float
    ) {
        geometry = Geometry(
            screenWidth.coerceAtLeast(1),
            screenHeight.coerceAtLeast(1),
            x.coerceAtLeast(0),
            y.coerceAtLeast(0),
            width.coerceAtLeast(1),
            height.coerceAtLeast(1),
            rotation
        )
        applyGeometry()
    }

    @Synchronized
    fun detach(track: RemoteVideoTrack) {
        if (activeTrack !== track) return
        detachInternal()
    }

    private fun installFilterIfReady() {
        val currentStream = stream ?: return
        val videoView = renderer ?: return
        if (filter != null) return
        try {
            val layer = ViewFilterRender().apply {
                targetFps = 20
                view = videoView
            }
            val gl = currentStream.getGlInterface()
            gl.addFilter(layer)
            filterIndex = gl.filtersCount() - 1
            filter = layer
            applyGeometry()
            statusListener?.invoke("Guest video filter attached; encoded YouTube frames are NOT yet verified.")
        } catch (error: Exception) {
            // Keep the guest control window alive, but explicitly report that
            // encoder composition failed instead of silently implying it is live.
            filter?.let { runCatching { it.release() } }
            filter = null
            filterIndex = -1
            statusListener?.invoke("Guest video is NOT being sent: encoder attachment failed (" + (error.message ?: "unknown error") + ").")
        }
    }

    private fun applyGeometry() {
        val layer = filter ?: return
        val g = geometry
        if (g.screenWidth <= 0 || g.screenHeight <= 0) return
        // The overlay's pixel geometry is converted to percentages of the
        // encoder frame; this keeps drag/resize/rotation in sync with RTMP.
        layer.setScale(
            g.width.toFloat() / g.screenWidth * 100f,
            g.height.toFloat() / g.screenHeight * 100f
        )
        layer.setPosition(
            g.x.toFloat() / g.screenWidth * 100f,
            g.y.toFloat() / g.screenHeight * 100f
        )
        layer.rotation = g.rotation.roundToInt()
    }

    private fun removeFilter() {
        val currentStream = stream
        val oldFilter = filter
        if (currentStream != null && filterIndex >= 0) {
            runCatching {
                val gl = currentStream.getGlInterface()
                if (filterIndex < gl.filtersCount()) gl.removeFilter(filterIndex)
            }
        }
        if (oldFilter != null) runCatching { oldFilter.release() }
        filter = null
        filterIndex = -1
    }

    private fun detachInternal() {
        removeFilter()
        activeTrack = null
        renderer = null
    }
}
