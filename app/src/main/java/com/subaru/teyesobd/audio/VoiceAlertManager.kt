package com.subaru.teyesobd.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Голосовые предупреждения на русском языке через системный Android TTS
 * с аккуратным приглушением музыки (audio ducking) на Teyes SPRO Plus.
 */
class VoiceAlertManager(
    context: Context,
    private val scope: CoroutineScope,
    private val onLog: (String) -> Unit
) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    private var lastCoolantAlertMs = 0L
    private var lastCvtAlertMs = 0L
    private var lastVoltageAlertMs = 0L
    private var lastBeepMs = 0L

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .build()

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val ru = Locale("ru", "RU")
                val langResult = tts?.setLanguage(ru)
                ttsReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                    langResult != TextToSpeech.LANG_NOT_SUPPORTED
                if (ttsReady) {
                    tts?.setSpeechRate(1.0f)
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            abandonFocus()
                        }

                        @Deprecated("Deprecated in API 21")
                        override fun onError(utteranceId: String?) {
                            abandonFocus()
                        }
                    })
                    onLog("Голосовой движок (TTS ru-RU) готов.")
                } else {
                    onLog("TTS: русский языковой пакет не установлен — будет звуковой сигнал.")
                }
            } else {
                ttsReady = false
                onLog("TTS недоступен (код $status) — будет звуковой сигнал.")
            }
        }
    }

    fun evaluate(snap: TelemetrySnapshot, prefs: AppPreferences) {
        val now = System.currentTimeMillis()
        val coolant = snap.coolantTempC
        val cvt = snap.cvtTempC
        val volt = snap.voltageV
        val rpm = snap.rpm ?: 0

        val coolantHot = coolant != null && coolant >= prefs.coolantWarnC
        val cvtHot = cvt != null && cvt >= prefs.cvtWarnC
        val lowVolt = volt != null && volt < 12.2f && rpm > 400
        val highVolt = volt != null && volt > 14.9f

        if (!coolantHot && !cvtHot && !lowVolt && !highVolt) return

        // 1. Голосовые предупреждения (с независимыми паузами)
        if (prefs.voiceAlertEnabled && ttsReady) {
            when {
                coolantHot && (now - lastCoolantAlertMs >= 25_000L) -> {
                    lastCoolantAlertMs = now
                    speak("Внимание! Температура двигателя $coolant градусов. Возможен перегрев.")
                    return
                }

                cvtHot && (now - lastCvtAlertMs >= 25_000L) -> {
                    lastCvtAlertMs = now
                    speak("Внимание! Вариатор нагрелся до $cvt градусов. Снизьте нагрузку.")
                    return
                }

                highVolt && (now - lastVoltageAlertMs >= 45_000L) -> {
                    lastVoltageAlertMs = now
                    speak("Внимание! Перезаряд аккумулятора, проверьте генератор.")
                    return
                }

                lowVolt && (now - lastVoltageAlertMs >= 45_000L) -> {
                    lastVoltageAlertMs = now
                    speak("Внимание! Низкое напряжение бортсети, проверьте генератор.")
                    return
                }
            }
        }

        // 2. Резервный звуковой сигнал (если голос выключен или TTS недоступен)
        if (prefs.soundAlertEnabled && (coolantHot || cvtHot) && (now - lastBeepMs >= 15_000L)) {
            lastBeepMs = now
            playWarningBeep()
        }
    }

    fun speakTest() {
        if (ttsReady) {
            speak("Субару Аутбек. Проверка голосовых предупреждений. Система работает в штатном режиме.")
        } else {
            onLog("TTS не готов — проигрываю звуковой сигнал.")
            playWarningBeep()
        }
    }

    fun speak(phrase: String) {
        if (!ttsReady) return
        try {
            audioManager.requestAudioFocus(focusRequest)
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            tts?.speak(phrase, TextToSpeech.QUEUE_FLUSH, params, UUID.randomUUID().toString())
        } catch (e: Exception) {
            onLog("Ошибка TTS: ${e.message}")
            abandonFocus()
        }
    }

    private fun abandonFocus() {
        try {
            audioManager.abandonAudioFocusRequest(focusRequest)
        } catch (_: Exception) {
        }
    }

    private fun playWarningBeep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 85)
            tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 450)
            scope.launch {
                delay(600L)
                tone.release()
            }
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        abandonFocus()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
    }
}
