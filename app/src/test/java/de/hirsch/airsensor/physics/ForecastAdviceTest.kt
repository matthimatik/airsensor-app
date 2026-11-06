package de.hirsch.airsensor.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Werte (AF g/m³ / Taupunkt °C): 20/60 → 10,35/12,0 · 15/60 → 7,68 ·
 * 12/80 → Taupunkt-Nähe · 15/85 → Taupunkt 12,5 · 22/35 → 6,78 · 21/40 → 7,31
 */
class ForecastAdviceTest {

    private val h = 60 * 60_000L
    private val now = 1_000 * h
    private val cfg = VanConfig()
    private val fmt: (Long) -> String = { "T+${(it - now) / h}" }

    private fun c(t: Double, rh: Double) = Conditions(t, rh)
    private fun fc(vararg hours: Pair<Int, Pair<Double, Double>>) =
        hours.map { (dh, v) -> ClimatePoint(now + dh * h, v.first, v.second) }

    private fun advice(indoor: Conditions, outNow: Conditions?, forecast: List<ClimatePoint>) =
        forecastAdvice(indoor, outNow, forecast, cfg, now, fmt)

    @Test
    fun `ohne Vorhersage im Horizont keine Vorausschau`() {
        assertNull(advice(c(20.0, 60.0), c(15.0, 60.0), fc(-1 to (10.0 to 80.0), 13 to (10.0 to 80.0))))
    }

    @Test
    fun `kommende Kondensatgefahr - jetzt noch lueften`() {
        val a = advice(c(20.0, 60.0), c(15.0, 60.0), fc(1 to (14.0 to 60.0), 2 to (12.0 to 80.0)))!!
        assertEquals(now + 2 * h, a.condensationStartsAt)
        assertTrue(a.ventilateNowBeforeRisk)
        assertTrue(a.reasons.toString(), a.reasons.any { it.startsWith("Jetzt lüften") && it.contains("T+2") })
    }

    @Test
    fun `bestehende Gefahr laesst nach`() {
        val a = advice(c(15.0, 85.0), c(12.0, 95.0), fc(1 to (12.0 to 95.0), 2 to (15.0 to 60.0)))!!
        assertNull(a.condensationStartsAt)
        assertEquals(now + 2 * h, a.condensationEndsAt)
        assertFalse(a.condensationPersists)
    }

    @Test
    fun `bestehende Gefahr haelt an`() {
        val a = advice(c(15.0, 85.0), c(12.0, 95.0), fc(1 to (10.0 to 80.0), 6 to (10.0 to 80.0)))!!
        assertTrue(a.condensationPersists)
        assertTrue(a.reasons.first().contains("hält"))
    }

    @Test
    fun `bestes Lueftungsfenster spaeter`() {
        val a = advice(
            c(20.0, 60.0), c(20.0, 55.0),
            fc(1 to (20.0 to 50.0), 3 to (22.0 to 35.0), 5 to (21.0 to 40.0)),
        )!!
        assertEquals(now + 3 * h, a.bestVentilationAt)
        assertEquals(3.57, a.bestVentilationDeltaAf!!, 0.05)
        assertTrue(a.reasons.toString(), a.reasons.any { it.startsWith("Bestes Lüftungsfenster: ca. T+3") })
        assertNull(a.condensationStartsAt)
    }

    @Test
    fun `jetzt ist das beste Fenster`() {
        val a = advice(c(20.0, 60.0), c(22.0, 35.0), fc(1 to (21.0 to 40.0), 2 to (20.0 to 50.0)))!!
        assertTrue(a.reasons.toString(), a.reasons.any { it.startsWith("Jetzt ist das beste Lüftungsfenster") })
    }

    @Test
    fun `lueften lohnt kaum`() {
        val a = advice(c(20.0, 60.0), c(20.0, 55.0), fc(1 to (20.0 to 55.0), 2 to (20.0 to 50.0)))!!
        assertNull(a.bestVentilationAt)
        assertTrue(a.reasons.toString(), a.reasons.any { it.contains("lohnt Lüften laut Vorhersage kaum") })
    }

    @Test
    fun `ohne aktuellen Aussenwert trotzdem Vorausschau`() {
        val a = advice(c(20.0, 60.0), null, fc(2 to (12.0 to 80.0)))!!
        assertEquals(now + 2 * h, a.condensationStartsAt)
        assertFalse(a.ventilateNowBeforeRisk)
    }
}
