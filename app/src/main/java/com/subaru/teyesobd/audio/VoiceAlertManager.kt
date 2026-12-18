package com.subaru.teyesobd.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import androidx.annotation.RawRes
import com.subaru.teyesobd.R
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Студийные нейросетевые голосовые предупреждения на русском языке (женский и мужской голос),
 * встроенные в APK (100% офлайн, звучат одинаково качественно на телефоне и Teyes SPRO Plus).
 *
 * Гарантирует отсутствие наложений и заиканий:
 * - пока играет одна фраза, вторая её не прерывает;
 * - при одновременном перегреве ДВС и CVT проигрывается единая цельная фраза;
 * - на время озвучки музыка аккуратно приглушается (audio ducking).
 */
class VoiceAlertManager(
    context: Context,
    private val scope: CoroutineScope,
    private val onLog: (String) -> Unit
) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var playingActive: Boolean = false

    private var lastOverheatAlertMs = 0L
    private var lastVoltageAlertMs = 0L
    private var lastAnyAlertMs = 0L
    private var lastBeepMs = 0L

    private val speechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(speechAttributes)
        .build()

    fun evaluate(snap: TelemetrySnapshot, prefs: AppPreferences) {
        val coolant = snap.coolantTempC
        val cvt = snap.cvtTempC
        val volt = snap.voltageV
        val rpm = snap.rpm ?: 0

        val coolantHot = coolant != null && coolant >= prefs.coolantWarnC
        val cvtHot = cvt != null && cvt >= prefs.cvtWarnC
        val lowVolt = volt != null && volt < 12.2f && rpm > 400
        val highVolt = volt != null && volt > 14.9f

        if (!coolantHot && !cvtHot && !lowVolt && !highVolt) return

        val now = System.currentTimeMillis()
        // Никогда не прерываем уже звучащую фразу и держим минимум 8 сек между любыми алертами
        if (playingActive || (now - lastAnyAlertMs < 8_000L)) return

        val isMale = prefs.voiceGender == AppPreferences.VOICE_MALE

        if (prefs.voiceAlertEnabled) {
            when {
                coolantHot && cvtHot && (now - lastOverheatAlertMs >= 25_000L) -> {
                    lastOverheatAlertMs = now
                    lastAnyAlertMs = now
                    playRawClip(if (isMale) R.raw.voice_m_both else R.raw.voice_f_both)
                    return
                }

                coolantHot && (now - lastOverheatAlertMs >= 25_000L) -> {
                    lastOverheatAlertMs = now
                    lastAnyAlertMs = now
                    playRawClip(if (isMale) R.raw.voice_m_coolant else R.raw.voice_f_coolant)
                    return
                }

                cvtHot && (now - lastOverheatAlertMs >= 25_000L) -> {
                    lastOverheatAlertMs = now
                    lastAnyAlertMs = now
                    playRawClip(if (isMale) R.raw.voice_m_cvt else R.raw.voice_f_cvt)
                    return
                }

                highVolt && (now - lastVoltageAlertMs >= 45_000L) -> {
                    lastVoltageAlertMs = now
                    lastAnyAlertMs = now
                    playRawClip(if (isMale) R.raw.voice_m_high_volt else R.raw.voice_f_high_volt)
                    return
                }

                lowVolt && (now - lastVoltageAlertMs >= 45_000L) -> {
                    lastVoltageAlertMs = now
                    lastAnyAlertMs = now
                    playRawClip(if (isMale) R.raw.voice_m_low_volt else R.raw.voice_f_low_volt)
                    return
                }
            }
        }

        // Резервный звуковой сигнал, если голос выключен в настройках
        if (!prefs.voiceAlertEnabled && prefs.soundAlertEnabled &&
            (coolantHot || cvtHot) && (now - lastBeepMs >= 15_000L)
        ) {
            lastBeepMs = now
            lastAnyAlertMs = now
            playWarningBeep()
        }
    }

    fun speakTest(gender: String) {
        val isMale = gender == AppPreferences.VOICE_MALE
        stopCurrentPlayback()
        playRawClip(if (isMale) R.raw.voice_m_test else R.raw.voice_f_test)
    }

    private fun playRawClip(@RawRes resId: Int) {
        try {
            stopCurrentPlayback()
            val afd = appContext.resources.openRawResourceFd(resId) ?: return
            audioManager.requestAudioFocus(focusRequest)

            val player = MediaPlayer().apply {
                setAudioAttributes(speechAttributes)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setOnCompletionListener { mp ->
                    playingActive = false
                    releasePlayer(mp)
                    abandonFocus()
                }
                setOnErrorListener { mp, _, _ ->
                    playingActive = false
                    releasePlayer(mp)
                    abandonFocus()
                    true
                }
                prepare()
                playingActive = true
                start()
            }
            mediaPlayer = player
        } catch (e: Exception) {
            playingActive = false
            abandonFocus()
            onLog("Ошибка воспроизведения голоса: ${e.message}")
            playWarningBeep()
        }
    }

    private fun stopCurrentPlayback() {
        val current = mediaPlayer
        mediaPlayer = null
        playingActive = false
        if (current != null) {
            releasePlayer(current)
            abandonFocus()
        }
    }

    private fun releasePlayer(mp: MediaPlayer) {
        try {
            if (mp.isPlaying) mp.stop()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
        if (mediaPlayer === mp) {
            mediaPlayer = null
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
        stopCurrentPlayback()
    }
}
