package com.punjabbgmi.scanner

import android.view.View
import com.pedro.encoder.input.gl.render.filters.ViewFilterRender
import com.pedro.library.generic.GenericStream

/**
 * Renders the live PBO leaderboard as its own encoder GL layer.
 *
 * The WindowManager leaderboard window is marked FLAG_SECURE so MediaProjection
 * cannot capture it as part of the game/display layer. This filter draws the
 * same live view into the outgoing encoder pipeline instead.
 *
 * This is the first compositor-separation step only. Room Privacy must not be
 * exposed until device tests confirm secure-window exclusion and GL ordering.
 */
internal object PboLeaderboardVideoEncoderLayer {
    private var stream: GenericStream? = null
    private var leaderboardView: View? = null
    private var filter: ViewFilterRender? = null
    private var pendingInstall: Runnable? = null
    @Volatile private var statusListener: ((String) -> Unit)? = null

    @Synchronized
    fun setStatusListener(listener: ((String) -> Unit)?) {
        statusListener = listener
    }

    @Synchronized
    fun setView(view: View?) {
        if (leaderboardView === view) return
        removeFilter()
        leaderboardView = view
        installFilterIfReady()
    }

    @Synchronized
    fun setStream(value: GenericStream?) {
        if (stream === value) return
        removeFilter()
        stream = value
        installFilterIfReady()
    }

    private fun installFilterIfReady() {
        val currentStream = stream ?: return
        val view = leaderboardView ?: return
        if (filter != null || pendingInstall != null) return

        val install = Runnable {
            synchronized(this) {
                pendingInstall = null
                if (stream !== currentStream || leaderboardView !== view || filter != null) return@synchronized
                try {
                    val width = view.width
                    val height = view.height
                    if (width <= 0 || height <= 0) {
                        statusListener?.invoke("PBO leaderboard encoder layer is waiting for layout.")
                        view.postDelayed({ synchronized(this) { installFilterIfReady() } }, 150L)
                        return@synchronized
                    }
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                    )
                    view.layout(0, 0, width, height)

                    val layer = ViewFilterRender().apply {
                        targetFps = 15
                        isHardwareMode = true
                        this.view = view
                    }
                    currentStream.getGlInterface().addFilter(layer)
                    filter = layer
                    statusListener?.invoke("PBO leaderboard encoder layer attached; device stream verification required.")
                } catch (error: Exception) {
                    filter?.let { old ->
                        runCatching { currentStream.getGlInterface().removeFilter(old) }
                        runCatching { old.release() }
                    }
                    filter = null
                    statusListener?.invoke("PBO leaderboard encoder layer failed: ${error.message ?: "unknown error"}.")
                }
            }
        }
        pendingInstall = install
        view.post(install)
    }

    private fun removeFilter() {
        val view = leaderboardView
        pendingInstall?.let { view?.removeCallbacks(it) }
        pendingInstall = null
        val currentStream = stream
        val oldFilter = filter
        if (currentStream != null && oldFilter != null) {
            runCatching { currentStream.getGlInterface().removeFilter(oldFilter) }
        }
        if (oldFilter != null) runCatching { oldFilter.release() }
        filter = null
    }
}
