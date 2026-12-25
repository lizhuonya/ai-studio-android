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
        val bg = Color.parseColor("#0B111E")
        val surface = Color.parseColor("#121A2B")
        val card = Color.parseColor("#19243A")
        val accent = Color.parseColor("#7AA8F8")
        val stroke = Color.parseColor("#263550")
        val textPrimary = Color.parseColor("#EEF3FA")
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
            onAccent = Color.parseColor("#0B1528"),
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0x99),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(accent)
        )
    }

    private fun amoledPalette(): ThemePalette {
        val bg = Color.parseColor("#000000")
        val surface = Color.parseColor("#0B0D10")
        val card = Color.parseColor("#14171D")
        val accent = Color.parseColor("#8AB4F8")
        val stroke = Color.parseColor("#222730")
        val textPrimary = Color.parseColor("#F2F5FA")
        val textSecondary = Color.parseColor("#939CA8")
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
            onAccent = Color.parseColor("#050911"),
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
        val bg = Color.parseColor("#F5F7FA")
        val surface = Color.parseColor("#FFFFFF")
        val card = Color.parseColor("#FFFFFF")
        val accent = Color.parseColor("#3B66F5")
        val stroke = Color.parseColor("#DCE3EE")
        val textPrimary = Color.parseColor("#18202B")
        val textSecondary = Color.parseColor("#5B6675")
        return ThemePalette(
            id = THEME_LIGHT,
            displayName = "护眼浅纸",
            isLight = true,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = ColorUtils.setAlphaComponent(Color.parseColor("#EAEFF6"), 0xFF),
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
        val rawAccent = try {
            ContextCompat.getColor(context, android.R.color.system_accent1_300)
        } catch (_: Exception) {
            Color.parseColor("#7AA8F8")
        }
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(rawAccent, hsl)
        val hue = hsl[0]
        val accentSat = hsl[1].coerceIn(0.32f, 0.72f)
        val accentLight = hsl[2].coerceIn(0.64f, 0.78f)
        val accent = ColorUtils.HSLToColor(floatArrayOf(hue, accentSat, accentLight))
        val onAccent = ColorUtils.HSLToColor(floatArrayOf(hue, 0.35f, 0.14f))

        val neutralSat = (accentSat * 0.36f).coerceIn(0.14f, 0.28f)
        val bg = ColorUtils.HSLToColor(floatArrayOf(hue, neutralSat, 0.08f))
        val surface = ColorUtils.HSLToColor(floatArrayOf(hue, neutralSat, 0.125f))
        val card = ColorUtils.HSLToColor(floatArrayOf(hue, neutralSat, 0.16f))
        val stroke = ColorUtils.HSLToColor(floatArrayOf(hue, neutralSat * 1.15f, 0.23f))
        val pillBg = ColorUtils.HSLToColor(floatArrayOf(hue, neutralSat, 0.175f))
        val pillSelectedBg = ColorUtils.HSLToColor(floatArrayOf(hue, (accentSat * 0.45f).coerceAtMost(0.38f), 0.26f))
        val textPrimary = ColorUtils.HSLToColor(floatArrayOf(hue, 0.14f, 0.94f))
        val textSecondary = ColorUtils.HSLToColor(floatArrayOf(hue, 0.12f, 0.64f))

        return ThemePalette(
            id = THEME_WALLPAPER,
            displayName = "壁纸取色",
            isLight = false,
            windowBg = bg,
            sheetGlassBg = ColorUtils.setAlphaComponent(surface, 0xF2),
            sheetStroke = stroke,
            cardBg = card,
            cardStroke = stroke,
            pillBg = pillBg,
            pillSelectedBg = pillSelectedBg,
            accent = accent,
            onAccent = onAccent,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            divider = ColorUtils.setAlphaComponent(stroke, 0x99),
            webBgHex = hex(bg),
            webSurfaceHex = hex(surface),
            webBorderHex = hex(stroke),
            webAccentHex = hex(accent)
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
        val surfaceHighHex = when (palette.id) {
            THEME_AMOLED -> "#14171D"
            THEME_LIGHT -> "#EAEFF6"
            THEME_WALLPAPER -> hex(palette.pillBg)
            else -> "#19243A"
        }
        val surfaceHighestHex = when (palette.id) {
            THEME_AMOLED -> "#1D222B"
            THEME_LIGHT -> "#DFE6F0"
            THEME_WALLPAPER -> hex(palette.pillSelectedBg)
            else -> "#22304C"
        }
        val accentContainerHex = when (palette.id) {
            THEME_AMOLED -> "#162844"
            THEME_LIGHT -> "#DCE6FF"
            THEME_WALLPAPER -> hex(palette.pillSelectedBg)
            else -> "#1B3156"
        }
        val json = JSONObject()
        json.put("id", palette.id)
        json.put("isLight", palette.isLight)
        json.put("bg", palette.webBgHex)
        json.put("surface", palette.webSurfaceHex)
        json.put("card", hex(palette.cardBg))
        json.put("surfaceHigh", surfaceHighHex)
        json.put("surfaceHighest", surfaceHighestHex)
        json.put("border", palette.webBorderHex)
        json.put("accent", palette.webAccentHex)
        json.put("onAccent", hex(palette.onAccent))
        json.put("accentContainer", accentContainerHex)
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
