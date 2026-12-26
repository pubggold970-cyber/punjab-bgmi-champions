package com.punjabbgmi.scanner

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Checks the latest public stable GitHub Release. Only downloads an APK asset
 * from a published release; workflow artifacts and draft/prerelease builds are
 * never offered to users.
 */
object PboUpdateChecker {
    private const val RELEASE_API =
        "https://api.github.com/repos/pubggold970-cyber/punjab-bgmi-champions/releases/latest"
    private const val RELEASE_PAGE =
        "https://github.com/pubggold970-cyber/punjab-bgmi-champions/releases/latest"

    fun checkOnLaunch(context: Context) {
        val appContext = context.applicationContext
        thread(name = "pbo-update-check") {
            try {
                val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("User-Agent", "PBO-Live-Studio-Android")
                }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) return@thread

                val release = JSONObject(body)
                if (release.optBoolean("draft", true) || release.optBoolean("prerelease", true)) return@thread
                val latestVersion = release.optString("tag_name").removePrefix("v").trim()
                val currentVersion = appContext.packageManager
                    .getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
                if (compareVersions(latestVersion, currentVersion) <= 0) return@thread

                val assets = release.optJSONArray("assets") ?: return@thread
                var apkName = ""
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    val url = asset.optString("browser_download_url")
                    if (name.startsWith("PBO-Live-Studio", ignoreCase = true) &&
                        name.endsWith(".apk", ignoreCase = true) &&
                        url.startsWith("https://github.com/")) {
                        apkName = name
                        apkUrl = url
                        break
                    }
                }
                if (apkUrl.isBlank()) return@thread

                val activity = context as? android.app.Activity ?: return@thread
                activity.runOnUiThread {
                    if (activity.isFinishing || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed)) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("NEW UPDATE AVAILABLE")
                        .setMessage("PBO Live Studio $latestVersion is available. Your teams, players and saved scores will remain in this app. Android will ask you to confirm the update.")
                        .setPositiveButton("UPDATE NOW") { _, _ -> downloadAndInstall(context, apkName, apkUrl) }
                        .setNegativeButton("LATER", null)
                        .show()
                }
            } catch (_: Exception) {
                // Update checks are optional; never block app startup or OCR.
            }
        }
    }

    private fun compareVersions(latest: String, current: String): Int {
        val a = Regex("\\d+").findAll(latest).mapNotNull { it.value.toIntOrNull() }.toList()
        val b = Regex("\\d+").findAll(current).mapNotNull { it.value.toIntOrNull() }.toList()
        if (a.isEmpty() || b.isEmpty()) return 0
        for (i in 0 until maxOf(a.size, b.size)) {
            val left = a.getOrElse(i) { 0 }
            val right = b.getOrElse(i) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    private fun downloadAndInstall(context: Context, fileName: String, apkUrl: String) {
        val appContext = context.applicationContext
        var downloadId = 0L
        var receiverRegistered = false
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != downloadId) return
                try {
                    val uri = manager.getUriForDownloadedFile(downloadId)
                    if (uri == null) {
                        Toast.makeText(appContext, "Update download failed. Please retry from the official PBO Releases page.", Toast.LENGTH_LONG).show()
                        return
                    }
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(installIntent)
                } catch (_: Exception) {
                    Toast.makeText(appContext, "Download complete. Tap the PBO update notification to install.", Toast.LENGTH_LONG).show()
                } finally {
                    try { appContext.unregisterReceiver(this) } catch (_: Exception) {}
                }
            }
        }

        try {
            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(receiver, filter)
            }
            receiverRegistered = true

            val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
                setTitle("PBO Live Studio update")
                setDescription("Downloading $fileName")
                setMimeType("application/vnd.android.package-archive")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
            }
            downloadId = manager.enqueue(request)
            Toast.makeText(context, "Update downloading. Android will open the installer when the download finishes.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            if (receiverRegistered) {
                try { appContext.unregisterReceiver(receiver) } catch (_: Exception) {}
            }
            Toast.makeText(context, "Could not start the update download. Open the official PBO Releases page.", Toast.LENGTH_LONG).show()
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)))
        }
    }
}
}
