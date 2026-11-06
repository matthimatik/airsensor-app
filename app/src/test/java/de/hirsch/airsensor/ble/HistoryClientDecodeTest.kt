package de.hirsch.airsensor.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests für HistoryClient.decodeHistory – Rahmen, Salvage eines
 * abgebrochenen Streams und Plausibilitätsfilter.
 */
class HistoryClientDecodeTest {

    /** Baut einen kompletten Rahmen inkl. CS-Byte (Inhalt egal, nicht geprüft). */
    private fun frame(records: List<Pair<Double, Int>>, declared: Int? = null): ByteArray {
        val payload = ByteArray(records.size * 3)
        records.forEachIndexed { i, (tempC, humidity) ->
            val raw = Math.round(tempC * 10).toInt()
            payload[i * 3] = (raw and 0xFF).toByte()
            payload[i * 3 + 1] = ((raw shr 8) and 0xFF).toByte()
            payload[i * 3 + 2] = humidity.toByte()
        }
        val len = declared ?: (records.size * 3 + 1)
        val header = byteArrayOf(
            0xCC.toByte(), 0xCC.toByte(), 0x01,
            (len and 0xFF).toByte(),
            ((len shr 8) and 0xFF).toByte(),
            ((len shr 16) and 0xFF).toByte(),
            0x00,
        )
        return header + payload + byteArrayOf(0x00, 0x66, 0x66)
    }

    @Test
    fun `vollstaendiger Rahmen wird dekodiert`() {
        val records = listOf(21.4 to 62, -3.5 to 40, 0.0 to 0, 59.9 to 100, 18.3 to 58)
        val out = HistoryClient.decodeHistory(frame(records))
        assertEquals(5, out.size)
        assertEquals(21.4, out[0]!!.first, 1e-9)
        assertEquals(62, out[0]!!.second)
        assertEquals(-3.5, out[1]!!.first, 1e-9)
        assertEquals(40, out[1]!!.second)
        assertEquals(0.0, out[2]!!.first, 1e-9)
        assertEquals(59.9, out[3]!!.first, 1e-9)
        assertEquals(100, out[3]!!.second)
        assertEquals(18.3, out[4]!!.first, 1e-9)
        assertEquals(58, out[4]!!.second)
    }

    @Test
    fun `Laengenbruch im kompletten Rahmen wird verworfen`() {
        // 997 % 3 == 1 (passt zur Rahmenlogik), passt aber nicht zu 10 Einträgen
        val buf = frame(List(10) { 20.0 to 50 }, declared = 997)
        val e = assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(buf)
        }
        assertTrue(e.message!!.contains("Laengenbruch"))
    }

    @Test
    fun `abgebrochener Stream ohne Salvage-Flag wird verworfen`() {
        val full = frame(List(10) { 20.0 to 50 })
        val cut = full.copyOf(7 + 3 * 4) // 4 ganze Eintraege, kein Trailer
        assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(cut, allowPartial = false)
        }
    }

    @Test
    fun `Salvage – abgebrochener Stream liefert ganze Eintraege`() {
        val records = List(10) { i -> (15.0 + i) to (40 + i) }
        val full = frame(records)
        // Schnitt mitten im 5. Tupel: 4 ganze Eintraege + 1 Byte
        val cut = full.copyOf(7 + 3 * 4 + 1)
        val out = HistoryClient.decodeHistory(cut, allowPartial = true)
        assertEquals(4, out.size)
        assertEquals(15.0, out[0]!!.first, 1e-9)
        assertEquals(18.0, out[3]!!.first, 1e-9)
    }

    @Test
    fun `Salvage – Schnitt im Trailer laesst Eintraege unberuehrt`() {
        val records = List(6) { i -> (20.0 + i) to 55 }
        val full = frame(records)
        // Trailer: CS + erstes 0x66 angekommen, zweites fehlt
        val cut = full.copyOf(full.size - 1)
        val out = HistoryClient.decodeHistory(cut, allowPartial = true)
        assertEquals(6, out.size)
        assertEquals(25.0, out[5]!!.first, 1e-9)
    }

    @Test
    fun `Salvage – nur Header ohne Eintraege wirft Fehler`() {
        val headerOnly = frame(emptyList()).copyOf(7)
        val e = assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(headerOnly, allowPartial = true)
        }
        assertTrue(e.message!!.contains("verwertbare"))
    }

    @Test
    fun `unplausible Werte werden zu Luecken`() {
        val good = 21.0 to 50
        val badHumidity = 20.0 to 200 // 200 % gibt es nicht
        val badTemp = 500.0 to 30 // 500 °C gibt es nicht
        val out = HistoryClient.decodeHistory(frame(listOf(badHumidity, good, badTemp)))
        assertEquals(3, out.size)
        assertNull(out[0])
        assertEquals(21.0, out[1]!!.first, 1e-9)
        assertNull(out[2])
    }

    @Test
    fun `Ausreisser verschiebt aeltere Werte nicht (Issue 1)`() {
        // neueste zuerst: Index i = Minute i vor der Anfrage
        val out = HistoryClient.decodeHistory(
            frame(listOf(20.0 to 50, 20.1 to 51, 500.0 to 30, 20.3 to 53, 20.4 to 54))
        )
        assertEquals(5, out.size)
        assertNull(out[2])
        assertEquals(20.3, out[3]!!.first, 1e-9)
        assertEquals(54, out[4]!!.second)
    }

    @Test
    fun `nur unplausible Werte wirft Fehler`() {
        assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(frame(listOf(500.0 to 30, 20.0 to 200)))
        }
    }

    @Test
    fun `defekter Rahmen wirft Fehler`() {
        assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(byteArrayOf(0x01, 0x02, 0x03))
        }
        assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(ByteArray(0))
        }
    }

    @Test
    fun `unsinnige Laengenangabe wird verworfen`() {
        // declared % 3 != 1 (hier 12), also kein gueltiger Rahmen
        val buf = byteArrayOf(
            0xCC.toByte(), 0xCC.toByte(), 0x01,
            12, 0, 0, 0x00,
            0x66, 0x66,
        )
        val e = assertThrows(HistoryException::class.java) {
            HistoryClient.decodeHistory(buf)
        }
        assertTrue(e.message!!.contains("Unsinnige"))
    }
}
