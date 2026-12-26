package com.punjabbgmi.scanner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.library.generic.GenericStream

class YouTubeLiveService : Service(), ConnectChecker {
    companion object {
        const val ACTION_START = "com.punjabbgmi.pbo.YOUTUBE_START"
        const val ACTION_STOP = "com.punjabbgmi.pbo.YOUTUBE_STOP"
        const val ACTION_TOGGLE_MIC = "com.punjabbgmi.pbo.YOUTUBE_TOGGLE_MIC"
        const val EXTRA_RESULT_CODE = "youtube_result_code"
        const val EXTRA_RESULT_DATA = "youtube_result_data"
        const val EXTRA_RTMP_URL = "youtube_rtmp_url"
        private const val CHANNEL_ID = "pbo_youtube_live"
        private const val NOTIFICATION_ID = 74
    }

    private var projection: MediaProjection? = null
    private var stream: GenericStream? = null
    private var guestMixSource: PboGuestMixAudioSource? = null
    private var stopped = false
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
        if (intent?.action == ACTION_STOP) {
            stopLive()
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = notification("Preparing direct YouTube stream…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val endpoint = intent?.getStringExtra(EXTRA_RTMP_URL).orEmpty()
        if (data == null || endpoint.isBlank()) {
            update("Missing screen permission or RTMP destination.")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Android did not provide screen capture")
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopLive()
                    stopSelf()
                }
            }, android.os.Handler(mainLooper))

            val mixer = PboGuestMixAudioSource()
            val encoder = GenericStream(this, this, NoVideoSource(), mixer)
            val videoReady = encoder.prepareVideo(854, 480, 650_000, rotation = 0)
            val audioReady = encoder.prepareAudio(32000, true, 64000, echoCanceler = true, noiseSuppressor = true)
            if (!videoReady || !audioReady) throw IllegalStateException("This phone could not prepare video/audio encoding")
            // MediaProjection may deliver frames only when the game screen changes.
            // Force encoder renders so the independent PBO leaderboard layer keeps
            // refreshing even during static/loading screens and between OCR updates.
            encoder.getGlInterface().setForceRender(true, 15)
            encoder.changeVideoSource(ScreenSource(applicationContext, projection!!))
            PboGuestVideoEncoderLayer.setStream(encoder)
            PboLeaderboardVideoEncoderLayer.setStream(encoder)
            guestMixSource = mixer
            PboGuestAudioBridge.attach(mixer)
            stream = encoder
            update("Connecting to YouTube…")
            encoder.startStream(endpoint)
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
        guestMixSource?.let { PboGuestAudioBridge.detach(it) }
        guestMixSource = null
        PboGuestVideoEncoderLayer.setStream(null)
        PboGuestVideoEncoderLayer.setStatusListener(null)
        PboLeaderboardVideoEncoderLayer.setStream(null)
        PboLeaderboardVideoEncoderLayer.setStatusListener(null)
        try { stream?.stopStream() } catch (_: Exception) {}
        try { stream?.release() } catch (_: Exception) {}
        stream = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    override fun onDestroy() {
        try { unregisterReceiver(micToggleReceiver) } catch (_: Exception) {}
        stopLive()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConnectionStarted(url: String) { update("Connecting to YouTube…") }
    override fun onConnectionSuccess() { update("LIVE · YouTube connection established") }
    override fun onNewBitrate(bitrate: Long) { update("LIVE · ${bitrate / 1000} kbps") }
    override fun onConnectionFailed(reason: String) { update("YouTube connection failed: ${reason.take(100)}") }
    override fun onDisconnect() { update("YouTube stream disconnected") }
    override fun onAuthError() { update("YouTube rejected the stream key. Check the key.") }
    override fun onAuthSuccess() { update("YouTube stream key accepted") }
}
