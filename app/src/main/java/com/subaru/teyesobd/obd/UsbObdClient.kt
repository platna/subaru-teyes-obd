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
import kotlinx.coroutines.delay
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Проводной USB-транспорт для OBD-II адаптеров (Vgate vLinker FS USB / FTDI / ELM327 CH340).
 */
class UsbObdClient(
    private val context: Context,
    private val onLog: (String) -> Unit
) : ObdTransport {

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var serialPort: UsbSerialPort? = null

    override var displayName: String = "USB OBD-II"
        private set

    override fun isConnected(): Boolean = serialPort?.isOpen == true

    private fun findAvailableDriver(): UsbSerialDriver? {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        return drivers.firstOrNull()
    }

    private fun requestPermissionIfNeeded(device: UsbDevice): Boolean {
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

    override suspend fun connect(): Boolean {
        disconnect()
        val driver = findAvailableDriver()
        if (driver == null) {
            onLog("USB OBD-адаптер не найден.")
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

        displayName = device.productName?.takeIf { it.isNotBlank() }
            ?: "USB OBD (${String.format("%04X:%04X", device.vendorId, device.productId)})"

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

                onLog("USB: пробуем $displayName @ $baud бод...")
                val ati = sendCommand("ATI", timeoutMs = 1200)
                if (ati.contains("ELM", ignoreCase = true) ||
                    ati.contains("STN", ignoreCase = true) ||
                    ati.contains("vLinker", ignoreCase = true)
                ) {
                    onLog("USB ответ ($baud): ${ati.replace("\r", " ").trim()}")
                    return true
                }
                port.close()
                serialPort = null
            } catch (e: Exception) {
                onLog("USB ошибка на $baud бод: ${e.message}")
                try {
                    port.close()
                } catch (_: Exception) {
                }
                serialPort = null
            }
        }

        onLog("USB-адаптер не ответил на ATI.")
        return false
    }

    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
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

    override fun disconnect() {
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
