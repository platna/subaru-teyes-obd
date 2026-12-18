package com.subaru.teyesobd.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.subaru.teyesobd.BuildConfig
import com.subaru.teyesobd.R
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.data.TelemetryRepository
import com.subaru.teyesobd.databinding.ActivityMainBinding
import com.subaru.teyesobd.model.ConnectionMode
import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DemoScenario
import com.subaru.teyesobd.model.TelemetrySnapshot
import com.subaru.teyesobd.service.TelemetryOverlayService
import com.subaru.teyesobd.update.OtaUpdater
import com.subaru.teyesobd.update.UpdateInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private var pendingBtAction: (() -> Unit)? = null
    private var availableUpdate: UpdateInfo? = null
    private var pendingInstallApk: File? = null

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apk = pendingInstallApk
            pendingInstallApk = null
            if (apk != null && apk.exists()) {
                if (packageManager.canRequestPackageInstalls()) {
                    OtaUpdater.launchInstaller(this, apk)
                } else {
                    Toast.makeText(
                        this,
                        "Разрешите установку обновлений для Subaru OBD, чтобы обновиться.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (Settings.canDrawOverlays(this)) {
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SHOW_OVERLAY)
            } else {
                Toast.makeText(
                    this,
                    "Без разрешения «Поверх других приложений» плашку не показать.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val allGranted = grants.values.all { it }
            if (allGranted) {
                pendingBtAction?.invoke()
            } else {
                Toast.makeText(
                    this,
                    "Нужны разрешения Bluetooth / Геолокации для поиска vLinker BM+.",
                    Toast.LENGTH_LONG
                ).show()
            }
            pendingBtAction = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)

        TelemetryOverlayService.sendAction(this)

        setupControls()
        observeState()
        handleUsbLaunchIntent(intent)
        checkUpdates(silent = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbLaunchIntent(intent)
    }

    private fun handleUsbLaunchIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            TelemetryRepository.appendLog("Запуск по подключению USB-адаптера.")
            applyConnectionMode(ConnectionMode.USB)
        }
    }

    private fun setupControls() {
        updateModeUi(prefs.connectionMode)

        binding.btnConnectionMode.setOnClickListener {
            showConnectionModeDialog()
        }

        binding.btnUpdateAvailable.setOnClickListener {
            availableUpdate?.let { showUpdateAvailableDialog(it) }
        }

        binding.btnBluetoothPicker.setOnClickListener {
            ensureBluetoothPermissions { showBluetoothPickerDialog() }
        }

        binding.btnDemoWarmup.setOnClickListener { selectDemoScenario(DemoScenario.WARMUP) }
        binding.btnDemoHighway.setOnClickListener { selectDemoScenario(DemoScenario.HIGHWAY) }
        binding.btnDemoTraffic.setOnClickListener { selectDemoScenario(DemoScenario.TRAFFIC_HOT) }
        binding.btnDemoOverheat.setOnClickListener { selectDemoScenario(DemoScenario.OVERHEAT) }

        binding.btnToggleOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                requestOverlayPermission()
            } else {
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_TOGGLE_OVERLAY)
            }
        }

        binding.btnMinimizeToOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                requestOverlayPermission()
            } else {
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SHOW_OVERLAY)
                moveTaskToBack(true)
            }
        }

        binding.btnResetMinMax.setOnClickListener {
            TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_RESET_MIN_MAX)
            Toast.makeText(this, "Мин/макс за поездку сброшены", Toast.LENGTH_SHORT).show()
        }

        binding.btnDtc.setOnClickListener {
            TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SCAN_DTC)
            binding.root.postDelayed({ showDtcDialog() }, 350)
        }

        binding.btnObdLog.setOnClickListener {
            showObdLogDialog()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun updateModeUi(mode: ConnectionMode) {
        binding.btnConnectionMode.text = "Режим: ${mode.titleRu}"
        binding.layoutDemoBar.visibility =
            if (mode == ConnectionMode.DEMO) View.VISIBLE else View.GONE
    }

    private fun applyConnectionMode(mode: ConnectionMode) {
        prefs.connectionMode = mode
        updateModeUi(mode)
        TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SET_CONNECTION_MODE) {
            putExtra(TelemetryOverlayService.EXTRA_CONNECTION_MODE, mode.name)
        }
    }

    private fun showConnectionModeDialog() {
        val modes = ConnectionMode.entries.toTypedArray()
        val labels = arrayOf(
            "Демо-симулятор (без адаптера)",
            "Bluetooth Classic (vLinker BM-Android / ELM327)",
            "BLE 4.0 (vLinker BM-IOS / Vgate iCar Pro, без спаривания)",
            "USB-кабель (vLinker FS USB / ELM327 USB)"
        )
        val currentIdx = modes.indexOf(prefs.connectionMode).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle("Выберите способ подключения")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val selected = modes[which]
                dialog.dismiss()
                if (selected == ConnectionMode.BLUETOOTH_CLASSIC || selected == ConnectionMode.BLUETOOTH_BLE) {
                    ensureBluetoothPermissions { applyConnectionMode(selected) }
                } else {
                    applyConnectionMode(selected)
                }
            }
            .setNeutralButton("Выбрать адаптер BT") { _, _ ->
                ensureBluetoothPermissions { showBluetoothPickerDialog() }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun ensureBluetoothPermissions(onGranted: () -> Unit) {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        if (needed.isEmpty()) {
            onGranted()
        } else {
            pendingBtAction = onGranted
            btPermissionLauncher.launch(needed.toTypedArray())
        }
    }

    private data class BtCandidate(
        val name: String,
        val address: String,
        val isBle: Boolean
    )

    @SuppressLint("MissingPermission")
    private fun showBluetoothPickerDialog() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null) {
            Toast.makeText(this, "Bluetooth не поддерживается на этом устройстве.", Toast.LENGTH_LONG).show()
            return
        }
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Включите Bluetooth в настройках Teyes.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }

        val candidates = linkedMapOf<String, BtCandidate>()

        // 1. Сначала добавляем уже спаренные устройства (Classic SPP)
        val bonded = try {
            adapter.bondedDevices
        } catch (_: Exception) {
            emptySet()
        }
        bonded.sortedByDescending { d ->
            val n = d.name?.uppercase() ?: ""
            n.contains("VLINKER") || n.contains("VGATE") || n.contains("OBD")
        }.forEach { dev ->
            val name = dev.name?.takeIf { it.isNotBlank() } ?: "BT устройство"
            candidates["C:${dev.address}"] = BtCandidate(name, dev.address, isBle = false)
        }

        // 2. Короткий 4-секундный BLE-скан, чтобы найти vLinker BM-IOS / Vgate BLE без спаривания
        Toast.makeText(this, "Поиск Bluetooth / BLE адаптеров (4 сек)...", Toast.LENGTH_SHORT).show()
        val scanner = adapter.bluetoothLeScanner
        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val rawName = dev.name ?: result.scanRecord?.deviceName ?: return
                if (rawName.isBlank()) return
                val upper = rawName.uppercase()
                val looksObd = upper.contains("VLINKER") || upper.contains("VGATE") ||
                    upper.contains("V-LINK") || upper.contains("OBD") || upper.contains("ELM")
                if (looksObd) {
                    candidates["B:${dev.address}"] = BtCandidate(rawName, dev.address, isBle = true)
                }
            }
        }

        lifecycleScope.launch {
            try {
                scanner?.startScan(scanCallback)
                delay(4000L)
            } catch (_: Exception) {
            } finally {
                try {
                    scanner?.stopScan(scanCallback)
                } catch (_: Exception) {
                }
            }

            if (isFinishing || isDestroyed) return@launch
            presentBtCandidatesDialog(candidates.values.toList())
        }
    }

    private fun presentBtCandidatesDialog(list: List<BtCandidate>) {
        if (list.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("OBD-адаптеры не найдены")
                .setMessage(
                    "Убедитесь, что Vgate vLinker BM+ вставлен в разъём OBD-II и зажигание включено.\n\n" +
                        "Если адаптер ещё не спарен с Teyes, нажмите «Настройки BT Android» (PIN обычно 1234 или 0000)."
                )
                .setPositiveButton("Настройки BT Android") { _, _ ->
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton("Закрыть", null)
                .show()
            return
        }

        val labels = list.map { item ->
            val tag = if (item.isBle) "[BLE 4.0]" else "[BT Classic]"
            "$tag ${item.name}\n${item.address}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("Выберите Vgate / OBD-адаптер")
            .setItems(labels) { _, which ->
                val chosen = list[which]
                prefs.btDeviceAddress = chosen.address
                prefs.btDeviceName = chosen.name
                val targetMode = if (chosen.isBle) {
                    ConnectionMode.BLUETOOTH_BLE
                } else {
                    ConnectionMode.BLUETOOTH_CLASSIC
                }
                applyConnectionMode(targetMode)
                Toast.makeText(
                    this,
                    "Подключаемся к ${chosen.name} (${targetMode.titleRu})...",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton("Настройки BT Android") { _, _ ->
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun selectDemoScenario(scenario: DemoScenario) {
        TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SET_DEMO_SCENARIO) {
            putExtra(TelemetryOverlayService.EXTRA_SCENARIO_NAME, scenario.name)
        }
    }

    private fun requestOverlayPermission() {
        Toast.makeText(this, getString(R.string.perm_overlay_hint), Toast.LENGTH_LONG).show()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(intent)
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    TelemetryRepository.snapshot.collect { snap ->
                        renderSnapshot(snap)
                    }
                }
                launch {
                    TelemetryRepository.overlayVisible.collect { visible ->
                        binding.btnToggleOverlay.text =
                            if (visible) "Плашка: ВКЛ" else "Плашка: ВЫКЛ"
                    }
                }
                launch {
                    TelemetryRepository.demoScenario.collect { scenario ->
                        highlightScenarioButton(scenario)
                    }
                }
            }
        }
    }

    private fun highlightScenarioButton(active: DemoScenario) {
        val activeColor = ContextCompat.getColor(this, R.color.accent_cyan)
        val normalColor = ContextCompat.getColor(this, R.color.stroke_subtle)
        val alertColor = ContextCompat.getColor(this, R.color.status_alert)

        binding.btnDemoWarmup.strokeColor = ColorStateList.valueOf(
            if (active == DemoScenario.WARMUP) activeColor else normalColor
        )
        binding.btnDemoHighway.strokeColor = ColorStateList.valueOf(
            if (active == DemoScenario.HIGHWAY) activeColor else normalColor
        )
        binding.btnDemoTraffic.strokeColor = ColorStateList.valueOf(
            if (active == DemoScenario.TRAFFIC_HOT) activeColor else normalColor
        )
        binding.btnDemoOverheat.strokeColor = ColorStateList.valueOf(
            if (active == DemoScenario.OVERHEAT) alertColor else normalColor
        )
    }

    private fun renderSnapshot(snap: TelemetrySnapshot) {
        binding.tvConnectionStatus.text = "${snap.statusMessage} · ${snap.adapterName}"
        val dotColor = when (snap.connectionState) {
            ConnectionState.CONNECTED -> ContextCompat.getColor(this, R.color.status_ok)
            ConnectionState.DEMO_ACTIVE -> ContextCompat.getColor(this, R.color.status_demo)
            ConnectionState.CONNECTING -> ContextCompat.getColor(this, R.color.status_warn)
            ConnectionState.ERROR -> ContextCompat.getColor(this, R.color.status_alert)
            ConnectionState.DISCONNECTED -> ContextCompat.getColor(this, R.color.text_muted)
        }
        (binding.viewHeaderStatusDot.background.mutate() as? GradientDrawable)?.setColor(dotColor)

        binding.tvCoolantThreshold.text = "Порог ${prefs.coolantWarnC}°"
        binding.tvCvtThreshold.text = "Порог ${prefs.cvtWarnC}°"

        // Card 1: Engine Coolant
        val cTemp = snap.coolantTempC
        binding.tvCoolantValue.text = cTemp?.let { "${it}°C" } ?: "--°C"
        binding.pbCoolant.progress = (cTemp ?: 0).coerceIn(0, 120)
        val cColor = tempColor(cTemp, coldMax = 59, warnMin = prefs.coolantWarnC - 5, alertMin = prefs.coolantWarnC)
        binding.tvCoolantValue.setTextColor(cColor)
        binding.pbCoolant.progressTintList = ColorStateList.valueOf(cColor)
        binding.cardCoolant.setBackgroundResource(
            when {
                cTemp != null && cTemp >= prefs.coolantWarnC -> R.drawable.bg_card_alert
                cTemp != null && cTemp >= prefs.coolantWarnC - 5 -> R.drawable.bg_card_warn
                else -> R.drawable.bg_card
            }
        )
        binding.tvCoolantState.text = when {
            cTemp == null -> "Нет данных"
            cTemp >= prefs.coolantWarnC -> "ПЕРЕГРЕВ ДВС!"
            cTemp >= prefs.coolantWarnC - 5 -> "Повышенная"
            cTemp < 60 -> "Прогрев"
            else -> "Рабочая норма"
        }
        binding.tvCoolantState.setTextColor(cColor)
        binding.tvCoolantMinMax.text = "мин ${snap.coolantMinC ?: "--"}° / макс ${snap.coolantMaxC ?: "--"}°"

        // Card 2: CVT Fluid Temp
        val cvtTemp = snap.cvtTempC
        binding.tvCvtValue.text = cvtTemp?.let { "${it}°C" } ?: "--°C"
        binding.pbCvt.progress = (cvtTemp ?: 0).coerceIn(0, 125)
        val cvtColor = tempColor(cvtTemp, coldMax = 49, warnMin = prefs.cvtWarnC - 7, alertMin = prefs.cvtWarnC)
        binding.tvCvtValue.setTextColor(cvtColor)
        binding.pbCvt.progressTintList = ColorStateList.valueOf(cvtColor)
        binding.cardCvt.setBackgroundResource(
            when {
                cvtTemp != null && cvtTemp >= prefs.cvtWarnC -> R.drawable.bg_card_alert
                cvtTemp != null && cvtTemp >= prefs.cvtWarnC - 7 -> R.drawable.bg_card_warn
                else -> R.drawable.bg_card
            }
        )
        binding.tvCvtState.text = when {
            cvtTemp == null -> "PID: ${snap.activeCvtPid}"
            cvtTemp >= prefs.cvtWarnC -> "ПЕРЕГРЕВ CVT!"
            cvtTemp >= prefs.cvtWarnC - 7 -> "Греется (${snap.activeCvtPid})"
            cvtTemp < 50 -> "Холодный (${snap.activeCvtPid})"
            else -> "Норма (${snap.activeCvtPid})"
        }
        binding.tvCvtState.setTextColor(cvtColor)
        binding.tvCvtMinMax.text = "мин ${snap.cvtMinC ?: "--"}° / макс ${snap.cvtMaxC ?: "--"}°"

        // Card 3: Battery Voltage
        val volt = snap.voltageV
        binding.tvVoltageValue.text = volt?.let { String.format(Locale.US, "%.1fV", it) } ?: "--.-V"
        binding.pbVoltage.progress = ((volt ?: 0f) * 10f).toInt().coerceIn(0, 160)
        val vColor = when {
            volt == null -> ContextCompat.getColor(this, R.color.text_muted)
            volt < 12.2f || volt > 14.9f -> ContextCompat.getColor(this, R.color.status_alert)
            volt < 13.3f -> ContextCompat.getColor(this, R.color.status_warn)
            else -> ContextCompat.getColor(this, R.color.accent_cyan)
        }
        binding.tvVoltageValue.setTextColor(vColor)
        binding.pbVoltage.progressTintList = ColorStateList.valueOf(vColor)
        binding.cardVoltage.setBackgroundResource(
            if (volt != null && (volt < 12.2f || volt > 14.9f)) R.drawable.bg_card_alert else R.drawable.bg_card
        )
        binding.tvVoltageState.text = when {
            volt == null -> "Нет данных"
            volt > 14.9f -> "Перезаряд!"
            volt < 12.2f -> "Низкий заряд!"
            volt < 13.3f -> "От АКБ / просадка"
            else -> "Генератор норма"
        }
        binding.tvVoltageState.setTextColor(vColor)
        binding.tvAdapterName.text = snap.adapterName

        // Secondary 6 metrics
        binding.tvRpmValue.text = snap.rpm?.toString() ?: "---"
        binding.tvSpeedValue.text = snap.speedKmh?.let { "$it км/ч" } ?: "-- км/ч"
        binding.tvLoadValue.text = snap.engineLoadPct?.let { "$it%" } ?: "--%"
        binding.tvIntakeValue.text = snap.intakeTempC?.let { "${it}°C" } ?: "--°C"

        val stftStr = snap.stftPct?.let { String.format(Locale.US, "%+.1f", it) } ?: "--"
        val ltftStr = snap.ltftPct?.let { String.format(Locale.US, "%+.1f", it) } ?: "--"
        binding.tvFuelTrimValue.text = "$stftStr / $ltftStr"

        if (snap.awdDutyPct != null) {
            binding.tvExtraLabel.text = "AWD (ЗАД)"
            binding.tvExtraValue.text = "${snap.awdDutyPct}%"
        } else {
            binding.tvExtraLabel.text = "MAF (г/с)"
            binding.tvExtraValue.text = snap.mafGs?.let { String.format(Locale.US, "%.1f", it) } ?: "--.-"
        }
    }

    private fun tempColor(tempC: Int?, coldMax: Int, warnMin: Int, alertMin: Int): Int {
        if (tempC == null) return ContextCompat.getColor(this, R.color.text_muted)
        return when {
            tempC >= alertMin -> ContextCompat.getColor(this, R.color.status_alert)
            tempC >= warnMin -> ContextCompat.getColor(this, R.color.status_warn)
            tempC <= coldMax -> ContextCompat.getColor(this, R.color.status_cold)
            else -> ContextCompat.getColor(this, R.color.status_ok)
        }
    }

    private fun showDtcDialog() {
        val codes = TelemetryRepository.dtcs.value
        val message = if (codes.isEmpty()) {
            "Активных ошибок в ECM / TCM не найдено.\n\nЕсли вы только что нажали «Ошибки», нажмите «Обновить» через секунду."
        } else {
            codes.joinToString("\n\n") { dtc ->
                "• ${dtc.code} [${dtc.module}]\n  ${dtc.description}"
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Диагностика ошибок (DTC)")
            .setMessage(message)
            .setPositiveButton("Закрыть", null)
            .setNeutralButton("Обновить") { _, _ ->
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SCAN_DTC)
                binding.root.postDelayed({ showDtcDialog() }, 900)
            }
            .setNegativeButton("Сбросить DTC") { _, _ ->
                confirmClearDtc()
            }
            .show()
    }

    private fun confirmClearDtc() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Сбросить ошибки ЭБУ?")
            .setMessage("Команда Mode 04 сотрёт сохранённые ошибки и потушит Check Engine. Продолжить?")
            .setPositiveButton("Сбросить") { _, _ ->
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_CLEAR_DTC)
                Toast.makeText(this, "Команда сброса отправлена", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showObdLogDialog() {
        val logs = TelemetryRepository.logs.value
        val text = if (logs.isEmpty()) "Лог пока пуст." else logs.takeLast(45).joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle("Лог OBD-II (Bluetooth / BLE / USB)")
            .setMessage(text)
            .setPositiveButton("Закрыть", null)
            .setNeutralButton("Переподключить") { _, _ ->
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_RECONNECT)
            }
            .show()
    }

    private fun showSettingsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        val tvCoolantLabel = dialogView.findViewById<TextView>(R.id.tvSettingCoolantLabel)
        val seekCoolant = dialogView.findViewById<SeekBar>(R.id.seekCoolantWarn)
        val tvCvtLabel = dialogView.findViewById<TextView>(R.id.tvSettingCvtLabel)
        val seekCvt = dialogView.findViewById<SeekBar>(R.id.seekCvtWarn)
        val radioCvtOffset = dialogView.findViewById<RadioGroup>(R.id.radioCvtOffset)
        val radioSize = dialogView.findViewById<RadioGroup>(R.id.radioOverlaySize)
        val switchVoice = dialogView.findViewById<MaterialSwitch>(R.id.switchVoiceAlert)
        val radioVoiceGender = dialogView.findViewById<RadioGroup>(R.id.radioVoiceGender)
        val btnTestVoice = dialogView.findViewById<MaterialButton>(R.id.btnTestVoice)
        val switchSound = dialogView.findViewById<MaterialSwitch>(R.id.switchSoundAlert)
        val switchAutoStart = dialogView.findViewById<MaterialSwitch>(R.id.switchAutoStart)
        val tvAppVersion = dialogView.findViewById<TextView>(R.id.tvAppVersion)
        val btnCheckUpdates = dialogView.findViewById<MaterialButton>(R.id.btnCheckUpdates)

        tvAppVersion.text = "Версия: v${BuildConfig.VERSION_NAME} (сборка ${BuildConfig.VERSION_CODE})"

        seekCoolant.progress = (prefs.coolantWarnC - 90).coerceIn(0, 25)
        tvCoolantLabel.text = "Порог перегрева двигателя (ОЖ): ${prefs.coolantWarnC} °C"
        seekCoolant.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvCoolantLabel.text = "Порог перегрева двигателя (ОЖ): ${90 + progress} °C"
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekCvt.progress = (prefs.cvtWarnC - 90).coerceIn(0, 35)
        tvCvtLabel.text = "Порог перегрева вариатора (CVT): ${prefs.cvtWarnC} °C"
        seekCvt.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvCvtLabel.text = "Порог перегрева вариатора (CVT): ${90 + progress} °C"
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        radioCvtOffset.check(if (prefs.cvtOffsetC == 40) R.id.rbCvtOffset40 else R.id.rbCvtOffset50)

        when (prefs.overlaySize) {
            0 -> radioSize.check(R.id.rbSizeCompact)
            2 -> radioSize.check(R.id.rbSizeLarge)
            else -> radioSize.check(R.id.rbSizeMedium)
        }

        switchVoice.isChecked = prefs.voiceAlertEnabled
        radioVoiceGender.check(
            if (prefs.voiceGender == AppPreferences.VOICE_MALE) R.id.rbVoiceMale else R.id.rbVoiceFemale
        )
        switchSound.isChecked = prefs.soundAlertEnabled
        switchAutoStart.isChecked = prefs.autoStartOnBoot

        btnTestVoice.setOnClickListener {
            val selectedGender = if (radioVoiceGender.checkedRadioButtonId == R.id.rbVoiceMale) {
                AppPreferences.VOICE_MALE
            } else {
                AppPreferences.VOICE_FEMALE
            }
            TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_TEST_VOICE) {
                putExtra(TelemetryOverlayService.EXTRA_VOICE_GENDER, selectedGender)
            }
        }

        val settingsDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Настройки Subaru OBD v${BuildConfig.VERSION_NAME}")
            .setView(dialogView)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.coolantWarnC = 90 + seekCoolant.progress
                prefs.cvtWarnC = 90 + seekCvt.progress
                prefs.cvtOffsetC = if (radioCvtOffset.checkedRadioButtonId == R.id.rbCvtOffset40) 40 else 50
                prefs.overlaySize = when (radioSize.checkedRadioButtonId) {
                    R.id.rbSizeCompact -> 0
                    R.id.rbSizeLarge -> 2
                    else -> 1
                }
                prefs.voiceAlertEnabled = switchVoice.isChecked
                prefs.voiceGender = if (radioVoiceGender.checkedRadioButtonId == R.id.rbVoiceMale) {
                    AppPreferences.VOICE_MALE
                } else {
                    AppPreferences.VOICE_FEMALE
                }
                prefs.soundAlertEnabled = switchSound.isChecked
                prefs.autoStartOnBoot = switchAutoStart.isChecked

                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_REFRESH_SETTINGS)
                renderSnapshot(TelemetryRepository.snapshot.value)
                Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .create()

        btnCheckUpdates.setOnClickListener {
            settingsDialog.dismiss()
            checkUpdates(silent = false)
        }

        settingsDialog.show()
    }

    private fun checkUpdates(silent: Boolean) {
        if (!silent) {
            Toast.makeText(this, "Проверка обновлений...", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch {
            val result = OtaUpdater.checkForUpdate()
            if (isFinishing || isDestroyed) return@launch

            result.onSuccess { info ->
                if (info != null) {
                    availableUpdate = info
                    binding.btnUpdateAvailable.text = "Обновить v${info.versionName}"
                    binding.btnUpdateAvailable.visibility = View.VISIBLE
                    TelemetryRepository.appendLog("Доступно OTA-обновление: v${info.versionName}")
                    if (!silent) {
                        showUpdateAvailableDialog(info)
                    }
                } else {
                    availableUpdate = null
                    binding.btnUpdateAvailable.visibility = View.GONE
                    if (!silent) {
                        Toast.makeText(
                            this@MainActivity,
                            "Установлена самая свежая версия (v${BuildConfig.VERSION_NAME})",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }.onFailure { err ->
                if (!silent) {
                    Toast.makeText(
                        this@MainActivity,
                        "Не удалось проверить обновления: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(info: UpdateInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Доступно обновление v${info.versionName}")
            .setMessage(
                "Текущая версия: v${BuildConfig.VERSION_NAME}\n" +
                    "Новая версия: v${info.versionName}\n\n" +
                    "Что нового:\n${info.changelog}"
            )
            .setPositiveButton("Скачать и установить") { _, _ ->
                startOtaDownloadAndInstall(info)
            }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun startOtaDownloadAndInstall(info: UpdateInfo) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (22 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val tvProgress = TextView(this).apply {
            text = "Подключение к серверу..."
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            textSize = 14f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
        }
        container.addView(tvProgress)
        container.addView(progressBar)

        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Загрузка v${info.versionName}")
            .setView(container)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val downloadResult = OtaUpdater.downloadApk(this@MainActivity, info.apkUrl) { pct, done, total ->
                if (pct >= 0 && total > 0) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = pct
                    val doneMb = done / (1024f * 1024f)
                    val totalMb = total / (1024f * 1024f)
                    tvProgress.text = String.format(
                        Locale.US,
                        "Скачано: %d%% (%.1f / %.1f МБ)",
                        pct,
                        doneMb,
                        totalMb
                    )
                } else {
                    tvProgress.text = String.format(
                        Locale.US,
                        "Скачано: %.1f МБ...",
                        done / (1024f * 1024f)
                    )
                }
            }

            if (isFinishing || isDestroyed) return@launch
            progressDialog.dismiss()

            downloadResult.onSuccess { apkFile ->
                installDownloadedApk(apkFile)
            }.onFailure { err ->
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Ошибка загрузки")
                    .setMessage("Не удалось скачать обновление: ${err.message}\nПроверьте мобильный интернет (SIM).")
                    .setPositiveButton("Повторить") { _, _ -> startOtaDownloadAndInstall(info) }
                    .setNegativeButton("Закрыть", null)
                    .show()
            }
        }
    }

    private fun installDownloadedApk(apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            Toast.makeText(
                this,
                "Разрешите «Установка неизвестных приложений» для Subaru OBD, затем вернитесь назад.",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            installPermissionLauncher.launch(intent)
            return
        }
        OtaUpdater.launchInstaller(this, apkFile)
    }
}
