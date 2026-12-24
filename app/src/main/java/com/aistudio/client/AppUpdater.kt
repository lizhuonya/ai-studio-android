package com.aistudio.client

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 直连 GitHub Releases 的应用内自更新模块（对齐参考工程 v2.1.2 全部踩坑经验）：
 * - 点击检查更新立即 Toast 反馈，避免网络慢时以为按钮无反应
 * - 手动处理 302 重定向，下载 manifest / APK 时绝不携带 Accept: application/vnd.github+json
 * - update_manifest.json 支持重试 + asset API 兜底（Accept: application/octet-stream）
 * - 支持本地已校验 APK 缓存复用（取消安装或授权未知来源后无需重下 80MB+）
 * - 优先走 AISDLT01 增量补丁合成（含磁盘余量检查），任意失败自动无缝回落整包下载
 * - 主题化圆角弹窗 + 限高可滚动更新日志 + 「浏览器查看 ↗」外跳兜底 + 带「取消」进度窗
 */
object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val REPO = "lizhuonya/ai-studio-android"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MANIFEST_NAME = "update_manifest.json"
    private const val UPDATES_DIR = "updates"
    private const val USER_AGENT = "AIStudio-Android-Updater"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_API_MS = 15_000
    private const val READ_TIMEOUT_DL_MS = 30_000
    private const val BUFFER_SIZE = 32 * 1024

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val checking = AtomicBoolean(false)

    data class DeltaPatchInfo(
        val fromVersion: String,
        val fromSha256: String,
        val patchName: String,
        val patchDownloadUrl: String,
        val patchSizeBytes: Long,
        val patchSha256: String,
        val targetApkSha256: String,
        val targetApkSizeBytes: Long
    )

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val versionCode: Int,
        val title: String,
        val notes: String,
        val apkName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val apkSha256: String,
        val htmlUrl: String,
        val matchedPatch: DeltaPatchInfo? = null,
        val cachedApkFile: File? = null,
        val deltaFallbackHint: String = ""
    )

    private data class ManifestParseResult(
        val targetSha: String,
        val targetSize: Long,
        val versionCode: Int,
        val apkName: String,
        val patch: DeltaPatchInfo?,
        val fallbackHint: String = ""
    )

    /**
     * 启动时自动清理已安装完成或已过时的本地安装包缓存与残留临时文件。
     */
    fun cleanupObsoleteCache(context: Context) {
        ioExecutor.execute {
            try {
                val updateDir = File(context.cacheDir, UPDATES_DIR)
                if (!updateDir.exists()) return@execute
                val currentVer = getCurrentVersionName(context)
                val apkRegex = Regex("""AIStudio-v([0-9.]+)(?:-arm64)?\.apk""", RegexOption.IGNORE_CASE)
                updateDir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val m = apkRegex.matchEntire(file.name)
                    if (m == null) {
                        // 清理残留的 .aisdelta / .part / .tmp 文件
                        file.delete()
                    } else {
                        val fileVer = m.groupValues[1]
                        // 当前已装版本 >= 缓存包版本时，说明已升级完成，自动清理释放空间
                        if (!isNewerVersion(fileVer, currentVer)) {
                            file.delete()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun getCurrentVersionName(context: Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun getCurrentVersionCode(context: Context): Int {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode
            }
        } catch (_: Exception) {
            0
        }
    }

    fun checkForUpdate(activity: Activity, prefs: AppPrefs, silent: Boolean = false) {
        if (!silent) {
            toastOnUi(activity, "正在检查 GitHub 最新版本…")
        }
        if (!checking.compareAndSet(false, true)) {
            if (!silent) {
                toastOnUi(activity, "正在检查中，请稍候…")
            }
            return
        }

        ioExecutor.execute {
            try {
                val baseApk = File(activity.applicationInfo.sourceDir)
                val updateDir = File(activity.cacheDir, UPDATES_DIR)
                val release = fetchLatestRelease(baseApk, updateDir)
                val currentVer = getCurrentVersionName(activity)
                val currentCode = getCurrentVersionCode(activity)

                runOnUi(activity) {
                    if (release == null) {
                        if (!silent) {
                            Toast.makeText(activity, "未找到可用的发布版本", Toast.LENGTH_SHORT).show()
                        }
                        return@runOnUi
                    }

                    val hasUpdate = when {
                        release.versionCode > 0 && currentCode > 0 -> release.versionCode > currentCode
                        else -> isNewerVersion(release.versionName, currentVer)
                    }
                    if (hasUpdate) {
                        showUpdateDialog(activity, prefs, currentVer, release)
                    } else if (!silent) {
                        Toast.makeText(
                            activity,
                            "当前已是最新版本（v$currentVer）",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "checkForUpdate failed", e)
                if (!silent) {
                    runOnUi(activity) {
                        Toast.makeText(
                            activity,
                            "检查更新失败：${e.message ?: "请检查网络或代理"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } finally {
                checking.set(false)
            }
        }
    }

    private fun fetchLatestRelease(baseApk: File, updateDir: File): ReleaseInfo? {
        val body = fetchTextWithRedirects(
            LATEST_API,
            accept = "application/vnd.github+json",
            readTimeoutMs = READ_TIMEOUT_API_MS
        )
        val json = JSONObject(body)
        val tag = json.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null

        val assets = json.optJSONArray("assets") ?: return null
        var apkName = ""
        var downloadUrl = ""
        var sizeBytes = 0L
        var manifestUrl = ""
        var manifestApiUrl = ""
        val assetUrlMap = mutableMapOf<String, String>()

        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.isNotEmpty() && url.isNotEmpty()) {
                assetUrlMap[name] = url
            }
            if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isEmpty()) {
                apkName = name
                downloadUrl = url
                sizeBytes = asset.optLong("size", 0L)
            } else if (name.equals(MANIFEST_NAME, ignoreCase = true)) {
                manifestUrl = url
                manifestApiUrl = asset.optString("url", "")
            }
        }
        if (downloadUrl.isEmpty()) return null

        val versionName = tag.removePrefix("v").removePrefix("V")
        var apkSha256 = ""
        var manifestVersionCode = -1
        var matchedPatch: DeltaPatchInfo? = null
        var deltaFallbackHint = ""

        if (manifestUrl.isNotEmpty() || manifestApiUrl.isNotEmpty()) {
            val mRes = tryParseManifest(manifestUrl, manifestApiUrl, baseApk, assetUrlMap)
            apkSha256 = mRes.targetSha
            manifestVersionCode = mRes.versionCode
            if (mRes.targetSize > 0L) sizeBytes = mRes.targetSize
            if (mRes.apkName.isNotBlank() && assetUrlMap.containsKey(mRes.apkName)) {
                apkName = mRes.apkName
                downloadUrl = assetUrlMap[mRes.apkName] ?: downloadUrl
            }
            matchedPatch = mRes.patch
            deltaFallbackHint = mRes.fallbackHint
        }

        val cachedApk = findValidCachedApk(updateDir, apkName, sizeBytes, apkSha256)

        return ReleaseInfo(
            tagName = tag,
            versionName = versionName,
            versionCode = manifestVersionCode,
            title = json.optString("name", tag).ifBlank { tag },
            notes = json.optString("body", "").ifBlank { "包含体验优化与问题修复。" },
            apkName = apkName,
            downloadUrl = downloadUrl,
            sizeBytes = sizeBytes,
            apkSha256 = apkSha256,
            htmlUrl = json.optString("html_url", "https://github.com/$REPO/releases/latest"),
            matchedPatch = matchedPatch,
            cachedApkFile = cachedApk,
            deltaFallbackHint = deltaFallbackHint
        )
    }

    private fun safeUpdateFile(updateDir: File, rawName: String): File {
        val base = rawName.trim()
        if (base.isEmpty() || base.contains('/') || base.contains('\\') || base.contains("..")) {
            throw IOException("非法更新文件名：$rawName")
        }
        val dirCanonical = updateDir.canonicalPath
        val target = File(updateDir, base)
        val targetCanonical = target.canonicalPath
        if (!targetCanonical.startsWith(dirCanonical + File.separator)) {
            throw IOException("更新文件路径越界：$rawName")
        }
        return target
    }

    private fun findValidCachedApk(
        updateDir: File,
        apkName: String,
        expectedSize: Long,
        expectedSha256: String
    ): File? {
        // 缺少 SHA-256 或合法文件名时绝不复用缓存，避免误装残包/篡改包
        if (apkName.isBlank() || expectedSha256.isBlank()) return null
        val candidate = try {
            safeUpdateFile(updateDir, apkName)
        } catch (_: Exception) {
            return null
        }
        if (!candidate.exists() || !candidate.isFile) return null
        if (expectedSize > 0L && candidate.length() != expectedSize) return null
        val actualSha = try {
            DeltaPatcher.sha256Hex(candidate)
        } catch (_: Exception) {
            return null
        }
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) return null
        return candidate
    }

    private fun fetchManifestWithRetry(downloadUrl: String, apiUrl: String): String {
        var lastError: Exception? = null
        if (downloadUrl.isNotEmpty()) {
            repeat(2) { attempt ->
                try {
                    // 下载 browser_download_url 时不带 application/vnd.github+json
                    return fetchTextWithRedirects(downloadUrl, accept = null, readTimeoutMs = READ_TIMEOUT_API_MS)
                } catch (e: Exception) {
                    lastError = e
                    if (attempt == 0) {
                        try {
                            Thread.sleep(600L)
                        } catch (_: InterruptedException) {
                        }
                    }
                }
            }
        }
        if (apiUrl.isNotEmpty()) {
            try {
                return fetchTextWithRedirects(
                    apiUrl,
                    accept = "application/octet-stream",
                    readTimeoutMs = READ_TIMEOUT_API_MS
                )
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("增量清单为空")
    }

    private fun tryParseManifest(
        manifestUrl: String,
        manifestApiUrl: String,
        baseApk: File,
        assetUrlMap: Map<String, String>
    ): ManifestParseResult {
        return try {
            val text = fetchManifestWithRetry(manifestUrl, manifestApiUrl)
            val manifest = JSONObject(text)
            // 兼容 tools/apk_delta.py 的 snake_case 字段
            val targetSha = manifest.optString("apk_sha256", "")
            val targetSize = manifest.optLong("apk_size", 0L)
            val versionCode = manifest.optInt("version_code", -1)
            val apkName = manifest.optString("apk_name", "")
            val deltas = manifest.optJSONArray("deltas")

            if (targetSha.isBlank() || targetSize <= 0L || deltas == null || deltas.length() == 0) {
                return ManifestParseResult(
                    targetSha, targetSize, versionCode, apkName, null,
                    "（当前版本未提供增量补丁，将下载完整安装包）"
                )
            }
            if (!baseApk.exists() || !baseApk.canRead()) {
                return ManifestParseResult(
                    targetSha, targetSize, versionCode, apkName, null,
                    "（无法读取本机安装包基线，将下载完整安装包）"
                )
            }

            val installedSha = DeltaPatcher.sha256Hex(baseApk)
            for (i in 0 until deltas.length()) {
                val p = deltas.optJSONObject(i) ?: continue
                val fromSha = p.optString("from_sha256", "")
                if (fromSha.equals(installedSha, ignoreCase = true)) {
                    val patchName = p.optString("patch_name", "")
                    val patchUrl = assetUrlMap[patchName].orEmpty()
                    val patchSize = p.optLong("patch_size", 0L)
                    val patchSha = p.optString("patch_sha256", "")
                    if (patchName.isNotBlank() && patchUrl.isNotBlank() &&
                        patchSize > 0L && patchSha.isNotBlank() &&
                        targetSha.isNotBlank() && targetSize > 0L &&
                        !patchName.contains('/') && !patchName.contains('\\') && !patchName.contains("..")
                    ) {
                        val patch = DeltaPatchInfo(
                            fromVersion = p.optString("from_version", ""),
                            fromSha256 = fromSha,
                            patchName = patchName,
                            patchDownloadUrl = patchUrl,
                            patchSizeBytes = patchSize,
                            patchSha256 = patchSha,
                            targetApkSha256 = targetSha,
                            targetApkSizeBytes = targetSize
                        )
                        return ManifestParseResult(targetSha, targetSize, versionCode, apkName, patch)
                    }
                }
            }
            ManifestParseResult(
                targetSha, targetSize, versionCode, apkName, null,
                "（本机包校验与增量基线不一致，将下载完整安装包）"
            )
        } catch (e: Exception) {
            Log.w(TAG, "tryParseManifest failed: ${e.message}")
            ManifestParseResult(
                "", 0L, -1, "", null,
                "（未命中增量补丁：清单拉取失败，已回落整包）"
            )
        }
    }

    // ---------------------------------------------------------------------
    // Dialog UI helpers（与参考工程 v2.1.2 保持同款清晰层级与主题适配）
    // ---------------------------------------------------------------------

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private fun roundedDrawable(
        context: Context,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 16f,
        strokeWidthDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                radiusDp,
                context.resources.displayMetrics
            )
            setColor(fillColor)
            if (strokeColor != Color.TRANSPARENT && strokeWidthDp > 0f) {
                val strokePx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    strokeWidthDp,
                    context.resources.displayMetrics
                ).toInt().coerceAtLeast(1)
                setStroke(strokePx, strokeColor)
            }
        }
    }

    private fun rippleRoundedDrawable(
        context: Context,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 22f,
        strokeWidthDp: Float = 1f,
        rippleColor: Int
    ): RippleDrawable {
        val content = roundedDrawable(context, fillColor, strokeColor, radiusDp, strokeWidthDp)
        val mask = roundedDrawable(context, Color.WHITE, Color.TRANSPARENT, radiusDp, 0f)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val clamped = View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, clamped)
        }
    }

    private fun appendInlineFormatted(sb: SpannableStringBuilder, text: String) {
        val cleaned = text.replace("`", "")
        var idx = 0
        while (idx < cleaned.length) {
            val start = cleaned.indexOf("**", idx)
            if (start < 0) {
                sb.append(cleaned.substring(idx))
                break
            }
            val end = cleaned.indexOf("**", start + 2)
            if (end < 0) {
                sb.append(cleaned.substring(idx))
                break
            }
            sb.append(cleaned.substring(idx, start))
            val boldStart = sb.length
            sb.append(cleaned.substring(start + 2, end))
            sb.setSpan(StyleSpan(Typeface.BOLD), boldStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = end + 2
        }
    }

    private fun formatReleaseNotes(rawNotes: String, palette: AppThemeManager.ThemePalette): CharSequence {
        val lines = rawNotes.replace("\r\n", "\n").lines()
        val sb = SpannableStringBuilder()
        var first = true
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (!first) sb.append("\n")
            first = false
            when {
                trimmed.startsWith("#") -> {
                    val heading = trimmed.trimStart('#').trim()
                    val start = sb.length
                    sb.append(heading)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(palette.accent), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    sb.append("• ")
                    appendInlineFormatted(sb, trimmed.substring(2).trim())
                }
                else -> appendInlineFormatted(sb, trimmed)
            }
        }
        return if (sb.isEmpty()) "包含体验优化与问题修复。" else sb
    }

    private fun showUpdateDialog(
        activity: Activity,
        prefs: AppPrefs,
        currentVer: String,
        release: ReleaseInfo
    ) {
        val palette = AppThemeManager.resolve(activity, prefs.themeId)
        val fullMb = if (release.sizeBytes > 0) {
            String.format("%.1f MB", release.sizeBytes / (1024.0 * 1024.0))
        } else {
            "未知大小"
        }
        val cachedApk = release.cachedApkFile
        val patch = release.matchedPatch
        val isHighlighted = cachedApk != null || patch != null
        val badgeText = when {
            cachedApk != null -> "安装包已就绪（$fullMb），无需重复下载"
            patch != null -> {
                val patchMb = String.format("%.2f MB", patch.patchSizeBytes / (1024.0 * 1024.0))
                val savedPct = if (release.sizeBytes > 0) {
                    (100 - (patch.patchSizeBytes * 100 / release.sizeBytes)).coerceIn(1, 99)
                } else {
                    90
                }
                "极速增量更新 · $patchMb（省流 $savedPct%）"
            }
            else -> "完整安装包 · $fullMb"
        }
        val positiveLabel = when {
            cachedApk != null -> "直接安装"
            patch != null -> "极速增量升级"
            else -> "立即下载安装"
        }

        val rippleNeutral = if (palette.isLight) Color.argb(32, 0, 0, 0) else Color.argb(48, 255, 255, 255)
        val rippleAccent = if (palette.isLight) Color.argb(48, 255, 255, 255) else Color.argb(56, 0, 0, 0)

        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 20)
            setPadding(pad, pad, pad, pad)
            background = roundedDrawable(activity, palette.sheetGlassBg, palette.sheetStroke, radiusDp = 24f, strokeWidthDp = 1f)
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(activity).apply {
            text = "发现新版本"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val browserLink = TextView(activity).apply {
            text = "浏览器查看 ↗"
            setTextColor(palette.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 4), dp(activity, 4))
            background = rippleRoundedDrawable(activity, Color.TRANSPARENT, radiusDp = 10f, rippleColor = rippleNeutral)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                } catch (_: Exception) {
                }
            }
        }
        headerRow.addView(titleView)
        headerRow.addView(browserLink)
        rootCard.addView(headerRow)

        val subtitleView = TextView(activity).apply {
            text = "v$currentVer  →  v${release.versionName}"
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) }
        }
        rootCard.addView(subtitleView)

        val badgeView = TextView(activity).apply {
            text = badgeText
            setTextColor(if (isHighlighted) palette.accent else palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            if (isHighlighted) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(activity, 12), dp(activity, 9), dp(activity, 12), dp(activity, 9))
            background = roundedDrawable(
                activity,
                if (isHighlighted) palette.pillSelectedBg else palette.pillBg,
                palette.cardStroke,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 12) }
        }
        rootCard.addView(badgeView)

        if (cachedApk == null && patch == null && release.deltaFallbackHint.isNotBlank()) {
            val hintView = TextView(activity).apply {
                text = release.deltaFallbackHint
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(activity, 2), 0, dp(activity, 2), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 6) }
            }
            rootCard.addView(hintView)
        }

        val notesCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(activity, palette.cardBg, palette.cardStroke, radiusDp = 14f, strokeWidthDp = 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 12) }
        }
        val maxNotesHeight = (activity.resources.displayMetrics.heightPixels * 0.42f).toInt()
        val scrollView = MaxHeightScrollView(activity, maxNotesHeight).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val notesView = TextView(activity).apply {
            text = formatReleaseNotes(release.notes.trim(), palette)
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(0f, 1.35f)
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
        }
        scrollView.addView(notesView)
        notesCard.addView(scrollView)
        rootCard.addView(notesCard)

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 16) }
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(rootCard)
            .create()

        val btnLater = TextView(activity).apply {
            text = "稍后再说"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = rippleRoundedDrawable(
                activity, palette.pillBg, palette.cardStroke,
                radiusDp = 22f, strokeWidthDp = 1f, rippleColor = rippleNeutral
            )
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(activity, 44), 1f)
            setOnClickListener { dialog.dismiss() }
        }
        val spacer = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(activity, 10), 1)
        }
        val btnAction = TextView(activity).apply {
            text = positiveLabel
            setTextColor(palette.onAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = rippleRoundedDrawable(
                activity, palette.accent, Color.TRANSPARENT,
                radiusDp = 22f, strokeWidthDp = 0f, rippleColor = rippleAccent
            )
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(activity, 44), 1.35f)
            setOnClickListener {
                dialog.dismiss()
                if (cachedApk != null) {
                    installApk(activity, cachedApk)
                } else {
                    startDownloadAndInstall(activity, prefs, release)
                }
            }
        }

        buttonRow.addView(btnLater)
        buttonRow.addView(spacer)
        buttonRow.addView(btnAction)
        rootCard.addView(buttonRow)

        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val targetWidth = (activity.resources.displayMetrics.widthPixels * 0.90f)
                .toInt()
                .coerceAtMost(dp(activity, 420))
            setLayout(targetWidth, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun startDownloadAndInstall(
        activity: Activity,
        prefs: AppPrefs,
        release: ReleaseInfo
    ) {
        val cancelled = AtomicBoolean(false)
        val activeConn = AtomicReference<HttpURLConnection?>(null)
        val palette = AppThemeManager.resolve(activity, prefs.themeId)
        val rippleNeutral = if (palette.isLight) Color.argb(32, 0, 0, 0) else Color.argb(48, 255, 255, 255)

        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 20)
            setPadding(pad, pad, pad, pad)
            background = roundedDrawable(activity, palette.sheetGlassBg, palette.sheetStroke, radiusDp = 24f, strokeWidthDp = 1f)
        }
        val titleView = TextView(activity).apply {
            text = "正在更新至 v${release.versionName}"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(palette.accent)
            indeterminateTintList = ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(palette.pillBg)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 18) }
        }
        val statusText = TextView(activity).apply {
            text = "正在连接 GitHub…"
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 10) }
        }

        val progressDialog = MaterialAlertDialogBuilder(activity)
            .setView(rootCard)
            .setCancelable(false)
            .create()

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 18) }
        }
        val btnCancel = TextView(activity).apply {
            text = "取消"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(dp(activity, 24), 0, dp(activity, 24), 0)
            background = rippleRoundedDrawable(
                activity, palette.pillBg, palette.cardStroke,
                radiusDp = 20f, strokeWidthDp = 1f, rippleColor = rippleNeutral
            )
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 40))
            setOnClickListener {
                cancelled.set(true)
                val conn = activeConn.getAndSet(null)
                if (conn != null) {
                    Thread {
                        try {
                            conn.disconnect()
                        } catch (_: Exception) {
                        }
                    }.start()
                }
                progressDialog.dismiss()
            }
        }
        btnRow.addView(btnCancel)

        rootCard.addView(titleView)
        rootCard.addView(progressBar)
        rootCard.addView(statusText)
        rootCard.addView(btnRow)

        progressDialog.show()
        progressDialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val targetWidth = (activity.resources.displayMetrics.widthPixels * 0.90f)
                .toInt()
                .coerceAtMost(dp(activity, 420))
            setLayout(targetWidth, WindowManager.LayoutParams.WRAP_CONTENT)
        }

        ioExecutor.execute {
            val updateDir = File(activity.cacheDir, UPDATES_DIR).apply { mkdirs() }
            val safeApkName = release.apkName.ifBlank { "AIStudio-v${release.versionName}-arm64.apk" }
            val targetApk = try {
                safeUpdateFile(updateDir, safeApkName)
            } catch (e: Exception) {
                runOnUi(activity) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    Toast.makeText(activity, "更新失败：${e.message}", Toast.LENGTH_LONG).show()
                }
                return@execute
            }
            val partApk = File(updateDir, "${targetApk.name}.part")
            val patch = release.matchedPatch
            val patchFile = if (patch != null) {
                try {
                    safeUpdateFile(updateDir, patch.patchName)
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }

            try {
                var deltaSucceeded = false
                if (patch != null && patchFile != null &&
                    patch.patchSha256.isNotBlank() && patch.targetApkSha256.isNotBlank() &&
                    patch.patchSizeBytes > 0L && patch.targetApkSizeBytes > 0L &&
                    updateDir.usableSpace > patch.patchSizeBytes + patch.targetApkSizeBytes + 20L * 1024 * 1024
                ) {
                    try {
                        downloadFile(
                            activity = activity,
                            url = patch.patchDownloadUrl,
                            dest = patchFile,
                            expectedSize = patch.patchSizeBytes,
                            labelPrefix = "增量补丁下载中",
                            progressBar = progressBar,
                            statusText = statusText,
                            cancelled = cancelled,
                            activeConn = activeConn
                        )
                        if (cancelled.get()) return@execute

                        val actualPatchSha = DeltaPatcher.sha256Hex(patchFile)
                        if (!actualPatchSha.equals(patch.patchSha256, ignoreCase = true)) {
                            throw IOException("增量补丁 SHA-256 不一致")
                        }

                        runOnUi(activity) {
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                            statusText.text = "正在本地极速合成新版 APK…"
                        }
                        val baseApk = File(activity.applicationInfo.sourceDir)
                        var lastPatchPct = -1
                        val res = DeltaPatcher.applyPatch(baseApk, patchFile, targetApk) { written, total ->
                            val pct = if (total > 0) ((written * 100) / total).toInt().coerceIn(0, 100) else 0
                            if (pct != lastPatchPct) {
                                lastPatchPct = pct
                                runOnUi(activity) {
                                    progressBar.progress = pct
                                    statusText.text = "正在本地极速合成新版 APK（$pct%）…"
                                }
                            }
                        }
                        if (res.isFailure || !targetApk.exists()) {
                            throw res.exceptionOrNull() ?: IOException("增量合成失败")
                        }
                        val actualTargetSha = DeltaPatcher.sha256Hex(targetApk)
                        if (!actualTargetSha.equals(patch.targetApkSha256, ignoreCase = true)) {
                            throw IOException("合成安装包 SHA-256 不一致")
                        }
                        deltaSucceeded = true
                    } catch (e: Exception) {
                        Log.w(TAG, "delta failed, fallback to full apk: ${e.message}")
                        targetApk.delete()
                        if (cancelled.get()) return@execute
                        runOnUi(activity) {
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                            statusText.text = "增量补丁未通过校验，自动切换整包下载…"
                        }
                    } finally {
                        patchFile.delete()
                    }
                }

                if (!deltaSucceeded) {
                    downloadFile(
                        activity = activity,
                        url = release.downloadUrl,
                        dest = partApk,
                        expectedSize = release.sizeBytes,
                        labelPrefix = "整包下载中",
                        progressBar = progressBar,
                        statusText = statusText,
                        cancelled = cancelled,
                        activeConn = activeConn
                    )
                    if (cancelled.get()) {
                        partApk.delete()
                        return@execute
                    }
                    if (release.apkSha256.isNotBlank()) {
                        val actual = DeltaPatcher.sha256Hex(partApk)
                        if (!actual.equals(release.apkSha256, ignoreCase = true)) {
                            partApk.delete()
                            throw IOException("安装包校验失败，请重试")
                        }
                    } else {
                        Log.w(TAG, "apkSha256 missing; relying on Android APK signature verification")
                    }
                    if (targetApk.exists()) targetApk.delete()
                    if (!partApk.renameTo(targetApk)) {
                        partApk.copyTo(targetApk, overwrite = true)
                        partApk.delete()
                    }
                }

                runOnUi(activity) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    installApk(activity, targetApk)
                }
            } catch (e: Exception) {
                partApk.delete()
                patchFile?.delete()
                Log.e(TAG, "update download failed", e)
                runOnUi(activity) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!cancelled.get()) {
                        Toast.makeText(
                            activity,
                            "更新失败：${e.message ?: "请检查网络或代理"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // HTTP helpers（手动跟随重定向，下载资产绝不带 GitHub API Accept 头）
    // ---------------------------------------------------------------------

    private fun downloadFile(
        activity: Activity,
        url: String,
        dest: File,
        expectedSize: Long,
        labelPrefix: String,
        progressBar: ProgressBar,
        statusText: TextView,
        cancelled: AtomicBoolean,
        activeConn: AtomicReference<HttpURLConnection?>
    ) {
        val conn = openWithRedirects(url, accept = null, readTimeoutMs = READ_TIMEOUT_DL_MS)
        activeConn.set(conn)
        try {
            val total = if (conn.contentLengthLong > 0L) conn.contentLengthLong else expectedSize
            var downloaded = 0L
            var lastUiUpdate = 0L

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        if (cancelled.get()) return
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate >= 160) {
                            lastUiUpdate = now
                            val dlMb = downloaded / (1024.0 * 1024.0)
                            val totalMb = total / (1024.0 * 1024.0)
                            val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
                            runOnUi(activity) {
                                if (total > 0) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = pct
                                    statusText.text = String.format("%s：%.2f / %.2f MB（%d%%）", labelPrefix, dlMb, totalMb, pct)
                                } else {
                                    progressBar.isIndeterminate = true
                                    statusText.text = String.format("%s：%.2f MB…", labelPrefix, dlMb)
                                }
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (!cancelled.get() && expectedSize > 0L && downloaded != expectedSize) {
                throw IOException("文件大小校验失败（期望 $expectedSize 字节，实际 $downloaded 字节）")
            }
        } finally {
            activeConn.compareAndSet(conn, null)
            conn.disconnect()
        }
    }

    private fun fetchTextWithRedirects(
        startUrl: String,
        accept: String? = null,
        readTimeoutMs: Int = READ_TIMEOUT_API_MS
    ): String {
        val conn = openWithRedirects(startUrl, accept, readTimeoutMs)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openWithRedirects(
        startUrl: String,
        accept: String? = null,
        readTimeoutMs: Int = READ_TIMEOUT_DL_MS
    ): HttpURLConnection {
        var url = startUrl
        repeat(6) {
            val parsed = URL(url)
            if (!parsed.protocol.equals("https", ignoreCase = true)) {
                throw IOException("仅允许 HTTPS 连接：${parsed.protocol}")
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", USER_AGENT)
                // 仅在首次/显式请求 GitHub API 时带 Accept，避免跳往 CDN 时携带 api Accept 导致 406/失败
                if (!accept.isNullOrBlank() && url == startUrl) {
                    setRequestProperty("Accept", accept)
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("重定向地址为空")
                url = URL(parsed, loc).toString()
            } else if (code == HttpURLConnection.HTTP_OK) {
                return conn
            } else {
                conn.disconnect()
                throw IOException("HTTP $code")
            }
        }
        throw IOException("重定向次数过多")
    }

    // ---------------------------------------------------------------------
    // Install
    // ---------------------------------------------------------------------

    private fun installApk(activity: Activity, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            runOnUi(activity) {
                MaterialAlertDialogBuilder(activity)
                    .setTitle("需要允许安装更新")
                    .setMessage("新版本已就绪，请先开启「允许安装未知应用」权限，开启后再次点击「检查更新」即可直接安装（无需重新下载）。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("去开启") { _, _ ->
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
                    .show()
            }
            return
        }

        runOnUi(activity) {
            try {
                val apkUri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    apkFile
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "installApk failed", e)
                Toast.makeText(activity, "拉起系统安装器失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val r = remote.split(".", "-").map { it.toIntOrNull() ?: 0 }
        val l = local.split(".", "-").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun runOnUi(activity: Activity, block: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                try {
                    block()
                } catch (e: Exception) {
                    Log.w(TAG, "ui block failed", e)
                }
            }
        }
    }

    private fun toastOnUi(activity: Activity, msg: String) {
        runOnUi(activity) {
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
