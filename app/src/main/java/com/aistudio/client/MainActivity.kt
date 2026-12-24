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
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private lateinit var geckoSession: GeckoSession
    private lateinit var studioBridge: StudioBridge
    private lateinit var voiceInputHelper: VoiceInputHelper

    private var currentUrl: String = AppPrefs.DEFAULT_URL
    private var canGoBackState: Boolean = false
    private var lastBackPressTime: Long = 0L
    private var pendingPermissionCallback: GeckoSession.PermissionDelegate.Callback? = null
    private var pendingMediaCallback: GeckoSession.PermissionDelegate.MediaCallback? = null
    private var pendingMediaVideo: GeckoSession.PermissionDelegate.MediaSource? = null
    private var pendingMediaAudio: GeckoSession.PermissionDelegate.MediaSource? = null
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
    private var fabLongPressRunnable: Runnable? = null

    private val keepAliveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                KeepAliveService.ACTION_REFRESH -> {
                    reloadCurrentPage()
                }
                KeepAliveService.ACTION_STOPPED -> {
                    prefs.keepAliveEnabled = false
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
            val allGranted = result.values.all { it }
            val cb = pendingPermissionCallback
            pendingPermissionCallback = null
            if (allGranted) cb?.grant() else cb?.reject()
        }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val videoGranted = result[Manifest.permission.CAMERA] ?: false
            val audioGranted = result[Manifest.permission.RECORD_AUDIO] ?: false
            val cb = pendingMediaCallback
            val video = pendingMediaVideo
            val audio = pendingMediaAudio
            pendingMediaCallback = null
            pendingMediaVideo = null
            pendingMediaAudio = null
            if (cb == null) return@registerForActivityResult
            val selectedVideo = if (videoGranted) video else null
            val selectedAudio = if (audioGranted) audio else null
            if (selectedVideo != null || selectedAudio != null) {
                cb.grant(selectedVideo, selectedAudio)
            } else {
                cb.reject()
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
        setupGeckoSession()
        setupFab()
        setupBackPressed()
        registerKeepAliveReceiver()
        handleIntent(intent)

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

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data
            if (uri != null && isAiStudioUrl(uri.toString())) {
                loadUrl(uri.toString())
                return
            }
        }
        val saved = prefs.lastUrl
        loadUrl(if (saved.isNullOrBlank()) AppPrefs.DEFAULT_URL else saved)
    }

    private fun setupEdgeToEdge() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars())
            binding.rootContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = bars.bottom
            }
            insets
        }
    }

    private fun setupGeckoSession() {
        val runtime = sharedRuntime(this)
        val settings = GeckoSessionSettings.Builder()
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
        geckoSession = GeckoSession(settings)

        studioBridge = sharedBridge(applicationContext, prefs).apply {
            onPageStateChanged = { title, url ->
                if (url.isNotBlank()) currentUrl = url
                val label = title.ifBlank { "AI Studio 后台保活运行中" }
                KeepAliveService.updateStatus(this@MainActivity, label)
            }
        }
        studioBridge.install(runtime)

        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    if (url.contains("aistudio.google.com", ignoreCase = true)) {
                        prefs.lastUrl = url
                    }
                }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                if (isAllowedInternalUrl(uri)) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                if (!request.isRedirect && isHttpUrl(uri)) {
                    openExternal(uri)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession> {
                if (uri.isNotBlank()) {
                    if (isAllowedInternalUrl(uri)) {
                        session.loadUri(uri)
                    } else if (isHttpUrl(uri)) {
                        openExternal(uri)
                    }
                }
                return GeckoResult.fromValue(null)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                canGoBackState = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {}

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                return null
            }
        }

        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                runOnUiThread {
                    if (progress in 1..99) {
                        binding.progressBar.visibility = View.VISIBLE
                        binding.progressBar.progress = progress
                    } else {
                        binding.progressBar.visibility = View.GONE
                    }
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                runOnUiThread {
                    binding.progressBar.visibility = View.GONE
                }
            }
        }

        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                handleExternalResponse(response)
            }

            override fun onCrash(session: GeckoSession) {
                recoverGeckoSession()
            }

            override fun onKill(session: GeckoSession) {
                recoverGeckoSession()
            }

            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    KeepAliveService.updateStatus(this@MainActivity, title.trim())
                }
            }
        }

        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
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

        geckoSession.permissionDelegate = object : GeckoSession.PermissionDelegate {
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
                pendingPermissionCallback = callback
                runtimePermissionLauncher.launch(missing.toTypedArray())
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
                pendingMediaCallback = callback
                pendingMediaVideo = videoSource
                pendingMediaAudio = audioSource
                mediaPermissionLauncher.launch(needed.toTypedArray())
            }
        }

        geckoSession.open(runtime)
        geckoSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        geckoSession.setActive(true)
        runtime.webExtensionController.setTabActive(geckoSession, true)
        binding.geckoView.setSession(geckoSession)
    }

    private var recoverTimestamps = mutableListOf<Long>()

    private fun recoverGeckoSession() {
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
            val now = System.currentTimeMillis()
            recoverTimestamps.removeAll { now - it > 60_000L }
            if (recoverTimestamps.size >= 3) {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("渲染进程多次异常退出")
                    .setMessage("已暂停自动恢复以防无限重启，点击重试重新加载 AI Studio。")
                    .setPositiveButton("重试") { _, _ ->
                        recoverTimestamps.clear()
                        recoverGeckoSession()
                    }
                    .setNegativeButton("退出") { _, _ -> finish() }
                    .show()
                return@post
            }
            recoverTimestamps.add(now)
            try {
                binding.geckoView.releaseSession()
                geckoSession.close()
            } catch (_: Throwable) {
            }
            setupGeckoSession()
            loadUrl(currentUrl.ifBlank { AppPrefs.DEFAULT_URL })
        }
    }

    private fun handleExternalResponse(response: WebResponse) {
        val uri = response.uri
        val headers = response.headers ?: emptyMap()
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

    private fun setupFab() {
        val fab = binding.fabMenu
        applyFabPosition()
        fab.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fabDragging = true
                    fabMoved = false
                    fabLongPressed = false
                    fabTouchDownX = event.rawX
                    fabTouchDownY = event.rawY
                    fabStartX = fab.x
                    fabStartY = fab.y
                    fabLongPressRunnable = Runnable {
                        if (!fabMoved) {
                            fabLongPressed = true
                            startVoiceInput()
                        }
                    }
                    mainHandler.postDelayed(fabLongPressRunnable!!, 500L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - fabTouchDownX
                    val dy = event.rawY - fabTouchDownY
                    if (Math.abs(dx) > 8f || Math.abs(dy) > 8f) {
                        fabMoved = true
                        fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    }
                    if (fabMoved) {
                        val parent = fab.parent as? ViewGroup ?: return@setOnTouchListener true
                        val newX = (fabStartX + dx).coerceIn(0f, (parent.width - fab.width).toFloat())
                        val newY = (fabStartY + dy).coerceIn(0f, (parent.height - fab.height).toFloat())
                        fab.x = newX
                        fab.y = newY
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    fabDragging = false
                    fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (fabMoved) {
                        snapFabToEdge()
                    } else if (!fabLongPressed) {
                        fab.performClick()
                    }
                    true
                }
            }
            false
        }
        fab.setOnClickListener {
            if (!fabLongPressed) {
                openControlSheet()
            }
        }
        fab.setOnLongClickListener {
            startVoiceInput()
            true
        }
        updateFabVisibility()
        applyGestureExclusion()
    }

    private fun applyFabPosition() {
        val fab = binding.fabMenu
        val parent = fab.parent as? ViewGroup ?: return
        parent.post {
            val w = parent.width
            val h = parent.height
            if (w == 0 || h == 0) return@post
            val fabW = fab.width.takeIf { it > 0 } ?: fab.layoutParams.width
            val fabH = fab.height.takeIf { it > 0 } ?: fab.layoutParams.height
            val y = (prefs.fabYRatio * (h - fabH)).coerceIn(0f, (h - fabH).toFloat())
            val x = if (prefs.fabAutoEdgeDock) {
                if (prefs.fabDockLeft) 0f else (w - fabW).toFloat()
            } else {
                (prefs.fabFreeXRatio * (w - fabW)).coerceIn(0f, (w - fabW).toFloat())
            }
            fab.x = x
            fab.y = y
        }
    }

    private fun snapFabToEdge() {
        val fab = binding.fabMenu
        val parent = fab.parent as? ViewGroup ?: return
        val w = parent.width
        val h = parent.height
        val fabW = fab.width
        val fabH = fab.height
        val centerX = fab.x + fabW / 2f
        val dockLeft = centerX < w / 2f
        prefs.fabDockLeft = dockLeft
        prefs.fabYRatio = if (h - fabH > 0) (fab.y / (h - fabH)).coerceIn(0f, 1f) else 0f
        if (prefs.fabAutoEdgeDock) {
            fab.animate().x(if (dockLeft) 0f else (w - fabW).toFloat()).setDuration(180).start()
        } else {
            prefs.fabFreeXRatio = if (w - fabW > 0) (fab.x / (w - fabW)).coerceIn(0f, 1f) else 0f
        }
    }

    private fun updateFabVisibility() {
        binding.fabMenu.visibility = if (prefs.fabHidden) View.GONE else View.VISIBLE
    }

    private fun applyGestureExclusion() {
        val fab = binding.fabMenu
        fab.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rect = android.graphics.Rect()
                fab.getGlobalVisibleRect(rect)
                fab.systemGestureExclusionRects = listOf(rect)
            }
        }
    }

    private fun openControlSheet() {
        ControlSheetDialog(
            this,
            prefs,
            object : ControlSheetDialog.Callbacks {
                override fun getCurrentUrl(): String = currentUrl
                override fun getBadgeText(): String = studioBridge.statusSummary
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
                override fun onFabAutoDockToggled(enabled: Boolean) = applyFabPosition()
                override fun onCheckUpdate() = AppUpdater.checkForUpdate(this@MainActivity, prefs, silent = false)
                override fun onBatteryOptimize() = requestIgnoreBatteryOptimizations()
                override fun onHideFab() {
                    prefs.fabHidden = true
                    updateFabVisibility()
                    Toast.makeText(this@MainActivity, "悬浮球已隐藏，可重启或在双指返回提示中恢复", Toast.LENGTH_LONG).show()
                }
                override fun onClearData() = clearLoginState()
            }
        ).show()
    }

    private fun applyActiveTheme() {
        val palette = AppThemeManager.resolve(this, prefs.themeId)
        AppThemeManager.applyToWindow(this, palette)
        binding.rootContainer.setBackgroundColor(palette.windowBg)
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
        geckoSession.reload()
    }

    fun loadUrl(url: String) {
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

    private fun isHttpUrl(uri: String): Boolean {
        val lower = uri.lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun isAiStudioUrl(uri: String): Boolean {
        return uri.contains("aistudio.google.com", ignoreCase = true)
    }

    private fun isAllowedInternalUrl(uri: String): Boolean {
        val lower = uri.lowercase(Locale.ROOT)
        if (lower.startsWith("about:") || lower.startsWith("blob:") || lower.startsWith("data:")) {
            return true
        }
        val host = try {
            Uri.parse(uri).host?.lowercase(Locale.ROOT) ?: return false
        } catch (_: Exception) {
            return false
        }
        return ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    override fun onResume() {
        super.onResume()
        geckoSession.setActive(true)
        updateFabVisibility()
    }

    override fun onPause() {
        geckoSession.setActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(keepAliveReceiver)
        } catch (_: Exception) {
        }
        fabLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        if (::studioBridge.isInitialized) {
            studioBridge.onPageStateChanged = null
        }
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

        private val ALLOWED_HOSTS = listOf(
            "aistudio.google.com",
            "accounts.google.com",
            "myaccount.google.com",
            "gds.google.com",
            "accounts.youtube.com",
            "consent.google.com",
            "ssl.gstatic.com",
            "apis.google.com",
            "oauth2.googleapis.com",
            "www.google.com"
        )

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
                val theme = AppThemeManager.resolve(appContext, AppPrefs(appContext).themeId)
                val settings = GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    .preferredColorScheme(if (theme.isLight) GeckoRuntimeSettings.COLOR_SCHEME_LIGHT else GeckoRuntimeSettings.COLOR_SCHEME_DARK)
                    .locales(arrayOf("en-US", "zh-CN"))
                    .automaticFontSizeAdjustment(true)
                    .build()
                val runtime = GeckoRuntime.create(appContext, settings)
                runtimeInstance = runtime
                return runtime
            }
        }
    }
}
