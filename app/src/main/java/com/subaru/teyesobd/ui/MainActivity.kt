package com.subaru.teyesobd.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.subaru.teyesobd.R
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.data.TelemetryRepository
import com.subaru.teyesobd.databinding.ActivityMainBinding
import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DemoScenario
import com.subaru.teyesobd.model.TelemetrySnapshot
import com.subaru.teyesobd.service.TelemetryOverlayService
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private var suppressDemoListener = false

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)

        // Запускаем фоновый сервис телеметрии
        TelemetryOverlayService.sendAction(this)

        setupControls()
        observeState()
        handleUsbLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbLaunchIntent(intent)
    }

    private fun handleUsbLaunchIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            TelemetryRepository.appendLog("Запуск по подключению USB-адаптера.")
            if (prefs.demoMode) {
                prefs.demoMode = false
                suppressDemoListener = true
                binding.switchDemoMode.isChecked = false
                suppressDemoListener = false
                binding.layoutDemoBar.visibility = View.GONE
                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SET_DEMO_MODE) {
                    putExtra(TelemetryOverlayService.EXTRA_DEMO_ENABLED, false)
                }
            }
        }
    }

    private fun setupControls() {
        suppressDemoListener = true
        binding.switchDemoMode.isChecked = prefs.demoMode
        suppressDemoListener = false
        binding.layoutDemoBar.visibility = if (prefs.demoMode) View.VISIBLE else View.GONE

        binding.switchDemoMode.setOnCheckedChangeListener { _, isChecked ->
            if (suppressDemoListener) return@setOnCheckedChangeListener
            binding.layoutDemoBar.visibility = if (isChecked) View.VISIBLE else View.GONE
            TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_SET_DEMO_MODE) {
                putExtra(TelemetryOverlayService.EXTRA_DEMO_ENABLED, isChecked)
            }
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

        binding.btnUsbLog.setOnClickListener {
            showUsbLogDialog()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }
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
        // Header connection indicator
        binding.tvConnectionStatus.text = "${snap.statusMessage} · ${snap.adapterName}"
        val dotColor = when (snap.connectionState) {
            ConnectionState.CONNECTED -> ContextCompat.getColor(this, R.color.status_ok)
            ConnectionState.DEMO_ACTIVE -> ContextCompat.getColor(this, R.color.status_demo)
            ConnectionState.CONNECTING -> ContextCompat.getColor(this, R.color.status_warn)
            ConnectionState.ERROR -> ContextCompat.getColor(this, R.color.status_alert)
            ConnectionState.DISCONNECTED -> ContextCompat.getColor(this, R.color.text_muted)
        }
        (binding.viewHeaderStatusDot.background.mutate() as? GradientDrawable)?.setColor(dotColor)

        // Threshold labels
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
            "Активных ошибок в ECM / TCM не найдено.\n\nЕсли вы только что нажали «Ошибки», подождите секунду и откройте окно ещё раз для обновления."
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

    private fun showUsbLogDialog() {
        val logs = TelemetryRepository.logs.value
        val text = if (logs.isEmpty()) "Лог пока пуст." else logs.takeLast(40).joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle("Лог USB / OBD-II")
            .setMessage(text)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun showSettingsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        val tvCoolantLabel = dialogView.findViewById<TextView>(R.id.tvSettingCoolantLabel)
        val seekCoolant = dialogView.findViewById<SeekBar>(R.id.seekCoolantWarn)
        val tvCvtLabel = dialogView.findViewById<TextView>(R.id.tvSettingCvtLabel)
        val seekCvt = dialogView.findViewById<SeekBar>(R.id.seekCvtWarn)
        val radioSize = dialogView.findViewById<RadioGroup>(R.id.radioOverlaySize)
        val switchSound = dialogView.findViewById<MaterialSwitch>(R.id.switchSoundAlert)
        val switchAutoStart = dialogView.findViewById<MaterialSwitch>(R.id.switchAutoStart)

        // Coolant range: 90..115 (max=25)
        seekCoolant.progress = (prefs.coolantWarnC - 90).coerceIn(0, 25)
        tvCoolantLabel.text = "Порог перегрева двигателя (ОЖ): ${prefs.coolantWarnC} °C"
        seekCoolant.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvCoolantLabel.text = "Порог перегрева двигателя (ОЖ): ${90 + progress} °C"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // CVT range: 90..125 (max=35)
        seekCvt.progress = (prefs.cvtWarnC - 90).coerceIn(0, 35)
        tvCvtLabel.text = "Порог перегрева вариатора (CVT): ${prefs.cvtWarnC} °C"
        seekCvt.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvCvtLabel.text = "Порог перегрева вариатора (CVT): ${90 + progress} °C"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        when (prefs.overlaySize) {
            0 -> radioSize.check(R.id.rbSizeCompact)
            2 -> radioSize.check(R.id.rbSizeLarge)
            else -> radioSize.check(R.id.rbSizeMedium)
        }

        switchSound.isChecked = prefs.soundAlertEnabled
        switchAutoStart.isChecked = prefs.autoStartOnBoot

        MaterialAlertDialogBuilder(this)
            .setTitle("Настройки Subaru OBD")
            .setView(dialogView)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.coolantWarnC = 90 + seekCoolant.progress
                prefs.cvtWarnC = 90 + seekCvt.progress
                prefs.overlaySize = when (radioSize.checkedRadioButtonId) {
                    R.id.rbSizeCompact -> 0
                    R.id.rbSizeLarge -> 2
                    else -> 1
                }
                prefs.soundAlertEnabled = switchSound.isChecked
                prefs.autoStartOnBoot = switchAutoStart.isChecked

                TelemetryOverlayService.sendAction(this, TelemetryOverlayService.ACTION_REFRESH_SETTINGS)
                renderSnapshot(TelemetryRepository.snapshot.value)
                Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
