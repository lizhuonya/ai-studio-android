package com.aistudio.client

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

class VoiceInputHelper(
    private val activity: Activity,
    private val prefs: AppPrefs,
    private val launchRecognizerIntent: (Intent) -> Unit,
    private val requestAudioPermission: (onGranted: () -> Unit) -> Unit,
    private val onTextRecognized: (String) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var dialog: AlertDialog? = null
    private var partialTextView: TextView? = null
    private var statusTextView: TextView? = null
    private var stopButton: Button? = null
    private var cancelButton: Button? = null

    private var released = false
    private var inAppActive = false
    private var pendingPermissionCallback: (() -> Unit)? = null

    fun start() {
        if (released) return
        if (inAppActive) return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话")
        }

        val canHandle = try {
            activity.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
        } catch (t: Throwable) {
            false
        }

        if (canHandle) {
            try {
                launchRecognizerIntent(intent)
                return
            } catch (t: Throwable) {
                // 降级到应用内识别
            }
        }

        startInAppRecognition()
    }

    fun handleActivityResult(resultCode: Int, data: Intent?) {
        if (released) return
        if (resultCode != Activity.RESULT_OK || data == null) return

        val results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val text = firstNonBlank(results)
        if (!text.isNullOrEmpty()) {
            onTextRecognized(text)
        }
    }

    fun release() {
        released = true
        inAppActive = false
        pendingPermissionCallback = null

        dismissDialogSafely()
        destroyRecognizerSafely()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun startInAppRecognition() {
        if (released) return

        if (!hasAudioPermission()) {
            pendingPermissionCallback = {
                pendingPermissionCallback = null
                if (!released) {
                    startInAppRecognitionInternal()
                }
            }
            try {
                requestAudioPermission {
                    val cb = pendingPermissionCallback
                    pendingPermissionCallback = null
                    if (!released && cb != null) {
                        cb.invoke()
                    }
                }
            } catch (t: Throwable) {
                pendingPermissionCallback = null
            }
            return
        }

        startInAppRecognitionInternal()
    }

    private fun startInAppRecognitionInternal() {
        if (released) return
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            return
        }

        destroyRecognizerSafely()
        inAppActive = true

        showDialog()

        val recognizer = SpeechRecognizer.createSpeechRecognizer(activity)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                updateStatus("正在聆听…")
            }

            override fun onBeginningOfSpeech() {
                updateStatus("正在聆听…")
            }

            override fun onRmsChanged(rmsdB: Float) {
                // 忽略
            }

            override fun onBufferReceived(buffer: ByteArray?) {
                // 忽略
            }

            override fun onEndOfSpeech() {
                updateStatus("识别中…")
            }

            override fun onError(error: Int) {
                if (released) return
                val message = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "音频错误"
                    SpeechRecognizer.ERROR_CLIENT -> "客户端错误"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限"
                    SpeechRecognizer.ERROR_NETWORK -> "网络错误"
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "网络超时"
                    SpeechRecognizer.ERROR_NO_MATCH -> "未识别到内容"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "识别器忙"
                    SpeechRecognizer.ERROR_SERVER -> "服务错误"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到语音"
                    else -> "识别失败"
                }
                updateStatus(message)
                finishInAppRecognition()
            }

            override fun onResults(results: Bundle?) {
                if (released) return
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = firstNonBlank(list)
                finishInAppRecognition()
                if (!text.isNullOrEmpty()) {
                    onTextRecognized(text)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (released) return
                val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = firstNonBlank(list)
                if (!text.isNullOrEmpty()) {
                    updatePartial(text)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {
                // 忽略
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }

        try {
            recognizer.startListening(intent)
        } catch (t: Throwable) {
            updateStatus("无法启动识别")
            finishInAppRecognition()
        }
    }

    private fun finishInAppRecognition() {
        inAppActive = false
        destroyRecognizerSafely()
        dismissDialogSafely()
    }

    private fun stopListening() {
        val recognizer = speechRecognizer
        if (recognizer != null) {
            try {
                recognizer.stopListening()
            } catch (t: Throwable) {
                // 忽略
            }
        }
        updateStatus("识别中…")
    }

    private fun cancelInAppRecognition() {
        inAppActive = false
        val recognizer = speechRecognizer
        if (recognizer != null) {
            try {
                recognizer.cancel()
            } catch (t: Throwable) {
                // 忽略
            }
        }
        destroyRecognizerSafely()
        dismissDialogSafely()
    }

    private fun destroyRecognizerSafely() {
        val recognizer = speechRecognizer
        speechRecognizer = null
        if (recognizer != null) {
            try {
                recognizer.setRecognitionListener(null)
            } catch (t: Throwable) {
                // 忽略
            }
            try {
                recognizer.cancel()
            } catch (t: Throwable) {
                // 忽略
            }
            try {
                recognizer.destroy()
            } catch (t: Throwable) {
                // 忽略
            }
        }
    }

    private fun dismissDialogSafely() {
        val d = dialog
        dialog = null
        partialTextView = null
        statusTextView = null
        stopButton = null
        cancelButton = null
        if (d != null) {
            try {
                if (d.isShowing) {
                    d.dismiss()
                }
            } catch (t: Throwable) {
                // 忽略
            }
        }
    }

    private fun showDialog() {
        dismissDialogSafely()

        val palette = AppThemeManager.resolve(activity, prefs.themeId)
        val glassColor = palette.sheetGlassBg
        val borderColor = palette.sheetStroke
        val textColor = palette.textPrimary
        val accentColor = palette.accent

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(glassColor)
                setStroke(dp(1), borderColor)
            }
        }

        val titleView = TextView(activity).apply {
            text = "语音输入"
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
        }
        container.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val statusView = TextView(activity).apply {
            text = "正在准备…"
            setTextColor(textColor)
            alpha = 0.75f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        container.addView(
            statusView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val partialView = TextView(activity).apply {
            text = ""
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        container.addView(
            partialView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }

        val cancelBtn = Button(activity).apply {
            text = "取消"
            isAllCaps = false
            setTextColor(textColor)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), borderColor)
            }
            setOnClickListener { cancelInAppRecognition() }
        }

        val stopBtn = Button(activity).apply {
            text = "停止"
            isAllCaps = false
            setTextColor(accentColor)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), accentColor)
            }
            setOnClickListener { stopListening() }
        }

        val btnParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        }
        buttonRow.addView(cancelBtn, btnParams)
        buttonRow.addView(stopBtn, btnParams)

        container.addView(
            buttonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        partialTextView = partialView
        statusTextView = statusView
        stopButton = stopBtn
        cancelButton = cancelBtn

        val builder = AlertDialog.Builder(activity)
        builder.setView(container)
        builder.setCancelable(true)
        builder.setOnCancelListener { cancelInAppRecognition() }

        val d = builder.create()
        d.setCanceledOnTouchOutside(false)
        d.setOnDismissListener {
            if (inAppActive) {
                cancelInAppRecognition()
            }
        }
        dialog = d
        try {
            d.show()
        } catch (t: Throwable) {
            dialog = null
        }
    }

    private fun updateStatus(text: String) {
        val view = statusTextView
        if (view == null) return
        mainHandler.post {
            if (released) return@post
            statusTextView?.text = text
        }
    }

    private fun updatePartial(text: String) {
        val view = partialTextView
        if (view == null) return
        mainHandler.post {
            if (released) return@post
            partialTextView?.text = text
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun firstNonBlank(list: List<String>?): String? {
        if (list == null) return null
        for (item in list) {
            if (!TextUtils.isEmpty(item) && item.trim().isNotEmpty()) {
                return item.trim()
            }
        }
        return null
    }
}
