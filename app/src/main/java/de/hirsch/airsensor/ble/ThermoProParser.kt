package de.hirsch.airsensor.ble

/**
 * Dekodierung der ThermoPro-Werbung (TP357/TP357S u. a.) – verifiziert an
 * echten Paketen, siehe PROTOCOL.md Abschnitt 1.
 *
 * Wichtig: Der Herstellerdaten-Frame hat **keine echte Company-ID**. Das
 * erste Byte ist der Live-Opcode 0xc2, das zweite Byte ist das
 * niederwertige Temperaturbyte und ändert sich damit bei jedem
 * Temperaturwechsel. Androids `ScanRecord.getManufacturerSpecificData(code)`
 * ist deshalb unbrauchbar (Schlüssel = interpretierte "Company-ID");
 * stattdessen muss der rohe Frame aus dem ScanRecord gelesen werden
 * ([extractManufacturerFrame]).
 */
object ThermoProParser {

    private val NAME_PREFIXES = listOf("TP35", "TP39", "TP59", "TP96", "TP97")
    private val BATTERY_LEVEL = mapOf(0 to 1, 1 to 50, 2 to 100)

    /** Erkennung über den Advertising-Namen, z. B. `TP357S (0B85)`. */
    fun isThermoProName(name: String?): Boolean =
        name != null && NAME_PREFIXES.any { name.startsWith(it) }

    data class Reading(
        val tempC: Double,
        val humidityPercent: Int,
        /** 1, 50 oder 100; null wenn nicht enthalten. */
        val batteryPercent: Int?,
    )

    /**
     * Parst den kompletten Manufacturer-Frame (inkl. der beiden Bytes, die
     * Android als Company-ID interpretieren würde).
     *
     * | Offset | Inhalt                                    |
     * |--------|-------------------------------------------|
     * | 0      | 0xc2 Live-Opcode                          |
     * | 1–2    | Temperatur int16 LE signed, ÷10 → °C      |
     * | 3      | rel. Feuchte, %                           |
     * | 4      | untere 2 Bits = Batterie (0/1/2 → 1/50/100) |
     *
     * @return null, wenn kein gültiger ThermoPro-Frame (falscher Name,
     * zu kurz oder Ungültigwert `FF FF FF`).
     */
    fun parseFrame(name: String?, frame: ByteArray): Reading? {
        if (!isThermoProName(name)) return null
        if (frame.size < 6) return null
        if (frame[1] == 0xFF.toByte() && frame[2] == 0xFF.toByte() &&
            frame[3] == 0xFF.toByte()
        ) {
            return null // TP357S meldet damit ungültige Messwerte
        }
        val raw = (frame[1].toInt() and 0xFF) or (frame[2].toInt() shl 8)
        val tempC = raw.toShort().toInt() / 10.0
        val humidity = frame[3].toInt() and 0xFF
        if (humidity > 100) return null
        val battery = BATTERY_LEVEL[frame[4].toInt() and 0x03]
        return Reading(tempC = tempC, humidityPercent = humidity, batteryPercent = battery)
    }

    /**
     * Holt den Herstellerdaten-Frame (AD-Type 0xFF) aus dem rohen
     * ScanRecord, der als Folge von Länge, Typ und Daten aufgebaut ist.
     *
     * Der Frame enthält die beiden "Company-ID"-Bytes am Anfang, die für
     * das Parsing gebraucht werden.
     */
    fun extractManufacturerFrame(scanRecord: ByteArray): ByteArray? {
        var i = 0
        while (i < scanRecord.size) {
            val len = scanRecord[i].toInt() and 0xFF
            if (len == 0) return null
            if (i + len >= scanRecord.size) return null
            val type = scanRecord[i + 1].toInt() and 0xFF
            if (type == 0xFF) {
                return scanRecord.copyOfRange(i + 2, i + 1 + len)
            }
            i += len + 1
        }
        return null
    }
}
