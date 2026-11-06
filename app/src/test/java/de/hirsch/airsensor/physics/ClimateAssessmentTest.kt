package de.hirsch.airsensor.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClimateAssessmentTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val cfg = VanConfig()

    // innen feucht (20 °C/70 % ≈ 12,1 g/m³), außen trocken (5 °C/60 % ≈ 4,1 g/m³)
    private val humidIn = 20.0 to 70.0
    private val dryOut = 5.0 to 60.0
    // innen trocken genug (20 °C/30 % ≈ 5,2 g/m³)
    private val okIn = 20.0 to 30.0

    private fun pts(start: Long, n: Int, step: Long, v: Pair<Double, Double>) =
        (0 until n).map { ClimatePoint(start + it * step, v.first, v.second) }

    @Test
    fun `kriterien stimmen mit recommend ueberein`() {
        val i = Conditions(humidIn.first, humidIn.second)
        val o = Conditions(dryOut.first, dryOut.second)
        val rec = recommend(i, o, cfg)
        assertEquals(rec.ventilationWorthwhile, isVentilationWorthwhile(i, o, cfg))
        assertEquals(rec.condensationRisk, isCondensationRisk(i, o, cfg))
    }

    @Test
    fun `feucht innen, trocken aussen - durchgehendes Lueftungsfenster`() {
        val indoor = pts(0, 6, 10 * min, humidIn)
        val outdoor = pts(0, 2, hour, dryOut)
        val a = assessClimate(indoor, outdoor, cfg)
        assertEquals(1, a.ventilation.size)
        assertEquals(-5 * min, a.ventilation[0].fromMs)
        assertEquals(55 * min, a.ventilation[0].toMs)
        assertTrue(a.ventilationAt(30 * min))
    }

    @Test
    fun `wechsel teilt in zwei Abschnitte`() {
        val indoor = pts(0, 3, 10 * min, humidIn) + pts(30 * min, 3, 10 * min, okIn) + pts(60 * min, 3, 10 * min, humidIn)
        val a = assessClimate(indoor, pts(0, 3, hour, dryOut), cfg)
        assertEquals(2, a.ventilation.size)
        assertFalse(a.ventilationAt(40 * min))
        // [-5,25) beschnitten auf ab 0 = 25 min, plus [55,85) = 30 min
        assertEquals(55 * min, a.ventilationMs(0, 2 * hour))
    }

    @Test
    fun `datenluecke wird nicht ueberbrueckt`() {
        val indoor = pts(0, 3, 10 * min, humidIn) + pts(3 * hour, 3, 10 * min, humidIn)
        val a = assessClimate(indoor, pts(0, 5, hour, dryOut), cfg)
        assertEquals(2, a.ventilation.size)
    }

    @Test
    fun `ohne passenden Aussenwert keine Bewertung`() {
        val indoor = pts(0, 3, 10 * min, humidIn)
        val outdoor = pts(10 * hour, 2, hour, dryOut)
        assertEquals(ClimateAssessment.EMPTY, assessClimate(indoor, outdoor, cfg))
    }

    @Test
    fun `kondensatgefahr wenn Taupunkt innen an Aussentemperatur`() {
        // innen 15 °C/85 % -> Taupunkt ≈ 12,5 °C; außen 12 °C -> Gefahr
        val indoor = pts(0, 3, 10 * min, 15.0 to 85.0)
        val a = assessClimate(indoor, pts(0, 2, hour, 12.0 to 95.0), cfg)
        assertEquals(30 * min, a.condensationMs(-hour, hour))
        assertTrue(a.condensationAt(10 * min))
    }

    @Test
    fun `dauer wird auf den Ausschnitt beschnitten`() {
        val a = ClimateAssessment(listOf(Interval(0, 10 * min)), emptyList())
        assertEquals(5 * min, a.ventilationMs(5 * min, hour))
    }
}
