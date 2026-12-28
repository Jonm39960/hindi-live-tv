package com.example.cleantv.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val version: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long
)

/**
 * Fully automatic GitHub Releases OTA updater.
 * - Compares BOTH semantic version (1.2.0) AND build number (-build-106) so every push to main
 *   that auto-publishes a GitHub Release automatically prompts all installed TV/phone devices.
 * - Checks quietly on launch and periodically onResume (every 15 minutes).
 */
object AppUpdater {
    private const val REPO_LATEST_API =
        "https://api.github.com/repos/Jonm39960/hindi-live-tv/releases/latest"
    private const val CHECK_INTERVAL_MS = 15L * 60 * 1000 // 15 minutes

    @Volatile
    private var lastCheckAtMillis = 0L

    @Volatile
    private var checkingNow = false

    @Volatile
    private var dismissedVersionThisSession: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCurrentVersionName(activity: Activity): String {
        return runCatching {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            info.versionName.orEmpty().ifBlank { "1.0.0" }
        }.getOrDefault("1.0.0")
    }

    @Suppress("DEPRECATION")
    fun getCurrentVersionCode(activity: Activity): Int {
        return runCatching {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
            else info.versionCode
        }.getOrDefault(0)
    }

    fun checkForUpdates(activity: Activity, manual: Boolean) {
        val now = System.currentTimeMillis()
        if (checkingNow) return
        if (!manual && (now - lastCheckAtMillis) < CHECK_INTERVAL_MS) return

        checkingNow = true
        lastCheckAtMillis = now

        val currentVersion = getCurrentVersionName(activity)
        val currentCode = getCurrentVersionCode(activity)

        if (manual) {
            dismissedVersionThisSession = null
            Toast.makeText(activity, "Checking for updates...", Toast.LENGTH_SHORT).show()
        }

        Thread {
            val result = fetchLatestRelease()
            mainHandler.post {
                checkingNow = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                result.fold(
                    onSuccess = { release ->
                        val isNewer = isNewerVersion(release.version, currentVersion, currentCode)
                        if (isNewer) {
                            if (manual || dismissedVersionThisSession != release.version) {
                                showUpdateDialog(activity, currentVersion, release)
                            }
                        } else if (manual) {
                            Toast.makeText(
                                activity,
                                "You are on the latest version (v$currentVersion)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onFailure = { err ->
                        if (manual) {
                            Toast.makeText(
                                activity,
                                "Update check failed: ${err.message ?: "Check internet"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
            }
        }.start()
    }

    private fun fetchLatestRelease(): Result<ReleaseInfo> = runCatching {
        val conn = (URL(REPO_LATEST_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            useCaches = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "HindiLiveTV-Updater/2.0")
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) {
                if (code == 404) "No public release found (HTTP 404)" else "GitHub returned HTTP $code"
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val version = tag.removePrefix("v").removePrefix("V").trim()
            require(version.isNotEmpty()) { "Invalid release version" }

            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            var apkName = "update.apk"
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        apkName = name
                        apkSize = a.optLong("size", 0L)
                        break
                    }
                }
            }
            require(apkUrl.startsWith("https://", ignoreCase = true)) {
                "No APK asset found in release $tag"
            }

            val title = json.optString("name", "Update $tag").ifBlank { "Update $tag" }
            val notes = json.optString("body", "").trim().take(600)
            ReleaseInfo(version, title, notes, apkUrl, apkName, apkSize)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractBuildNumber(version: String): Int {
        val m = Regex("""build[-_.]?(\d+)""", RegexOption.IGNORE_CASE).find(version)
        return m?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    internal fun isNewerVersion(remote: String, current: String, currentVersionCode: Int = 0): Boolean {
        val rParts = remote.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val cParts = current.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        // Same semantic version -> compare auto-incrementing build number (-build-N)
        val rBuild = extractBuildNumber(remote)
        val cBuild = extractBuildNumber(current)
        if (rBuild > 0 && cBuild > 0) return rBuild > cBuild
        if (rBuild > 0 && cBuild == 0) return rBuild > currentVersionCode
        return false
    }

    private fun showUpdateDialog(activity: Activity, currentVersion: String, release: ReleaseInfo) {
        val sizeMb = if (release.apkSizeBytes > 0) {
            "%.1f MB".format(release.apkSizeBytes / (1024.0 * 1024.0))
        } else {
            "APK"
        }
        val msg = buildString {
            append("Current: v$currentVersion  →  New: v${release.version} ($sizeMb)\n")
            if (release.notes.isNotBlank()) {
                append("\n")
                append(release.notes.replace("#", "").trim())
            }
        }

        AlertDialog.Builder(activity)
            .setTitle("Update Available")
            .setMessage(msg)
            .setPositiveButton("Update Now") { _, _ ->
                if (canInstallPackages(activity)) {
                    downloadAndInstall(activity, release)
                } else {
                    promptInstallPermission(activity)
                }
            }
            .setNegativeButton("Later") { _, _ ->
                dismissedVersionThisSession = release.version
            }
            .show()
    }

    private fun canInstallPackages(activity: Activity): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    private fun promptInstallPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AlertDialog.Builder(activity)
                .setTitle("Allow App Updates")
                .setMessage(
                    "One-time setting: enable \"Allow from this source\", then tap the version badge or \"Update Now\" again."
                )
                .setPositiveButton("Open Settings") { _, _ ->
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}")
                            )
                        )
                    }.onFailure {
                        Toast.makeText(
                            activity,
                            "Please allow 'Install unknown apps' in Settings",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun downloadAndInstall(activity: Activity, release: ReleaseInfo) {
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val statusView = TextView(activity).apply {
            text = "Connecting to GitHub..."
            textSize = 14f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * density).toInt() }
            isIndeterminate = release.apkSizeBytes <= 0
        }
        val pctView = TextView(activity).apply {
            text = "0%"
            gravity = Gravity.END
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }
        container.addView(statusView)
        container.addView(progressBar)
        container.addView(pctView)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading v${release.version}")
            .setView(container)
            .setCancelable(false)
            .create()
        dialog.show()

        Thread {
            val result = runCatching {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(dir, "update.apk")
                if (apkFile.exists()) apkFile.delete()

                val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "HindiLiveTV-Updater/2.0")
                }
                try {
                    val code = conn.responseCode
                    require(code in 200..299) { "Download failed (HTTP $code)" }
                    val total = if (release.apkSizeBytes > 0) release.apkSizeBytes else conn.contentLength.toLong()
                    var downloaded = 0L
                    var lastPct = -1

                    conn.inputStream.use { input ->
                        apkFile.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                downloaded += n
                                if (total > 0) {
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        val dlMb = "%.1f".format(downloaded / (1024.0 * 1024.0))
                                        val totMb = "%.1f".format(total / (1024.0 * 1024.0))
                                        mainHandler.post {
                                            if (dialog.isShowing) {
                                                progressBar.isIndeterminate = false
                                                progressBar.progress = pct
                                                statusView.text = "$dlMb MB / $totMb MB"
                                                pctView.text = "$pct%"
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    apkFile
                } finally {
                    conn.disconnect()
                }
            }

            mainHandler.post {
                if (dialog.isShowing) dialog.dismiss()
                result.fold(
                    onSuccess = { apkFile -> launchInstaller(activity, apkFile) },
                    onFailure = { err ->
                        Toast.makeText(
                            activity,
                            "Update download failed: ${err.message ?: "Error"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                )
            }
        }.start()
    }

    private fun launchInstaller(activity: Activity, apkFile: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        }.onFailure { err ->
            Toast.makeText(
                activity,
                "Could not open installer: ${err.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
