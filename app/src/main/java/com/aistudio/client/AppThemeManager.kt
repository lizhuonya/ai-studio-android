package com.aistudio.client

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.Window
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject

object AppThemeManager {

    const val THEME_STARLIGHT = "starlight"
    const val THEME_AMOLED = "amoled_black"
    const val THEME_LIGHT = "eye_light"
    const val THEME_WALLPAPER = "wallpaper"

    const val FONT_COMPACT = "compact"
    const val FONT_STANDARD = "standard"
    const val FONT_COMFORTABLE = "comfortable"

    data class ThemePalette(
        val id: String,
        val displayName: String,
        val isLight: Boolean,
        val windowBg: Int,
        val sheetGlassBg: Int,
        val sheetStroke: Int,
        val cardBg: Int,
        val cardStroke: Int,
        val pillBg: Int,
        val pillSelectedBg: Int,
        val accent: Int,
        val onAccent: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val divider: Int,
        val webBgHex: String,
        val webSurfaceHex: String,
        val webBorderHex: String,
        val webAccentHex: String
    )

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    private fun starlightPalette(): ThemePalette {
        val bg = Color.parseColor("#0B0E14")
        val surface = Color.parseColor("#141923")
        val card = Color.parseColor("#1B2230")
        val accent = Color.parseColor("#6384FF")
        val accentSky = Color.parseColor("#7DD3FC")
        val stroke = Color.parseColor("#2A3342")
        val textPrimary = Color.parseColor("#F2F5FA")
        val textSecondary = Color.parseColor("#94A3B8")
        return ThemePalette(
            id = THEME_STARLIGHT,
            displayName = "星夜",
            isLight = false,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = ColorUtils.setAlphaComponent(card, 0xCC),
            pillSelectedBg = ColorUtils.setAlphaComponent(accent, 0x33),
            accent = accent,
            onAccent = Color.parseColor("#0B0E14"),
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0x99),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(accentSky)
        )
    }

    private fun amoledPalette(): ThemePalette {
        val bg = Color.parseColor("#000000")
        val surface = Color.parseColor("#0A0A0C")
        val card = Color.parseColor("#121214")
        val accent = Color.parseColor("#8AB4F8")
        val stroke = Color.parseColor("#232327")
        val textPrimary = Color.parseColor("#F2F2F2")
        val textSecondary = Color.parseColor("#9A9AA0")
        return ThemePalette(
            id = THEME_AMOLED,
            displayName = "纯黑省电",
            isLight = false,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = ColorUtils.setAlphaComponent(card, 0xCC),
            pillSelectedBg = ColorUtils.setAlphaComponent(accent, 0x2E),
            accent = accent,
            onAccent = Color.parseColor("#000000"),
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0x99),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(accent)
        )
    }

    private fun lightPalette(): ThemePalette {
        val bg = Color.parseColor("#F6F7FA")
        val surface = Color.parseColor("#FFFFFF")
        val card = Color.parseColor("#FFFFFF")
        val accent = Color.parseColor("#4F6EF7")
        val stroke = Color.parseColor("#DDE1EA")
        val textPrimary = Color.parseColor("#1A1D24")
        val textSecondary = Color.parseColor("#5B6472")
        return ThemePalette(
            id = THEME_LIGHT,
            displayName = "护眼浅纸",
            isLight = true,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = ColorUtils.setAlphaComponent(Color.parseColor("#EEF1F7"), 0xFF),
            pillSelectedBg = ColorUtils.setAlphaComponent(accent, 0x1F),
            accent = accent,
            onAccent = Color.parseColor("#FFFFFF"),
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0xCC),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(accent)
        )
    }

    fun supportsWallpaperColor(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun wallpaperPalette(context: Context): ThemePalette {
        if (!supportsWallpaperColor()) return starlightPalette()
        val accent = ContextCompat.getColor(context, android.R.color.system_accent1_400)
        val accent2 = ContextCompat.getColor(context, android.R.color.system_accent2_400)
        val neutral = ContextCompat.getColor(context, android.R.color.system_neutral1_900)
        val neutral2 = ContextCompat.getColor(context, android.R.color.system_neutral2_900)

        val bg = ColorUtils.blendARGB(Color.parseColor("#0B0E14"), neutral, 0.35f)
        val surface = ColorUtils.blendARGB(Color.parseColor("#141923"), neutral2, 0.30f)
        val card = ColorUtils.blendARGB(Color.parseColor("#1B2230"), neutral2, 0.22f)
        val stroke = ColorUtils.blendARGB(Color.parseColor("#2A3342"), neutral, 0.25f)
        val textPrimary = Color.parseColor("#F2F5FA")
        val textSecondary = Color.parseColor("#94A3B8")
        val webAccent = ColorUtils.blendARGB(accent, accent2, 0.35f)

        return ThemePalette(
            id = THEME_WALLPAPER,
            displayName = "壁纸取色",
            isLight = false,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = ColorUtils.setAlphaComponent(card, 0xCC),
            pillSelectedBg = ColorUtils.setAlphaComponent(accent, 0x33),
            accent = accent,
            onAccent = Color.parseColor("#0B0E14"),
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0x99),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(webAccent)
        )
    }

    fun resolve(context: Context, themeId: String): ThemePalette {
        return when (themeId) {
            THEME_AMOLED -> amoledPalette()
            THEME_LIGHT -> lightPalette()
            THEME_WALLPAPER -> wallpaperPalette(context)
            THEME_STARLIGHT -> starlightPalette()
            else -> starlightPalette()
        }
    }

    fun applyToWindow(activity: Activity, palette: ThemePalette) {
        val window: Window = activity.window
        window.decorView.setBackgroundColor(palette.windowBg)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = palette.isLight
        controller.isAppearanceLightNavigationBars = palette.isLight
    }

    fun toWebPayload(palette: ThemePalette): JSONObject {
        val json = JSONObject()
        json.put("id", palette.id)
        json.put("isLight", palette.isLight)
        json.put("bg", palette.webBgHex)
        json.put("surface", palette.webSurfaceHex)
        json.put("card", hex(palette.cardBg))
        json.put("border", palette.webBorderHex)
        json.put("accent", palette.webAccentHex)
        json.put("textPrimary", hex(palette.textPrimary))
        json.put("textSecondary", hex(palette.textSecondary))
        return json
    }

    fun fontFactor(mode: String): Float {
        return when (mode) {
            FONT_COMPACT -> 0.86f
            FONT_COMFORTABLE -> 1.18f
            FONT_STANDARD -> 1.0f
            else -> 1.0f
        }
    }
}
