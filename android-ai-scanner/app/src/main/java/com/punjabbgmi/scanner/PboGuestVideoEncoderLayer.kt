package com.punjabbgmi.scanner

import android.view.View
import com.pedro.encoder.input.gl.render.filters.ViewFilterRender
import com.pedro.library.generic.GenericStream
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.track.RemoteVideoTrack

/**
 * Composites the guest renderer into RootEncoder's outgoing GL pipeline.
 *
 * RootEncoder's ViewFilterRender does not measure/layout its View. The guest
 * renderer must therefore be measured and laid out after the overlay window
 * has attached it, before it is handed to the filter.
 */
internal object PboGuestVideoEncoderLayer {
    private var stream: GenericStream? = null
    private var activeTrack: RemoteVideoTrack? = null
    private var renderer: TextureViewRenderer? = null
    private var filter: ViewFilterRender? = null
    private var pendingInstall: Runnable? = null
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
        if (filter != null || pendingInstall != null) return

        // Wait until WindowManager has measured/la[id] out the overlay renderer.
        val install = Runnable {
            synchronized(this) {
                pendingInstall = null
                if (stream !== currentStream || renderer !== videoView || filter != null) return@synchronized
                try {
                    val width = videoView.width
                    val height = videoView.height
                    if (width <= 0 || height <= 0) {
                        statusListener?.invoke("Guest video renderer has no size yet; waiting for its layout.")
                        videoView.postDelayed({ synchronized(this) { installFilterIfReady() } }, 120)
                        return@synchronized
                    }
                    val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                    val heightSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                    videoView.measure(widthSpec, heightSpec)
                    videoView.layout(0, 0, width, height)

                    val layer = ViewFilterRender().apply {
                        targetFps = 20
                        isHardwareMode = true
                        view = videoView
                    }
                    currentStream.getGlInterface().addFilter(layer)
                    filter = layer
                    applyGeometry()
                    statusListener?.invoke("Guest video compositor attached to encoder; verify actual YouTube frames in device test.")
                } catch (error: Exception) {
                    filter?.let { old -> runCatching { currentStream.getGlInterface().removeFilter(old) }; runCatching { old.release() } }
                    filter = null
                    statusListener?.invoke("Guest video is NOT being sent: encoder compositor failed (" + (error.message ?: "unknown error") + ").")
                }
            }
        }
        pendingInstall = install
        videoView.post(install)
    }

    private fun applyGeometry() {
        val layer = filter ?: return
        val g = geometry
        if (g.screenWidth <= 0 || g.screenHeight <= 0) return
        layer.setScale(
            g.width.toFloat() / g.screenWidth * 100f,
            g.height.toFloat() / g.screenHeight * 100f
        )
        layer.setPosition(
            g.x.toFloat() / g.screenWidth * 100f,
            g.y.toFloat() / g.screenHeight * 100f
        )
        layer.rotation = g.rotation.toInt()
    }

    private fun removeFilter() {
        val videoView = renderer
        pendingInstall?.let { pending -> videoView?.removeCallbacks(pending) }
        pendingInstall = null
        val currentStream = stream
        val oldFilter = filter
        if (currentStream != null && oldFilter != null) {
            // Remove by object identity, not a cached index that may become stale
            // when another encoder filter is inserted or removed.
            runCatching { currentStream.getGlInterface().removeFilter(oldFilter) }
        }
        if (oldFilter != null) runCatching { oldFilter.release() }
        filter = null
    }

    private fun detachInternal() {
        removeFilter()
        activeTrack = null
        renderer = null
    }
}
