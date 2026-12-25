package com.aistudio.client

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aistudio.client.databinding.DialogControlSheetBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch

class ControlSheetDialog(
    private val activity: Activity,
    private val prefs: AppPrefs,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun getCurrentUrl(): String
        fun getBadgeText(): String
        fun getDiagnosticReport(): String
        fun canGoBack(): Boolean
        fun onBack()
        fun onRefresh()
        fun onGoHome()
        fun onOpenUrl(url: String)
        fun onVoiceInput()
        fun onThemeChanged(themeId: String)
        fun onFontScaleChanged(fontMode: String)
        fun onKeepAliveToggled(enabled: Boolean)
        fun onDesktopModeToggled(enabled: Boolean)
        fun onKeepScreenOnToggled(enabled: Boolean)
        fun onFabAutoDockToggled(enabled: Boolean)
        fun onCheckUpdate()
        fun onBatteryOptimize()
        fun onHideFab()
        fun onClearData()
    }

    private var dialog: BottomSheetDialog? = null
    private var activeSubDialog: AlertDialog? = null
    private var binding: DialogControlSheetBinding? = null
    private var updatingSwitches = false
    private var baseBottomPaddingPx = 0

    fun isShowing(): Boolean = dialog?.isShowing == true

    fun dismiss() {
        try {
            activeSubDialog?.dismiss()
        } catch (_: Exception) {
        }
        activeSubDialog = null
        try {
            dialog?.dismiss()
        } catch (_: Exception) {
        }
    }

    fun refreshSwitches() {
        val b = binding ?: return
        if (dialog?.isShowing == true) {
            applySwitchStates(b)
        }
    }

    fun refreshBackState() {
        val b = binding ?: return
        if (dialog?.isShowing == true) {
            b.btnBack.alpha = if (callbacks.canGoBack()) 1f else 0.45f
        }
    }

    fun refreshBadge() {
        val b = binding ?: return
        if (dialog?.isShowing == true) {
            b.tvKernelBadge.text = callbacks.getBadgeText()
        }
    }

    private fun themedAlertDialogBuilder(): AlertDialog.Builder {
        val theme = AppThemeManager.resolve(activity, prefs.themeId)
        val styleRes = if (theme.isLight) {
            androidx.appcompat.R.style.Theme_AppCompat_Light_Dialog_Alert
        } else {
            androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert
        }
        return AlertDialog.Builder(activity, styleRes)
    }

    private val themeIds = listOf(
        AppThemeManager.THEME_STARLIGHT,
        AppThemeManager.THEME_AMOLED,
        AppThemeManager.THEME_LIGHT,
        AppThemeManager.THEME_WALLPAPER
    )

    private val fontModes = listOf(
        AppThemeManager.FONT_COMPACT,
        AppThemeManager.FONT_STANDARD,
        AppThemeManager.FONT_COMFORTABLE
    )

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (dialog?.isShowing == true) {
            refreshAll()
            return
        }

        val d = BottomSheetDialog(activity, R.style.Theme_AIStudioClient_BottomSheet)
        val b = DialogControlSheetBinding.inflate(LayoutInflater.from(activity))
        dialog = d
        binding = b
        baseBottomPaddingPx = b.sheetContainer.paddingBottom

        d.setContentView(b.root)
        d.setCanceledOnTouchOutside(true)

        // 为全面屏小白条/导航栏补充底部安全区，避免「隐藏悬浮球 · 清除登录态」被遮挡
        ViewCompat.setOnApplyWindowInsetsListener(b.sheetContainer) { view, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val desired = baseBottomPaddingPx + navBottom
            if (view.paddingBottom != desired) {
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, desired)
            }
            insets
        }

        configureBehavior(d)
        bindStaticListeners(b)
        refreshAll()

        d.setOnDismissListener {
            dialog = null
            binding = null
        }
        d.setOnShowListener {
            configureBehavior(d)
            ViewCompat.requestApplyInsets(b.sheetContainer)
        }
        d.show()
    }

    private fun configureBehavior(d: BottomSheetDialog) {
        val sheet = d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
        val lp = sheet.layoutParams
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        sheet.layoutParams = lp
        sheet.setBackgroundColor(Color.TRANSPARENT)
        val behavior = BottomSheetBehavior.from(sheet)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
        behavior.isHideable = true
        behavior.isDraggable = true
        behavior.peekHeight = 0
        behavior.maxHeight = (activity.resources.displayMetrics.heightPixels * 0.92f).toInt()
        behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (newState == BottomSheetBehavior.STATE_COLLAPSED) {
                    behavior.state = BottomSheetBehavior.STATE_EXPANDED
                }
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) {
                // no-op
            }
        })
    }

    private fun bindStaticListeners(b: DialogControlSheetBinding) {
        b.tvKernelBadge.setOnLongClickListener {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("render_diagnostic", callbacks.getDiagnosticReport()))
            Toast.makeText(activity, "已复制渲染诊断日志", Toast.LENGTH_SHORT).show()
            true
        }
        b.btnBack.setOnClickListener {
            if (!callbacks.canGoBack()) {
                Toast.makeText(activity, "已经是第一页了", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog?.dismiss()
            callbacks.onBack()
        }
        b.btnRefresh.setOnClickListener {
            dialog?.dismiss()
            callbacks.onRefresh()
        }
        b.btnHome.setOnClickListener {
            dialog?.dismiss()
            callbacks.onGoHome()
        }
        b.btnVoiceInput.setOnClickListener {
            dialog?.dismiss()
            callbacks.onVoiceInput()
        }

        b.cardUrlBar.setOnClickListener { copyCurrentUrl() }
        b.btnOpenLink.setOnClickListener { showOpenLinkDialog() }

        b.pillThemeMist.setOnClickListener { selectTheme(AppThemeManager.THEME_STARLIGHT) }
        b.pillThemeAmoled.setOnClickListener { selectTheme(AppThemeManager.THEME_AMOLED) }
        b.pillThemeLight.setOnClickListener { selectTheme(AppThemeManager.THEME_LIGHT) }
        b.pillThemeWallpaper.setOnClickListener { selectTheme(AppThemeManager.THEME_WALLPAPER) }

        b.pillFontCompact.setOnClickListener { selectFont(AppThemeManager.FONT_COMPACT) }
        b.pillFontStandard.setOnClickListener { selectFont(AppThemeManager.FONT_STANDARD) }
        b.pillFontComfortable.setOnClickListener { selectFont(AppThemeManager.FONT_COMFORTABLE) }

        b.switchKeepAlive.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            prefs.keepAliveEnabled = checked
            callbacks.onKeepAliveToggled(checked)
        }
        b.switchDesktopMode.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            prefs.desktopMode = checked
            dialog?.dismiss()
            callbacks.onDesktopModeToggled(checked)
        }
        b.switchKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            prefs.keepScreenOn = checked
            callbacks.onKeepScreenOnToggled(checked)
        }
        b.switchFabAutoDock.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            prefs.fabAutoEdgeDock = checked
            callbacks.onFabAutoDockToggled(checked)
        }

        b.btnCheckUpdate.setOnClickListener {
            dialog?.dismiss()
            callbacks.onCheckUpdate()
        }
        b.btnBatteryOptimize.setOnClickListener {
            dialog?.dismiss()
            callbacks.onBatteryOptimize()
        }
        b.btnHideFab.setOnClickListener {
            dialog?.dismiss()
            callbacks.onHideFab()
        }
        b.btnClearData.setOnClickListener { showClearDataConfirm() }
    }

    private fun selectTheme(themeId: String) {
        if (themeId == AppThemeManager.THEME_WALLPAPER && !AppThemeManager.supportsWallpaperColor()) {
            Toast.makeText(activity, "当前系统版本不支持壁纸动态取色（需 Android 12+）", Toast.LENGTH_SHORT).show()
            return
        }
        if (prefs.themeId == themeId) {
            refreshAll()
            return
        }
        prefs.themeId = themeId
        callbacks.onThemeChanged(themeId)
        refreshAll()
    }

    private fun selectFont(fontMode: String) {
        if (prefs.fontScaleMode == fontMode) {
            refreshAll()
            return
        }
        prefs.fontScaleMode = fontMode
        callbacks.onFontScaleChanged(fontMode)
        refreshAll()
    }

    private fun copyCurrentUrl() {
        val url = callbacks.getCurrentUrl()
        if (url.isBlank()) {
            Toast.makeText(activity, "当前无可用链接", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(activity, "链接已复制", Toast.LENGTH_SHORT).show()
    }

    private fun showOpenLinkDialog() {
        val edit = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "输入或粘贴 https:// 链接"
            setSingleLine(true)
            setText(callbacks.getCurrentUrl())
            setSelection(text.length)
        }
        val container = FrameLayout(activity).apply {
            val pad = (activity.resources.displayMetrics.density * 20).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(edit, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val dlg = themedAlertDialogBuilder()
            .setTitle("打开链接")
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("打开", null)
            .create()
        activeSubDialog?.dismiss()
        activeSubDialog = dlg
        dlg.setOnDismissListener {
            if (activeSubDialog === dlg) activeSubDialog = null
        }
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val raw = edit.text?.toString()?.trim().orEmpty()
                val normalized = normalizeUrl(raw)
                if (normalized == null) {
                    edit.error = "请输入有效的 http/https 链接"
                    return@setOnClickListener
                }
                dlg.dismiss()
                dialog?.dismiss()
                callbacks.onOpenUrl(normalized)
            }
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
    }

    private fun normalizeUrl(raw: String): String? {
        if (raw.isBlank()) return null
        val candidate = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            raw
        } else if (raw.contains(".") && !raw.contains(" ")) {
            "https://$raw"
        } else {
            return null
        }
        return try {
            val uri = android.net.Uri.parse(candidate)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank()) candidate else null
        } catch (_: Exception) {
            null
        }
    }

    private fun showClearDataConfirm() {
        val dlg = themedAlertDialogBuilder()
            .setTitle("清除登录态")
            .setMessage("这将清除全部 Cookie、缓存与 Google 登录状态，需要重新登录。")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("清除") { _, _ ->
                dialog?.dismiss()
                callbacks.onClearData()
            }
            .create()
        activeSubDialog?.dismiss()
        activeSubDialog = dlg
        dlg.setOnDismissListener {
            if (activeSubDialog === dlg) activeSubDialog = null
        }
        dlg.show()
    }

    private fun refreshAll() {
        val b = binding ?: return
        val theme = AppThemeManager.resolve(activity, prefs.themeId)

        b.tvSheetTitle.text = "AI Studio 控制台"
        b.tvKernelBadge.text = callbacks.getBadgeText()
        b.tvCurrentUrl.text = callbacks.getCurrentUrl().ifBlank { "https://aistudio.google.com" }

        applyThemeColors(b, theme)
        applySelectionState(b)
        applySwitchStates(b)
        applyWallpaperAvailability(b)

        val canBack = callbacks.canGoBack()
        b.btnBack.alpha = if (canBack) 1f else 0.45f
    }

    private fun applyThemeColors(b: DialogControlSheetBinding, theme: AppThemeManager.ThemePalette) {
        val surface = theme.sheetGlassBg
        val surfaceAlt = theme.cardBg
        val textPrimary = theme.textPrimary
        val textSecondary = theme.textSecondary
        val accent = theme.accent
        val divider = theme.divider
        val outline = theme.cardStroke
        val danger = ContextCompat.getColor(activity, R.color.danger_red)

        b.sheetContainer.background = roundedTopBg(surface, 22f, theme.sheetStroke)
        b.dragHandle.setBackgroundColor(outline)
        dialog?.window?.let { win ->
            val ctrl = WindowInsetsControllerCompat(win, win.decorView)
            ctrl.isAppearanceLightNavigationBars = theme.isLight
            ctrl.isAppearanceLightStatusBars = theme.isLight
        }

        val ripple = if (theme.isLight) Color.argb(30, 0, 0, 0) else Color.argb(46, 255, 255, 255)

        b.tvSheetTitle.setTextColor(textPrimary)
        b.tvKernelBadge.setTextColor(accent)
        b.tvKernelBadge.background = roundedBg(accent, 0.14f, 999f)

        b.cardUrlBar.background = rippleBg(surfaceAlt, 16f, outline, ripple)
        b.cardUrlBar.isClickable = true
        b.cardUrlBar.isFocusable = true
        b.tvCurrentUrl.setTextColor(textPrimary)
        b.tvCopyHint.setTextColor(accent)

        styleIconButton(b.btnBack, surfaceAlt, textPrimary, outline, ripple)
        styleIconButton(b.btnRefresh, surfaceAlt, textPrimary, outline, ripple)
        styleIconButton(b.btnHome, surfaceAlt, textPrimary, outline, ripple)
        styleIconButton(b.btnOpenLink, surfaceAlt, textPrimary, outline, ripple)
        styleIconButton(b.btnVoiceInput, surfaceAlt, accent, outline, ripple)

        b.tvGroupAppearance.setTextColor(textSecondary)
        b.tvGroupSwitches.setTextColor(textSecondary)
        b.tvGroupTools.setTextColor(textSecondary)

        b.cardAppearance.background = roundedBg(surfaceAlt, 1f, 18f, outline)
        b.cardSwitches.background = roundedBg(surfaceAlt, 1f, 18f, outline)

        b.tvLabelTheme.setTextColor(textPrimary)
        b.tvLabelFont.setTextColor(textPrimary)

        b.segmentTheme.background = roundedBg(surface, 1f, 999f, outline)
        b.segmentFont.background = roundedBg(surface, 1f, 999f, outline)

        stylePill(b.pillThemeMist, surfaceAlt, textPrimary, outline)
        stylePill(b.pillThemeAmoled, surfaceAlt, textPrimary, outline)
        stylePill(b.pillThemeLight, surfaceAlt, textPrimary, outline)
        stylePill(b.pillThemeWallpaper, surfaceAlt, textPrimary, outline)

        stylePill(b.pillFontCompact, surfaceAlt, textPrimary, outline)
        stylePill(b.pillFontStandard, surfaceAlt, textPrimary, outline)
        stylePill(b.pillFontComfortable, surfaceAlt, textPrimary, outline)

        val switchTrackOff = if (theme.isLight) Color.parseColor("#E2E7F0") else surface
        val switchThumbOff = if (theme.isLight) Color.parseColor("#8C96A8") else textSecondary
        styleSwitch(b.switchKeepAlive, accent, switchTrackOff, switchThumbOff, textPrimary, outline)
        styleSwitch(b.switchDesktopMode, accent, switchTrackOff, switchThumbOff, textPrimary, outline)
        styleSwitch(b.switchKeepScreenOn, accent, switchTrackOff, switchThumbOff, textPrimary, outline)
        styleSwitch(b.switchFabAutoDock, accent, switchTrackOff, switchThumbOff, textPrimary, outline)

        b.div1.setBackgroundColor(divider)
        b.div2.setBackgroundColor(divider)
        b.div3.setBackgroundColor(divider)

        styleActionButton(b.btnCheckUpdate, surfaceAlt, textPrimary, outline, ripple)
        styleActionButton(b.btnBatteryOptimize, surfaceAlt, textPrimary, outline, ripple)
        styleActionButton(b.btnHideFab, Color.TRANSPARENT, textSecondary, Color.TRANSPARENT, ripple)
        styleActionButton(b.btnClearData, Color.TRANSPARENT, danger, Color.TRANSPARENT, ripple)

        b.tvFooterDot.setTextColor(textSecondary)
    }

    private fun applySelectionState(b: DialogControlSheetBinding) {
        val theme = AppThemeManager.resolve(activity, prefs.themeId)
        val accent = theme.accent

        val ripple = if (theme.isLight) Color.argb(30, 0, 0, 0) else Color.argb(46, 255, 255, 255)
        val themePills = mapOf(
            AppThemeManager.THEME_STARLIGHT to b.pillThemeMist,
            AppThemeManager.THEME_AMOLED to b.pillThemeAmoled,
            AppThemeManager.THEME_LIGHT to b.pillThemeLight,
            AppThemeManager.THEME_WALLPAPER to b.pillThemeWallpaper
        )
        themePills.forEach { (id, pill) ->
            val selected = prefs.themeId == id
            pill.isClickable = true
            pill.isFocusable = true
            if (selected) {
                pill.background = rippleBg(accent, 999f, null, ripple)
                pill.setTextColor(theme.onAccent)
            } else {
                // 未选中分段保持透明无描边，消除外框内嵌双描边杂乱感
                pill.background = rippleBg(Color.TRANSPARENT, 999f, null, ripple)
                pill.setTextColor(theme.textSecondary)
            }
        }

        val fontPills = mapOf(
            AppThemeManager.FONT_COMPACT to b.pillFontCompact,
            AppThemeManager.FONT_STANDARD to b.pillFontStandard,
            AppThemeManager.FONT_COMFORTABLE to b.pillFontComfortable
        )
        fontPills.forEach { (mode, pill) ->
            val selected = prefs.fontScaleMode == mode
            pill.isClickable = true
            pill.isFocusable = true
            if (selected) {
                pill.background = rippleBg(accent, 999f, null, ripple)
                pill.setTextColor(theme.onAccent)
            } else {
                pill.background = rippleBg(Color.TRANSPARENT, 999f, null, ripple)
                pill.setTextColor(theme.textSecondary)
            }
        }
    }

    private fun applySwitchStates(b: DialogControlSheetBinding) {
        updatingSwitches = true
        try {
            b.switchKeepAlive.isChecked = prefs.keepAliveEnabled
            b.switchDesktopMode.isChecked = prefs.desktopMode
            b.switchKeepScreenOn.isChecked = prefs.keepScreenOn
            b.switchFabAutoDock.isChecked = prefs.fabAutoEdgeDock
        } finally {
            updatingSwitches = false
        }
    }

    private fun roundedTopBg(color: Int, radiusDp: Float, strokeColor: Int): GradientDrawable {
        val density = activity.resources.displayMetrics.density
        val r = radiusDp * density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(color)
            setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun applyWallpaperAvailability(b: DialogControlSheetBinding) {
        val supported = AppThemeManager.supportsWallpaperColor()
        b.pillThemeWallpaper.visibility = if (supported) View.VISIBLE else View.GONE
        b.pillThemeWallpaper.isEnabled = supported
        b.pillThemeWallpaper.alpha = if (supported) 1f else 0.4f
    }

    private fun styleIconButton(view: View, bg: Int, tint: Int, outline: Int, rippleColor: Int) {
        view.background = rippleBg(bg, 14f, outline, rippleColor)
        view.isClickable = true
        view.isFocusable = true
        if (view is android.widget.ImageButton) {
            view.setColorFilter(tint)
        } else if (view is android.widget.ImageView) {
            view.setColorFilter(tint)
        } else if (view is android.widget.TextView) {
            view.setTextColor(tint)
        }
    }

    private fun stylePill(view: android.widget.TextView, bg: Int, text: Int, outline: Int) {
        view.background = roundedBg(bg, 1f, 999f, outline)
        view.setTextColor(text)
    }

    private fun styleActionButton(view: View, bg: Int, text: Int, outline: Int, rippleColor: Int) {
        val stroke = if (outline == Color.TRANSPARENT) null else outline
        view.background = rippleBg(bg, 14f, stroke, rippleColor)
        view.isClickable = true
        view.isFocusable = true
        if (view is android.widget.TextView) {
            view.setTextColor(text)
        }
    }

    private fun rippleBg(color: Int, radiusDp: Float, strokeColor: Int?, rippleColor: Int): RippleDrawable {
        val content = roundedBg(color, 1f, radiusDp, strokeColor)
        val mask = roundedBg(Color.WHITE, 1f, radiusDp, null)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private fun styleSwitch(
        sw: MaterialSwitch,
        accent: Int,
        trackOff: Int,
        thumbOff: Int,
        textColor: Int,
        outline: Int
    ) {
        sw.setTextColor(textColor)
        sw.thumbTintList = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(accent, thumbOff)
        )
        sw.trackTintList = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(withAlpha(accent, 0.36f), trackOff)
        )
        sw.trackDecorationTintList = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(withAlpha(accent, 0.55f), outline)
        )
    }

    private fun roundedBg(color: Int, alpha: Float, radiusDp: Float, strokeColor: Int? = null): GradientDrawable {
        val density = activity.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            // 透明色绝不可被 withAlpha(alpha=1f) 改写为 #FF000000 纯黑
            setColor(if (color == Color.TRANSPARENT) Color.TRANSPARENT else withAlpha(color, alpha))
            if (strokeColor != null && strokeColor != Color.TRANSPARENT) {
                setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }
}
