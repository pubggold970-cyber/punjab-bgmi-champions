package com.punjabbgmi.scanner

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.RemoteVideoTrack
import livekit.org.webrtc.RendererCommon

/**
 * Renders the subscribed guest camera in a non-touchable Android overlay.
 *
 * YouTubeLiveService captures the default display with MediaProjection/ScreenSource,
 * so this view is included in the same broadcast without replacing the existing
 * BGMI screen source or changing the separate face-camera overlay.
 */
internal object PboGuestVideoOverlay {
    private var activeTrack: RemoteVideoTrack? = null
    private var renderer: TextureViewRenderer? = null
    private var container: FrameLayout? = null
    private var windowManager: WindowManager? = null

    @Synchronized
    fun attach(context: Context, room: Room, track: RemoteVideoTrack) {
        if (activeTrack === track && renderer != null) return
        detachInternal()

        val appContext = context.applicationContext
        if (!Settings.canDrawOverlays(appContext)) {
            throw IllegalStateException("Allow PBO display-over-other-apps permission to show guest video")
        }

        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val videoRenderer = TextureViewRenderer(appContext)
        try {
            room.initVideoRenderer(videoRenderer)
            videoRenderer.setMirror(false)
            videoRenderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)

            val frame = FrameLayout(appContext).apply {
                setBackgroundColor(Color.BLACK)
                addView(videoRenderer, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ))
                addView(TextView(appContext).apply {
                    text = "PBO · GUEST"
                    textSize = 10f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0x99000000.toInt())
                    setPadding(dp(appContext, 7), dp(appContext, 3), dp(appContext, 7), dp(appContext, 3))
                }, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ))
            }

            val params = WindowManager.LayoutParams(
                dp(appContext, 220),
                dp(appContext, 150),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                x = dp(appContext, 16)
                y = dp(appContext, 110)
            }

            wm.addView(frame, params)
            track.addRenderer(videoRenderer)
            activeTrack = track
            renderer = videoRenderer
            container = frame
            windowManager = wm
        } catch (error: Exception) {
            try { videoRenderer.release() } catch (_: Exception) {}
            throw error
        }
    }

    @Synchronized
    fun detach(context: Context, track: RemoteVideoTrack? = null) {
        if (track != null && activeTrack !== track) return
        detachInternal()
    }

    private fun detachInternal() {
        val oldTrack = activeTrack
        val oldRenderer = renderer
        if (oldTrack != null && oldRenderer != null) {
            try { oldTrack.removeRenderer(oldRenderer) } catch (_: Exception) {}
        }
        container?.let { view ->
            try { windowManager?.removeViewImmediate(view) } catch (_: Exception) {}
        }
        try { oldRenderer?.release() } catch (_: Exception) {}
        activeTrack = null
        renderer = null
        container = null
        windowManager = null
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
