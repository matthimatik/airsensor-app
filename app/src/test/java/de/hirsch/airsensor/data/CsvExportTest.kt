package de.hirsch.airsensor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class CsvExportTest {

    private val csv = CsvFormat(TimeZone.getTimeZone("Europe/Berlin"))

    // 2026-11-06 17:41 UTC = 18:41 MEZ
    private val t = 1_793_986_860_000L

    @Test
    fun `kopfzeile hat vierzehn Spalten`() {
        assertEquals(14, csv.header().split(";").size)
    }

    @Test
    fun `zustandszeile`() {
        val row = csv.row(VanState(t, 1.4, 40, HatchState.SLIGHT, WindowState.CLOSED)).split(";")
        assertEquals(14, row.size)
        assertEquals("zustand", row[2])
        assertEquals(listOf("1,4", "40", "angeklappt", "zu"), row.subList(10, 14))
    }

    @Test
    fun `messwert mit Dezimalkomma und Ortszeit`() {
        val row = csv.row(Measurement(t, MeasurementKind.INDOOR_HISTORY, 20.2, 55.0, 100)).split(";")
        assertEquals(14, row.size)
        assertEquals("06.11.2026 18:41", row[0])
        assertEquals("2026-11-06T17:41:00Z", row[1])
        assertEquals("innen_sensor", row[2])
        assertEquals("20,2", row[3])
        assertEquals("55", row[4])
        assertTrue(row[5], row[5].matches(Regex("""\d+,\d\d""")))
        assertEquals("10,9", row[6]) // Taupunkt 20,2 °C / 55 %
        assertEquals("100", row[7])
        assertEquals("", row[8])
    }

    @Test
    fun `aussenwert ohne Batterie, negative Temperatur`() {
        val row = csv.row(Measurement(t, MeasurementKind.OUTDOOR, -3.5, 90.0)).split(";")
        assertEquals("aussen", row[2])
        assertEquals("-3,5", row[3])
        assertEquals("", row[7])
    }

    @Test
    fun `standortzeile`() {
        val row = csv.row(LocationFix(t, 52.52, 13.405)).split(";")
        assertEquals(14, row.size)
        assertEquals("standort", row[2])
        assertEquals("", row[3])
        assertEquals("52,52000", row[8])
        assertEquals("13,40500", row[9])
    }

    @Test
    fun `messwerte und Standorte chronologisch gemischt`() {
        val m = listOf(
            Measurement(t, MeasurementKind.OUTDOOR, 9.0, 94.0),
            Measurement(t + 120_000, MeasurementKind.INDOOR_LIVE, 20.0, 55.0),
        )
        val f = listOf(LocationFix(t + 60_000, 52.5, 13.4))
        val s = listOf(VanState(t + 90_000, heaterKw = 1.1))
        val kinds = csv.rows(m, f, s).map { it.split(";")[2] }
        assertEquals(listOf("aussen", "standort", "zustand", "innen_live"), kinds)
    }
}
