package com.aistudio.client

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object AppUpdater {

    private const val TAG = "AppUpdater"
    private const val REPO = "lizhuonya/ai-studio-android"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MANIFEST_ASSET_NAME = "update_manifest.json"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 64 * 1024
    private const val UPDATES_DIR = "updates"

    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)

    // ---------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------

    fun getCurrentVersionName(context: Context): String {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageInfo(context.packageName, 0)
            info.versionName ?: "0.0.0"
        } catch (e: Exception) {
            Log.w(TAG, "getCurrentVersionName failed", e)
            "0.0.0"
        }
    }

    fun checkForUpdate(activity: Activity, prefs: AppPrefs, silent: Boolean = false) {
        if (running.get()) {
            if (!silent) toastOnUi(activity, "正在检查更新，请稍候…")
            return
        }
        running.set(true)
        executor.execute {
            try {
                doCheck(activity, prefs, silent)
            } catch (e: Exception) {
                Log.e(TAG, "checkForUpdate failed", e)
                if (!silent) toastOnUi(activity, "检查更新失败：${e.message ?: "网络错误"}")
            } finally {
                running.set(false)
            }
        }
    }

    fun cleanupObsoleteCache(context: Context) {
        executor.execute {
            try {
                val dir = File(context.cacheDir, UPDATES_DIR)
                if (!dir.exists()) return@execute
                val currentSha = try {
                    DeltaPatcher.sha256Hex(File(context.applicationInfo.sourceDir))
                } catch (e: Exception) {
                    null
                }
                val files = dir.listFiles() ?: return@execute
                for (f in files) {
                    if (!f.isFile) continue
                    val keep = currentSha != null && try {
                        DeltaPatcher.sha256Hex(f).equals(currentSha, ignoreCase = true)
                    } catch (e: Exception) {
                        false
                    }
                    if (!keep) {
                        // 保留最近 24 小时内下载的文件，避免误删正在安装的包
                        val age = System.currentTimeMillis() - f.lastModified()
                        if (age > 24L * 60 * 60 * 1000) {
                            f.delete()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "cleanupObsoleteCache failed", e)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Core flow
    // ---------------------------------------------------------------------

    private fun doCheck(activity: Activity, prefs: AppPrefs, silent: Boolean) {
        val release = fetchJson(API_LATEST) ?: run {
            if (!silent) toastOnUi(activity, "无法获取版本信息")
            return
        }
        val tagName = release.optString("tag_name", "").trim()
        val body = release.optString("body", "")
        val assets = release.optJSONArray("assets") ?: JSONArray()

        val manifestAsset = findAsset(assets, MANIFEST_ASSET_NAME)
        val manifest: JSONObject? = if (manifestAsset != null) {
            val url = manifestAsset.optString("browser_download_url", "")
            if (url.isNotEmpty()) {
                try {
                    val text = fetchText(url)
                    if (text != null) JSONObject(text) else null
                } catch (e: Exception) {
                    Log.w(TAG, "manifest parse failed", e)
                    null
                }
            } else null
        } else null

        val remoteVersionName = manifest?.optString("version", "")?.takeIf { it.isNotBlank() }
            ?: tagName.removePrefix("v").removePrefix("V")
        val remoteVersionCode = manifest?.optInt("version_code", -1) ?: -1

        val currentName = getCurrentVersionName(activity)
        val currentCode = getCurrentVersionCode(activity)

        val hasUpdate = when {
            remoteVersionCode > 0 && currentCode > 0 -> remoteVersionCode > currentCode
            else -> compareVersionNames(remoteVersionName, currentName) > 0
        }

        if (!hasUpdate) {
            if (!silent) toastOnUi(activity, "已是最新版本 v$currentName")
            return
        }

        val apkName = manifest?.optString("apk_name", "")?.takeIf { it.isNotBlank() }
            ?: "AIStudio-v$remoteVersionName.apk"
        val apkSha = manifest?.optString("apk_sha256", "")?.takeIf { it.isNotBlank() }
        val apkSize = manifest?.optLong("apk_size", -1L) ?: -1L

        val fullApkAsset = findAssetByName(assets, apkName)
            ?: findApkAsset(assets)
        val fullApkUrl = fullApkAsset?.optString("browser_download_url", "")?.takeIf { it.isNotBlank() }

        if (fullApkUrl == null && manifest == null) {
            if (!silent) toastOnUi(activity, "未找到可下载的安装包")
            return
        }

        // 判断是否可走增量
        var delta: JSONObject? = null
        var deltaUrl: String? = null
        val deltas = manifest?.optJSONArray("deltas")
        if (deltas != null && deltas.length() > 0) {
            val installedSha = try {
                DeltaPatcher.sha256Hex(File(activity.applicationInfo.sourceDir))
            } catch (e: Exception) {
                Log.w(TAG, "installed sha failed", e)
                null
            }
            if (installedSha != null) {
                for (i in 0 until deltas.length()) {
                    val d = deltas.optJSONObject(i) ?: continue
                    val fromSha = d.optString("from_sha256", "")
                    if (fromSha.equals(installedSha, ignoreCase = true)) {
                        val patchName = d.optString("patch_name", "")
                        val patchAsset = findAssetByName(assets, patchName)
                        val patchUrl = patchAsset?.optString("browser_download_url", "")
                        if (patchUrl != null && patchUrl.isNotBlank()) {
                            delta = d
                            deltaUrl = patchUrl
                            break
                        }
                    }
                }
            }
        }

        val useDelta = delta != null && deltaUrl != null && fullApkUrl != null
        val downloadUrl = if (useDelta) deltaUrl!! else fullApkUrl
        if (downloadUrl == null) {
            if (!silent) toastOnUi(activity, "未找到可下载的安装包")
            return
        }

        val expectedSize = if (useDelta) {
            delta!!.optLong("patch_size", -1L)
        } else apkSize

        val expectedSha = if (useDelta) {
            delta!!.optString("patch_sha256", "").takeIf { it.isNotBlank() }
        } else apkSha

        val title = if (useDelta) "发现新版本 v$remoteVersionName（增量更新）" else "发现新版本 v$remoteVersionName"
        val message = buildString {
            append("当前版本：v$currentName\n")
            append("最新版本：v$remoteVersionName\n")
            if (expectedSize > 0) {
                append("下载大小：").append(formatSize(expectedSize)).append("\n")
            }
            if (body.isNotBlank()) {
                append("\n更新内容：\n")
                append(body.trim().take(600))
            }
        }

        showUpdateDialog(activity, prefs, title, message, useDelta, delta, fullApkUrl, apkName, apkSha, expectedSha, expectedSize, downloadUrl)
    }

    private fun showUpdateDialog(
        activity: Activity,
        prefs: AppPrefs,
        title: String,
        message: String,
        useDelta: Boolean,
        delta: JSONObject?,
        fullApkUrl: String?,
        apkName: String,
        apkSha: String?,
        expectedSha: String?,
        expectedSize: Long,
        downloadUrl: String
    ) {
        runOnUi(activity) {
            val theme = AppThemeManager.resolve(activity, prefs.themeId)
            val builder = AlertDialog.Builder(activity)
            builder.setTitle(title)
            builder.setMessage(message)
            builder.setPositiveButton("立即更新", null)
            builder.setNegativeButton("稍后", null)
            val dialog = builder.create()
            dialog.setOnShowListener {
                val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                positive.setOnClickListener {
                    dialog.dismiss()
                    startDownload(
                        activity, prefs, useDelta, delta, fullApkUrl,
                        apkName, apkSha, expectedSha, expectedSize, downloadUrl
                    )
                }
            }
            dialog.show()
        }
    }

    private fun startDownload(
        activity: Activity,
        prefs: AppPrefs,
        useDelta: Boolean,
        delta: JSONObject?,
        fullApkUrl: String?,
        apkName: String,
        apkSha: String?,
        expectedSha: String?,
        expectedSize: Long,
        downloadUrl: String
    ) {
        val updatesDir = File(activity.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val targetApk = File(updatesDir, apkName)
        val tempFile = if (useDelta) {
            File(updatesDir, "patch_${System.currentTimeMillis()}.aisdelta")
        } else {
            File(updatesDir, "$apkName.part")
        }

        val progressDialog = createProgressDialog(activity, prefs, if (useDelta) "正在下载增量补丁…" else "正在下载安装包…")
        runOnUi(activity) { progressDialog.show() }

        executor.execute {
            var success = false
            try {
                if (useDelta) {
                    var deltaOk = false
                    try {
                        downloadFile(downloadUrl, tempFile, expectedSize) { downloaded, total ->
                            updateProgress(activity, progressDialog, downloaded, total)
                        }
                        if (expectedSha != null) {
                            val actual = DeltaPatcher.sha256Hex(tempFile)
                            if (!actual.equals(expectedSha, ignoreCase = true)) {
                                throw IOException("增量补丁校验失败")
                            }
                        }
                        updateProgressText(activity, progressDialog, "正在合成安装包…")
                        val installedApk = File(activity.applicationInfo.sourceDir)
                        deltaOk = DeltaPatcher.applyPatch(installedApk, tempFile, targetApk).isSuccess && targetApk.exists()
                        if (deltaOk && apkSha != null) {
                            val actual = DeltaPatcher.sha256Hex(targetApk)
                            if (!actual.equals(apkSha, ignoreCase = true)) {
                                targetApk.delete()
                                deltaOk = false
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "delta stage failed, will fallback to full apk", e)
                        deltaOk = false
                    } finally {
                        tempFile.delete()
                    }
                    if (!deltaOk) {
                        if (fullApkUrl == null) throw IOException("增量升级失败且无完整包地址")
                        updateProgressText(activity, progressDialog, "增量失败，正在下载完整安装包…")
                        val part = File(updatesDir, "$apkName.part")
                        downloadFile(fullApkUrl, part, -1L) { downloaded, total ->
                            updateProgress(activity, progressDialog, downloaded, total)
                        }
                        if (apkSha != null) {
                            val actual = DeltaPatcher.sha256Hex(part)
                            if (!actual.equals(apkSha, ignoreCase = true)) {
                                part.delete()
                                throw IOException("完整包校验失败")
                            }
                        }
                        if (targetApk.exists()) targetApk.delete()
                        if (!part.renameTo(targetApk)) {
                            part.copyTo(targetApk, overwrite = true)
                            part.delete()
                        }
                    }
                } else {
                    downloadFile(downloadUrl, tempFile, expectedSize) { downloaded, total ->
                        updateProgress(activity, progressDialog, downloaded, total)
                    }
                    if (expectedSha != null) {
                        val actual = DeltaPatcher.sha256Hex(tempFile)
                        if (!actual.equals(expectedSha, ignoreCase = true)) {
                            throw IOException("下载文件校验失败")
                        }
                    }
                    if (targetApk.exists()) targetApk.delete()
                    if (!tempFile.renameTo(targetApk)) {
                        tempFile.copyTo(targetApk, overwrite = true)
                        tempFile.delete()
                    }
                }

                success = true
                runOnUi(activity) {
                    progressDialog.dismiss()
                    installApk(activity, targetApk)
                }
            } catch (e: Exception) {
                Log.e(TAG, "download failed", e)
                try { tempFile.delete() } catch (_: Exception) {}
                runOnUi(activity) {
                    progressDialog.dismiss()
                    toastOnUi(activity, "更新失败：${e.message ?: "未知错误"}")
                }
            } finally {
                if (!success) {
                    try { tempFile.delete() } catch (_: Exception) {}
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Download / progress
    // ---------------------------------------------------------------------

    private fun downloadFile(
        urlStr: String,
        dest: File,
        expectedSize: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        var currentUrl = urlStr
        var redirects = 0
        while (true) {
            val conn = openConnection(currentUrl)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank() || redirects++ > 5) throw IOException("重定向失败")
                    currentUrl = loc
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val total = if (expectedSize > 0) expectedSize else conn.contentLengthLong
                var downloaded = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(dest).use { output ->
                        val buf = ByteArray(BUFFER_SIZE)
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 120) {
                                lastReport = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, total)
                return
            } finally {
                try { conn.disconnect() } catch (_: Exception) {}
            }
        }
    }

    private fun createProgressDialog(activity: Activity, prefs: AppPrefs, initialText: String): AlertDialog {
        val theme = AppThemeManager.resolve(activity, prefs.themeId)
        val view = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val textView = TextView(activity).apply {
            text = initialText
            textSize = 15f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
        }
        view.addView(textView)
        view.addView(progressBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (12 * activity.resources.displayMetrics.density).toInt() })

        val dialog = AlertDialog.Builder(activity)
            .setTitle("应用更新")
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        return dialog
    }

    private fun updateProgress(activity: Activity, dialog: AlertDialog, downloaded: Long, total: Long) {
        runOnUi(activity) {
            if (!dialog.isShowing) return@runOnUi
            val view = dialog.window?.decorView?.findViewById<View>(android.R.id.content)
            val root = dialog.findViewById<LinearLayout>(android.R.id.content)
            // 通过自定义 view 查找
            val content = dialog.window?.decorView?.let { findProgressViews(it) }
            if (content != null) {
                val (tv, pb) = content
                if (total > 0) {
                    pb.isIndeterminate = false
                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                    pb.progress = pct
                    tv.text = "正在下载… ${formatSize(downloaded)} / ${formatSize(total)} ($pct%)"
                } else {
                    pb.isIndeterminate = true
                    tv.text = "正在下载… ${formatSize(downloaded)}"
                }
            }
        }
    }

    private fun updateProgressText(activity: Activity, dialog: AlertDialog, text: String) {
        runOnUi(activity) {
            if (!dialog.isShowing) return@runOnUi
            val content = dialog.window?.decorView?.let { findProgressViews(it) }
            if (content != null) {
                val (tv, pb) = content
                tv.text = text
                pb.isIndeterminate = true
            }
        }
    }

    private fun findProgressViews(root: View): Pair<TextView, ProgressBar>? {
        var tv: TextView? = null
        var pb: ProgressBar? = null
        fun walk(v: View) {
            if (v is TextView && tv == null) tv = v
            if (v is ProgressBar && pb == null) pb = v
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return if (tv != null && pb != null) Pair(tv!!, pb!!) else null
    }

    // ---------------------------------------------------------------------
    // Install
    // ---------------------------------------------------------------------

    private fun installApk(activity: Activity, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canInstall = activity.packageManager.canRequestPackageInstalls()
            if (!canInstall) {
                runOnUi(activity) {
                    AlertDialog.Builder(activity)
                        .setTitle("需要安装权限")
                        .setMessage("请允许本应用安装未知来源的应用，然后返回继续安装。")
                        .setPositiveButton("去设置") { _, _ ->
                            try {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${activity.packageName}")
                                )
                                activity.startActivity(intent)
                            } catch (e: Exception) {
                                Log.w(TAG, "open unknown sources settings failed", e)
                            }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
                return
            }
        }
        runOnUi(activity) {
            try {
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
            } catch (e: Exception) {
                Log.e(TAG, "installApk failed", e)
                toastOnUi(activity, "无法启动安装器：${e.message ?: "未知错误"}")
            }
        }
    }

    // ---------------------------------------------------------------------
    // HTTP helpers
    // ---------------------------------------------------------------------

    private fun openConnection(urlStr: String): HttpURLConnection {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AIStudio-Android-Updater")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        return conn
    }

    private fun fetchJson(urlStr: String): JSONObject? {
        val text = fetchText(urlStr) ?: return null
        return try { JSONObject(text) } catch (e: Exception) { null }
    }

    private fun fetchText(urlStr: String): String? {
        var currentUrl = urlStr
        var redirects = 0
        while (true) {
            val conn = openConnection(currentUrl)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank() || redirects++ > 5) return null
                    currentUrl = loc
                    continue
                }
                if (code !in 200..299) return null
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                try { conn.disconnect() } catch (_: Exception) {}
            }
        }
    }

    // ---------------------------------------------------------------------
    // Asset helpers
    // ---------------------------------------------------------------------

    private fun findAsset(assets: JSONArray, name: String): JSONObject? {
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name", "").equals(name, ignoreCase = true)) return a
        }
        return null
    }

    private fun findAssetByName(assets: JSONArray, name: String): JSONObject? {
        if (name.isBlank()) return null
        return findAsset(assets, name)
    }

    private fun findApkAsset(assets: JSONArray): JSONObject? {
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val n = a.optString("name", "")
            if (n.endsWith(".apk", ignoreCase = true)) return a
        }
        return null
    }

    // ---------------------------------------------------------------------
    // Version helpers
    // ---------------------------------------------------------------------

    private fun getCurrentVersionCode(context: Context): Int {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode
            }
        } catch (e: Exception) {
            0
        }
    }

    private fun compareVersionNames(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").removePrefix("V").split(".", "-")
        val pb = b.trim().removePrefix("v").removePrefix("V").split(".", "-")
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val sa = pa.getOrNull(i) ?: "0"
            val sb = pb.getOrNull(i) ?: "0"
            val na = sa.toIntOrNull()
            val nb = sb.toIntOrNull()
            if (na != null && nb != null) {
                if (na != nb) return na.compareTo(nb)
            } else {
                val c = sa.compareTo(sb, ignoreCase = true)
                if (c != 0) return c
            }
        }
        return 0
    }

    // ---------------------------------------------------------------------
    // UI helpers
    // ---------------------------------------------------------------------

    private fun runOnUi(activity: Activity, block: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                try { block() } catch (e: Exception) { Log.w(TAG, "ui block failed", e) }
            }
        }
    }

    private fun toastOnUi(activity: Activity, msg: String) {
        runOnUi(activity) {
            android.widget.Toast.makeText(activity, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 0) return "未知"
        val kb = 1024.0
        val mb = kb * 1024
        return when {
            bytes >= mb -> String.format("%.2f MB", bytes / mb)
            bytes >= kb -> String.format("%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
