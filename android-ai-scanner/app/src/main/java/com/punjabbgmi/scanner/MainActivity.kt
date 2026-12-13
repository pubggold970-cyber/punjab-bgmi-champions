package com.punjabbgmi.scanner

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recognized: TextView
    private val requestCode = 701

    private val ocrReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val text = intent?.getStringExtra(CaptureService.EXTRA_OCR_TEXT).orEmpty()
            if (text.isNotBlank()) {
                recognized.text = text
                status.text = "Status: Screen capture active · OCR text received"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 40, 28, 28)
            setBackgroundColor(0xFF071321.toInt())
        }
        val title = TextView(this).apply {
            text = "PUNJAB BGMI CHAMPIONS\nANDROID AI SCANNER"
            textSize = 22f
            setTextColor(0xFFF3C45B.toInt())
        }
        status = TextView(this).apply {
            text = "Status: Not started\n\nStart capture and approve Android's screen-sharing prompt."
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 22, 0, 18)
        }
        val start = Button(this).apply {
            text = "START SCREEN CAPTURE"
            setOnClickListener {
                startActivityForResult(manager.createScreenCaptureIntent(), requestCode)
            }
        }
        val stop = Button(this).apply {
            text = "STOP CAPTURE"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Status: Stopped"
            }
        }
        val scanTitle = TextView(this).apply {
            text = "LATEST SCREEN TEXT · ON-DEVICE OCR"
            textSize = 14f
            setTextColor(0xFFF3C45B.toInt())
            setPadding(0, 24, 0, 8)
        }
        recognized = TextView(this).apply {
            text = "Waiting for screen text…\n\nThis panel displays OCR text only. It does not confirm kills yet."
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(14, 14, 14, 14)
            setBackgroundColor(0xFF142638.toInt())
        }
        val scroll = ScrollView(this).apply {
            addView(recognized, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        layout.addView(title)
        layout.addView(status)
        layout.addView(start)
        layout.addView(stop)
        layout.addView(scanTitle)
        layout.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(layout)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(CaptureService.ACTION_OCR_TEXT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(ocrReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(ocrReceiver, filter)
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(ocrReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was not registered.
        }
        super.onStop()
    }

    @Deprecated("Legacy callback retained for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != this.requestCode) return
        if (resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(service)
            status.text = "Status: Permission approved · starting screen capture and OCR"
        } else {
            status.text = "Status: Screen-sharing permission not granted."
        }
    }
}
