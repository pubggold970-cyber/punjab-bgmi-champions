package com.punjabbgmi.scanner

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.IBinder
import android.app.PendingIntent
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class FaceCameraOverlayService : Service(), TextureView.SurfaceTextureListener {
    private lateinit var wm: WindowManager
    private var window: FrameLayout? = null
    private var texture: TextureView? = null
    private var params: WindowManager.LayoutParams? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var closing = false
    private var cameraEnabled = true
    private var selectedCameraId: String? = null
    private var tiltedLayout = false
    private var windowRotationDegrees = 0f
    // Camera sensor orientation is corrected inside the preview only. The floating
    // window itself is never rotated, so the head/body cannot be turned upside down.
    private var cameraSensorOrientation = 0
    private var cameraLensFacing = android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
    private val configurationListener = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) { applyOrientationLock() }
        override fun onLowMemory() {}
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        registerComponentCallbacks(configurationListener)
        val saved = getSharedPreferences("pbo_face_camera", MODE_PRIVATE)
        selectedCameraId = saved.getString("camera_id", null)
        tiltedLayout = saved.getBoolean("tilted_layout", false)
        windowRotationDegrees = saved.getFloat("window_rotation_degrees", 0f)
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
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setContentTitle("PBO Face Camera active")
            .setContentText("Choose camera source and Straight / Tilted layout in the floating controls.")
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
                text = "☰  PBO FACE CAM · DRAG / PINCH"
                textSize = 9f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0x99000000.toInt())
                setPadding(6, 5, 6, 5)
            }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            val controls = LinearLayout(this@FaceCameraOverlayService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setBackgroundColor(0xDD102A55.toInt())
            }
            fun addControl(label: String, action: () -> Unit) {
                controls.addView(TextView(this@FaceCameraOverlayService).apply {
                    text = label
                    textSize = 9f
                    gravity = Gravity.CENTER
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(3, 8, 3, 8)
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(0, dp(38), 1f))
            }
            addControl("−") { resizeWindow(-1) }
            addControl("+") { resizeWindow(1) }
            addControl("MIC") {
                val mic = Intent(YouTubeLiveService.ACTION_TOGGLE_MIC).setPackage(packageName)
                sendBroadcast(mic)
            }
            addControl("CAM") {
                cameraEnabled = !cameraEnabled
                if (cameraEnabled) texture?.let { if (it.isAvailable) openFrontCamera() } else closeCamera()
            }
            addControl("SRC") { cycleCameraSource() }
            addControl(if (tiltedLayout) "TILT" else "STRAIGHT") {
                tiltedLayout = !tiltedLayout
                applyCameraLayout()
            }
            addControl("ROT 0") { windowRotationDegrees = 0f; viewRotation(this@apply); saveCameraLayout() }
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
        attachMoveAndResize(frame, p)
        viewRotation(frame)
        try { wm.addView(frame, p) } catch (_: Exception) { stopSelf() }
    }

    private fun attachMoveAndResize(view: View, p: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var startDistance = 0f
        var startAngle = 0f
        var startRotation = windowRotationDegrees
        var startWidth = p.width
        var startHeight = p.height
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = p.x; startY = p.y
                    startWidth = p.width; startHeight = p.height
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        startDistance = distance(event)
                        startAngle = angle(event)
                        startRotation = windowRotationDegrees
                        startWidth = p.width; startHeight = p.height
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2 && startDistance > 0f) {
                        val factor = (distance(event) / startDistance).coerceIn(0.65f, 2.2f)
                        val newWidth = (startWidth * factor).toInt().coerceIn(dp(120), dp(420))
                        val ratio = startHeight.toFloat() / startWidth.toFloat()
                        p.width = newWidth
                        p.height = (newWidth * ratio).toInt().coerceIn(dp(80), dp(300))
                        windowRotationDegrees = normalizeRotation(startRotation + angleDelta(startAngle, angle(event)))
                        viewRotation(view)
                    } else if (event.pointerCount == 1) {
                        p.x = startX + (event.rawX - downX).toInt()
                        p.y = startY + (event.rawY - downY).toInt()
                    }
                    try { wm.updateViewLayout(view, p) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> { startDistance = 0f; true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { startDistance = 0f; saveCameraLayout(); true }
                else -> true
            }
        }
    }

    private fun angle(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        return Math.toDegrees(kotlin.math.atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
    }

    private fun angleDelta(from: Float, to: Float): Float {
        var delta = to - from
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        return delta
    }

    private fun normalizeRotation(value: Float): Float = ((value % 360f) + 360f) % 360f

    private fun viewRotation(view: View) { view.rotation = windowRotationDegrees }

    private fun resizeWindow(direction: Int) {
        val view = window ?: return
        val p = params ?: return
        val maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
        val newWidth = (p.width + dp(24) * direction).coerceIn(dp(120), maxWidth)
        val ratio = p.height.toFloat() / p.width.toFloat()
        p.width = newWidth
        p.height = (newWidth * ratio).toInt().coerceIn(dp(80), dp(320))
        try { wm.updateViewLayout(view, p) } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun windowManagerDefaultDisplayRotation(): Int = wm.defaultDisplay.rotation

    private fun applyOrientationLock() {
        // Recalculate only the camera image. Never rotate the overlay container.
        texture?.let { updatePreviewTransform(it) }
    }

    private fun updatePreviewTransform(view: TextureView) {
        if (view.width <= 0 || view.height <= 0) return
        val displayDegrees = when (windowManagerDefaultDisplayRotation()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        // Camera2 preview rotation differs for front and rear lenses. The front
        // sensor must ADD display rotation; subtracting it made the face preview
        // swing/tilt when Android changed between portrait and landscape.
        val rotationDegrees = if (cameraLensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) {
            (cameraSensorOrientation + displayDegrees) % 360
        } else {
            (cameraSensorOrientation - displayDegrees + 360) % 360
        }
        val cx = view.width / 2f
        val cy = view.height / 2f
        val matrix = Matrix()
        matrix.setRotate(rotationDegrees.toFloat(), cx, cy)

        // A quarter-turn swaps width/height; scale the preview to fill its fixed
        // portrait window without changing the window's orientation or controls.
        if (rotationDegrees % 180 != 0) {
            val scale = maxOf(view.width.toFloat() / view.height, view.height.toFloat() / view.width)
            matrix.postScale(scale, scale, cx, cy)
        }
        if (cameraLensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) {
            matrix.postScale(-1f, 1f, cx, cy)
        }
        if (tiltedLayout) matrix.postRotate(8f, cx, cy)
        view.setTransform(matrix)
    }

    private fun applyCameraLayout() {
        texture?.let { updatePreviewTransform(it) }
        window?.let { view -> params?.let { p -> try { wm.updateViewLayout(view, p) } catch (_: Exception) {} } }
    }

    private fun saveCameraLayout() {
        getSharedPreferences("pbo_face_camera", MODE_PRIVATE).edit()
            .putString("camera_id", selectedCameraId)
            .putBoolean("tilted_layout", tiltedLayout)
            .putFloat("window_rotation_degrees", windowRotationDegrees)
            .apply()
    }

    private fun cycleCameraSource() {
        try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = manager.cameraIdList.toList()
            if (ids.isEmpty()) return
            val current = ids.indexOf(selectedCameraId).let { if (it < 0) 0 else it }
            selectedCameraId = ids[(current + 1) % ids.size]
            saveCameraLayout()
            closeCamera()
            if (cameraEnabled) texture?.let { if (it.isAvailable) openFrontCamera() }
        } catch (_: Exception) {}
    }

    private fun distance(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        openFrontCamera()
    }

    private fun closeCamera() {
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        session = null
        camera = null
    }

    private fun openFrontCamera() {
        if (!cameraEnabled || camera != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = manager.cameraIdList
            val id = selectedCameraId?.takeIf { ids.contains(it) }
                ?: ids.firstOrNull { manager.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT }
                ?: ids.firstOrNull() ?: return
            selectedCameraId = id
            val characteristics = manager.getCameraCharacteristics(id)
            cameraSensorOrientation = characteristics.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            cameraLensFacing = characteristics.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                ?: android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
            texture?.let { updatePreviewTransform(it) }
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    val st = texture?.surfaceTexture ?: return
                    st.setDefaultBufferSize(640, 480)
                    val output = Surface(st)
                    device.createCaptureSession(listOf(output), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(value: CameraCaptureSession) {
                            session = value
                            try {
                                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(output)
                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                }.build()
                                value.setRepeatingRequest(request, null, null)
                            } catch (_: Exception) {}
                        }
                        override fun onConfigureFailed(value: CameraCaptureSession) {}
                    }, null)
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); camera = null }
                override fun onError(device: CameraDevice, error: Int) { device.close(); camera = null }
            }, null)
        } catch (_: SecurityException) { stopSelf() }
        catch (_: Exception) { stopSelf() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { texture?.let { updatePreviewTransform(it) } }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        closing = true
        unregisterComponentCallbacks(configurationListener)
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        session = null; camera = null
        window?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        window = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.punjabbgmi.scanner.action.STOP_FACE_CAMERA"
    }
}