package com.punjabbgmi.scanner

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private val requestCode = 701

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 48, 28, 28)
            setBackgroundColor(0xFF071321.toInt())
        }
        val title = TextView(this).apply {
            text = "PUNJAB BGMI CHAMPIONS\nANDROID AI SCANNER"
            textSize = 22f
            setTextColor(0xFFF3C45B.toInt())
        }
        status = TextView(this).apply {
            text = "Status: Not started\n\nPress Start Capture and approve Android's screen-sharing prompt."
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 28, 0, 28)
        }
        val start = Button(this).apply {
            text = "START SCREEN CAPTURE"
            setOnClickListener { startActivityForResult(manager.createScreenCaptureIntent(), requestCode) }
        }
        val stop = Button(this).apply {
            text = "STOP CAPTURE"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Status: Stopped"
            }
        }
        layout.addView(title)
        layout.addView(status)
        layout.addView(start)
        layout.addView(stop)
        setContentView(layout)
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
            status.text = "Status: Permission approved. Capture service starting.\n\nNext milestone: OCR kill-feed reading."
        } else {
            status.text = "Status: Permission not granted."
        }
    }
}
