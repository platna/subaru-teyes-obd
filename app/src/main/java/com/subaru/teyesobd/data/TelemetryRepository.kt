package com.subaru.teyesobd.data

import com.subaru.teyesobd.model.DemoScenario
import com.subaru.teyesobd.model.DtcCode
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Общее хранилище состояния между ForegroundService (оверлей + USB опрос) и MainActivity.
 */
object TelemetryRepository {

    private val _snapshot = MutableStateFlow(TelemetrySnapshot())
    val snapshot: StateFlow<TelemetrySnapshot> = _snapshot.asStateFlow()

    private val _overlayVisible = MutableStateFlow(false)
    val overlayVisible: StateFlow<Boolean> = _overlayVisible.asStateFlow()

    private val _demoScenario = MutableStateFlow(DemoScenario.HIGHWAY)
    val demoScenario: StateFlow<DemoScenario> = _demoScenario.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _dtcs = MutableStateFlow<List<DtcCode>>(emptyList())
    val dtcs: StateFlow<List<DtcCode>> = _dtcs.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun updateSnapshot(newSnapshot: TelemetrySnapshot) {
        _snapshot.value = newSnapshot
    }

    fun setOverlayVisible(visible: Boolean) {
        _overlayVisible.value = visible
    }

    fun setDemoScenario(scenario: DemoScenario) {
        _demoScenario.value = scenario
    }

    fun setDtcs(codes: List<DtcCode>) {
        _dtcs.value = codes
    }

    fun appendLog(message: String) {
        val stamp = timeFormat.format(Date())
        val current = _logs.value.toMutableList()
        current.add("[$stamp] $message")
        if (current.size > 120) {
            current.removeAt(0)
        }
        _logs.value = current
    }
}
