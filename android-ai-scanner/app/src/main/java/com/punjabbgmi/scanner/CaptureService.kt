package com.punjabbgmi.scanner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioAttributes
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var frameCount = 0L
    private var lastOcrAt = 0L
    private var lastLiveFrameAt = 0L
    private var lastEnhancedRetryAt = 0L
    private var lastRecognizedText = ""
    private val ocrBusy = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameThread = HandlerThread("PBO-frame-fanout").apply { start() }
    private val frameHandler = Handler(frameThread.looper)
    @Volatile private var liveFrameListener: ((IntArray) -> Unit)? = null
    @Volatile private var gameAudioListener: ((ByteArray) -> Unit)? = null
    @Volatile private var gameAudioRunning = false
    @Volatile private var captureActive = false
    @Volatile private var captureStateListener: ((Boolean, String) -> Unit)? = null
    private var playbackAudioRecord: AudioRecord? = null
    private var playbackAudioThread: Thread? = null
    private val localBinder = LocalBinder()
    private val failClosedLiveFrame = IntArray(LIVE_WIDTH * LIVE_HEIGHT) { android.graphics.Color.BLACK }

    inner class LocalBinder : Binder() {
        fun isCapturing(): Boolean = captureActive && projection != null && display != null
        fun setCaptureStateListener(listener: ((Boolean, String) -> Unit)?) {
            captureStateListener = listener
            listener?.invoke(captureActive, if (captureActive) "Screen capture active" else "Screen capture is not active")
        }
        fun setLiveFrameListener(listener: ((IntArray) -> Unit)?) { liveFrameListener = listener }
        fun setGameAudioListener(listener: ((ByteArray) -> Unit)?) {
            gameAudioListener = listener
            if (listener == null) stopGameAudioCapture() else startGameAudioCapture()
        }
        fun isGameAudioCaptureRunning(): Boolean = gameAudioRunning
    }
    private val recognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            tearDownCapture("Screen capture stopped by host")
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        startForeground(NOTIFICATION_ID, notification("BGMI screen capture is starting"))
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        // Avoid opening a second projection/ImageReader session if Android redelivers start.
        if (projection != null && display != null) {
            updateNotification("Screen capture active · adaptive OCR running")
            return START_NOT_STICKY
        }

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // Explicitly notify bound clients: stopSelf() alone does not destroy
                // a service while YouTubeLiveService remains bound to it.
                tearDownCapture("Android stopped or revoked screen capture", stopProjection = false)
                stopSelf()
            }
        }, mainHandler)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        reader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 3)
        reader?.setOnImageAvailableListener({ source ->
            val frame = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            frameCount += 1
            val now = SystemClock.elapsedRealtime()
            val sendLiveFrame = liveFrameListener != null && now - lastLiveFrameAt >= LIVE_FRAME_INTERVAL_MS
            val runOcrNow = now - lastOcrAt >= OCR_INTERVAL_MS && ocrBusy.compareAndSet(false, true)
            if (!sendLiveFrame && !runOcrNow) {
                frame.close()
                return@setOnImageAvailableListener
            }
            val bitmap = try {
                imageToBitmap(frame)
            } catch (error: Exception) {
                Log.e(TAG, "Could not copy shared capture frame", error)
                if (runOcrNow) ocrBusy.set(false)
                null
            } finally {
                frame.close()
            }
            if (bitmap != null) {
                // Convert only frames needed by the 15 FPS encoder or adaptive OCR.
                if (sendLiveFrame) {
                    lastLiveFrameAt = now
                    publishLiveFrame(bitmap)
                }
                if (runOcrNow) {
                    lastOcrAt = now
                    runOcr(bitmap)
                } else if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            if (frameCount == 1L) {
                updateNotification("Screen connected · OCR and live frame source ready")
            }
        }, frameHandler)

        display = projection?.createVirtualDisplay(
            "PunjabBGMI-Capture", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, mainHandler
        )
        if (display == null) {
            tearDownCapture("Could not create the screen capture display")
            stopSelf()
            return START_NOT_STICKY
        }
        captureActive = true
        captureStateListener?.invoke(true, "Screen capture active")
        updateNotification("Screen capture active · adaptive on-device OCR ready")
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) startService(Intent(this, LiveOverlayService::class.java))
        return START_NOT_STICKY
    }

    /**
     * Captures playback audio through the SAME MediaProjection used by the OCR
     * VirtualDisplay. Android only supplies audio for apps that permit playback
     * capture; failure is non-fatal so host mic and guest audio keep working.
     */
    private fun startGameAudioCapture() {
        if (Build.VERSION.SDK_INT < 29 || gameAudioRunning || projection == null) return
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(GAME_AUDIO_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minimum = AudioRecord.getMinBufferSize(
                GAME_AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minimum <= 0) throw IllegalStateException("Android returned invalid playback audio buffer size")
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, GAME_AUDIO_BUFFER_BYTES))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("Android could not initialize BGMI playback capture")
            }
            playbackAudioRecord = record
            record.startRecording()
            gameAudioRunning = true
            playbackAudioThread = Thread({
                val buffer = ByteArray(GAME_AUDIO_BUFFER_BYTES)
                while (gameAudioRunning && !Thread.currentThread().isInterrupted) {
                    val count = try { record.read(buffer, 0, buffer.size) } catch (_: Exception) { -1 }
                    if (count > 0) {
                        val packet = buffer.copyOf(count - (count % 4))
                        if (packet.isNotEmpty()) {
                            try { gameAudioListener?.invoke(packet) } catch (error: Exception) {
                                Log.w(TAG, "BGMI playback audio delivery failed", error)
                            }
                        }
                    } else if (count < 0) {
                        Log.w(TAG, "BGMI playback capture read failed: $count")
                        break
                    }
                }
                gameAudioRunning = false
            }, "PBO-game-playback-audio").apply { start() }
            Log.i(TAG, "Android playback audio capture started at $GAME_AUDIO_SAMPLE_RATE Hz")
        } catch (error: Exception) {
            gameAudioRunning = false
            playbackAudioRecord?.release()
            playbackAudioRecord = null
            Log.w(TAG, "BGMI playback audio capture unavailable; mic and guest audio remain active", error)
        }
    }

    private fun stopGameAudioCapture() {
        gameAudioRunning = false
        val record = playbackAudioRecord
        playbackAudioRecord = null
        try { if (record?.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() } catch (_: Exception) {}
        try { record?.release() } catch (_: Exception) {}
        playbackAudioThread?.interrupt()
        playbackAudioThread = null
    }

    private fun imageToBitmap(frame: Image): Bitmap {
        val plane = frame.planes.firstOrNull()
            ?: throw IllegalStateException("Screen frame has no pixel plane")
        val pixelStride = plane.pixelStride
        val rowPaddingPixels = (plane.rowStride - pixelStride * frame.width) / pixelStride
        val paddedWidth = frame.width + rowPaddingPixels
        val padded = Bitmap.createBitmap(paddedWidth, frame.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        if (paddedWidth == frame.width) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, frame.width, frame.height)
        padded.recycle()
        return cropped
    }

    private fun publishLiveFrame(bitmap: Bitmap) {
        val listener = liveFrameListener ?: return
        try {
            val scaled = Bitmap.createScaledBitmap(bitmap, LIVE_WIDTH, LIVE_HEIGHT, true)
            try {
                val pixels = IntArray(LIVE_WIDTH * LIVE_HEIGHT)
                scaled.getPixels(pixels, 0, LIVE_WIDTH, 0, 0, LIVE_WIDTH, LIVE_HEIGHT)
                listener.invoke(pixels)
            } finally {
                if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
            }
        } catch (error: Exception) {
            Log.e(TAG, "Live encoder frame delivery failed", error)
        }
    }

    private fun runOcr(bitmap: Bitmap) {
        // First pass uses the untouched frame. A second, throttled contrast pass is
        // used only when the first result is sparse, so normal live matches stay light.
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                val originalLines = extractLines(result)
                val now = SystemClock.elapsedRealtime()
                val shouldRetry = shouldRetryWithEnhancedPass(originalLines) &&
                    now - lastEnhancedRetryAt >= ENHANCED_RETRY_INTERVAL_MS

                if (!shouldRetry) {
                    publishOcrLines(originalLines)
                    finishFrame(bitmap)
                    return@addOnSuccessListener
                }

                lastEnhancedRetryAt = now
                val enhanced = try {
                    createEnhancedBitmap(bitmap)
                } catch (error: Exception) {
                    Log.w(TAG, "Enhanced OCR preprocessing failed; keeping original result", error)
                    publishOcrLines(originalLines)
                    finishFrame(bitmap)
                    return@addOnSuccessListener
                }

                recognizer.process(InputImage.fromBitmap(enhanced, 0))
                    .addOnSuccessListener { enhancedResult ->
                        val enhancedLines = extractLines(enhancedResult)
                        val selected = if (qualityScore(enhancedLines) > qualityScore(originalLines) + 2) {
                            enhancedLines
                        } else {
                            originalLines
                        }
                        publishOcrLines(selected)
                    }
                    .addOnFailureListener { error ->
                        Log.w(TAG, "Enhanced OCR retry failed; keeping original result", error)
                        publishOcrLines(originalLines)
                    }
                    .addOnCompleteListener {
                        enhanced.recycle()
                        finishFrame(bitmap)
                    }
            }
            .addOnFailureListener { error ->
                Log.e(TAG, "On-device OCR failed", error)
                updateNotification("Screen capture active · OCR scan error")
                finishFrame(bitmap)
            }
    }

    private fun extractLines(result: Text): List<String> =
        result.textBlocks
            .flatMap { block -> block.lines.map { it.text.trim() } }
            .filter { it.isNotBlank() }
            .distinct()

    private fun shouldRetryWithEnhancedPass(lines: List<String>): Boolean {
        val text = lines.joinToString(" ")
        val usefulCharacters = text.count { it.isLetterOrDigit() }
        return lines.isEmpty() || lines.size < 3 || usefulCharacters < 24
    }

    private fun qualityScore(lines: List<String>): Int =
        lines.sumOf { line ->
            val useful = line.count { it.isLetterOrDigit() }
            useful + (line.length / 8) - if (useful <= 1) 4 else 0
        }

    private fun createEnhancedBitmap(source: Bitmap): Bitmap {
        val enhanced = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val grayscale = ColorMatrix().apply { setSaturation(0f) }
        val contrast = ColorMatrix(
            floatArrayOf(
                1.18f, 0f, 0f, 0f, -22f,
                0f, 1.18f, 0f, 0f, -22f,
                0f, 0f, 1.18f, 0f, -22f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        grayscale.postConcat(contrast)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(grayscale)
        }
        Canvas(enhanced).drawBitmap(source, 0f, 0f, paint)
        return enhanced
    }

    private fun publishOcrLines(lines: List<String>) {
        val text = lines.joinToString(" | ").take(MAX_OCR_CHARS)
        if (text.isBlank()) return
        if (text != lastRecognizedText) {
            lastRecognizedText = text
            Log.d(TAG, "OCR_TEXT: $text")
            updateNotification("OCR reading screen · text detected")
        }
        sendBroadcast(Intent(ACTION_OCR_TEXT).apply {
            setPackage(packageName)
            putExtra(EXTRA_OCR_TEXT, text)
        })
    }

    private fun finishFrame(bitmap: Bitmap) {
        if (!bitmap.isRecycled) bitmap.recycle()
        ocrBusy.set(false)
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "BGMI Screen Capture", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(message))
    }

    private fun notification(message: String): Notification =
        if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Punjab BGMI Scanner")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Punjab BGMI Scanner")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build()
        }

    private fun tearDownCapture(reason: String, stopProjection: Boolean = true) {
        val wasActive = captureActive || projection != null || display != null
        captureActive = false
        // Blacken the encoder before notifying the client or releasing the source.
        try { liveFrameListener?.invoke(failClosedLiveFrame) } catch (_: Exception) {}
        if (wasActive) {
            try { captureStateListener?.invoke(false, reason) } catch (error: Exception) {
                Log.w(TAG, "Capture-stop listener failed", error)
            }
        }
        liveFrameListener = null
        gameAudioListener = null
        stopGameAudioCapture()
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        display = null
        reader?.close()
        reader = null
        val oldProjection = projection
        projection = null
        if (stopProjection) {
            try { oldProjection?.stop() } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        tearDownCapture("Screen capture service stopped")
        captureStateListener = null
        stopService(Intent(this, LiveOverlayService::class.java))
        frameHandler.removeCallbacksAndMessages(null)
        frameThread.quitSafely()
        recognizer.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = localBinder

    companion object {
        const val ACTION_STOP = "com.punjabbgmi.scanner.CAPTURE_STOP"
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        const val ACTION_OCR_TEXT = "com.punjabbgmi.scanner.OCR_TEXT"
        const val EXTRA_OCR_TEXT = "ocr_text"
        private const val CHANNEL_ID = "bgmi_capture"
        private const val NOTIFICATION_ID = 31
        private const val OCR_INTERVAL_MS = 900L
        const val LIVE_WIDTH = 854
        const val LIVE_HEIGHT = 480
        private const val LIVE_FRAME_INTERVAL_MS = 66L
        private const val GAME_AUDIO_SAMPLE_RATE = 48000
        private const val GAME_AUDIO_BUFFER_BYTES = 8192
        private const val ENHANCED_RETRY_INTERVAL_MS = 2500L
        private const val MAX_OCR_CHARS = 1200
        private const val TAG = "PunjabBGMI-OCR"
    }
}
