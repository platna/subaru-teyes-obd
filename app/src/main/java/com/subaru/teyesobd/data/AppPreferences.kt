package com.subaru.teyesobd.data

import android.content.Context
import android.content.SharedPreferences

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var demoMode: Boolean
        get() = prefs.getBoolean(KEY_DEMO_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_DEMO_MODE, value).apply()

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START, value).apply()

    var soundAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_ALERT, true)
        set(value) = prefs.edit().putBoolean(KEY_SOUND_ALERT, value).apply()

    var coolantWarnC: Int
        get() = prefs.getInt(KEY_COOLANT_WARN, 102)
        set(value) = prefs.edit().putInt(KEY_COOLANT_WARN, value.coerceIn(90, 115)).apply()

    var cvtWarnC: Int
        get() = prefs.getInt(KEY_CVT_WARN, 105)
        set(value) = prefs.edit().putInt(KEY_CVT_WARN, value.coerceIn(90, 125)).apply()

    /** 0 = Компакт, 1 = Средний, 2 = Крупный */
    var overlaySize: Int
        get() = prefs.getInt(KEY_OVERLAY_SIZE, 1)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_SIZE, value.coerceIn(0, 2)).apply()

    var overlayX: Int
        get() = prefs.getInt(KEY_OVERLAY_X, 24)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_X, value).apply()

    var overlayY: Int
        get() = prefs.getInt(KEY_OVERLAY_Y, 16)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_Y, value).apply()

    companion object {
        private const val PREFS_NAME = "subaru_teyes_obd_prefs"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_SOUND_ALERT = "sound_alert"
        private const val KEY_COOLANT_WARN = "coolant_warn_c"
        private const val KEY_CVT_WARN = "cvt_warn_c"
        private const val KEY_OVERLAY_SIZE = "overlay_size"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
    }
}
