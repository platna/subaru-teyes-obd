package com.subaru.teyesobd.model

enum class ConnectionMode(val titleRu: String) {
    DEMO("Демо"),
    BLUETOOTH_CLASSIC("BT Classic"),
    BLUETOOTH_BLE("BLE 4.0"),
    USB("USB")
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DEMO_ACTIVE,
    ERROR
}

enum class DemoScenario(val titleRu: String) {
    WARMUP("Прогрев"),
    HIGHWAY("Трасса"),
    TRAFFIC_HOT("Пробка"),
    OVERHEAT("Перегрев!")
}

data class DtcCode(
    val code: String,
    val module: String,
    val description: String
)

data class TelemetrySnapshot(
    val coolantTempC: Int? = null,
    val cvtTempC: Int? = null,
    val voltageV: Float? = null,
    val rpm: Int? = null,
    val speedKmh: Int? = null,
    val engineLoadPct: Int? = null,
    val intakeTempC: Int? = null,
    val stftPct: Float? = null,
    val ltftPct: Float? = null,
    val mafGs: Float? = null,
    val awdDutyPct: Int? = null,
    val coolantMinC: Int? = null,
    val coolantMaxC: Int? = null,
    val cvtMinC: Int? = null,
    val cvtMaxC: Int? = null,
    val activeCvtPid: String = "—",
    val adapterName: String = "Не подключен",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val statusMessage: String = "Ожидание подключения",
    val timestampMs: Long = System.currentTimeMillis()
)
