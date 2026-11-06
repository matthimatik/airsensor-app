package de.hirsch.airsensor.physics

import org.junit.Assert.assertEquals
import org.junit.Test

class MoldRiskTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour

    private fun pts(start: Long, n: Int, step: Long, temp: Double, rh: Double) =
        (0 until n).map { ClimatePoint(start + it * step, temp, rh) }

    @Test
    fun `feuchte Zeit und Abdeckung im Zeitraum`() {
        // 6 h trocken, dann 3 h feucht, 10-min-Raster
        val indoor = pts(0, 36, 10 * min, 20.0, 50.0) + pts(6 * hour, 18, 10 * min, 20.0, 75.0)
        val s = moldStats(indoor, ClimateAssessment.EMPTY, 0, day, rhThreshold = 70.0)
        assertEquals(3 * hour, s.humidMs)
        assertEquals(9 * hour, s.coveredMs)
        assertEquals(1.0 / 3, s.humidShare, 1e-9)
    }

    @Test
    fun `schwelle ist inklusive und einstellbar`() {
        val indoor = pts(0, 6, 10 * min, 20.0, 70.0)
        assertEquals(hour, moldStats(indoor, ClimateAssessment.EMPTY, 0, day, 70.0).humidMs)
        assertEquals(0L, moldStats(indoor, ClimateAssessment.EMPTY, 0, day, 71.0).humidMs)
    }

    @Test
    fun `kondensatdauer kommt aus der Bewertung`() {
        val a = ClimateAssessment(emptyList(), listOf(Interval(hour, 3 * hour)))
        val s = moldStats(pts(0, 24, 10 * min, 20.0, 50.0), a, 0, day, 70.0)
        assertEquals(2 * hour, s.condensationMs)
    }

    @Test
    fun `woche gegen Vorwoche`() {
        val now = 14 * day
        // Vorwoche: 1 Tag feucht; diese Woche: 2 Tage feucht (Stundenraster)
        val indoor = pts(0, 7 * 24, hour, 20.0, 50.0).mapIndexed { i, p ->
            if (i < 24) p.copy(rh = 80.0) else p
        } + pts(7 * day, 7 * 24, hour, 20.0, 50.0).mapIndexed { i, p ->
            if (i < 48) p.copy(rh = 80.0) else p
        }
        // 18 °C außen: Taupunkt innen (20 °C/80 % ≈ 16,4 °C) bleibt > 1 K darunter
        val outdoor = pts(0, 14 * 24, hour, 18.0, 50.0)
        val m = moldSummary(indoor, outdoor, VanConfig(), now)
        assertEquals(2 * day, m.current.humidMs)
        assertEquals(day, m.previous.humidMs)
        assertEquals(0L, m.current.condensationMs)
    }

    @Test
    fun `ohne Daten keine Anteile`() {
        val s = moldStats(emptyList(), ClimateAssessment.EMPTY, 0, day, 70.0)
        assertEquals(0.0, s.humidShare, 0.0)
    }
}
