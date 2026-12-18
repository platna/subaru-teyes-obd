package com.subaru.teyesobd.data

import android.content.Context
import android.content.SharedPreferences
import com.subaru.teyesobd.model.ConnectionMode

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var connectionMode: ConnectionMode
        get() {
            val saved = prefs.getString(KEY_CONN_MODE, null)
            if (saved != null) {
                return ConnectionMode.entries.firstOrNull { it.name == saved } ?: ConnectionMode.DEMO
            }
            // Миграция со старой настройки demo_mode
            val legacyDemo = prefs.getBoolean(KEY_DEMO_MODE, true)
            return if (legacyDemo) ConnectionMode.DEMO else ConnectionMode.BLUETOOTH_CLASSIC
        }
        set(value) = prefs.edit().putString(KEY_CONN_MODE, value.name).apply()

    var btDeviceAddress: String?
        get() = prefs.getString(KEY_BT_ADDRESS, null)
        set(value) = prefs.edit().putString(KEY_BT_ADDRESS, value).apply()

    var btDeviceName: String?
        get() = prefs.getString(KEY_BT_NAME, null)
        set(value) = prefs.edit().putString(KEY_BT_NAME, value).apply()

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START, value).apply()

    var soundAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_ALERT, true)
        set(value) = prefs.edit().putBoolean(KEY_SOUND_ALERT, value).apply()

    var voiceAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_ALERT, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_ALERT, value).apply()

    /** "female" (женский, как в навигаторе) или "male" (мужской диктор) */
    var voiceGender: String
        get() = prefs.getString(KEY_VOICE_GENDER, VOICE_FEMALE) ?: VOICE_FEMALE
        set(value) = prefs.edit().putString(
            KEY_VOICE_GENDER,
            if (value == VOICE_MALE) VOICE_MALE else VOICE_FEMALE
        ).apply()

    var coolantWarnC: Int
        get() = prefs.getInt(KEY_COOLANT_WARN, 102)
        set(value) = prefs.edit().putInt(KEY_COOLANT_WARN, value.coerceIn(90, 115)).apply()

    var cvtWarnC: Int
        get() = prefs.getInt(KEY_CVT_WARN, 105)
        set(value) = prefs.edit().putInt(KEY_CVT_WARN, value.coerceIn(90, 125)).apply()

    /** Смещение формулы температуры вариатора: 50 (A-50, по умолчанию для Subaru) или 40 (A-40) */
    var cvtOffsetC: Int
        get() = prefs.getInt(KEY_CVT_OFFSET, 50)
        set(value) = prefs.edit().putInt(KEY_CVT_OFFSET, if (value == 40) 40 else 50).apply()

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
        private const val KEY_CONN_MODE = "connection_mode"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_BT_ADDRESS = "bt_device_address"
        private const val KEY_BT_NAME = "bt_device_name"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_SOUND_ALERT = "sound_alert"
        private const val KEY_VOICE_ALERT = "voice_alert"
        private const val KEY_VOICE_GENDER = "voice_gender"
        const val VOICE_FEMALE = "female"
        const val VOICE_MALE = "male"
        private const val KEY_COOLANT_WARN = "coolant_warn_c"
        private const val KEY_CVT_WARN = "cvt_warn_c"
        private const val KEY_CVT_OFFSET = "cvt_offset_c"
        private const val KEY_OVERLAY_SIZE = "overlay_size"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
    }
}
