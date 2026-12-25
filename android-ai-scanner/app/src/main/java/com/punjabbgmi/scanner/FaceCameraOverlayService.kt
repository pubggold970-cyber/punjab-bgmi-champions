package com.punjabbgmi.scanner

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.atan2
import kotlin.math.PI

class FaceCameraOverlayService : Service(), TextureView.SurfaceTextureListener {
    private lateinit var wm: WindowManager
    private var window: FrameLayout? = null
    private var texture: TextureView? = null
    private var params: WindowManager.LayoutParams? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var cameraEnabled = true
    private var cameraSensorOrientation = 0
    private var cameraLensFacing = android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
    private val configurationListener = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) { texture?.let { updatePreviewTransform(it) } }
        override fun onLowMemory() {}
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        registerComponentCallbacks(configurationListener)
        createNotification()
    }

    private fun createNotification() {
        val channelId = "pbo_face_camera"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "PBO Face Camera", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val stopIntent = Intent(this, FaceCameraOverlayService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(this, 431, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channelId) else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder.setContentTitle("PBO Face Camera active")
            .setContentText("Drag to move; pinch with two fingers to resize.")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "STOP FACE CAMERA", stopPendingIntent)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(43, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        else startForeground(43, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (window == null) showCameraWindow()
        return START_STICKY
    }

    private fun showCameraWindow() {
        val preview = TextureView(this).apply { surfaceTextureListener = this@FaceCameraOverlayService }
        texture = preview
        val frame = FrameLayout(this).apply {
            setBackgroundColor(0xEE101820.toInt())
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(TextView(this@FaceCameraOverlayService).apply {
                text = "☰  PBO FACE CAM"
                textSize = 9f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0x00000000)
                setPadding(6, 5, 6, 5)
            }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            val controls = LinearLayout(this@FaceCameraOverlayService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setBackgroundColor(0x00000000)
            }
            fun addControl(label: String, action: () -> Unit) {
                controls.addView(TextView(this@FaceCameraOverlayService).apply {
                    text = label
                    textSize = 9f
                    gravity = Gravity.CENTER
                    setTextColor(0xFFFFFFFF.toInt())
                    setBackgroundColor(0x00000000)
                    setPadding(8, 8, 8, 8)
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(0, dp(38), 1f))
            }
            addControl("MIC") {
                sendBroadcast(Intent(YouTubeLiveService.ACTION_TOGGLE_MIC).setPackage(packageName))
            }
            addControl("CAM") {
                cameraEnabled = !cameraEnabled
                if (cameraEnabled) {
                    if (texture?.isAvailable == true) openFrontCamera()
                } else {
                    closeCamera()
                    texture?.setBackgroundColor(0xEE101820.toInt())
                }
            }
            addControl("INVITE") {
                // Keep the invite action in the existing host Face Camera window.
                // MainActivity creates one private room and opens Android's share sheet.
                sendBroadcast(
                    Intent(ACTION_CREATE_GUEST_INVITE).setPackage(packageName)
                )
            }
            addControl("SAVE") { saveCameraLayout() }
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        window = frame
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val p = WindowManager.LayoutParams(
            dp(220), dp(300), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(18); y = dp(110) }
        params = p
        attachMoveAndPinchResize(frame, p)
        try { wm.addView(frame, p) } catch (_: Exception) { stopSelf() }
    }

    private fun attachMoveAndPinchResize(view: View, p: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var startWidth = p.width
        var startHeight = p.height
        var startDistance = 0f
        var startAngle = 0f
        var startRotation = view.rotation
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = p.x; startY = p.y
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        startDistance = pointerDistance(event)
                        startAngle = pointerAngle(event)
                        startRotation = view.rotation
                        startWidth = p.width
                        startHeight = p.height
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2 && startDistance > 0f) {
                        val factor = pointerDistance(event) / startDistance
                        val maxWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
                        val newWidth = (startWidth * factor).toInt().coerceIn(dp(140), maxWidth.coerceAtLeast(dp(140)))
                        val newHeight = (startHeight.toFloat() * newWidth / startWidth).toInt()
                        p.width = newWidth
                        p.height = newHeight.coerceIn(dp(150), (resources.displayMetrics.heightPixels * 0.8f).toInt())
                        var angleDelta = pointerAngle(event) - startAngle
                        while (angleDelta > 180f) angleDelta -= 360f
                        while (angleDelta < -180f) angleDelta += 360f
                        view.rotation = startRotation + angleDelta
                    } else if (event.pointerCount == 1) {
                        p.x = startX + (event.rawX - downX).toInt()
                        p.y = startY + (event.rawY - downY).toInt()
                    }
                    try { wm.updateViewLayout(view, p) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    startDistance = 0f
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    downX = event.getRawX(remaining)
                    downY = event.getRawY(remaining)
                    startX = p.x
                    startY = p.y
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { saveCameraLayout(); true }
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

    private fun saveCameraLayout() {
        params?.let { p ->
            getSharedPreferences("pbo_face_camera", MODE_PRIVATE).edit()
                .putInt("window_width", p.width)
                .putInt("window_height", p.height)
                .putInt("window_x", p.x)
                .putInt("window_y", p.y)
                .apply()
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (cameraEnabled) openFrontCamera()
    }

    private fun openFrontCamera() {
        if (camera != null || !cameraEnabled) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = manager.cameraIdList
            val id = ids.firstOrNull { manager.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT }
                ?: ids.firstOrNull() ?: return
            val characteristics = manager.getCameraCharacteristics(id)
            cameraSensorOrientation = characteristics.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            cameraLensFacing = characteristics.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                ?: android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
            texture?.let { updatePreviewTransform(it) }
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (!cameraEnabled) { device.close(); return }
                    camera = device
                    val st = texture?.surfaceTexture ?: return
                    st.setDefaultBufferSize(640, 480)
                    val output = Surface(st)
                    device.createCaptureSession(listOf(output), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(value: CameraCaptureSession) {
                            if (!cameraEnabled) { value.close(); return }
                            session = value
                            try {
                                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(output)
                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                }.build()
                                value.setRepeatingRequest(request, null, null)
                            } catch (_: Exception) {}
                        }
                        override fun onConfigureFailed(value: CameraCaptureSession) { value.close() }
                    }, null)
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); if (camera === device) camera = null }
                override fun onError(device: CameraDevice, error: Int) { device.close(); if (camera === device) camera = null }
            }, null)
        } catch (_: SecurityException) { stopSelf() }
        catch (_: Exception) { stopSelf() }
    }

    private fun closeCamera() {
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        session = null
        camera = null
    }

    private fun updatePreviewTransform(view: TextureView) {
        if (view.width <= 0 || view.height <= 0) return
        val displayDegrees = when (wm.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val rotationDegrees = if (cameraLensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT)
            (cameraSensorOrientation + displayDegrees) % 360
        else (cameraSensorOrientation - displayDegrees + 360) % 360
        val cx = view.width / 2f
        val cy = view.height / 2f
        val matrix = android.graphics.Matrix().apply {
            setRotate(rotationDegrees.toFloat(), cx, cy)
            if (rotationDegrees % 180 != 0) {
                val scale = maxOf(view.width.toFloat() / view.height, view.height.toFloat() / view.width)
                postScale(scale, scale, cx, cy)
            }
            if (cameraLensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) postScale(-1f, 1f, cx, cy)
        }
        view.setTransform(matrix)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        texture?.let { updatePreviewTransform(it) }
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        unregisterComponentCallbacks(configurationListener)
        closeCamera()
        window?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        window = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.punjabbgmi.scanner.action.STOP_FACE_CAMERA"
        const val ACTION_CREATE_GUEST_INVITE = "com.punjabbgmi.scanner.action.CREATE_GUEST_INVITE"
    }
}