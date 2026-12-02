package com.subaru.teyesobd.obd

import com.subaru.teyesobd.model.DtcCode

/**
 * Парсер стандартных OBD-II (Mode 01/03) и расширенных Subaru CAN (TCM 7E1) ответов
 * для Subaru Outback 2012 (BR, EJ253 + Lineartronic TR690).
 */
object SubaruObdProtocol {

    data class CvtPidCandidate(
        val label: String,
        val header: String,
        val command: String,
        val responsePrefix: String,
        val offsetC: Int
    )

    /**
     * Кандидаты PID температуры масла вариатора TR690 (блок TCM 7E1).
     * Пробуются по порядку при подключении, рабочий кешируется.
     */
    val CVT_TEMP_CANDIDATES = listOf(
        CvtPidCandidate(
            label = "7E1:221017",
            header = "7E1",
            command = "221017",
            responsePrefix = "621017",
            offsetC = 50
        ),
        CvtPidCandidate(
            label = "7E1:2210D2",
            header = "7E1",
            command = "2210D2",
            responsePrefix = "6210D2",
            offsetC = 50
        ),
        CvtPidCandidate(
            label = "7E1:221017(-40)",
            header = "7E1",
            command = "221017",
            responsePrefix = "621017",
            offsetC = 40
        )
    )

    fun cleanHex(raw: String): String {
        return raw
            .uppercase()
            .replace("\r", "")
            .replace("\n", "")
            .replace(">", "")
            .replace(" ", "")
            .trim()
    }

    fun isErrorResponse(raw: String): Boolean {
        val u = raw.uppercase()
        return u.contains("NO DATA") ||
            u.contains("ERROR") ||
            u.contains("UNABLE") ||
            u.contains("?") ||
            u.contains("STOPPED") ||
            u.contains("7F")
    }

    fun parseVoltage(raw: String): Float? {
        val match = Regex("""(\d{1,2}\.\d)""").find(raw) ?: return null
        val value = match.groupValues[1].toFloatOrNull() ?: return null
        return if (value in 5.0f..20.0f) value else null
    }

    private fun extractPayloadBytes(raw: String, prefixHex: String, count: Int): IntArray? {
        if (isErrorResponse(raw)) return null
        val hex = cleanHex(raw)
        val idx = hex.indexOf(prefixHex.uppercase())
        if (idx < 0) return null
        val start = idx + prefixHex.length
        if (hex.length < start + count * 2) return null
        val out = IntArray(count)
        for (i in 0 until count) {
            val byteStr = hex.substring(start + i * 2, start + i * 2 + 2)
            out[i] = byteStr.toIntOrNull(16) ?: return null
        }
        return out
    }

    /** Mode 01 PID 05 — температура ОЖ двигателя (°C) */
    fun parseCoolantTemp(raw: String): Int? {
        val b = extractPayloadBytes(raw, "4105", 1) ?: return null
        val temp = b[0] - 40
        return if (temp in -40..150) temp else null
    }

    /** Mode 01 PID 0C — обороты двигателя (RPM) */
    fun parseRpm(raw: String): Int? {
        val b = extractPayloadBytes(raw, "410C", 2) ?: return null
        return ((b[0] * 256) + b[1]) / 4
    }

    /** Mode 01 PID 0D — скорость (км/ч) */
    fun parseSpeed(raw: String): Int? {
        val b = extractPayloadBytes(raw, "410D", 1) ?: return null
        return b[0]
    }

    /** Mode 01 PID 04 — расчётная нагрузка двигателя (%) */
    fun parseEngineLoad(raw: String): Int? {
        val b = extractPayloadBytes(raw, "4104", 1) ?: return null
        return (b[0] * 100) / 255
    }

    /** Mode 01 PID 0F — температура воздуха на впуске (°C) */
    fun parseIntakeTemp(raw: String): Int? {
        val b = extractPayloadBytes(raw, "410F", 1) ?: return null
        return b[0] - 40
    }

    /** Mode 01 PID 06/07 — коррекции топлива STFT/LTFT (%) */
    fun parseFuelTrim(raw: String, pidHex: String): Float? {
        val b = extractPayloadBytes(raw, "41$pidHex", 1) ?: return null
        return ((b[0] - 128) * 100f) / 128f
    }

    /** Mode 01 PID 10 — массовый расход воздуха MAF (г/с) */
    fun parseMaf(raw: String): Float? {
        val b = extractPayloadBytes(raw, "4110", 2) ?: return null
        return ((b[0] * 256) + b[1]) / 100f
    }

    /** Температура масла вариатора (TCM 7E1 Mode 22) */
    fun parseCvtTemp(raw: String, candidate: CvtPidCandidate): Int? {
        val b = extractPayloadBytes(raw, candidate.responsePrefix, 1) ?: return null
        val temp = b[0] - candidate.offsetC
        return if (temp in -40..160) temp else null
    }

    /** Mode 03 — декодирование кодов неисправностей (DTC) */
    fun parseDtcResponse(raw: String, moduleName: String): List<DtcCode> {
        if (isErrorResponse(raw)) return emptyList()
        val hex = cleanHex(raw)
        val idx = hex.indexOf("43")
        if (idx < 0) return emptyList()

        // После 43 в CAN-ответе часто идёт байт количества кодов или сразу пары байтов
        val body = hex.substring(idx + 2)
        val codes = mutableListOf<DtcCode>()
        var pos = 0
        // Если длина нечётная в байтах и первый байт выглядит как счётчик (например 01, 02)
        if ((body.length / 2) % 2 == 1 && body.length >= 6) {
            pos = 2
        }
        while (pos + 4 <= body.length) {
            val chunk = body.substring(pos, pos + 4)
            pos += 4
            if (chunk == "0000") continue
            val firstNibble = chunk[0].digitToIntOrNull(16) ?: continue
            val prefix = when ((firstNibble shr 2) and 0x03) {
                0 -> "P"
                1 -> "C"
                2 -> "B"
                else -> "U"
            }
            val secondDigit = firstNibble and 0x03
            val code = "$prefix$secondDigit${chunk.substring(1)}"
            if (codes.none { it.code == code }) {
                codes.add(
                    DtcCode(
                        code = code,
                        module = moduleName,
                        description = SUBARU_DTC_DESCRIPTIONS[code]
                            ?: "Код неисправности Subaru ($moduleName). Рекомендуется проверка."
                    )
                )
            }
        }
        return codes
    }

    private val SUBARU_DTC_DESCRIPTIONS = mapOf(
        "P0102" to "Низкий уровень сигнала датчика MAF (расход воздуха)",
        "P0118" to "Высокий уровень сигнала датчика температуры ОЖ",
        "P0128" to "Термостат: температура ОЖ ниже рабочей",
        "P0131" to "Низкое напряжение переднего кислородного датчика (A/F Bank 1)",
        "P0137" to "Низкое напряжение заднего датчика O2 (после катализатора)",
        "P0171" to "Слишком бедная смесь (возможен подсос воздуха или MAF)",
        "P0172" to "Слишком богатая топливная смесь",
        "P0300" to "Множественные пропуски зажигания",
        "P0301" to "Пропуски зажигания в цилиндре 1",
        "P0302" to "Пропуски зажигания в цилиндре 2",
        "P0303" to "Пропуски зажигания в цилиндре 3",
        "P0304" to "Пропуски зажигания в цилиндре 4",
        "P0328" to "Высокий сигнал датчика детонации",
        "P0400" to "Неисправность системы рециркуляции EGR",
        "P0420" to "Низкая эффективность катализатора (Bank 1)",
        "P0700" to "Запрос Check Engine от блока управления вариатором (TCM)",
        "P0712" to "Датчик температуры масла CVT: низкий уровень сигнала",
        "P0713" to "Датчик температуры масла CVT: высокий уровень сигнала",
        "P0841" to "Датчик давления масла CVT: выход за пределы диапазона",
        "P2763" to "Соленоид блокировки гидротрансформатора CVT (высокий сигнал)",
        "P2764" to "Соленоид блокировки гидротрансформатора CVT (обрыв/низкий сигнал)"
    )
}
