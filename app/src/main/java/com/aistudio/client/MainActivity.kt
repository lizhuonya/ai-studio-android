package com.aistudio.client

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.aistudio.client.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private lateinit var geckoSession: GeckoSession
    private var popupSession: GeckoSession? = null
    private var popupGeckoView: GeckoView? = null
    private var popupCanGoBack: Boolean = false
    private var sessionNeedsRecovery: Boolean = false
    private var isRecoveringSession: Boolean = false
    private var hasPaintedCurrentPage: Boolean = false
    private var hasStartedInitialLoad: Boolean = false
    private var isPageLoading: Boolean = false
    private var lastPageStartAt: Long = 0L
    private var surfaceRecoveryAttempts: Int = 0
    private var surfaceWatchdogRunnable: Runnable? = null
    private var renderCurtainTimeoutRunnable: Runnable? = null
    private val diagLogs = ArrayDeque<String>()
    private lateinit var studioBridge: StudioBridge
    private lateinit var voiceInputHelper: VoiceInputHelper

    private var currentUrl: String = AppPrefs.DEFAULT_URL
    private var canGoBackState: Boolean = false
    private var lastBackPressTime: Long = 0L
    private data class PendingAndroidPerm(
        val permissions: Array<String>,
        val callback: GeckoSession.PermissionDelegate.Callback
    )

    private data class PendingMediaPerm(
        val needed: Array<String>,
        val video: GeckoSession.PermissionDelegate.MediaSource?,
        val audio: GeckoSession.PermissionDelegate.MediaSource?,
        val callback: GeckoSession.PermissionDelegate.MediaCallback
    )

    private val androidPermQueue = ArrayDeque<PendingAndroidPerm>()
    private var activeAndroidPerm: PendingAndroidPerm? = null
    private val mediaPermQueue = ArrayDeque<PendingMediaPerm>()
    private var activeMediaPerm: PendingMediaPerm? = null
    private var pendingFilePrompt: GeckoSession.PromptDelegate.FilePrompt? = null
    private var pendingFileResult: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? = null
    private var pendingVoiceAudioCallback: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var fabDragging = false
    private var fabTouchDownX = 0f
    private var fabTouchDownY = 0f
    private var fabStartX = 0f
    private var fabStartY = 0f
    private var fabMoved = false
    private var fabLongPressed = false
    private var fabNeedsRelayout = false
    private var fabLongPressRunnable: Runnable? = null
    private var controlSheet: ControlSheetDialog? = null

    private val keepAliveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                KeepAliveService.ACTION_REFRESH -> {
                    reloadCurrentPage()
                }
                KeepAliveService.ACTION_STOPPED -> {
                    prefs.keepAliveEnabled = false
                    controlSheet?.refreshSwitches()
                }
            }
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Android 13+ 即便拒绝通知权限，也允许启动前台保活服务维持长流式连接
            startKeepAliveIfEnabled()
        }

    private val runtimePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val current = activeAndroidPerm
            activeAndroidPerm = null
            if (current != null) {
                val allGranted = result.values.all { it }
                if (allGranted) current.callback.grant() else current.callback.reject()
            }
            dispatchNextAndroidPerm()
        }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val current = activeMediaPerm
            activeMediaPerm = null
            if (current != null) {
                val videoGranted = result[Manifest.permission.CAMERA] ?: false
                val audioGranted = result[Manifest.permission.RECORD_AUDIO] ?: false
                val selectedVideo = if (videoGranted) current.video else null
                val selectedAudio = if (audioGranted) current.audio else null
                if (selectedVideo != null || selectedAudio != null) {
                    current.callback.grant(selectedVideo, selectedAudio)
                } else {
                    current.callback.reject()
                }
            }
            dispatchNextMediaPerm()
        }

    private fun dispatchNextAndroidPerm() {
        if (activeAndroidPerm != null) return
        val next = androidPermQueue.removeFirstOrNull() ?: return
        activeAndroidPerm = next
        try {
            runtimePermissionLauncher.launch(next.permissions)
        } catch (e: RuntimeException) {
            Log.w(TAG, "runtimePermissionLauncher failed: ${e.message}")
            activeAndroidPerm = null
            next.callback.reject()
            dispatchNextAndroidPerm()
        }
    }

    private fun dispatchNextMediaPerm() {
        if (activeMediaPerm != null) return
        val next = mediaPermQueue.removeFirstOrNull() ?: return
        activeMediaPerm = next
        try {
            mediaPermissionLauncher.launch(next.needed)
        } catch (e: RuntimeException) {
            Log.w(TAG, "mediaPermissionLauncher failed: ${e.message}")
            activeMediaPerm = null
            next.callback.reject()
            dispatchNextMediaPerm()
        }
    }

    private val voiceAudioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val cb = pendingVoiceAudioCallback
            pendingVoiceAudioCallback = null
            if (granted) {
                cb?.invoke()
            } else {
                Toast.makeText(this, "需要麦克风权限以使用语音输入", Toast.LENGTH_SHORT).show()
            }
        }

    private val voiceIntentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            voiceInputHelper.handleActivityResult(result.resultCode, result.data)
        }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val prompt = pendingFilePrompt
            val promptResult = pendingFileResult
            pendingFilePrompt = null
            pendingFileResult = null
            if (prompt == null || promptResult == null) return@registerForActivityResult
            if (result.resultCode != Activity.RESULT_OK) {
                promptResult.complete(prompt.dismiss())
                return@registerForActivityResult
            }
            val data = result.data
            val uris = mutableListOf<Uri>()
            if (data != null) {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                } else {
                    data.data?.let { uris.add(it) }
                }
            }
            if (uris.isEmpty()) {
                promptResult.complete(prompt.dismiss())
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                val files = withContext(Dispatchers.IO) {
                    copyUrisToUploadCache(uris)
                }
                if (files.isEmpty()) {
                    promptResult.complete(prompt.dismiss())
                    return@launch
                }
                val fileUris = files.map { Uri.fromFile(it) }.toTypedArray()
                promptResult.complete(prompt.confirm(this@MainActivity, fileUris))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.rootContainer)

        prefs = AppPrefs(this)
        DownloadHelper.ensureNotificationChannel(this)
        voiceInputHelper = VoiceInputHelper(
            activity = this,
            prefs = prefs,
            launchRecognizerIntent = { intent -> voiceIntentLauncher.launch(intent) },
            requestAudioPermission = { onGranted ->
                pendingVoiceAudioCallback = onGranted
                voiceAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onTextRecognized = { text -> deliverVoiceText(text) }
        )
        applyActiveTheme()
        applyScreenOnFlag()

        setupEdgeToEdge()
        binding.btnClosePopup.setOnClickListener { closePopupSession() }
        binding.btnRecoveryReload.setOnClickListener {
            recoverTimestamps.clear()
            recoverGeckoSession("manual_overlay_reload")
        }
        binding.btnRecoveryHome.setOnClickListener {
            recoverTimestamps.clear()
            currentUrl = AppPrefs.DEFAULT_URL
            recoverGeckoSession("manual_overlay_home")
        }
        binding.btnRecoveryCopyLog.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("render_diagnostic", buildDiagnosticReport()))
            Toast.makeText(this, "已复制渲染诊断日志", Toast.LENGTH_SHORT).show()
        }
        setupGeckoSession()
        setupFab()
        setupBackPressed()
        registerKeepAliveReceiver()

        val initialUrl = resolveInitialUrl(intent)
        currentUrl = initialUrl
        // 优先等待内置扩展挂载再加载首屏；同时设置 3 秒 Watchdog，确保桥接异常/卡住时绝不阻塞首屏
        val initialLoadTriggered = java.util.concurrent.atomic.AtomicBoolean(false)
        val triggerInitialLoad = Runnable {
            if (!isFinishing && !isDestroyed && initialLoadTriggered.compareAndSet(false, true)) {
                loadUrl(initialUrl)
            }
        }
        mainHandler.postDelayed(triggerInitialLoad, 3000L)
        studioBridge.install(sharedRuntime(this)) {
            mainHandler.removeCallbacks(triggerInitialLoad)
            triggerInitialLoad.run()
        }

        AppUpdater.cleanupObsoleteCache(this)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                AppUpdater.checkForUpdate(this, prefs, silent = true)
            }
        }, 2500L)

        if (prefs.keepAliveEnabled) {
            ensureNotificationPermissionAndStart()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun resolveInitialUrl(intent: Intent?): String {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data?.toString()
            if (!uri.isNullOrBlank() && isAiStudioUrl(uri)) {
                return uri
            }
        }
        val saved = prefs.lastUrl
        // 自动清洗旧版本因 contains("aistudio.google.com") 误存的过期 accounts.google.com 登录地址
        if (isAiStudioUrl(saved)) {
            return saved
        }
        prefs.lastUrl = AppPrefs.DEFAULT_URL
        return AppPrefs.DEFAULT_URL
    }

    private fun handleIntent(intent: Intent?) {
        // 仅当外部明确传入 AI Studio 深链接（ACTION_VIEW）且与当前页不同时才跳转，
        // 避免 singleTask 从桌面/通知栏/权限设置页切回前台时误重载刷新当前页面
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data?.toString()?.trim().orEmpty()
        if (uri.isEmpty() || !isAiStudioUrl(uri)) return
        if (uri != currentUrl) {
            loadUrl(uri)
        }
    }

    private fun setupEdgeToEdge() {
        // 仅在 insets 数值真实变化时更新 padding，避免 updateLayoutParams 触发 Insets/Layout 死循环卡死
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(sysBars.bottom, ime.bottom)
            if (view.paddingLeft != sysBars.left ||
                view.paddingTop != sysBars.top ||
                view.paddingRight != sysBars.right ||
                view.paddingBottom != bottomInset
            ) {
                view.setPadding(sysBars.left, sysBars.top, sysBars.right, bottomInset)
            }
            insets
        }
    }

    private fun buildSessionSettings(): GeckoSessionSettings {
        return GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .useTrackingProtection(false)
            .userAgentMode(
                if (prefs.desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(
                if (prefs.desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            )
            .build()
    }

    private fun setupGeckoSession() {
        val runtime = sharedRuntime(this)
        geckoSession = GeckoSession(buildSessionSettings())
        binding.geckoView.coverUntilFirstPaint(AppThemeManager.resolve(this, prefs.themeId).windowBg)

        studioBridge = sharedBridge(applicationContext, prefs).apply {
            onPageStateChanged = { title, url ->
                if (url.isNotBlank() && isHttpUrl(url)) currentUrl = url
                val label = title.ifBlank { "AI Studio 后台保活运行中" }
                KeepAliveService.updateStatus(this@MainActivity, label)
            }
            onStatusChanged = {
                controlSheet?.refreshBadge()
            }
        }

        attachSessionDelegates(geckoSession, isPopup = false)

        geckoSession.open(runtime)
        geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        geckoSession.setActive(true)
        runtime.webExtensionController.setTabActive(geckoSession, true)
        binding.geckoView.setSession(geckoSession)
    }

    private fun attachSessionDelegates(targetSession: GeckoSession, isPopup: Boolean) {
        targetSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url.isNullOrBlank()) return
                if (isPopup) {
                    runOnUiThread {
                        val host = try { Uri.parse(url).host.orEmpty() } catch (_: Exception) { "" }
                        if (host.isNotBlank()) {
                            binding.popupTitle.text = host
                        }
                    }
                    return
                }
                if (isHttpUrl(url)) {
                    currentUrl = url
                }
                if (isAiStudioUrl(url)) {
                    prefs.lastUrl = url
                }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                val lower = uri.lowercase(Locale.ROOT)
                // 明确拒绝 javascript: 伪协议导航，缩小注入面
                if (lower.startsWith("javascript:")) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                // 放行 http/https/about:blank/blob/data，避免误拦 Google 登录子域名、国家域、reCAPTCHA 或 iframe
                if (lower.startsWith("http://") ||
                    lower.startsWith("https://") ||
                    lower == "about:blank" ||
                    lower.startsWith("about:blank#") ||
                    lower.startsWith("about:blank?") ||
                    lower.startsWith("blob:") ||
                    lower.startsWith("data:")
                ) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                // 仅将 intent:/mailto:/tel: 等非网页协议交由系统处理
                if (!request.isRedirect && request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) {
                    openExternal(uri)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession> {
                val trimmed = uri.trim()
                val lower = trimmed.lowercase(Locale.ROOT)
                // 非网页协议（intent:/mailto:/tel:）交由系统处理，不创建空弹窗
                if (trimmed.isNotEmpty() &&
                    !isHttpUrl(trimmed) &&
                    !lower.startsWith("about:") &&
                    !lower.startsWith("blob:") &&
                    !lower.startsWith("data:")
                ) {
                    openExternal(trimmed)
                    return GeckoResult.fromValue(null)
                }
                // 所有网页/OAuth/about:blank 弹窗默认留在独立临时 GeckoSession，完整保留 window.opener 与关闭回调
                val newPopup = createPopupSession(trimmed)
                return GeckoResult.fromValue(newPopup)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                if (isPopup) {
                    popupCanGoBack = canGoBack
                } else {
                    canGoBackState = canGoBack
                    runOnUiThread { controlSheet?.refreshBackState() }
                }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {}

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                val rawUrl = uri.orEmpty()
                if (error.code == WebRequestError.ERROR_CONTENT_CRASHED) {
                    recordDiag("load_error_crashed")
                    if (isPopup) {
                        closePopupSession()
                    } else {
                        sessionNeedsRecovery = true
                        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                            recoverGeckoSession("load_error_crashed")
                        }
                    }
                    return null
                }
                // 非 http(s) 或无害/取消类错误不强行替换为整页报错，避免闪现「页面加载失败」
                if (!isHttpUrl(rawUrl)) {
                    return null
                }
                if (error.code == WebRequestError.ERROR_UNKNOWN) {
                    if (hasPaintedCurrentPage && isAiStudioUrl(currentUrl)) {
                        return null
                    }
                }
                val palette = AppThemeManager.resolve(this@MainActivity, prefs.themeId)
                val escapedUrl = escapeHtml(rawUrl)
                val reason = describeLoadError(error)
                val retryActionHtml = """<a href="$escapedUrl">重试当前页</a>"""
                val html = """
                    <!doctype html><html><head><meta charset="utf-8"/>
                    <meta name="viewport" content="width=device-width,initial-scale=1"/>
                    <style>
                    body{margin:0;padding:32px 20px;font-family:sans-serif;background:${palette.webBgHex};color:${colorHex(palette.textPrimary)};text-align:center;}
                    h2{font-size:18px;margin-bottom:10px;}
                    p{font-size:13px;color:${colorHex(palette.textSecondary)};word-break:break-all;line-height:1.5;}
                    a{display:inline-block;margin:12px 6px 0;padding:10px 20px;border-radius:10px;background:${palette.webAccentHex};color:${colorHex(palette.onAccent)};text-decoration:none;font-size:14px;}
                    a.alt{background:${colorHex(palette.cardBg)};color:${colorHex(palette.textPrimary)};border:1px solid ${colorHex(palette.cardStroke)};}
                    </style></head><body>
                    <h2>页面加载失败</h2>
                    <p>$reason（错误码：${error.code}）</p>
                    <p>$escapedUrl</p>
                    $retryActionHtml
                    <a class="alt" href="${AppPrefs.DEFAULT_URL}">返回 AI Studio</a>
                    </body></html>
                """.trimIndent()
                val encoded = android.util.Base64.encodeToString(
                    html.toByteArray(Charsets.UTF_8),
                    android.util.Base64.NO_WRAP
                )
                return GeckoResult.fromValue("data:text/html;charset=utf-8;base64,$encoded")
            }
        }

        targetSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (!isPopup) {
                    isPageLoading = true
                    lastPageStartAt = System.currentTimeMillis()
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                runOnUiThread {
                    val bar = if (isPopup) binding.popupProgressBar else binding.progressBar
                    if (progress in 1..99) {
                        bar.visibility = View.VISIBLE
                        bar.progress = progress
                    } else {
                        bar.visibility = View.GONE
                    }
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (!isPopup) {
                    isPageLoading = false
                    if (!hasPaintedCurrentPage && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        scheduleSurfaceWatchdog("page_stop", 1200L)
                    }
                }
                runOnUiThread {
                    val bar = if (isPopup) binding.popupProgressBar else binding.progressBar
                    bar.visibility = View.GONE
                }
            }
        }

        targetSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                handleExternalResponse(response)
            }

            override fun onCrash(session: GeckoSession) {
                if (isPopup) {
                    closePopupSession()
                } else if (session === geckoSession) {
                    showRenderCurtain("crash", 4500L)
                    recordDiag("crash")
                    sessionNeedsRecovery = true
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        recoverGeckoSession("crash")
                    }
                }
            }

            override fun onKill(session: GeckoSession) {
                if (isPopup) {
                    closePopupSession()
                } else if (session === geckoSession) {
                    showRenderCurtain("kill", 4500L)
                    recordDiag("kill")
                    sessionNeedsRecovery = true
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        recoverGeckoSession("kill")
                    }
                }
            }

            override fun onFirstComposite(session: GeckoSession) {
                if (!isPopup && session === geckoSession) {
                    hasPaintedCurrentPage = true
                    surfaceRecoveryAttempts = 0
                    surfaceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                    surfaceWatchdogRunnable = null
                    hideRenderCurtain()
                    hideRecoveryOverlay()
                }
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                if (!isPopup && session === geckoSession) {
                    hasPaintedCurrentPage = true
                    surfaceRecoveryAttempts = 0
                    surfaceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                    surfaceWatchdogRunnable = null
                    hideRenderCurtain()
                    hideRecoveryOverlay()
                }
            }

            override fun onPaintStatusReset(session: GeckoSession) {
                if (!isPopup && session === geckoSession) {
                    if (hasStartedInitialLoad) showRenderCurtain("paint_reset", 3500L)
                    recordDiag("paint_reset")
                    hasPaintedCurrentPage = false
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                        binding.recoveryOverlay.visibility != View.VISIBLE
                    ) {
                        scheduleSurfaceWatchdog("paint_reset", 2800L)
                    }
                }
            }

            override fun onCloseRequest(session: GeckoSession) {
                if (isPopup) {
                    closePopupSession()
                }
            }

            override fun onTitleChange(session: GeckoSession, title: String?) {
                val clean = title?.trim().orEmpty()
                if (clean.isBlank()) return
                if (isPopup) {
                    runOnUiThread { binding.popupTitle.text = clean }
                } else {
                    KeepAliveService.updateStatus(this@MainActivity, clean)
                }
            }
        }

        targetSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle(prompt.title ?: getString(R.string.app_name))
                        .setMessage(prompt.message ?: "")
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            result.complete(prompt.dismiss())
                        }
                        .setOnCancelListener { result.complete(prompt.dismiss()) }
                        .show()
                }
                return result
            }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle(prompt.title ?: getString(R.string.app_name))
                        .setMessage(prompt.message ?: "")
                        .setPositiveButton("确定") { _, _ ->
                            result.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE))
                        }
                        .setNegativeButton("取消") { _, _ ->
                            result.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE))
                        }
                        .setOnCancelListener { result.complete(prompt.dismiss()) }
                        .show()
                }
                return result
            }

            override fun onTextPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    val input = android.widget.EditText(this@MainActivity).apply {
                        setText(prompt.defaultValue ?: "")
                        setSelection(text.length)
                    }
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle(prompt.title ?: getString(R.string.app_name))
                        .setMessage(prompt.message ?: "")
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            result.complete(prompt.confirm(input.text.toString()))
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ ->
                            result.complete(prompt.dismiss())
                        }
                        .setOnCancelListener { result.complete(prompt.dismiss()) }
                        .show()
                }
                return result
            }

            override fun onChoicePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    val items = prompt.choices.map { it.label }.toTypedArray()
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle(prompt.title ?: getString(R.string.app_name))
                        .setItems(items) { _, which ->
                            result.complete(prompt.confirm(prompt.choices[which]))
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ ->
                            result.complete(prompt.dismiss())
                        }
                        .setOnCancelListener { result.complete(prompt.dismiss()) }
                        .show()
                }
                return result
            }

            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                pendingFilePrompt?.let { oldPrompt ->
                    pendingFileResult?.complete(oldPrompt.dismiss())
                }
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFilePrompt = prompt
                pendingFileResult = result
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    type = "*/*"
                    if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    val mimes = prompt.mimeTypes
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() && it.contains("/") }
                        ?.distinct()
                    if (!mimes.isNullOrEmpty() && !mimes.contains("*/*")) {
                        if (mimes.size == 1) {
                            type = mimes[0]
                        } else {
                            putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
                        }
                    }
                }
                try {
                    filePickerLauncher.launch(Intent.createChooser(intent, "选择要上传的文件"))
                } catch (e: Exception) {
                    pendingFilePrompt = null
                    pendingFileResult = null
                    result.complete(prompt.dismiss())
                }
                return result
            }
        }

        targetSession.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int> {
                return GeckoResult.fromValue(
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                )
            }

            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback
            ) {
                val perms = permissions?.toList() ?: emptyList()
                if (perms.isEmpty()) {
                    callback.grant()
                    return
                }
                val missing = perms.filter {
                    ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    callback.grant()
                    return
                }
                androidPermQueue.addLast(PendingAndroidPerm(missing.toTypedArray(), callback))
                dispatchNextAndroidPerm()
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback
            ) {
                val videoSource = video?.firstOrNull()
                val audioSource = audio?.firstOrNull()
                val needed = mutableListOf<String>()
                if (videoSource != null &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                ) {
                    needed.add(Manifest.permission.CAMERA)
                }
                if (audioSource != null &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                ) {
                    needed.add(Manifest.permission.RECORD_AUDIO)
                }
                if (needed.isEmpty()) {
                    callback.grant(videoSource, audioSource)
                    return
                }
                mediaPermQueue.addLast(PendingMediaPerm(needed.toTypedArray(), videoSource, audioSource, callback))
                dispatchNextMediaPerm()
            }
        }
    }

    private fun createPopupSession(initialUri: String): GeckoSession {
        closePopupSession()
        val popup = GeckoSession(buildSessionSettings())
        popupSession = popup
        popupCanGoBack = false
        attachSessionDelegates(popup, isPopup = true)
        popup.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        popup.setActive(true)
        runOnUiThread {
            val host = try { Uri.parse(initialUri).host.orEmpty() } catch (_: Exception) { "" }
            binding.popupTitle.text = host.ifBlank { "安全验证窗口" }
            binding.popupProgressBar.visibility = View.GONE
            binding.popupContainer.visibility = View.VISIBLE
            val view = GeckoView(this)
            view.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            view.coverUntilFirstPaint(AppThemeManager.resolve(this, prefs.themeId).windowBg)
            binding.popupGeckoContainer.removeAllViews()
            binding.popupGeckoContainer.addView(view)
            view.setSession(popup)
            popupGeckoView = view
        }
        return popup
    }

    private fun closePopupSession() {
        val old = popupSession
        popupSession = null
        popupCanGoBack = false
        runOnUiThread {
            binding.popupContainer.visibility = View.GONE
            binding.popupProgressBar.visibility = View.GONE
            try {
                popupGeckoView?.releaseSession()
            } catch (_: Throwable) {
            }
            popupGeckoView = null
            binding.popupGeckoContainer.removeAllViews()
            try {
                old?.close()
            } catch (_: Throwable) {
            }
            if (::geckoSession.isInitialized && geckoSession.isOpen &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            ) {
                geckoSession.setActive(true)
                binding.geckoView.requestLayout()
                ViewCompat.requestApplyInsets(binding.rootContainer)
            }
        }
    }

    private var recoverTimestamps = mutableListOf<Long>()

    private fun recordDiag(event: String) {
        val host = try { Uri.parse(currentUrl).host.orEmpty().ifBlank { "-" } } catch (_: Exception) { "-" }
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(diagLogs) {
            diagLogs.addLast("$time $event open=${::geckoSession.isInitialized && geckoSession.isOpen} painted=$hasPaintedCurrentPage loading=$isPageLoading host=$host")
            while (diagLogs.size > 16) diagLogs.removeFirst()
        }
    }

    private fun buildDiagnosticReport(): String {
        val version = BuildConfig.VERSION_NAME
        val snapshot = synchronized(diagLogs) { diagLogs.toList() }
        return buildString {
            appendLine("version=$version")
            appendLine("theme=${prefs.themeId}")
            appendLine("open=${::geckoSession.isInitialized && geckoSession.isOpen}")
            appendLine("painted=$hasPaintedCurrentPage")
            appendLine("loading=$isPageLoading")
            appendLine("logs:")
            snapshot.forEach { appendLine(it) }
        }
    }

    private fun showRenderCurtain(reason: String, autoHideMs: Long = 3500L) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            renderCurtainTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val palette = AppThemeManager.resolve(this, prefs.themeId)
            val curtain = binding.renderCurtain
            curtain.animate().cancel()
            curtain.setBackgroundColor(palette.windowBg)
            curtain.alpha = 1f
            curtain.visibility = View.VISIBLE

            val timeout = Runnable {
                hideRenderCurtain()
                if (!hasPaintedCurrentPage) {
                    scheduleSurfaceWatchdog("curtain_timeout:$reason", 0L)
                }
            }
            renderCurtainTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, autoHideMs)
        }
    }

    private fun hideRenderCurtain() {
        runOnUiThread {
            // 首次合成和首次内容绘制可能紧接着到达，只启动一次淡出。
            val timeout = renderCurtainTimeoutRunnable ?: return@runOnUiThread
            mainHandler.removeCallbacks(timeout)
            renderCurtainTimeoutRunnable = null
            val curtain = binding.renderCurtain
            if (curtain.visibility != View.VISIBLE) return@runOnUiThread
            curtain.animate().alpha(0f).setDuration(120L).withEndAction {
                curtain.visibility = View.GONE
                curtain.alpha = 1f
            }.start()
        }
    }

    private fun showRecoveryOverlay(title: String, desc: String) {
        runOnUiThread {
            binding.tvRecoveryTitle.text = title
            binding.tvRecoveryDesc.text = desc
            binding.recoveryOverlay.visibility = View.VISIBLE
            hideRenderCurtain()
        }
    }

    private fun hideRecoveryOverlay() {
        runOnUiThread { binding.recoveryOverlay.visibility = View.GONE }
    }

    private fun scheduleSurfaceWatchdog(reason: String, delayMs: Long) {
        if (!hasStartedInitialLoad) return
        surfaceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (isFinishing || isDestroyed ||
                !hasStartedInitialLoad ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) ||
                hasPaintedCurrentPage || binding.recoveryOverlay.visibility == View.VISIBLE
            ) return@Runnable
            if (isPageLoading && System.currentTimeMillis() - lastPageStartAt < 15_000L) {
                scheduleSurfaceWatchdog(reason, 2500L)
                return@Runnable
            }
            if (!geckoSession.isOpen || sessionNeedsRecovery) {
                recoverGeckoSession("watchdog:$reason")
                return@Runnable
            }
            if (surfaceRecoveryAttempts == 0) {
                surfaceRecoveryAttempts++
                recordDiag("req_new_surface:$reason")
                showRenderCurtain("watchdog:$reason")
                binding.geckoView.requestNewSurface()
                geckoSession.setActive(true)
                scheduleSurfaceWatchdog(reason, 3500L)
            } else {
                recoverGeckoSession("surface_stuck:$reason")
            }
        }
        surfaceWatchdogRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun recoverGeckoSession(reason: String = "auto") {
        if (isFinishing || isDestroyed || isRecoveringSession) return
        showRenderCurtain("recover:$reason", 4500L)
        recordDiag("recover:$reason")
        surfaceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        surfaceWatchdogRunnable = null
        sessionNeedsRecovery = false
        hasPaintedCurrentPage = false
        isPageLoading = false
        isRecoveringSession = true
        mainHandler.post {
            try {
                if (isFinishing || isDestroyed) return@post
                // 等待重建期间可能已切到后台，留到 onStart 再绑定新会话。
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    sessionNeedsRecovery = true
                    return@post
                }
                val now = System.currentTimeMillis()
                recoverTimestamps.removeAll { now - it > 60_000L }
                if (recoverTimestamps.size >= 3) {
                    showRecoveryOverlay(
                        "渲染进程多次异常退出",
                        "已暂停自动恢复以防反复闪屏。可点击下方按钮重新恢复或返回 AI Studio 首页。"
                    )
                    return@post
                }
                recoverTimestamps.add(now)
                val targetUrl = currentUrl.takeIf { isHttpUrl(it) }
                    ?: prefs.lastUrl.takeIf { isAiStudioUrl(it) }
                    ?: AppPrefs.DEFAULT_URL
                hideRecoveryOverlay()
                val palette = AppThemeManager.resolve(this, prefs.themeId)
                binding.geckoView.coverUntilFirstPaint(palette.windowBg)
                try {
                    binding.geckoView.releaseSession()
                    geckoSession.close()
                } catch (_: Throwable) {
                }
                setupGeckoSession()
                loadUrl(targetUrl)
                Toast.makeText(this, "渲染进程已自动恢复", Toast.LENGTH_SHORT).show()
            } finally {
                isRecoveringSession = false
            }
        }
    }

    private fun handleExternalResponse(response: WebResponse) {
        val uri = response.uri
        val headers = response.headers
        val contentType = headers.entries.firstOrNull {
            it.key.equals("Content-Type", ignoreCase = true)
        }?.value
        val disposition = headers.entries.firstOrNull {
            it.key.equals("Content-Disposition", ignoreCase = true)
        }?.value
        val filename = parseFilenameFromDisposition(disposition)
            ?: uri.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
        val userAgent = geckoSession.settings.userAgentOverride
        val cookie = ""
        DownloadHelper.downloadFromUrl(
            this,
            uri,
            DownloadHelper.sanitizeFilename(filename, contentType),
            contentType,
            userAgent,
            cookie
        )
    }

    private fun parseFilenameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val regex = Regex("filename\\*?=(?:UTF-8''|\"?)([^\";]+)", RegexOption.IGNORE_CASE)
        return regex.find(disposition)?.groupValues?.getOrNull(1)?.trim('"')
    }

    private fun copyUrisToUploadCache(uris: List<Uri>): List<File> {
        val cacheDir = File(cacheDir, "upload_cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val now = System.currentTimeMillis()
        cacheDir.listFiles()?.forEach { f ->
            if (now - f.lastModified() > 6 * 60 * 60 * 1000L) {
                f.delete()
            }
        }
        val result = mutableListOf<File>()
        for (uri in uris) {
            try {
                val resolver = contentResolver
                val mime = resolver.getType(uri)
                val ext = if (mime != null) MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) else null
                val name = "upload_${System.currentTimeMillis()}_${result.size}" + (if (ext != null) ".$ext" else "")
                val outFile = File(cacheDir, name)
                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
                if (outFile.exists() && outFile.length() > 0) {
                    result.add(outFile)
                }
            } catch (e: Exception) {
                Log.w(TAG, "copyUrisToUploadCache failed: ${e.message}")
            }
        }
        return result
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFab() {
        val fab = binding.fabMenu
        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        val parent = fab.parent as? ViewGroup

        // 软键盘弹起、旋转或分屏导致尺寸变化时，自动按记忆位置钳制重排，避免越界或被键盘挡住
        parent?.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            val sizeChanged = (r - l) != (or - ol) || (b - t) != (ob - ot)
            if (sizeChanged && (r - l) > 0 && (b - t) > 0) {
                if (fabDragging) {
                    fabNeedsRelayout = true
                } else {
                    applyFabPosition(animate = false)
                }
            }
        }

        applyFabPosition(animate = false)
        fab.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fab.animate().cancel()
                    fabDragging = true
                    fabMoved = false
                    fabLongPressed = false
                    fabTouchDownX = event.rawX
                    fabTouchDownY = event.rawY
                    fabStartX = fab.x
                    fabStartY = fab.y
                    fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    fabLongPressRunnable = Runnable {
                        if (fabDragging && !fabMoved) {
                            fabLongPressed = true
                            startVoiceInput()
                        }
                    }
                    mainHandler.postDelayed(fabLongPressRunnable!!, 520L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - fabTouchDownX
                    val dy = event.rawY - fabTouchDownY
                    if (!fabMoved && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                        fabMoved = true
                        fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    }
                    if (fabMoved) {
                        val container = fab.parent as? ViewGroup ?: return@setOnTouchListener true
                        val maxX = (container.width - fab.width).coerceAtLeast(0).toFloat()
                        val maxY = (container.height - fab.height).coerceAtLeast(0).toFloat()
                        fab.x = (fabStartX + dx).coerceIn(0f, maxX)
                        fab.y = (fabStartY + dy).coerceIn(0f, maxY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    fabDragging = false
                    fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    fabLongPressRunnable = null
                    when {
                        fabMoved -> snapFabToEdge()
                        !fabLongPressed -> view.performClick()
                    }
                    if (fabNeedsRelayout) {
                        fabNeedsRelayout = false
                        applyFabPosition(animate = true)
                    }
                    fabMoved = false
                    fabLongPressed = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    fabDragging = false
                    fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    fabLongPressRunnable = null
                    if (fabMoved) {
                        snapFabToEdge()
                    }
                    if (fabNeedsRelayout) {
                        fabNeedsRelayout = false
                        applyFabPosition(animate = true)
                    }
                    fabMoved = false
                    fabLongPressed = false
                    true
                }
                else -> false
            }
        }
        fab.setOnClickListener {
            openControlSheet()
        }
        updateFabVisibility()
        applyGestureExclusion()
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    private fun saveCurrentFabFreeXRatio() {
        val fab = binding.fabMenu
        val parent = fab.parent as? ViewGroup ?: return
        val availW = (parent.width - fab.width).coerceAtLeast(1)
        prefs.fabFreeXRatio = (fab.x / availW.toFloat()).coerceIn(0f, 1f)
    }

    private fun applyFabPosition(animate: Boolean = false) {
        val fab = binding.fabMenu
        val parent = fab.parent as? ViewGroup ?: return
        parent.post {
            val w = parent.width
            val h = parent.height
            if (w <= 0 || h <= 0) return@post
            val fabW = fab.width.takeIf { it > 0 } ?: fab.layoutParams.width.coerceAtLeast(1)
            val fabH = fab.height.takeIf { it > 0 } ?: fab.layoutParams.height.coerceAtLeast(1)
            val maxX = (w - fabW).coerceAtLeast(0).toFloat()
            val edgePad = dpToPx(4f).coerceAtMost(maxX / 2f)
            val maxY = (h - fabH).coerceAtLeast(0).toFloat()
            val padY = dpToPx(8f).coerceAtMost(maxY / 2f)
            val targetY = (prefs.fabYRatio * maxY).coerceIn(padY, (maxY - padY).coerceAtLeast(padY))
            val targetX = if (prefs.fabAutoEdgeDock) {
                if (prefs.fabDockLeft) edgePad else (maxX - edgePad).coerceAtLeast(edgePad)
            } else {
                val savedFreeX = prefs.fabFreeXRatio
                if (savedFreeX < 0f) {
                    // 尚未保存过自由位置时，沿用当前左右停靠边，绝不瞬移到左上角
                    val fallback = if (prefs.fabDockLeft) edgePad else (maxX - edgePad).coerceAtLeast(edgePad)
                    prefs.fabFreeXRatio = if (maxX > 0f) (fallback / maxX).coerceIn(0f, 1f) else 0f
                    fallback
                } else {
                    (savedFreeX * maxX).coerceIn(0f, maxX)
                }
            }
            fab.animate().cancel()
            if (animate) {
                fab.animate()
                    .x(targetX)
                    .y(targetY)
                    .setDuration(180L)
                    .withEndAction { applyGestureExclusion() }
                    .start()
            } else {
                fab.x = targetX
                fab.y = targetY
                applyGestureExclusion()
            }
        }
    }

    private fun snapFabToEdge() {
        val fab = binding.fabMenu
        val parent = fab.parent as? ViewGroup ?: return
        val w = parent.width
        val h = parent.height
        val fabW = fab.width
        val fabH = fab.height
        val maxX = (w - fabW).coerceAtLeast(0).toFloat()
        val maxY = (h - fabH).coerceAtLeast(0).toFloat()
        val edgePad = dpToPx(4f).coerceAtMost(maxX / 2f)
        val padY = dpToPx(8f).coerceAtMost(maxY / 2f)
        val clampedY = fab.y.coerceIn(padY, (maxY - padY).coerceAtLeast(padY))
        val clampedX = fab.x.coerceIn(0f, maxX)
        val centerX = clampedX + fabW / 2f
        val dockLeft = centerX < w / 2f
        prefs.fabDockLeft = dockLeft
        prefs.fabYRatio = if (maxY > 0f) (clampedY / maxY).coerceIn(0f, 1f) else 0f
        if (prefs.fabAutoEdgeDock) {
            val targetX = if (dockLeft) edgePad else (maxX - edgePad).coerceAtLeast(edgePad)
            fab.animate().cancel()
            fab.animate()
                .x(targetX)
                .y(clampedY)
                .setDuration(180L)
                .withEndAction { applyGestureExclusion() }
                .start()
        } else {
            prefs.fabFreeXRatio = if (maxX > 0f) (clampedX / maxX).coerceIn(0f, 1f) else 0f
            fab.animate().cancel()
            fab.animate()
                .x(clampedX)
                .y(clampedY)
                .setDuration(120L)
                .withEndAction { applyGestureExclusion() }
                .start()
        }
    }

    private fun updateFabVisibility() {
        binding.fabMenu.visibility = if (prefs.fabHidden) View.GONE else View.VISIBLE
    }

    private fun applyGestureExclusion() {
        val fab = binding.fabMenu
        fab.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (fab.visibility != View.VISIBLE || fab.width <= 0 || fab.height <= 0) {
                    fab.systemGestureExclusionRects = emptyList()
                    return@post
                }
                val rect = android.graphics.Rect(0, 0, fab.width, fab.height)
                fab.systemGestureExclusionRects = listOf(rect)
            }
        }
    }

    private fun openControlSheet() {
        if (isFinishing || isDestroyed) return
        val existing = controlSheet
        if (existing != null && existing.isShowing()) {
            existing.show()
            return
        }
        val sheet = ControlSheetDialog(
            this,
            prefs,
            object : ControlSheetDialog.Callbacks {
                override fun getCurrentUrl(): String = currentUrl
                override fun getBadgeText(): String = studioBridge.statusSummary
                override fun getDiagnosticReport(): String = buildDiagnosticReport()
                override fun canGoBack(): Boolean = canGoBackState
                override fun onBack() {
                    if (canGoBackState) geckoSession.goBack()
                }
                override fun onRefresh() = reloadCurrentPage()
                override fun onGoHome() = loadUrl(AppPrefs.DEFAULT_URL)
                override fun onOpenUrl(url: String) = loadUrl(url)
                override fun onVoiceInput() = startVoiceInput()
                override fun onThemeChanged(themeId: String) {
                    applyActiveTheme()
                    studioBridge.pushCurrentTheme()
                }
                override fun onFontScaleChanged(fontMode: String) {
                    applyFontScale(fontMode)
                    studioBridge.pushFontScale(fontMode)
                }
                override fun onKeepAliveToggled(enabled: Boolean) {
                    if (enabled) ensureNotificationPermissionAndStart() else KeepAliveService.stop(this@MainActivity)
                }
                override fun onDesktopModeToggled(enabled: Boolean) {
                    geckoSession.settings.userAgentMode = if (enabled) {
                        GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    } else {
                        GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                    }
                    geckoSession.settings.viewportMode = if (enabled) {
                        GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                    } else {
                        GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                    }
                    reloadCurrentPage()
                }
                override fun onKeepScreenOnToggled(enabled: Boolean) = applyScreenOnFlag()
                override fun onFabAutoDockToggled(enabled: Boolean) {
                    if (!enabled) {
                        // 关闭自动贴边时先保留当前位置作为自由坐标，防止球瞬移
                        saveCurrentFabFreeXRatio()
                    }
                    applyFabPosition(animate = true)
                }
                override fun onCheckUpdate() = AppUpdater.checkForUpdate(this@MainActivity, prefs, silent = false)
                override fun onBatteryOptimize() = requestIgnoreBatteryOptimizations()
                override fun onHideFab() {
                    prefs.fabHidden = true
                    updateFabVisibility()
                    applyGestureExclusion()
                    Toast.makeText(this@MainActivity, "悬浮球已隐藏，按返回键即可恢复显示", Toast.LENGTH_LONG).show()
                }
                override fun onClearData() = clearLoginState()
            }
        )
        controlSheet = sheet
        sheet.show()
    }

    private fun applyFontScale(mode: String = prefs.fontScaleMode) {
        val runtime = runtimeInstance ?: return
        val factor = AppThemeManager.fontFactor(mode)
        try {
            runtime.settings.fontInflationEnabled = false
            runtime.settings.automaticFontSizeAdjustment = false
            runtime.settings.fontSizeFactor = factor
        } catch (e: Exception) {
            Log.w(TAG, "applyFontScale failed: ${e.message}")
        }
    }

    private fun applyActiveTheme() {
        val palette = AppThemeManager.resolve(this, prefs.themeId)
        AppThemeManager.applyToWindow(this, palette)
        binding.rootContainer.setBackgroundColor(palette.windowBg)
        binding.renderCurtain.setBackgroundColor(palette.windowBg)
        // 仅在尚未首帧绘制时盖遮罩；已出帧后切主题只改清屏色，避免 coverUntilFirstPaint 永久盖住已绘制画面
        if (!hasPaintedCurrentPage) {
            binding.geckoView.coverUntilFirstPaint(palette.windowBg)
        } else if (::geckoSession.isInitialized) {
            try {
                geckoSession.compositorController.setClearColor(palette.windowBg)
            } catch (_: Throwable) {
            }
        }
        binding.popupHeader.setBackgroundColor(palette.cardBg)
        binding.popupTitle.setTextColor(palette.textPrimary)
        binding.btnClosePopup.setTextColor(palette.accent)
        binding.recoveryOverlay.setBackgroundColor(palette.windowBg)
        binding.tvRecoveryTitle.setTextColor(palette.textPrimary)
        binding.tvRecoveryDesc.setTextColor(palette.textSecondary)
        binding.btnRecoveryReload.backgroundTintList = null
        binding.btnRecoveryReload.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(10f)
            setColor(palette.accent)
        }
        binding.btnRecoveryReload.setTextColor(palette.onAccent)
        binding.btnRecoveryHome.backgroundTintList = null
        binding.btnRecoveryHome.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(10f)
            setColor(palette.pillBg)
            setStroke(dpToPx(1f).toInt().coerceAtLeast(1), palette.cardStroke)
        }
        binding.btnRecoveryHome.setTextColor(palette.textPrimary)
        binding.btnRecoveryCopyLog.setTextColor(palette.textSecondary)
        // 同步 GeckoView 原生深浅色偏好（驱动 prefers-color-scheme）与字体缩放因子
        runtimeInstance?.let { runtime ->
            try {
                runtime.settings.preferredColorScheme = if (palette.isLight) {
                    GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                } else {
                    GeckoRuntimeSettings.COLOR_SCHEME_DARK
                }
            } catch (e: Exception) {
                Log.w(TAG, "setPreferredColorScheme failed: ${e.message}")
            }
        }
        applyFontScale(prefs.fontScaleMode)
        // 同步悬浮球配色，避免「浅纸/壁纸」主题下仍保持深色硬编码
        val fabBg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            val fillAlpha = if (palette.isLight) 0xEB else 0xD8
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(palette.cardBg, fillAlpha))
            val strokePx = dpToPx(1.5f).toInt().coerceAtLeast(1)
            setStroke(strokePx, androidx.core.graphics.ColorUtils.setAlphaComponent(palette.accent, 0x99))
        }
        binding.fabMenu.background = fabBg
        binding.fabMenu.setColorFilter(palette.accent)
    }

    private fun applyScreenOnFlag() {
        if (prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun startVoiceInput() {
        voiceInputHelper.start()
    }

    private fun deliverVoiceText(text: String) {
        if (text.isBlank()) return
        studioBridge.insertVoiceText(text) { handled ->
            if (!handled) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("voice", text))
                Toast.makeText(this, "语音内容已复制到剪贴板，请直接粘贴", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupBackPressed() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val activePopup = popupSession
                if (activePopup != null) {
                    if (popupCanGoBack) {
                        activePopup.goBack()
                    } else {
                        closePopupSession()
                    }
                    return
                }
                if (canGoBackState) {
                    geckoSession.goBack()
                    return
                }
                if (prefs.fabHidden) {
                    prefs.fabHidden = false
                    updateFabVisibility()
                    Toast.makeText(this@MainActivity, "已恢复悬浮球显示", Toast.LENGTH_SHORT).show()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000L) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(this@MainActivity, "再按一次退出 AI Studio", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun registerKeepAliveReceiver() {
        val filter = IntentFilter().apply {
            addAction(KeepAliveService.ACTION_REFRESH)
            addAction(KeepAliveService.ACTION_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(keepAliveReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(keepAliveReceiver, filter)
        }
    }

    private fun ensureNotificationPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startKeepAliveIfEnabled()
    }

    private fun startKeepAliveIfEnabled() {
        if (prefs.keepAliveEnabled) {
            KeepAliveService.start(this)
        }
    }

    fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    startActivity(intent)
                }
            }
        }
    }

    fun clearLoginState() {
        sharedRuntime(this).storageController.clearData(StorageController.ClearFlags.ALL).accept(
            {
                runOnUiThread {
                    prefs.lastUrl = AppPrefs.DEFAULT_URL
                    Toast.makeText(this, "已清除全部登录态与缓存", Toast.LENGTH_SHORT).show()
                    loadUrl(AppPrefs.DEFAULT_URL)
                }
            },
            { e ->
                Log.w(TAG, "clearData failed: ${e?.message}")
                runOnUiThread {
                    Toast.makeText(this, "清除失败：${e?.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    fun reloadCurrentPage() {
        if (!geckoSession.isOpen || sessionNeedsRecovery || !hasPaintedCurrentPage) {
            recoverGeckoSession("manual_refresh")
        } else {
            geckoSession.reload()
        }
    }

    fun loadUrl(url: String) {
        hasStartedInitialLoad = true
        isPageLoading = true
        lastPageStartAt = System.currentTimeMillis()
        currentUrl = url
        geckoSession.loadUri(url)
    }

    private fun openExternal(uri: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "未找到可用的外部浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun escapeHtml(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }

    private fun colorHex(color: Int): String = String.format(Locale.ROOT, "#%06X", 0xFFFFFF and color)

    private fun describeLoadError(error: WebRequestError): String {
        return when (error.code) {
            WebRequestError.ERROR_OFFLINE -> "当前网络已断开，请检查 Wi-Fi 或移动数据"
            WebRequestError.ERROR_NET_TIMEOUT -> "连接超时，请检查网络或代理状态"
            WebRequestError.ERROR_NET_RESET,
            WebRequestError.ERROR_NET_INTERRUPT -> "连接被中断，请稍后重试"
            WebRequestError.ERROR_UNKNOWN_HOST -> "无法解析域名，请检查 DNS 或代理"
            WebRequestError.ERROR_CONNECTION_REFUSED,
            WebRequestError.ERROR_PROXY_CONNECTION_REFUSED,
            WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> "连接被拒绝，请检查代理配置"
            WebRequestError.ERROR_SECURITY_SSL,
            WebRequestError.ERROR_SECURITY_BAD_CERT,
            WebRequestError.ERROR_BAD_HSTS_CERT -> "安全证书校验失败，请检查系统时间或网络环境"
            WebRequestError.ERROR_REDIRECT_LOOP -> "重定向次数过多，请尝试返回首页"
            else -> "页面加载异常"
        }
    }

    private fun isHttpUrl(uri: String): Boolean {
        val lower = uri.lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun isAiStudioUrl(uri: String): Boolean {
        val parsed = try {
            Uri.parse(uri)
        } catch (_: Exception) {
            return false
        }
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
        return scheme == "https" && host == "aistudio.google.com"
    }

    override fun onResume() {
        super.onResume()
        if (::geckoSession.isInitialized) {
            if (!geckoSession.isOpen || sessionNeedsRecovery) {
                recoverGeckoSession("resume")
            } else {
                geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                geckoSession.setActive(true)
                sharedRuntime(this).webExtensionController.setTabActive(geckoSession, true)
                binding.geckoView.requestLayout()
                if (!hasPaintedCurrentPage && !isPageLoading) {
                    scheduleSurfaceWatchdog("resume", 1800L)
                }
            }
        }
        popupSession?.setActive(true)
        updateFabVisibility()
    }

    override fun onStart() {
        super.onStart()
        if (!::geckoSession.isInitialized) return
        if (!geckoSession.isOpen || sessionNeedsRecovery) {
            recoverGeckoSession("start")
        } else {
            geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
            geckoSession.setActive(true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !::geckoSession.isInitialized) return
        if (!geckoSession.isOpen || sessionNeedsRecovery) {
            recoverGeckoSession("focus")
        } else if (!hasPaintedCurrentPage && !isPageLoading) {
            scheduleSurfaceWatchdog("focus", 1500L)
        }
    }

    override fun onPause() {
        val inLoginFlow = currentUrl.contains("accounts.google", ignoreCase = true) || popupSession != null
        if (::geckoSession.isInitialized) {
            if (prefs.keepAliveEnabled || inLoginFlow) {
                geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                geckoSession.setActive(true)
            } else {
                geckoSession.setActive(false)
            }
        }
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Surface 销毁后只维持进程优先级，等回到前台再恢复合成。
        if (::geckoSession.isInitialized && geckoSession.isOpen) {
            geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(keepAliveReceiver)
        } catch (_: Exception) {
        }
        fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        surfaceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        surfaceWatchdogRunnable = null
        renderCurtainTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        renderCurtainTimeoutRunnable = null
        binding.renderCurtain.animate().cancel()
        controlSheet?.dismiss()
        controlSheet = null
        if (::studioBridge.isInitialized) {
            studioBridge.onPageStateChanged = null
            studioBridge.onStatusChanged = null
        }
        activeAndroidPerm?.callback?.reject()
        activeAndroidPerm = null
        while (androidPermQueue.isNotEmpty()) {
            androidPermQueue.removeFirst().callback.reject()
        }
        activeMediaPerm?.callback?.reject()
        activeMediaPerm = null
        while (mediaPermQueue.isNotEmpty()) {
            mediaPermQueue.removeFirst().callback.reject()
        }
        closePopupSession()
        voiceInputHelper.release()
        try {
            binding.geckoView.releaseSession()
            geckoSession.close()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MainActivity"

        @Volatile
        private var runtimeInstance: GeckoRuntime? = null

        @Volatile
        private var bridgeInstance: StudioBridge? = null

        @JvmStatic
        fun sharedBridge(context: Context, prefs: AppPrefs): StudioBridge {
            bridgeInstance?.let { return it }
            synchronized(this) {
                bridgeInstance?.let { return it }
                return StudioBridge(context.applicationContext, prefs).also {
                    bridgeInstance = it
                }
            }
        }

        @JvmStatic
        fun sharedRuntime(context: Context): GeckoRuntime {
            val existing = runtimeInstance
            if (existing != null) return existing
            synchronized(this) {
                val again = runtimeInstance
                if (again != null) return again
                val appContext = context.applicationContext
                val prefs = AppPrefs(appContext)
                val theme = AppThemeManager.resolve(appContext, prefs.themeId)
                val settings = GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    .glMsaaLevel(0)
                    .preferredColorScheme(if (theme.isLight) GeckoRuntimeSettings.COLOR_SCHEME_LIGHT else GeckoRuntimeSettings.COLOR_SCHEME_DARK)
                    .locales(arrayOf("zh-CN", "zh", "en-US"))
                    .automaticFontSizeAdjustment(false)
                    .fontSizeFactor(AppThemeManager.fontFactor(prefs.fontScaleMode))
                    .build()
                val runtime = GeckoRuntime.create(appContext, settings)
                runtime.settings.fontInflationEnabled = false
                runtimeInstance = runtime
                return runtime
            }
        }
    }
}
