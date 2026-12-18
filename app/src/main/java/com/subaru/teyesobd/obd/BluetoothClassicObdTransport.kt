package com.subaru.teyesobd.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import kotlinx.coroutines.delay
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Bluetooth Classic (SPP) транспорт для Vgate vLinker BM+ (vLinker BM-Android),
 * Vgate iCar Pro и ELM327 Bluetooth на Teyes SPRO Plus.
 * Включает обходной RFCOMM fallback для капризных Bluetooth-стеков Android-магнитол.
 */
class BluetoothClassicObdTransport(
    private val context: Context,
    private val targetAddressProvider: () -> String?,
    private val onLog: (String) -> Unit
) : ObdTransport {

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    override var displayName: String = "BT Classic OBD"
        private set

    override fun isConnected(): Boolean = socket?.isConnected == true

    @SuppressLint("MissingPermission")
    override suspend fun connect(): Boolean {
        disconnect()
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onLog("BT Classic: Bluetooth выключен на устройстве.")
            return false
        }

        val device = resolveTargetDevice(adapter)
        if (device == null) {
            onLog("BT Classic: не найден спаренный OBD-адаптер. Выберите vLinker BM в меню Bluetooth.")
            return false
        }

        displayName = device.name?.takeIf { it.isNotBlank() } ?: device.address
        onLog("BT Classic: подключаемся к $displayName (${device.address})...")

        try {
            adapter.cancelDiscovery()
        } catch (_: Exception) {
        }

        // 1. Стандартный защищённый SPP сокет
        if (tryConnectSocket { device.createRfcommSocketToServiceRecord(SPP_UUID) }) {
            return true
        }
        // 2. Незащищённый SPP сокет (часто спасает на Teyes / FYT)
        if (tryConnectSocket { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) }) {
            return true
        }
        // 3. Fallback напрямую на RFCOMM канал 1 через reflection
        if (tryConnectSocket {
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(device, 1) as BluetoothSocket
            }
        ) {
            return true
        }

        onLog("BT Classic: не удалось открыть SPP-соединение с $displayName. Попробуйте режим BLE 4.0.")
        disconnect()
        return false
    }

    @SuppressLint("MissingPermission")
    private fun tryConnectSocket(factory: () -> BluetoothSocket): Boolean {
        return try {
            val s = factory()
            s.connect()
            socket = s
            input = s.inputStream
            output = s.outputStream
            onLog("BT Classic: соединение с $displayName установлено!")
            true
        } catch (e: Exception) {
            onLog("BT Classic попытка не удалась: ${e.message}")
            disconnect()
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveTargetDevice(adapter: BluetoothAdapter): BluetoothDevice? {
        val savedAddr = targetAddressProvider()
        if (!savedAddr.isNullOrBlank()) {
            return try {
                adapter.getRemoteDevice(savedAddr)
            } catch (_: Exception) {
                null
            }
        }
        val bonded = try {
            adapter.bondedDevices
        } catch (_: Exception) {
            emptySet()
        }
        // Автопоиск спаренного Vgate vLinker / OBD адаптера
        return bonded.firstOrNull { d ->
            val n = d.name?.uppercase() ?: ""
            n.contains("VLINKER") || n.contains("VGATE") || n.contains("V-LINK") ||
                n.contains("OBD") || n.contains("ELM")
        }
    }

    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        val out = output ?: throw IOException("BT Classic: сокет закрыт")
        val inp = input ?: throw IOException("BT Classic: сокет закрыт")

        // Очищаем остатки буфера перед отправкой
        while (inp.available() > 0) {
            inp.read()
        }

        out.write("$command\r".toByteArray(StandardCharsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val buf = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs

        while (System.currentTimeMillis() < deadline) {
            val avail = inp.available()
            if (avail > 0) {
                val n = inp.read(buf, 0, minOf(avail, buf.size))
                if (n > 0) {
                    sb.append(String(buf, 0, n, StandardCharsets.US_ASCII))
                    if (sb.indexOf(">") >= 0) break
                }
            } else {
                delay(15)
            }
        }
        return sb.toString()
    }

    override fun disconnect() {
        try {
            input?.close()
        } catch (_: Exception) {
        }
        try {
            output?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        input = null
        output = null
        socket = null
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
