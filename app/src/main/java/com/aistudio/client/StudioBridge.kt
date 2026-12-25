package com.aistudio.client

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class StudioBridge(
    private val appContext: Context,
    private val prefs: AppPrefs
) {

    companion object {
        private const val TAG = "StudioBridge"
        private const val EXTENSION_LOCATION = "resource://android/assets/extensions/aistudio_bridge/"
        private const val NATIVE_APP_NAME = "aistudio_bridge"
        private const val VOICE_TIMEOUT_MS = 2500L
    }

    var statusSummary: String = "桥接初始化中"
        private set

    var onPageStateChanged: ((title: String, url: String) -> Unit)? = null
    var onStatusChanged: ((status: String) -> Unit)? = null

    private fun updateStatus(next: String) {
        statusSummary = next
        mainHandler.post { onStatusChanged?.invoke(next) }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val requestIdGenerator = AtomicLong(0L)
    private val pendingVoiceCallbacks = HashMap<Long, (Boolean) -> Unit>()

    @Volatile
    private var nativePort: WebExtension.Port? = null

    @Volatile
    private var installed = false

    fun install(runtime: GeckoRuntime, onReady: (() -> Unit)? = null) {
        if (installed) {
            onReady?.let { mainHandler.post(it) }
            return
        }
        installed = true

        try {
            runtime.webExtensionController.installBuiltIn(EXTENSION_LOCATION)
                .accept(
                    { installedExt ->
                        if (installedExt != null) {
                            connectPort(installedExt, onReady)
                        } else {
                            installed = false
                            updateStatus("桥接挂载为空")
                            onReady?.let { mainHandler.post(it) }
                        }
                    },
                    { error ->
                        installed = false
                        Log.e(TAG, "installBuiltIn failed", error)
                        updateStatus("桥接安装失败")
                        onReady?.let { mainHandler.post(it) }
                    }
                )
        } catch (t: Throwable) {
            installed = false
            Log.e(TAG, "install threw", t)
            updateStatus("桥接安装异常")
            onReady?.let { mainHandler.post(it) }
        }
    }

    private fun connectPort(extension: WebExtension, onReady: (() -> Unit)?) {
        try {
            extension.setMessageDelegate(messageDelegate, NATIVE_APP_NAME)
            // 仅在真正收到 onConnect(port) 或 READY 时才标记已连接，避免谎报就绪
            if (nativePort == null) {
                updateStatus("等待页面连接")
            }
        } catch (t: Throwable) {
            installed = false
            updateStatus("桥接注册失败")
            Log.e(TAG, "setMessageDelegate failed", t)
        }
        onReady?.let { mainHandler.post(it) }
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            handlePortMessage(message)
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (nativePort === port) {
                nativePort = null
            }
            updateStatus("桥接已断开")
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            nativePort = port
            port.setDelegate(portDelegate)
            updateStatus("桥接已连接")
            pushCurrentTheme()
            pushFontScale(prefs.fontScaleMode)
        }

        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender
        ): org.mozilla.geckoview.GeckoResult<Any>? {
            handlePortMessage(message)
            return null
        }
    }

    private fun handlePortMessage(message: Any) {
        val json = when (message) {
            is JSONObject -> message
            is String -> try {
                JSONObject(message)
            } catch (t: Throwable) {
                Log.e(TAG, "invalid message string", t)
                return
            }
            else -> return
        }

        val type = json.optString("type", "")
        when (type) {
            "BRIDGE_CONNECTED", "READY" -> {
                updateStatus("桥接已连接")
                pushCurrentTheme()
                pushFontScale(prefs.fontScaleMode)
            }
            "DOWNLOAD_BASE64" -> {
                val filename = json.optString("filename", "")
                val mimeType = json.optString("mimeType", "application/octet-stream")
                val base64Data = json.optString("base64Data", "")
                if (filename.isNotEmpty() && base64Data.isNotEmpty()) {
                    downloadExecutor.execute {
                        try {
                            DownloadHelper.saveBase64ToDownloads(
                                appContext,
                                filename,
                                mimeType,
                                base64Data
                            )
                        } catch (t: Throwable) {
                            Log.e(TAG, "saveBase64ToDownloads failed", t)
                        }
                    }
                }
            }
            "VOICE_TEXT_RESULT" -> {
                val requestId = json.optLong("requestId", -1L)
                val handled = json.optBoolean("handled", json.optBoolean("success", false))
                if (requestId >= 0L) {
                    val callback = synchronized(pendingVoiceCallbacks) {
                        pendingVoiceCallbacks.remove(requestId)
                    }
                    callback?.let { cb ->
                        mainHandler.post { cb(handled) }
                    }
                }
            }
            "PAGE_STATE" -> {
                val title = json.optString("title", "")
                val url = json.optString("url", "")
                mainHandler.post {
                    onPageStateChanged?.invoke(title, url)
                }
            }
        }
    }

    fun pushCurrentTheme() {
        val port = nativePort ?: return
        try {
            val palette = AppThemeManager.resolve(appContext, prefs.themeId)
            val payload = AppThemeManager.toWebPayload(palette)
            val message = JSONObject().apply {
                put("type", "SET_THEME")
                put("payload", payload)
            }
            port.postMessage(message)
        } catch (t: Throwable) {
            Log.e(TAG, "pushCurrentTheme failed", t)
        }
    }

    fun pushFontScale(mode: String) {
        val port = nativePort ?: return
        try {
            val factor = AppThemeManager.fontFactor(mode).toDouble()
            val message = JSONObject().apply {
                put("type", "SET_FONT_SCALE")
                put("factor", factor)
            }
            port.postMessage(message)
        } catch (t: Throwable) {
            Log.e(TAG, "pushFontScale failed", t)
        }
    }

    fun insertVoiceText(text: String, onResult: (Boolean) -> Unit) {
        val port = nativePort
        if (port == null) {
            mainHandler.post { onResult(false) }
            return
        }

        val requestId = requestIdGenerator.incrementAndGet()
        synchronized(pendingVoiceCallbacks) {
            pendingVoiceCallbacks[requestId] = onResult
        }

        val timeoutRunnable = Runnable {
            val callback = synchronized(pendingVoiceCallbacks) {
                pendingVoiceCallbacks.remove(requestId)
            }
            callback?.let { cb ->
                mainHandler.post { cb(false) }
            }
        }
        mainHandler.postDelayed(timeoutRunnable, VOICE_TIMEOUT_MS)

        try {
            val message = JSONObject().apply {
                put("type", "INSERT_VOICE_TEXT")
                put("requestId", requestId)
                put("text", text)
            }
            port.postMessage(message)
        } catch (t: Throwable) {
            Log.e(TAG, "insertVoiceText failed", t)
            mainHandler.removeCallbacks(timeoutRunnable)
            val callback = synchronized(pendingVoiceCallbacks) {
                pendingVoiceCallbacks.remove(requestId)
            }
            callback?.let { cb ->
                mainHandler.post { cb(false) }
            }
        }
    }
}
