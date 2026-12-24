package com.punjabbgmi.scanner

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Button
import android.widget.TextView
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.RemoteVideoTrack
import livekit.org.webrtc.RendererCommon
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.PI

/**
 * Renders the subscribed guest camera as a touch-controlled overlay.
 * The guest window supports the same drag, two-finger resize and rotate
 * gestures as the local PBO face-camera window.
 */
internal object PboGuestVideoOverlay {
    private var activeTrack: RemoteVideoTrack? = null
    private var renderer: TextureViewRenderer? = null
    private var container: FrameLayout? = null
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var appContext: Context? = null

    @Synchronized
    fun attach(context: Context, room: Room, track: RemoteVideoTrack, onMuteToggle: (Boolean) -> Unit, onCameraToggle: (Boolean) -> Unit, onDisconnect: () -> Unit) {
        if (activeTrack === track && renderer != null) return
        detachInternal()

        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            throw IllegalStateException("Allow PBO display-over-other-apps permission to show guest video")
        }

        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val prefs = app.getSharedPreferences("pbo_guest_camera", Context.MODE_PRIVATE)
        val videoRenderer = TextureViewRenderer(app)
        try {
            room.initVideoRenderer(videoRenderer)
            videoRenderer.setMirror(false)
            videoRenderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            videoRenderer.isClickable = false

            var guestMuted = false
            var guestCameraOff = false
            val frame = FrameLayout(app).apply {
                setBackgroundColor(Color.BLACK)
                addView(videoRenderer, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ))
                addView(TextView(app).apply {
                    text = "☰  PBO · GUEST CAM"
                    textSize = 10f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0x99000000.toInt())
                    setPadding(dp(app, 7), dp(app, 3), dp(app, 7), dp(app, 3))
                }, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ))
                val controls = LinearLayout(app).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(app, 5), dp(app, 4), dp(app, 5), dp(app, 4))
                    setBackgroundColor(0xCC071321.toInt())
                    val muteButton = Button(app).apply {
                        text = "MUTE 🔇"
                        textSize = 10f
                        isAllCaps = false
                        setPadding(dp(app, 8), 0, dp(app, 8), 0)
                        setOnClickListener {
                            guestMuted = !guestMuted
                            text = if (guestMuted) "UNMUTE 🔊" else "MUTE 🔇"
                            onMuteToggle(guestMuted)
                        }
                    }
                    val cameraButton = Button(app).apply {
                        text = "CAM OFF"
                        textSize = 10f
                        isAllCaps = false
                        setPadding(dp(app, 5), 0, dp(app, 5), 0)
                        setOnClickListener {
                            guestCameraOff = !guestCameraOff
                            text = if (guestCameraOff) "CAM ON" else "CAM OFF"
                            onCameraToggle(guestCameraOff)
                        }
                    }
                    val disconnectButton = Button(app).apply {
                        text = "DISCONNECT"
                        textSize = 10f
                        isAllCaps = false
                        setPadding(dp(app, 8), 0, dp(app, 8), 0)
                        setOnClickListener { onDisconnect() }
                    }
                    addView(muteButton, LinearLayout.LayoutParams(0, dp(app, 38), 1f))
                    addView(cameraButton, LinearLayout.LayoutParams(0, dp(app, 38), 1f).apply {
                        marginStart = dp(app, 4)
                    })
                    addView(disconnectButton, LinearLayout.LayoutParams(0, dp(app, 38), 1f).apply {
                        marginStart = dp(app, 4)
                    })
                }
                addView(controls, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ))
            }

            val defaultWidth = dp(app, 220)
            val defaultHeight = dp(app, 150)
            val params = WindowManager.LayoutParams(
                prefs.getInt("width", defaultWidth).coerceAtLeast(dp(app, 140)),
                prefs.getInt("height", defaultHeight).coerceAtLeast(dp(app, 100)),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.getInt("x", dp(app, 18)).coerceAtLeast(0)
                y = prefs.getInt("y", dp(app, 110)).coerceAtLeast(0)
            }
            frame.rotation = prefs.getFloat("rotation", 0f)
            attachMovePinchRotate(frame, params, wm, app, prefs)
            wm.addView(frame, params)
            track.addRenderer(videoRenderer)
            PboGuestVideoEncoderLayer.attach(track, videoRenderer)
            PboGuestVideoEncoderLayer.updateGeometry(
                app.resources.displayMetrics.widthPixels,
                app.resources.displayMetrics.heightPixels,
                params.x, params.y, params.width, params.height, frame.rotation
            )

            activeTrack = track
            renderer = videoRenderer
            container = frame
            windowManager = wm
            layoutParams = params
            appContext = app
        } catch (error: Exception) {
            try { videoRenderer.release() } catch (_: Exception) {}
            throw error
        }
    }

    private fun attachMovePinchRotate(
        view: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        context: Context,
        prefs: android.content.SharedPreferences
    ) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var startWidth = params.width
        var startHeight = params.height
        var startDistance = 0f
        var startAngle = 0f
        var startRotation = view.rotation

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        startDistance = pointerDistance(event)
                        startAngle = pointerAngle(event)
                        startRotation = view.rotation
                        startWidth = params.width
                        startHeight = params.height
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2 && startDistance > 0f) {
                        val factor = pointerDistance(event) / startDistance
                        val maxWidth = (context.resources.displayMetrics.widthPixels * 0.8f).toInt()
                        val newWidth = (startWidth * factor).toInt()
                            .coerceIn(dp(context, 140), maxWidth.coerceAtLeast(dp(context, 140)))
                        val newHeight = (startHeight.toFloat() * newWidth / startWidth).toInt()
                        params.width = newWidth
                        params.height = newHeight.coerceIn(
                            dp(context, 100),
                            (context.resources.displayMetrics.heightPixels * 0.8f).toInt()
                        )
                        var angleDelta = pointerAngle(event) - startAngle
                        while (angleDelta > 180f) angleDelta -= 360f
                        while (angleDelta < -180f) angleDelta += 360f
                        view.rotation = startRotation + angleDelta
                    } else if (event.pointerCount == 1) {
                        params.x = (startX + event.rawX - downX).toInt().coerceAtLeast(0)
                        params.y = (startY + event.rawY - downY).toInt().coerceAtLeast(0)
                    }
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                    PboGuestVideoEncoderLayer.updateGeometry(
                        context.resources.displayMetrics.widthPixels,
                        context.resources.displayMetrics.heightPixels,
                        params.x, params.y, params.width, params.height, view.rotation
                    )
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    startDistance = 0f
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    downX = event.getRawX(remaining)
                    downY = event.getRawY(remaining)
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    prefs.edit()
                        .putInt("width", params.width)
                        .putInt("height", params.height)
                        .putInt("x", params.x)
                        .putInt("y", params.y)
                        .putFloat("rotation", view.rotation)
                        .apply()
                    startDistance = 0f
                    true
                }
                else -> true
            }
        }
    }

    private fun pointerDistance(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        return hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
    }

    private fun pointerAngle(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        return (atan2(
            (event.getY(1) - event.getY(0)).toDouble(),
            (event.getX(1) - event.getX(0)).toDouble()
        ) * 180.0 / PI).toFloat()
    }

    @Synchronized
    fun detach(context: Context, track: RemoteVideoTrack? = null) {
        if (track != null && activeTrack !== track) return
        detachInternal()
    }

    private fun detachInternal() {
        val oldTrack = activeTrack
        val oldRenderer = renderer
        if (oldTrack != null) PboGuestVideoEncoderLayer.detach(oldTrack)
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
        layoutParams = null
        appContext = null
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
