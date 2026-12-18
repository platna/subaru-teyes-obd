package com.subaru.teyesobd.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.subaru.teyesobd.R
import com.subaru.teyesobd.audio.VoiceAlertManager
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.data.TelemetryRepository
import com.subaru.teyesobd.model.ConnectionMode
import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DemoScenario
import com.subaru.teyesobd.model.TelemetrySnapshot
import com.subaru.teyesobd.obd.BleObdTransport
import com.subaru.teyesobd.obd.BluetoothClassicObdTransport
import com.subaru.teyesobd.obd.DemoTelemetryGenerator
import com.subaru.teyesobd.obd.ObdTransport
import com.subaru.teyesobd.obd.SubaruObdSession
import com.subaru.teyesobd.obd.UsbObdClient
import com.subaru.teyesobd.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class TelemetryOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefs: AppPreferences
    private lateinit var windowManager: WindowManager
    private lateinit var voiceAlertManager: VoiceAlertManager
    private lateinit var obdSession: SubaruObdSession
    private val demoGenerator = DemoTelemetryGenerator()

    private var pollingJob: Job? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbObdClient.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    TelemetryRepository.appendLog(
                        if (granted) "Разрешение USB получено." else "Пользователь отклонил доступ к USB."
                    )
                    if (granted && prefs.connectionMode == ConnectionMode.USB) {
                        restartPollingLoop()
                    }
                }

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    TelemetryRepository.appendLog("Подключено USB-устройство.")
                    if (prefs.connectionMode == ConnectionMode.USB) {
                        restartPollingLoop()
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    TelemetryRepository.appendLog("USB-устройство отключено.")
                    if (prefs.connectionMode == ConnectionMode.USB) {
                        obdSession.disconnect()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        voiceAlertManager = VoiceAlertManager(this, serviceScope) { msg ->
            TelemetryRepository.appendLog(msg)
        }
        obdSession = SubaruObdSession(
            cvtOffsetProvider = { prefs.cvtOffsetC },
            onLog = { msg -> TelemetryRepository.appendLog(msg) }
        )

        createNotificationChannel()
        startForegroundCompat()

        val filter = IntentFilter().apply {
            addAction(UsbObdClient.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        TelemetryRepository.appendLog("Сервис Subaru OBD v1.1 запущен (${prefs.connectionMode.titleRu}).")
        restartPollingLoop()

        if (prefs.overlayEnabled && Settings.canDrawOverlays(this)) {
            showOverlay()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW_OVERLAY -> {
                prefs.overlayEnabled = true
                if (Settings.canDrawOverlays(this)) {
                    showOverlay()
                }
            }

            ACTION_HIDE_OVERLAY -> {
                prefs.overlayEnabled = false
                hideOverlay()
            }

            ACTION_TOGGLE_OVERLAY -> {
                if (overlayView != null) {
                    prefs.overlayEnabled = false
                    hideOverlay()
                } else if (Settings.canDrawOverlays(this)) {
                    prefs.overlayEnabled = true
                    showOverlay()
                }
            }

            ACTION_SET_CONNECTION_MODE -> {
                val modeName = intent.getStringExtra(EXTRA_CONNECTION_MODE)
                val mode = ConnectionMode.entries.firstOrNull { it.name == modeName } ?: ConnectionMode.DEMO
                prefs.connectionMode = mode
                TelemetryRepository.appendLog("Режим подключения: ${mode.titleRu}")
                restartPollingLoop()
            }

            ACTION_RECONNECT -> {
                TelemetryRepository.appendLog("Переподключение (${prefs.connectionMode.titleRu})...")
                restartPollingLoop()
            }

            ACTION_SET_DEMO_SCENARIO -> {
                val name = intent.getStringExtra(EXTRA_SCENARIO_NAME)
                val scenario = DemoScenario.entries.firstOrNull { it.name == name } ?: DemoScenario.HIGHWAY
                demoGenerator.scenario = scenario
                TelemetryRepository.setDemoScenario(scenario)
                TelemetryRepository.appendLog("Демо-сценарий: ${scenario.titleRu}")
            }

            ACTION_RESET_MIN_MAX -> {
                demoGenerator.resetTripStats()
                obdSession.resetTripStats()
                TelemetryRepository.appendLog("Статистика мин/макс сброшена.")
            }

            ACTION_SCAN_DTC -> scanDtcCodes()
            ACTION_CLEAR_DTC -> clearDtcCodes()
            ACTION_TEST_VOICE -> {
                val gender = intent.getStringExtra(EXTRA_VOICE_GENDER) ?: prefs.voiceGender
                voiceAlertManager.speakTest(gender)
            }

            ACTION_REFRESH_SETTINGS -> {
                applyOverlaySize()
                updateOverlayUi(TelemetryRepository.snapshot.value)
            }
        }
        return START_STICKY
    }

    private fun createTransportForMode(mode: ConnectionMode): ObdTransport? {
        return when (mode) {
            ConnectionMode.DEMO -> null
            ConnectionMode.USB -> UsbObdClient(this) { TelemetryRepository.appendLog(it) }
            ConnectionMode.BLUETOOTH_CLASSIC -> BluetoothClassicObdTransport(
                context = this,
                targetAddressProvider = { prefs.btDeviceAddress },
                onLog = { TelemetryRepository.appendLog(it) }
            )

            ConnectionMode.BLUETOOTH_BLE -> BleObdTransport(
                context = this,
                targetAddressProvider = { prefs.btDeviceAddress },
                onLog = { TelemetryRepository.appendLog(it) }
            )
        }
    }

    private fun restartPollingLoop() {
        pollingJob?.cancel()
        obdSession.disconnect()

        val mode = prefs.connectionMode
        pollingJob = serviceScope.launch(Dispatchers.IO) {
            if (mode == ConnectionMode.DEMO) {
                while (isActive) {
                    val snap = demoGenerator.nextSnapshot()
                    TelemetryRepository.updateSnapshot(snap)
                    withContext(Dispatchers.Main) {
                        updateOverlayUi(snap)
                        voiceAlertManager.evaluate(snap, prefs)
                    }
                    delay(700L)
                }
            } else {
                val transport = createTransportForMode(mode) ?: return@launch
                var currentSnap = TelemetrySnapshot(
                    adapterName = prefs.btDeviceName ?: mode.titleRu,
                    connectionState = ConnectionState.CONNECTING,
                    statusMessage = "Подключение (${mode.titleRu})..."
                )
                TelemetryRepository.updateSnapshot(currentSnap)
                withContext(Dispatchers.Main) { updateOverlayUi(currentSnap) }

                while (isActive) {
                    try {
                        if (!obdSession.isConnected()) {
                            val ok = obdSession.connect(transport)
                            if (!ok) {
                                currentSnap = currentSnap.copy(
                                    connectionState = ConnectionState.DISCONNECTED,
                                    statusMessage = "Ожидание адаптера (${mode.titleRu})"
                                )
                                TelemetryRepository.updateSnapshot(currentSnap)
                                withContext(Dispatchers.Main) { updateOverlayUi(currentSnap) }
                                delay(3000L)
                                continue
                            }
                        }

                        currentSnap = obdSession.pollOnce(currentSnap)
                        TelemetryRepository.updateSnapshot(currentSnap)
                        withContext(Dispatchers.Main) {
                            updateOverlayUi(currentSnap)
                            voiceAlertManager.evaluate(currentSnap, prefs)
                        }
                        delay(350L)
                    } catch (e: Exception) {
                        TelemetryRepository.appendLog("Ошибка связи (${mode.titleRu}): ${e.message}")
                        obdSession.disconnect()
                        currentSnap = currentSnap.copy(
                            connectionState = ConnectionState.ERROR,
                            statusMessage = "Потеряна связь — переподключение..."
                        )
                        TelemetryRepository.updateSnapshot(currentSnap)
                        withContext(Dispatchers.Main) { updateOverlayUi(currentSnap) }
                        delay(2500L)
                    }
                }
            }
        }
    }

    private fun scanDtcCodes() {
        serviceScope.launch(Dispatchers.IO) {
            if (prefs.connectionMode == ConnectionMode.DEMO) {
                TelemetryRepository.setDtcs(demoGenerator.demoDtcs())
                TelemetryRepository.appendLog("Демо-сканирование DTC завершено (2 примера).")
            } else {
                if (!obdSession.isConnected()) {
                    TelemetryRepository.appendLog("Невозможно прочитать ошибки: адаптер не подключён.")
                    return@launch
                }
                val codes = obdSession.readDtcCodes()
                TelemetryRepository.setDtcs(codes)
                TelemetryRepository.appendLog("Найдено ошибок DTC: ${codes.size}")
            }
        }
    }

    private fun clearDtcCodes() {
        serviceScope.launch(Dispatchers.IO) {
            if (prefs.connectionMode == ConnectionMode.DEMO) {
                TelemetryRepository.setDtcs(emptyList())
                TelemetryRepository.appendLog("Демо-ошибки очищены.")
            } else {
                val ok = obdSession.clearDtcCodes()
                if (ok) {
                    TelemetryRepository.setDtcs(emptyList())
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        if (overlayView != null) {
            applyOverlaySize()
            updateOverlayUi(TelemetryRepository.snapshot.value)
            return
        }

        val themedContext = ContextThemeWrapper(this, R.style.Theme_SubaruTeyesOBD)
        val view = LayoutInflater.from(themedContext).inflate(R.layout.overlay_telemetry_bar, null)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.overlayX
            y = prefs.overlayY
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        prefs.overlayX = params.x
                        prefs.overlayY = params.y
                    } else {
                        val launchIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        startActivity(launchIntent)
                    }
                    true
                }

                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            overlayView = view
            overlayParams = params
            TelemetryRepository.setOverlayVisible(true)
            applyOverlaySize()
            updateOverlayUi(TelemetryRepository.snapshot.value)
        } catch (e: Exception) {
            TelemetryRepository.appendLog("Не удалось показать плашку: ${e.message}")
        }
    }

    private fun hideOverlay() {
        val view = overlayView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        overlayView = null
        overlayParams = null
        TelemetryRepository.setOverlayVisible(false)
    }

    private fun applyOverlaySize() {
        val view = overlayView ?: return
        val valueSp = when (prefs.overlaySize) {
            0 -> 16f
            2 -> 25f
            else -> 20f
        }
        val voltSp = when (prefs.overlaySize) {
            0 -> 14f
            2 -> 22f
            else -> 18f
        }
        val labelSp = when (prefs.overlaySize) {
            0 -> 9f
            2 -> 12f
            else -> 10f
        }

        view.findViewById<TextView>(R.id.tvOverlayCoolantValue).setTextSize(TypedValue.COMPLEX_UNIT_SP, valueSp)
        view.findViewById<TextView>(R.id.tvOverlayCvtValue).setTextSize(TypedValue.COMPLEX_UNIT_SP, valueSp)
        view.findViewById<TextView>(R.id.tvOverlayVoltValue).setTextSize(TypedValue.COMPLEX_UNIT_SP, voltSp)
        view.findViewById<TextView>(R.id.tvOverlayCoolantLabel).setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        view.findViewById<TextView>(R.id.tvOverlayCvtLabel).setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        view.findViewById<TextView>(R.id.tvOverlayVoltLabel).setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
    }

    private fun updateOverlayUi(snap: TelemetrySnapshot) {
        val view = overlayView ?: return
        val root = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val dot = view.findViewById<View>(R.id.viewStatusDot)
        val tvCoolant = view.findViewById<TextView>(R.id.tvOverlayCoolantValue)
        val tvCvt = view.findViewById<TextView>(R.id.tvOverlayCvtValue)
        val tvVolt = view.findViewById<TextView>(R.id.tvOverlayVoltValue)

        val coolantAlert = (snap.coolantTempC ?: -999) >= prefs.coolantWarnC
        val cvtAlert = (snap.cvtTempC ?: -999) >= prefs.cvtWarnC
        val isOverheat = coolantAlert || cvtAlert

        root.setBackgroundResource(
            if (isOverheat) R.drawable.bg_overlay_pill_alert else R.drawable.bg_overlay_pill
        )

        val dotColor = when {
            isOverheat -> ContextCompat.getColor(this, R.color.status_alert)
            snap.connectionState == ConnectionState.CONNECTED -> ContextCompat.getColor(this, R.color.status_ok)
            snap.connectionState == ConnectionState.DEMO_ACTIVE -> ContextCompat.getColor(this, R.color.status_demo)
            else -> ContextCompat.getColor(this, R.color.status_warn)
        }
        (dot.background.mutate() as? GradientDrawable)?.setColor(dotColor)

        tvCoolant.text = snap.coolantTempC?.let { "${it}°" } ?: "--°"
        tvCoolant.setTextColor(tempColor(snap.coolantTempC, coldMax = 59, warnMin = prefs.coolantWarnC - 5, alertMin = prefs.coolantWarnC))

        tvCvt.text = snap.cvtTempC?.let { "${it}°" } ?: "--°"
        tvCvt.setTextColor(tempColor(snap.cvtTempC, coldMax = 49, warnMin = prefs.cvtWarnC - 7, alertMin = prefs.cvtWarnC))

        tvVolt.text = snap.voltageV?.let { String.format(Locale.US, "%.1fV", it) } ?: "--.-V"
        tvVolt.setTextColor(voltageColor(snap.voltageV))
    }

    private fun tempColor(tempC: Int?, coldMax: Int, warnMin: Int, alertMin: Int): Int {
        if (tempC == null) return ContextCompat.getColor(this, R.color.text_muted)
        return when {
            tempC >= alertMin -> ContextCompat.getColor(this, R.color.status_alert)
            tempC >= warnMin -> ContextCompat.getColor(this, R.color.status_warn)
            tempC <= coldMax -> ContextCompat.getColor(this, R.color.status_cold)
            else -> ContextCompat.getColor(this, R.color.text_primary)
        }
    }

    private fun voltageColor(voltage: Float?): Int {
        if (voltage == null) return ContextCompat.getColor(this, R.color.text_muted)
        return when {
            voltage < 12.2f || voltage > 14.9f -> ContextCompat.getColor(this, R.color.status_alert)
            voltage < 13.3f -> ContextCompat.getColor(this, R.color.status_warn)
            else -> ContextCompat.getColor(this, R.color.accent_cyan)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat() {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gauge_notif)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
        hideOverlay()
        pollingJob?.cancel()
        obdSession.disconnect()
        voiceAlertManager.shutdown()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "subaru_obd_channel"
        private const val NOTIFICATION_ID = 253

        const val ACTION_SHOW_OVERLAY = "com.subaru.teyesobd.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.subaru.teyesobd.HIDE_OVERLAY"
        const val ACTION_TOGGLE_OVERLAY = "com.subaru.teyesobd.TOGGLE_OVERLAY"
        const val ACTION_SET_CONNECTION_MODE = "com.subaru.teyesobd.SET_CONNECTION_MODE"
        const val ACTION_RECONNECT = "com.subaru.teyesobd.RECONNECT"
        const val ACTION_SET_DEMO_SCENARIO = "com.subaru.teyesobd.SET_DEMO_SCENARIO"
        const val ACTION_RESET_MIN_MAX = "com.subaru.teyesobd.RESET_MIN_MAX"
        const val ACTION_SCAN_DTC = "com.subaru.teyesobd.SCAN_DTC"
        const val ACTION_CLEAR_DTC = "com.subaru.teyesobd.CLEAR_DTC"
        const val ACTION_TEST_VOICE = "com.subaru.teyesobd.TEST_VOICE"
        const val ACTION_REFRESH_SETTINGS = "com.subaru.teyesobd.REFRESH_SETTINGS"

        const val EXTRA_CONNECTION_MODE = "extra_connection_mode"
        const val EXTRA_SCENARIO_NAME = "extra_scenario_name"
        const val EXTRA_VOICE_GENDER = "extra_voice_gender"

        fun sendAction(context: Context, action: String? = null, configure: (Intent.() -> Unit)? = null) {
            val intent = Intent(context, TelemetryOverlayService::class.java).apply {
                if (action != null) this.action = action
                configure?.invoke(this)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
