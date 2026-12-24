package com.aistudio.client

import android.content.Context
import android.content.SharedPreferences

/**
 * 客户端持久化配置（SharedPreferences: "aistudio_client_prefs"）。
 */
class AppPrefs(context: Context) {

    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var keepAliveEnabled: Boolean
        get() = prefs.getBoolean(KEY_KEEP_ALIVE_ENABLED, DEFAULT_KEEP_ALIVE_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_KEEP_ALIVE_ENABLED, value).apply()
        }

    var desktopMode: Boolean
        get() = prefs.getBoolean(KEY_DESKTOP_MODE, DEFAULT_DESKTOP_MODE)
        set(value) {
            prefs.edit().putBoolean(KEY_DESKTOP_MODE, value).apply()
        }

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, DEFAULT_KEEP_SCREEN_ON)
        set(value) {
            prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()
        }

    var fabHidden: Boolean
        get() = prefs.getBoolean(KEY_FAB_HIDDEN, DEFAULT_FAB_HIDDEN)
        set(value) {
            prefs.edit().putBoolean(KEY_FAB_HIDDEN, value).apply()
        }

    var fabDockLeft: Boolean
        get() = prefs.getBoolean(KEY_FAB_DOCK_LEFT, DEFAULT_FAB_DOCK_LEFT)
        set(value) {
            prefs.edit().putBoolean(KEY_FAB_DOCK_LEFT, value).apply()
        }

    var fabYRatio: Float
        get() = prefs.getFloat(KEY_FAB_Y_RATIO, DEFAULT_FAB_Y_RATIO)
            .coerceIn(MIN_FAB_Y_RATIO, MAX_FAB_Y_RATIO)
        set(value) {
            prefs.edit()
                .putFloat(KEY_FAB_Y_RATIO, value.coerceIn(MIN_FAB_Y_RATIO, MAX_FAB_Y_RATIO))
                .apply()
        }

    var fabAutoEdgeDock: Boolean
        get() = prefs.getBoolean(KEY_FAB_AUTO_EDGE_DOCK, DEFAULT_FAB_AUTO_EDGE_DOCK)
        set(value) {
            prefs.edit().putBoolean(KEY_FAB_AUTO_EDGE_DOCK, value).apply()
        }

    var fabFreeXRatio: Float
        get() = prefs.getFloat(KEY_FAB_FREE_X_RATIO, DEFAULT_FAB_FREE_X_RATIO)
        set(value) {
            prefs.edit().putFloat(KEY_FAB_FREE_X_RATIO, value).apply()
        }

    var lastUrl: String
        get() = prefs.getString(KEY_LAST_URL, DEFAULT_URL) ?: DEFAULT_URL
        set(value) {
            prefs.edit().putString(KEY_LAST_URL, value).apply()
        }

    var themeId: String
        get() = prefs.getString(KEY_THEME_ID, AppThemeManager.THEME_STARLIGHT)
            ?: AppThemeManager.THEME_STARLIGHT
        set(value) {
            prefs.edit().putString(KEY_THEME_ID, value).apply()
        }

    var fontScaleMode: String
        get() = prefs.getString(KEY_FONT_SCALE_MODE, AppThemeManager.FONT_STANDARD)
            ?: AppThemeManager.FONT_STANDARD
        set(value) {
            prefs.edit().putString(KEY_FONT_SCALE_MODE, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "aistudio_client_prefs"

        const val DEFAULT_URL = "https://aistudio.google.com"

        private const val KEY_KEEP_ALIVE_ENABLED = "keep_alive_enabled"
        private const val KEY_DESKTOP_MODE = "desktop_mode"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_FAB_HIDDEN = "fab_hidden"
        private const val KEY_FAB_DOCK_LEFT = "fab_dock_left"
        private const val KEY_FAB_Y_RATIO = "fab_y_ratio"
        private const val KEY_FAB_AUTO_EDGE_DOCK = "fab_auto_edge_dock"
        private const val KEY_FAB_FREE_X_RATIO = "fab_free_x_ratio"
        private const val KEY_LAST_URL = "last_url"
        private const val KEY_THEME_ID = "theme_id"
        private const val KEY_FONT_SCALE_MODE = "font_scale_mode"

        private const val DEFAULT_KEEP_ALIVE_ENABLED = true
        private const val DEFAULT_DESKTOP_MODE = false
        private const val DEFAULT_KEEP_SCREEN_ON = false
        private const val DEFAULT_FAB_HIDDEN = false
        private const val DEFAULT_FAB_DOCK_LEFT = false
        private const val DEFAULT_FAB_Y_RATIO = 0.52f
        private const val DEFAULT_FAB_AUTO_EDGE_DOCK = true
        private const val DEFAULT_FAB_FREE_X_RATIO = -1f

        private const val MIN_FAB_Y_RATIO = 0.08f
        private const val MAX_FAB_Y_RATIO = 0.88f
    }
}
