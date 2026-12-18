package com.subaru.teyesobd.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * BLE 4.0 (GATT) транспорт для Vgate vLinker BM+ (vLinker BM-IOS / vLinker BM) и Vgate iCar Pro BLE.
 * Поддерживает все профили Vgate: 18F0 (2AF0/2AF1), E7810A71 (BEF8D6C9) и FFF0 (FFF1/FFF2).
 * Работает на Teyes SPRO Plus даже без предварительного спаривания в звонилке!
 */
class BleObdTransport(
    private val context: Context,
    private val targetAddressProvider: () -> String?,
    private val onLog: (String) -> Unit
) : ObdTransport {

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var connected: Boolean = false

    private val responseLock = Any()
    private val responseBuffer = StringBuilder()

    @Volatile
    private var readyDeferred: CompletableDeferred<Boolean>? = null

    override var displayName: String = "BLE 4.0 OBD"
        private set

    override fun isConnected(): Boolean = connected && gatt != null && writeChar != null

    @SuppressLint("MissingPermission")
    override suspend fun connect(): Boolean {
        disconnect()
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onLog("BLE: Bluetooth выключен.")
            return false
        }

        val savedAddr = targetAddressProvider()
        val device: BluetoothDevice? = if (!savedAddr.isNullOrBlank()) {
            try {
                adapter.getRemoteDevice(savedAddr)
            } catch (_: Exception) {
                null
            }
        } else {
            scanForVgateBleDevice(adapter)
        }

        if (device == null) {
            onLog("BLE: vLinker BM / Vgate BLE не найден. Включите зажигание или выберите устройство вручную.")
            return false
        }

        displayName = device.name?.takeIf { it.isNotBlank() } ?: device.address
        onLog("BLE: подключаемся к $displayName (${device.address})...")

        val deferred = CompletableDeferred<Boolean>()
        readyDeferred = deferred

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    onLog("BLE: GATT подключён, ищем сервисы Vgate...")
                    g.discoverServices()
                } else {
                    connected = false
                    if (!deferred.isCompleted) deferred.complete(false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    onLog("BLE: ошибка discoverServices ($status)")
                    if (!deferred.isCompleted) deferred.complete(false)
                    return
                }
                val pair = findVgateCharacteristics(g)
                if (pair == null) {
                    onLog("BLE: подходящие OBD GATT-характеристики не найдены.")
                    if (!deferred.isCompleted) deferred.complete(false)
                    return
                }
                writeChar = pair.first
                notifyChar = pair.second
                onLog("BLE: найдены характеристики (write=${pair.first.uuid.toString().take(8)}, notify=${pair.second.uuid.toString().take(8)})")

                g.setCharacteristicNotification(pair.second, true)
                val cccd = pair.second.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    enableCccd(g, cccd)
                } else {
                    connected = true
                    if (!deferred.isCompleted) deferred.complete(true)
                }
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                connected = (status == BluetoothGatt.GATT_SUCCESS)
                if (connected) {
                    onLog("BLE: уведомления включены, $displayName готов!")
                } else {
                    onLog("BLE: ошибка включения уведомлений ($status)")
                }
                if (!deferred.isCompleted) deferred.complete(connected)
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val bytes = characteristic.value ?: return
                appendIncoming(bytes)
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                appendIncoming(value)
            }
        }

        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val ok = withTimeoutOrNull(12_000L) { deferred.await() } == true
        if (!ok) {
            onLog("BLE: таймаут подключения к $displayName.")
            disconnect()
        }
        return ok
    }

    private fun appendIncoming(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val chunk = String(bytes, StandardCharsets.US_ASCII)
        synchronized(responseLock) {
            responseBuffer.append(chunk)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableCccd(g: BluetoothGatt, cccd: BluetoothGattDescriptor) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanForVgateBleDevice(adapter: BluetoothAdapter): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice?>()
        onLog("BLE: сканируем vLinker BM / Vgate (5 сек)...")

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val name = (dev.name ?: result.scanRecord?.deviceName ?: "").uppercase()
                if (name.contains("VLINKER") || name.contains("VGATE") ||
                    name.contains("V-LINK") || name.contains("OBD")
                ) {
                    if (!found.isCompleted) found.complete(dev)
                }
            }
        }

        try {
            scanner.startScan(scanCallback)
            return withTimeoutOrNull(5500L) { found.await() }
        } catch (e: Exception) {
            onLog("BLE ошибка сканирования: ${e.message}")
            return null
        } finally {
            try {
                scanner.stopScan(scanCallback)
            } catch (_: Exception) {
            }
        }
    }

    private fun findVgateCharacteristics(
        g: BluetoothGatt
    ): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        // 1. Vgate vLinker 18F0 (write 2AF1, notify 2AF0)
        g.getService(SERVICE_18F0)?.let { svc ->
            val w = svc.getCharacteristic(CHAR_2AF1)
            val n = svc.getCharacteristic(CHAR_2AF0)
            if (w != null && n != null) return w to n
        }

        // 2. Vgate E7810A71 (single RW+Notify char BEF8D6C9)
        g.getService(SERVICE_E781)?.let { svc ->
            val c = svc.getCharacteristic(CHAR_BEF8)
            if (c != null) return c to c
        }

        // 3. Generic BLE ELM327 FFF0 (write FFF2, notify FFF1)
        g.getService(SERVICE_FFF0)?.let { svc ->
            val w = svc.getCharacteristic(CHAR_FFF2)
            val n = svc.getCharacteristic(CHAR_FFF1)
            if (w != null && n != null) return w to n
        }

        // 4. Универсальный автопоиск write + notify характеристики в нестандартных сервисах
        for (svc in g.services) {
            val uuidStr = svc.uuid.toString().lowercase()
            if (uuidStr.startsWith("00001800") || uuidStr.startsWith("00001801")) continue
            var w: BluetoothGattCharacteristic? = null
            var n: BluetoothGattCharacteristic? = null
            for (c in svc.characteristics) {
                val p = c.properties
                if ((p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                    (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ) {
                    w = c
                }
                if ((p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                    (p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                ) {
                    n = c
                }
            }
            if (w != null && n != null) return w to n
        }
        return null
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        val g = gatt ?: throw IOException("BLE: не подключён")
        val w = writeChar ?: throw IOException("BLE: нет write-характеристики")
        if (!connected) throw IOException("BLE: соединение потеряно")

        synchronized(responseLock) {
            responseBuffer.setLength(0)
        }

        val payload = "$command\r".toByteArray(StandardCharsets.US_ASCII)
        val writeType = if ((w.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(w, payload, writeType)
        } else {
            w.writeType = writeType
            w.value = payload
            g.writeCharacteristic(w)
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            synchronized(responseLock) {
                if (responseBuffer.indexOf(">") >= 0) {
                    return responseBuffer.toString()
                }
            }
            delay(15)
        }
        synchronized(responseLock) {
            return responseBuffer.toString()
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        connected = false
        try {
            gatt?.disconnect()
        } catch (_: Exception) {
        }
        try {
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        writeChar = null
        notifyChar = null
    }

    companion object {
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private val SERVICE_18F0: UUID = UUID.fromString("000018F0-0000-1000-8000-00805F9B34FB")
        private val CHAR_2AF0: UUID = UUID.fromString("00002AF0-0000-1000-8000-00805F9B34FB")
        private val CHAR_2AF1: UUID = UUID.fromString("00002AF1-0000-1000-8000-00805F9B34FB")

        private val SERVICE_E781: UUID = UUID.fromString("E7810A71-73AE-499D-8C15-FAA9AEF0C3F2")
        private val CHAR_BEF8: UUID = UUID.fromString("BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F")

        private val SERVICE_FFF0: UUID = UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB")
        private val CHAR_FFF1: UUID = UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB")
        private val CHAR_FFF2: UUID = UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB")
    }
}
