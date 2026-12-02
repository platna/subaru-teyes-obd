package com.subaru.teyesobd.obd

import com.subaru.teyesobd.model.ConnectionState
import com.subaru.teyesobd.model.DemoScenario
import com.subaru.teyesobd.model.DtcCode
import com.subaru.teyesobd.model.TelemetrySnapshot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Реалистичный симулятор телеметрии Subaru Outback 2012 (EJ253 2.5L + CVT TR690)
 * для проверки дизайна, плавающей плашки и алертов на Teyes до покупки адаптера.
 */
class DemoTelemetryGenerator {

    @Volatile
    var scenario: DemoScenario = DemoScenario.HIGHWAY
        set(value) {
            field = value
            tick = 0
        }

    private var tick = 0
    private var coolant = 88.0f
    private var cvt = 76.0f
    private var coolantMin: Int? = null
    private var coolantMax: Int? = null
    private var cvtMin: Int? = null
    private var cvtMax: Int? = null

    fun resetTripStats() {
        coolantMin = null
        coolantMax = null
        cvtMin = null
        cvtMax = null
    }

    fun nextSnapshot(): TelemetrySnapshot {
        tick++
        val wave = sin(tick * 0.25).toFloat()

        val targetCoolant: Float
        val targetCvt: Float
        val rpm: Int
        val speed: Int
        val load: Int
        val intake: Int
        val voltage: Float
        val awdDuty: Int
        val maf: Float
        val stft: Float
        val ltft: Float

        when (scenario) {
            DemoScenario.WARMUP -> {
                if (tick == 1) {
                    coolant = 34f
                    cvt = 24f
                }
                targetCoolant = 90f
                targetCvt = 74f
                coolant += (targetCoolant - coolant) * 0.08f
                cvt += (targetCvt - cvt) * 0.05f
                rpm = (1350 - (coolant - 34f).coerceIn(0f, 55f) * 11f).roundToInt().coerceAtLeast(700)
                speed = 0
                load = 24 + (wave * 3).roundToInt()
                intake = 18 + (wave * 2).roundToInt()
                voltage = 14.3f + (wave * 0.1f)
                awdDuty = 10
                maf = 4.2f + wave * 0.4f
                stft = 1.6f + wave * 1.2f
                ltft = -0.8f
            }

            DemoScenario.HIGHWAY -> {
                targetCoolant = 90f + wave * 2.0f
                targetCvt = 80f + wave * 2.5f
                coolant += (targetCoolant - coolant) * 0.25f
                cvt += (targetCvt - cvt) * 0.20f
                rpm = 2150 + (wave * 180).roundToInt()
                speed = 108 + (wave * 7).roundToInt()
                load = 44 + (wave * 10).roundToInt()
                intake = 23 + (wave * 2).roundToInt()
                voltage = 14.1f + (wave * 0.08f)
                awdDuty = 15 + (wave * 6).roundToInt().coerceAtLeast(0)
                maf = 18.4f + wave * 2.3f
                stft = 0.4f + wave * 1.5f
                ltft = 1.6f
            }

            DemoScenario.TRAFFIC_HOT -> {
                targetCoolant = 97f + wave * 2.2f
                targetCvt = 99f + wave * 2.5f
                coolant += (targetCoolant - coolant) * 0.22f
                cvt += (targetCvt - cvt) * 0.20f
                rpm = 750 + (if (tick % 6 < 3) 450 else 0)
                speed = if (tick % 6 < 3) 14 else 0
                load = 32 + (wave * 8).roundToInt()
                intake = 42 + (wave * 3).roundToInt()
                voltage = 13.7f + (wave * 0.15f)
                awdDuty = 28 + (wave * 12).roundToInt().coerceAtLeast(0)
                maf = 5.1f + wave * 1.2f
                stft = -2.3f + wave * 1.8f
                ltft = 2.3f
            }

            DemoScenario.OVERHEAT -> {
                targetCoolant = 105f + wave * 1.8f
                targetCvt = 109f + wave * 2.0f
                coolant += (targetCoolant - coolant) * 0.30f
                cvt += (targetCvt - cvt) * 0.30f
                rpm = 2850 + (wave * 250).roundToInt()
                speed = 62 + (wave * 5).roundToInt()
                load = 78 + (wave * 8).roundToInt()
                intake = 49 + (wave * 2).roundToInt()
                voltage = 13.4f + (wave * 0.1f)
                awdDuty = 45 + (wave * 10).roundToInt()
                maf = 32.5f + wave * 3.0f
                stft = -3.8f + wave * 1.4f
                ltft = 3.1f
            }
        }

        val cInt = coolant.roundToInt()
        val cvtInt = cvt.roundToInt()

        coolantMin = coolantMin?.let { minOf(it, cInt) } ?: cInt
        coolantMax = coolantMax?.let { maxOf(it, cInt) } ?: cInt
        cvtMin = cvtMin?.let { minOf(it, cvtInt) } ?: cvtInt
        cvtMax = cvtMax?.let { maxOf(it, cvtInt) } ?: cvtInt

        val jitterV = (Random.nextFloat() - 0.5f) * 0.06f

        return TelemetrySnapshot(
            coolantTempC = cInt,
            cvtTempC = cvtInt,
            voltageV = ((voltage + jitterV) * 10f).roundToInt() / 10f,
            rpm = rpm,
            speedKmh = speed,
            engineLoadPct = load.coerceIn(0, 100),
            intakeTempC = intake,
            stftPct = (stft * 10f).roundToInt() / 10f,
            ltftPct = ltft,
            mafGs = (maf * 10f).roundToInt() / 10f,
            awdDutyPct = awdDuty.coerceIn(0, 100),
            coolantMinC = coolantMin,
            coolantMaxC = coolantMax,
            cvtMinC = cvtMin,
            cvtMaxC = cvtMax,
            activeCvtPid = "DEMO (7E1:221017)",
            adapterName = "Симулятор EJ253 / TR690",
            connectionState = ConnectionState.DEMO_ACTIVE,
            statusMessage = "Демо: ${scenario.titleRu}",
            timestampMs = System.currentTimeMillis()
        )
    }

    fun demoDtcs(): List<DtcCode> = listOf(
        DtcCode(
            code = "P0420",
            module = "ECM (Двигатель)",
            description = "Низкая эффективность катализатора (Bank 1) [пример для теста]"
        ),
        DtcCode(
            code = "P0700",
            module = "TCM (Вариатор)",
            description = "Запрос Check Engine от блока управления вариатором [пример для теста]"
        )
    )
}
