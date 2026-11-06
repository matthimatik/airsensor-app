package de.hirsch.airsensor.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class ThermoProParserTest {

    // Echte Advertising-Pakete vom 2026-11-06 (tools/ble/scan2.py):
    //   c2 ff 00 31 22 0b 01  -> 25.5 °C, 49 %, Batterie 100 %
    //   c2 06 01 30 22 0b 01  -> 26.2 °C, 48 %, Batterie 100 %
    private val packet1 = byteArrayOf(
        0xC2.toByte(), 0xFF.toByte(), 0x00, 0x31, 0x22, 0x0B, 0x01
    )
    private val packet2 = byteArrayOf(
        0xC2.toByte(), 0x06, 0x01, 0x30, 0x22, 0x0B, 0x01
    )

    @Test
    fun `echtes Paket 1 - 25,5 Grad 49 Prozent`() {
        val r = ThermoProParser.parseFrame("TP357S (0B85)", packet1)!!
        assertEquals(25.5, r.tempC, 1e-9)
        assertEquals(49, r.humidityPercent)
        assertEquals(100, r.batteryPercent)
    }

    @Test
    fun `echtes Paket 2 - 26,2 Grad 48 Prozent`() {
        val r = ThermoProParser.parseFrame("TP357S (0B85)", packet2)!!
        assertEquals(26.2, r.tempC, 1e-9)
        assertEquals(48, r.humidityPercent)
        assertEquals(100, r.batteryPercent)
    }

    @Test
    fun `negative Temperatur wird signed gelesen`() {
        // -3.4 °C = 0xFFDE
        val frame = byteArrayOf(
            0xC2.toByte(), 0xDE.toByte(), 0xFF.toByte(), 0x50, 0x01, 0x00, 0x00
        )
        val r = ThermoProParser.parseFrame("TP357 (1234)", frame)!!
        assertEquals(-3.4, r.tempC, 1e-9)
        assertEquals(80, r.humidityPercent)
        assertEquals(50, r.batteryPercent)
    }

    @Test
    fun `Batterielevel 0 und 1`() {
        val b0 = byteArrayOf(0xC2.toByte(), 0x00, 0x01, 0x32, 0x00, 0x00, 0x00)
        val b1 = byteArrayOf(0xC2.toByte(), 0x00, 0x01, 0x32, 0x01, 0x00, 0x00)
        assertEquals(1, ThermoProParser.parseFrame("TP357S (0B85)", b0)!!.batteryPercent)
        assertEquals(50, ThermoProParser.parseFrame("TP357S (0B85)", b1)!!.batteryPercent)
    }

    @Test
    fun `ungueltiger Messwert FF FF FF wird verworfen`() {
        val frame = byteArrayOf(
            0xC2.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, 0x00
        )
        assertNull(ThermoProParser.parseFrame("TP357S (0B85)", frame))
    }

    @Test
    fun `fremder Name wird verworfen`() {
        assertNull(ThermoProParser.parseFrame("Mi Band 7", packet1))
        assertNull(ThermoProParser.parseFrame(null, packet1))
    }

    @Test
    fun `zu kurzer Frame wird verworfen`() {
        assertNull(ThermoProParser.parseFrame("TP357S (0B85)", packet1.copyOf(5)))
    }

    @Test
    fun `Name-Erkennung`() {
        ThermoProParser.isThermoProName("TP357S (0B85)")
        assertNotNull(ThermoProParser.parseFrame("TP357S (0B85)", packet1))
        org.junit.Assert.assertTrue(ThermoProParser.isThermoProName("TP357 (ABCD)"))
        org.junit.Assert.assertTrue(ThermoProParser.isThermoProName("TP59 (0001)"))
        org.junit.Assert.assertFalse(ThermoProParser.isThermoProName("TP-Link Kamera"))
        org.junit.Assert.assertFalse(ThermoProParser.isThermoProName("Headphones"))
    }

    @Test
    fun `extractManufacturerFrame holt den 0xFF-Eintrag aus dem ScanRecord`() {
        // ScanRecord: [len=2][01 06] (Flags), [len=7][09 "TP357S"] (Name),
        //            [len=8][FF c2 ff 00 31 22 0b 01] (Hersteller), 00 = Ende
        val scanRecord = byteArrayOf(
            0x02, 0x01, 0x06,
            0x07, 0x09, 'T'.code.toByte(), 'P'.code.toByte(), '3'.code.toByte(),
            '5'.code.toByte(), '7'.code.toByte(), 'S'.code.toByte(),
            0x08, 0xFF.toByte(),
            0xC2.toByte(), 0xFF.toByte(), 0x00, 0x31, 0x22, 0x0B, 0x01,
            0x00
        )
        val frame = ThermoProParser.extractManufacturerFrame(scanRecord)
        assertNotNull(frame)
        assertEquals(7, frame!!.size)
        assertContentEqualsHex("c2 ff 00 31 22 0b 01", frame)

        val reading = ThermoProParser.parseFrame("TP357S (0B85)", frame)
        assertNotNull(reading)
        assertEquals(25.5, reading!!.tempC, 1e-9)
        assertEquals(49, reading.humidityPercent)
    }

    @Test
    fun `extractManufacturerFrame ohne Herstellerdaten`() {
        val scanRecord = byteArrayOf(0x02, 0x01, 0x06, 0x00)
        assertNull(ThermoProParser.extractManufacturerFrame(scanRecord))
    }

    private fun assertContentEqualsHex(expected: String, actual: ByteArray) {
        assertEquals(
            expected.replace(" ", "").lowercase(),
            actual.joinToString("") { "%02x".format(it) }
        )
    }
}
