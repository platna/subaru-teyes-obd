package com.subaru.teyesobd.obd

import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DtcCode
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlinx.coroutines.delay

/**
 * Единая ELM327 / STN сессия поверх любого транспорта (BT Classic, BLE 4.0 или USB)
 * для Subaru Outback 2012 (EJ253 + Lineartronic TR690).
 */
class SubaruObdSession(
    private val cvtOffsetProvider: () -> Int,
    private val onLog: (String) -> Unit
) {

    private var transport: ObdTransport? = null
    private var activeCvtCandidate: SubaruObdProtocol.CvtPidCandidate? = null
    private var cvtProbeDone: Boolean = false

    private var coolantMin: Int? = null
    private var coolantMax: Int? = null
    private var cvtMin: Int? = null
    private var cvtMax: Int? = null

    fun isConnected(): Boolean = transport?.isConnected() == true

    fun resetTripStats() {
        coolantMin = null
        coolantMax = null
        cvtMin = null
        cvtMax = null
    }

    suspend fun connect(newTransport: ObdTransport): Boolean {
        disconnect()
        transport = newTransport
        if (!newTransport.connect()) {
            transport = null
            return false
        }
        return try {
            initializeElm(newTransport)
            true
        } catch (e: Exception) {
            onLog("Ошибка инициализации ELM/STN: ${e.message}")
            disconnect()
            false
        }
    }

    private suspend fun initializeElm(t: ObdTransport) {
        val reset = t.sendCommand("ATZ", timeoutMs = 2200)
        onLog("ATZ -> ${reset.replace("\r", " ").trim()}")
        delay(250)
        t.sendCommand("ATE0")
        t.sendCommand("ATL0")
        t.sendCommand("ATS0")
        t.sendCommand("ATH0")
        t.sendCommand("ATAT1")
        val sp = t.sendCommand("ATSP6") // CAN 11-bit 500 kbps (Subaru Outback 2012 BR)
        if (SubaruObdProtocol.isErrorResponse(sp)) {
            t.sendCommand("ATSP0")
        }
        cvtProbeDone = false
        activeCvtCandidate = null
        onLog("Адаптер ${t.displayName} готов (CAN 500k).")
    }

    suspend fun pollOnce(previous: TelemetrySnapshot): TelemetrySnapshot {
        val t = transport
        if (t == null || !t.isConnected()) {
            return previous.copy(
                connectionState = ConnectionState.DISCONNECTED,
                statusMessage = "Нет связи с адаптером"
            )
        }

        // 1. Блок двигателя ECM (7E0)
        t.sendCommand("ATSH7E0", timeoutMs = 500)
        val voltage = SubaruObdProtocol.parseVoltage(t.sendCommand("ATRV", timeoutMs = 500))
            ?: previous.voltageV
        val coolant = SubaruObdProtocol.parseCoolantTemp(t.sendCommand("0105", timeoutMs = 700))
            ?: previous.coolantTempC
        val rpm = SubaruObdProtocol.parseRpm(t.sendCommand("010C", timeoutMs = 700))
            ?: previous.rpm
        val speed = SubaruObdProtocol.parseSpeed(t.sendCommand("010D", timeoutMs = 600))
            ?: previous.speedKmh
        val load = SubaruObdProtocol.parseEngineLoad(t.sendCommand("0104", timeoutMs = 600))
            ?: previous.engineLoadPct
        val intake = SubaruObdProtocol.parseIntakeTemp(t.sendCommand("010F", timeoutMs = 600))
            ?: previous.intakeTempC
        val stft = SubaruObdProtocol.parseFuelTrim(t.sendCommand("0106", timeoutMs = 600), "06")
            ?: previous.stftPct
        val ltft = SubaruObdProtocol.parseFuelTrim(t.sendCommand("0107", timeoutMs = 600), "07")
            ?: previous.ltftPct
        val maf = SubaruObdProtocol.parseMaf(t.sendCommand("0110", timeoutMs = 600))
            ?: previous.mafGs

        // 2. Блок вариатора TCM (7E1) — температура CVT с текущим смещением (-50 / -40)
        val cvtTemp = readCvtTemp(t) ?: previous.cvtTempC

        if (coolant != null) {
            coolantMin = coolantMin?.let { minOf(it, coolant) } ?: coolant
            coolantMax = coolantMax?.let { maxOf(it, coolant) } ?: coolant
        }
        if (cvtTemp != null) {
            cvtMin = cvtMin?.let { minOf(it, cvtTemp) } ?: cvtTemp
            cvtMax = cvtMax?.let { maxOf(it, cvtTemp) } ?: cvtTemp
        }

        val offsetSuffix = if (cvtOffsetProvider() == 40) " (-40)" else ""

        return TelemetrySnapshot(
            coolantTempC = coolant,
            cvtTempC = cvtTemp,
            voltageV = voltage,
            rpm = rpm,
            speedKmh = speed,
            engineLoadPct = load,
            intakeTempC = intake,
            stftPct = stft,
            ltftPct = ltft,
            mafGs = maf,
            awdDutyPct = null,
            coolantMinC = coolantMin,
            coolantMaxC = coolantMax,
            cvtMinC = cvtMin,
            cvtMaxC = cvtMax,
            activeCvtPid = activeCvtCandidate?.let { "${it.label}$offsetSuffix" } ?: "Поиск TCM...",
            adapterName = t.displayName,
            connectionState = ConnectionState.CONNECTED,
            statusMessage = "Подключено",
            timestampMs = System.currentTimeMillis()
        )
    }

    private suspend fun readCvtTemp(t: ObdTransport): Int? {
        val offset = cvtOffsetProvider()
        val current = activeCvtCandidate
        if (current != null) {
            t.sendCommand("ATSH${current.header}", timeoutMs = 500)
            val resp = t.sendCommand(current.command, timeoutMs = 800)
            return SubaruObdProtocol.parseCvtTemp(resp, current, offset)
        }

        if (!cvtProbeDone) {
            for (candidate in SubaruObdProtocol.CVT_TEMP_CANDIDATES) {
                t.sendCommand("ATSH${candidate.header}", timeoutMs = 500)
                val resp = t.sendCommand(candidate.command, timeoutMs = 900)
                onLog("Тест CVT ${candidate.label} -> ${resp.replace("\r", " ").trim()}")
                val parsed = SubaruObdProtocol.parseCvtTemp(resp, candidate, offset)
                if (parsed != null) {
                    activeCvtCandidate = candidate
                    cvtProbeDone = true
                    onLog("Найден PID вариатора: ${candidate.label} = $parsed °C (смещение -$offset)")
                    return parsed
                }
            }
            cvtProbeDone = true
            onLog("TCM не ответил на стандартные Mode 22 PID — проверьте зажигание/лог.")
        }
        return null
    }

    suspend fun readDtcCodes(): List<DtcCode> {
        val t = transport ?: return emptyList()
        if (!t.isConnected()) return emptyList()
        val result = mutableListOf<DtcCode>()

        t.sendCommand("ATSH7E0", timeoutMs = 500)
        val ecmRaw = t.sendCommand("03", timeoutMs = 1500)
        onLog("DTC ECM (03) -> ${ecmRaw.replace("\r", " ").trim()}")
        result.addAll(SubaruObdProtocol.parseDtcResponse(ecmRaw, "ECM (Двигатель)"))

        t.sendCommand("ATSH7E1", timeoutMs = 500)
        val tcmRaw = t.sendCommand("03", timeoutMs = 1500)
        onLog("DTC TCM (03) -> ${tcmRaw.replace("\r", " ").trim()}")
        result.addAll(SubaruObdProtocol.parseDtcResponse(tcmRaw, "TCM (Вариатор)"))

        return result
    }

    suspend fun clearDtcCodes(): Boolean {
        val t = transport ?: return false
        if (!t.isConnected()) return false
        t.sendCommand("ATSH7DF", timeoutMs = 500)
        val resp = t.sendCommand("04", timeoutMs = 1500)
        onLog("Сброс DTC (04) -> ${resp.replace("\r", " ").trim()}")
        return !SubaruObdProtocol.isErrorResponse(resp)
    }

    fun disconnect() {
        try {
            transport?.disconnect()
        } catch (_: Exception) {
        }
        transport = null
    }
}
