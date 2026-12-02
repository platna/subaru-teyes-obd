package com.subaru.teyesobd.obd

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DtcCode
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlinx.coroutines.delay
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Прямой USB-драйвер для проводных OBD-II адаптеров (Vgate vLinker FS USB / FTDI / ELM327 CH340).
 * Работает напрямую через Android USB Host API — идеально для Teyes SPRO Plus.
 */
class UsbObdClient(
    private val context: Context,
    private val onLog: (String) -> Unit
) {

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var serialPort: UsbSerialPort? = null
    private var connectedAdapterName: String = "USB OBD-II"
    private var activeCvtCandidate: SubaruObdProtocol.CvtPidCandidate? = null
    private var cvtProbeDone: Boolean = false

    private var coolantMin: Int? = null
    private var coolantMax: Int? = null
    private var cvtMin: Int? = null
    private var cvtMax: Int? = null

    fun isConnected(): Boolean = serialPort?.isOpen == true

    fun resetTripStats() {
        coolantMin = null
        coolantMax = null
        cvtMin = null
        cvtMax = null
    }

    fun findAvailableDriver(): UsbSerialDriver? {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        return drivers.firstOrNull()
    }

    fun requestPermissionIfNeeded(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        onLog("Запрос разрешения USB для ${device.productName ?: device.deviceName}...")
        usbManager.requestPermission(device, intent)
        return false
    }

    suspend fun connect(): Boolean {
        disconnect()
        val driver = findAvailableDriver()
        if (driver == null) {
            onLog("USB OBD-адаптер не найден. Подключите vLinker FS USB или ELM327 USB.")
            return false
        }

        val device = driver.device
        if (!requestPermissionIfNeeded(device)) {
            return false
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            onLog("Не удалось открыть USB-устройство (${device.deviceName}).")
            return false
        }

        val port = driver.ports.firstOrNull() ?: run {
            connection.close()
            return false
        }

        connectedAdapterName = device.productName?.takeIf { it.isNotBlank() }
            ?: "USB OBD (${String.format("%04X:%04X", device.vendorId, device.productId)})"

        // Vgate vLinker FS USB работает на 115200, классический ELM327 v1.5 — на 38400
        val baudRates = listOf(115200, 38400, 9600)
        for (baud in baudRates) {
            try {
                port.open(connection)
                port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                try {
                    port.setDTR(true)
                    port.setRTS(true)
                } catch (_: UnsupportedOperationException) {
                }
                serialPort = port

                onLog("Пробуем $connectedAdapterName @ $baud бод...")
                val ati = sendCommand("ATI", timeoutMs = 1200)
                if (ati.contains("ELM", ignoreCase = true) ||
                    ati.contains("STN", ignoreCase = true) ||
                    ati.contains("vLinker", ignoreCase = true)
                ) {
                    onLog("Ответ адаптера ($baud): ${ati.replace("\r", " ").trim()}")
                    initializeElm()
                    return true
                }
                port.close()
                serialPort = null
            } catch (e: Exception) {
                onLog("Ошибка на $baud бод: ${e.message}")
                try {
                    port.close()
                } catch (_: Exception) {
                }
                serialPort = null
            }
        }

        onLog("Адаптер не ответил на команду ATI. Проверьте кабель и зажигание.")
        return false
    }

    private suspend fun initializeElm() {
        sendCommand("ATZ", timeoutMs = 2000)
        delay(200)
        sendCommand("ATE0")   // выключить эхо
        sendCommand("ATL0")   // выключить переводы строк
        sendCommand("ATS0")   // убрать пробелы (быстрее парсинг)
        sendCommand("ATH0")   // убрать заголовки в ответе
        sendCommand("ATAT1")  // адаптивный таймаут
        val sp = sendCommand("ATSP6") // ISO 15765-4 CAN 11-bit 500kbps (Subaru Outback 2012)
        if (SubaruObdProtocol.isErrorResponse(sp)) {
            sendCommand("ATSP0")
        }
        cvtProbeDone = false
        activeCvtCandidate = null
        onLog("Инициализация ELM/STN завершена (CAN 500k).")
    }

    suspend fun pollOnce(previous: TelemetrySnapshot): TelemetrySnapshot {
        if (!isConnected()) {
            return previous.copy(
                connectionState = ConnectionState.DISCONNECTED,
                statusMessage = "Нет связи по USB"
            )
        }

        // 1. Блок двигателя ECM (7E0)
        sendCommand("ATSH7E0", timeoutMs = 500)
        val voltage = SubaruObdProtocol.parseVoltage(sendCommand("ATRV", timeoutMs = 500))
            ?: previous.voltageV
        val coolant = SubaruObdProtocol.parseCoolantTemp(sendCommand("0105", timeoutMs = 700))
            ?: previous.coolantTempC
        val rpm = SubaruObdProtocol.parseRpm(sendCommand("010C", timeoutMs = 700))
            ?: previous.rpm
        val speed = SubaruObdProtocol.parseSpeed(sendCommand("010D", timeoutMs = 600))
            ?: previous.speedKmh
        val load = SubaruObdProtocol.parseEngineLoad(sendCommand("0104", timeoutMs = 600))
            ?: previous.engineLoadPct
        val intake = SubaruObdProtocol.parseIntakeTemp(sendCommand("010F", timeoutMs = 600))
            ?: previous.intakeTempC
        val stft = SubaruObdProtocol.parseFuelTrim(sendCommand("0106", timeoutMs = 600), "06")
            ?: previous.stftPct
        val ltft = SubaruObdProtocol.parseFuelTrim(sendCommand("0107", timeoutMs = 600), "07")
            ?: previous.ltftPct
        val maf = SubaruObdProtocol.parseMaf(sendCommand("0110", timeoutMs = 600))
            ?: previous.mafGs

        // 2. Блок вариатора TCM (7E1) — автопоиск и чтение температуры CVT
        val cvtTemp = readCvtTemp() ?: previous.cvtTempC

        if (coolant != null) {
            coolantMin = coolantMin?.let { minOf(it, coolant) } ?: coolant
            coolantMax = coolantMax?.let { maxOf(it, coolant) } ?: coolant
        }
        if (cvtTemp != null) {
            cvtMin = cvtMin?.let { minOf(it, cvtTemp) } ?: cvtTemp
            cvtMax = cvtMax?.let { maxOf(it, cvtTemp) } ?: cvtTemp
        }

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
            activeCvtPid = activeCvtCandidate?.label ?: "Поиск TCM...",
            adapterName = connectedAdapterName,
            connectionState = ConnectionState.CONNECTED,
            statusMessage = "USB подключён",
            timestampMs = System.currentTimeMillis()
        )
    }

    private suspend fun readCvtTemp(): Int? {
        val current = activeCvtCandidate
        if (current != null) {
            sendCommand("ATSH${current.header}", timeoutMs = 500)
            val resp = sendCommand(current.command, timeoutMs = 800)
            return SubaruObdProtocol.parseCvtTemp(resp, current)
        }

        if (!cvtProbeDone) {
            for (candidate in SubaruObdProtocol.CVT_TEMP_CANDIDATES) {
                sendCommand("ATSH${candidate.header}", timeoutMs = 500)
                val resp = sendCommand(candidate.command, timeoutMs = 900)
                onLog("Тест CVT ${candidate.label} -> ${resp.replace("\r", " ").trim()}")
                val parsed = SubaruObdProtocol.parseCvtTemp(resp, candidate)
                if (parsed != null) {
                    activeCvtCandidate = candidate
                    cvtProbeDone = true
                    onLog("Найден PID вариатора: ${candidate.label} = $parsed °C")
                    return parsed
                }
            }
            cvtProbeDone = true
            onLog("TCM не ответил на стандартные Mode 22 PID — проверьте зажигание/лог.")
        }
        return null
    }

    suspend fun readDtcCodes(): List<DtcCode> {
        if (!isConnected()) return emptyList()
        val result = mutableListOf<DtcCode>()

        sendCommand("ATSH7E0", timeoutMs = 500)
        val ecmRaw = sendCommand("03", timeoutMs = 1500)
        onLog("DTC ECM (03) -> ${ecmRaw.replace("\r", " ").trim()}")
        result.addAll(SubaruObdProtocol.parseDtcResponse(ecmRaw, "ECM (Двигатель)"))

        sendCommand("ATSH7E1", timeoutMs = 500)
        val tcmRaw = sendCommand("03", timeoutMs = 1500)
        onLog("DTC TCM (03) -> ${tcmRaw.replace("\r", " ").trim()}")
        result.addAll(SubaruObdProtocol.parseDtcResponse(tcmRaw, "TCM (Вариатор)"))

        return result
    }

    suspend fun clearDtcCodes(): Boolean {
        if (!isConnected()) return false
        sendCommand("ATSH7DF", timeoutMs = 500)
        val resp = sendCommand("04", timeoutMs = 1500)
        onLog("Сброс DTC (04) -> ${resp.replace("\r", " ").trim()}")
        return !SubaruObdProtocol.isErrorResponse(resp)
    }

    private suspend fun sendCommand(command: String, timeoutMs: Long = 1000L): String {
        val port = serialPort ?: throw IOException("USB порт закрыт")
        val payload = "$command\r".toByteArray(StandardCharsets.US_ASCII)
        port.write(payload, 500)

        val buffer = ByteArray(256)
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs

        while (System.currentTimeMillis() < deadline) {
            val len = port.read(buffer, 120)
            if (len > 0) {
                sb.append(String(buffer, 0, len, StandardCharsets.US_ASCII))
                if (sb.indexOf(">") >= 0) break
            } else {
                delay(15)
            }
        }
        return sb.toString()
    }

    fun disconnect() {
        try {
            serialPort?.close()
        } catch (_: Exception) {
        }
        serialPort = null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.subaru.teyesobd.USB_PERMISSION"
    }
}
