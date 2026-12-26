package com.punjabbgmi.scanner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.BufferVideoSource
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.generic.GenericStream

class YouTubeLiveService : Service(), ConnectChecker {
    companion object {
        const val ACTION_START = "com.punjabbgmi.pbo.YOUTUBE_START"
        const val ACTION_STOP = "com.punjabbgmi.pbo.YOUTUBE_STOP"
        const val ACTION_TOGGLE_MIC = "com.punjabbgmi.pbo.YOUTUBE_TOGGLE_MIC"
        const val ACTION_SET_ROOM_PRIVACY = "com.punjabbgmi.pbo.SET_ROOM_PRIVACY"
        const val ACTION_LIVE_STATE = "com.punjabbgmi.pbo.YOUTUBE_LIVE_STATE"
        const val EXTRA_LIVE_ACTIVE = "youtube_live_active"
        const val EXTRA_LIVE_MESSAGE = "youtube_live_message"
        const val EXTRA_PRIVACY_ENABLED = "room_privacy_enabled"
        const val EXTRA_RTMP_URL = "youtube_rtmp_url"
        private const val CHANNEL_ID = "pbo_youtube_live"
        private const val NOTIFICATION_ID = 74
        private const val VIDEO_WIDTH = 854
        private const val VIDEO_HEIGHT = 480
    }

    private var stream: GenericStream? = null
    private var videoSource: BufferVideoSource? = null
    private var guestMixSource: PboGuestMixAudioSource? = null
    private var captureBinder: CaptureService.LocalBinder? = null
    private var captureBound = false
    private var pendingEndpoint = ""
    @Volatile private var roomPrivacyEnabled = true
    private val privateFrame = IntArray(VIDEO_WIDTH * VIDEO_HEIGHT) { android.graphics.Color.BLACK }
    private var stopped = false

    private val captureConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? CaptureService.LocalBinder
            if (binder == null || !binder.isCapturing()) {
                update("Room capture is not active. Start screen capture/OCR before YouTube Live.")
                stopLive()
                stopSelf()
                return
            }
            captureBinder = binder
            binder.setCaptureStateListener { active, reason ->
                if (!active && !stopped) {
                    // Projection revocation/manual capture teardown must stop RTMP,
                    // not leave YouTube connected to a frozen frame.
                    roomPrivacyEnabled = true
                    videoSource?.setBuffer(privateFrame)
                    stopLive()
                    publishLiveState(false, "$reason · YouTube Live stopped; game video remains hidden.")
                    update("$reason · YouTube Live stopped.")
                    stopSelf()
                }
            }
            binder.setGameAudioListener { pcm ->
                PboGameAudioBridge.submitPcm16(pcm, sampleRate = 48000, channels = 2)
            }
            update(if (binder.isGameAudioCaptureRunning()) {
                "BGMI playback audio capture active · mixing host + guest"
            } else {
                "BGMI playback audio unavailable · host mic + guest remain active"
            })
            binder.setLiveFrameListener { pixels ->
                val source = videoSource ?: return@setLiveFrameListener
                // Privacy suppresses only the game frame. PBO/guest GL layers and
                // the existing audio mixer remain attached to the encoder.
                source.setBuffer(if (roomPrivacyEnabled) privateFrame else pixels)
            }
            try {
                // Keep the privacy control disabled until RTMP connection succeeds.
                stream?.startStream(pendingEndpoint)
                update("Connecting · ROOM PRIVACY ON (game video hidden)")
            } catch (error: Exception) {
                update("YouTube stream could not start: ${error.message ?: "unknown error"}")
                stopLive()
                stopSelf()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            captureBinder?.setCaptureStateListener(null)
            captureBinder?.setLiveFrameListener(null)
            captureBinder?.setGameAudioListener(null)
            captureBinder = null
            roomPrivacyEnabled = true
            // Replace the last game frame immediately if the shared capture service dies.
            videoSource?.setBuffer(privateFrame)
            stopLive()
            publishLiveState(false, "OCR capture disconnected · YouTube Live stopped; game video is not exposed.")
            update("OCR capture disconnected · YouTube Live stopped.")
            stopSelf()
        }
    }

    private val micToggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { toggleMicrophone() }
    }

    override fun onCreate() {
        super.onCreate()
        PboGuestVideoEncoderLayer.setStatusListener { message -> update(message) }
        PboLeaderboardVideoEncoderLayer.setStatusListener { message -> update(message) }
        val filter = IntentFilter(ACTION_TOGGLE_MIC)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(micToggleReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(micToggleReceiver, filter)
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "PBO YouTube Live", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopLive()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_ROOM_PRIVACY -> {
                if (stream == null) {
                    roomPrivacyEnabled = true
                    stopSelf()
                    return START_NOT_STICKY
                }
                roomPrivacyEnabled = intent.getBooleanExtra(EXTRA_PRIVACY_ENABLED, true)
                // Hide the last submitted game frame immediately. Do not wait for
                // another ImageReader callback: a static BGMI screen may not emit one.
                if (roomPrivacyEnabled) videoSource?.setBuffer(privateFrame)
                val message = if (roomPrivacyEnabled) "ROOM PRIVACY ON · game video hidden" else "ROOM PRIVACY OFF · game video visible"
                publishLiveState(true, message)
                update(message)
                return START_NOT_STICKY
            }
        }

        val endpoint = intent?.getStringExtra(EXTRA_RTMP_URL).orEmpty()
        if (endpoint.isBlank()) {
            update("Missing YouTube RTMP destination.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (stream != null) {
            update("YouTube Live is already running.")
            return START_NOT_STICKY
        }

        stopped = false
        roomPrivacyEnabled = true // Fail closed: never expose the game until host presses SHOW GAME.
        pendingEndpoint = endpoint
        val notification = notification("Preparing shared OCR + YouTube capture…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)

        try {
            val mixer = PboGuestMixAudioSource()
            val encoder = GenericStream(this, this, NoVideoSource(), mixer)
            val videoReady = encoder.prepareVideo(VIDEO_WIDTH, VIDEO_HEIGHT, 650_000, rotation = 0)
            val audioReady = encoder.prepareAudio(32000, true, 64000, echoCanceler = true, noiseSuppressor = true)
            if (!videoReady || !audioReady) throw IllegalStateException("This phone could not prepare video/audio encoding")
            encoder.getGlInterface().setForceRender(true, 15)
            val source = BufferVideoSource(BufferVideoSource.Format.ARGB, 650_000)
            encoder.changeVideoSource(source)
            PboGuestVideoEncoderLayer.setStream(encoder)
            PboLeaderboardVideoEncoderLayer.setStream(encoder)
            guestMixSource = mixer
            PboGuestAudioBridge.attach(mixer)
            PboGameAudioBridge.attach(mixer)
            videoSource = source
            stream = encoder

            captureBound = bindService(Intent(this, CaptureService::class.java), captureConnection, Context.BIND_AUTO_CREATE)
            if (!captureBound) throw IllegalStateException("Could not connect to the existing OCR capture session")
            update("Waiting for shared OCR capture frames · privacy ON")
        } catch (error: Exception) {
            update("Stream could not start: ${error.message ?: "unknown error"}")
            stopLive()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder.setContentTitle("PBO Live Studio")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()
    }

    private fun publishLiveState(active: Boolean, message: String) {
        sendBroadcast(Intent(ACTION_LIVE_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_LIVE_ACTIVE, active)
            putExtra(EXTRA_PRIVACY_ENABLED, roomPrivacyEnabled)
            putExtra(EXTRA_LIVE_MESSAGE, message)
        })
    }

    private fun update(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
    }

    private fun toggleMicrophone() {
        val microphone = guestMixSource ?: run {
            update("Microphone control is unavailable.")
            return
        }
        val muted = microphone.isHostMicrophoneMuted()
        microphone.setHostMicrophoneMuted(!muted)
        update(if (muted) "LIVE · Microphone ON" else "LIVE · Microphone OFF")
    }

    private fun stopLive() {
        if (stopped) return
        stopped = true
        publishLiveState(false, "YouTube Live is not running. Room Privacy control disabled.")
        captureBinder?.setCaptureStateListener(null)
        captureBinder?.setLiveFrameListener(null)
        captureBinder?.setGameAudioListener(null)
        captureBinder = null
        if (captureBound) {
            try { unbindService(captureConnection) } catch (_: Exception) {}
            captureBound = false
        }
        guestMixSource?.let {
            PboGuestAudioBridge.detach(it)
            PboGameAudioBridge.detach(it)
        }
        guestMixSource = null
        PboGuestVideoEncoderLayer.setStream(null)
        PboGuestVideoEncoderLayer.setStatusListener(null)
        PboLeaderboardVideoEncoderLayer.setStream(null)
        PboLeaderboardVideoEncoderLayer.setStatusListener(null)
        try { stream?.stopStream() } catch (_: Exception) {}
        try { stream?.release() } catch (_: Exception) {}
        stream = null
        videoSource = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    override fun onDestroy() {
        try { unregisterReceiver(micToggleReceiver) } catch (_: Exception) {}
        stopLive()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConnectionStarted(url: String) { update("Connecting to YouTube…") }
    override fun onConnectionSuccess() {
        publishLiveState(true, if (roomPrivacyEnabled) "LIVE · YouTube connected · ROOM PRIVACY ON" else "LIVE · YouTube connected · ROOM PRIVACY OFF")
        update(if (roomPrivacyEnabled) "LIVE · YouTube connected · ROOM PRIVACY ON" else "LIVE · YouTube connected · ROOM PRIVACY OFF")
    }
    override fun onNewBitrate(bitrate: Long) { update("LIVE · ${bitrate / 1000} kbps") }
    override fun onConnectionFailed(reason: String) {
        val message = "YouTube connection failed: ${reason.take(100)}"
        stopLive()
        publishLiveState(false, message)
        update(message)
        stopSelf()
    }
    override fun onDisconnect() {
        if (!stopped) {
            stopLive()
            publishLiveState(false, "YouTube stream disconnected · Room Privacy control disabled.")
            update("YouTube stream disconnected · Room Privacy control disabled.")
            stopSelf()
        }
    }
    override fun onAuthError() {
        val message = "YouTube rejected the stream key. Check the key."
        stopLive()
        publishLiveState(false, message)
        update(message)
        stopSelf()
    }
    override fun onAuthSuccess() { update("YouTube stream key accepted") }
}

// CI rerun marker: privacy-on immediately submits the preallocated black encoder frame.
