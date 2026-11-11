package de.hirsch.airsensor.physics

import de.hirsch.airsensor.data.HatchState
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.WindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import kotlin.math.exp

class HeatModelTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val utc = TimeZone.getTimeZone("UTC")

    /** „Wahrer“ Van für die Simulation. */
    private val truth = HeatModel(
        heatPerKw = 2.0, lossClosed = 0.10, lossFan100 = 0.08,
        lossHatchSlight = 0.03, lossHatchOpen = 0.06,
        lossWindowSlight = 0.05, lossWindowOpen = 0.12,
        r2 = 1.0, samples = 0, heatingSamples = 0,
    )

    /**
     * Simuliert [nights] Nächte (19–7 Uhr UTC) im Minutentakt; Zustand
     * wechselt alle 2 h nach Plan, Außentemperatur pendelt 2–8 °C.
     */
    private fun simulate(nights: Int): Triple<List<ClimatePoint>, List<ClimatePoint>, List<VanState>> {
        val plan = listOf(
            VanState(0, heaterKw = 2.0),
            VanState(0),
            VanState(0, heaterKw = 1.5, fanPercent = 50, hatch = HatchState.SLIGHT),
            VanState(0, hatch = HatchState.OPEN),
            VanState(0, heaterKw = 1.1, sideWindow = WindowState.SLIGHT),
            VanState(0, fanPercent = 100, hatch = HatchState.OPEN, sideWindow = WindowState.OPEN),
        )
        val indoor = mutableListOf<ClimatePoint>()
        val outdoor = mutableListOf<ClimatePoint>()
        val states = mutableListOf<VanState>()
        var temp = 15.0
        for (night in 0 until nights) {
            val start = (night * 24 + 19) * hour
            for (m in 0 until 12 * 60) {
                val t = start + m * min
                val tOut = 5.0 + 3.0 * kotlin.math.sin(t / (6.0 * hour) * Math.PI)
                if (m % 120 == 0) states += plan[(night + m / 120) % plan.size].copy(timestampMs = t)
                val s = states.last()
                temp += (truth.heatPerKw * s.heaterKw - truth.lossRate(s) * (temp - tOut)) / 60.0
                if (m % 10 == 0) indoor += ClimatePoint(t, temp, 60.0)
                if (m % 60 == 0) outdoor += ClimatePoint(t, tOut, 80.0)
            }
        }
        return Triple(indoor, outdoor, states)
    }

    @Test
    fun `schaetzung findet die wahren Parameter`() {
        val (indoor, outdoor, states) = simulate(nights = 4)
        val m = estimateHeatModel(indoor, outdoor, states, zone = utc).model
        assertNotNull(m)
        m!!
        assertEquals(2.0, m.heatPerKw, 0.15)
        assertEquals(0.10, m.lossClosed, 0.02)
        assertEquals(0.08, m.lossFan100, 0.03)
        assertEquals(0.06, m.lossHatchOpen, 0.03)
        assertEquals(0.12, m.lossWindowOpen, 0.03)
        assertTrue("R² ${m.r2}", m.r2 > 0.9)
        assertTrue(m.usable)
    }

    @Test
    fun `tagsueber und waehrend des Einschwingens keine Werte`() {
        val (indoor, outdoor, states) = simulate(nights = 1)
        // gleiche Daten um 12 h verschoben -> liegen tagsüber
        val shift = 12 * hour
        val day = estimateHeatModel(
            indoor.map { it.copy(t = it.t + shift) },
            outdoor.map { it.copy(t = it.t + shift) },
            states.map { it.copy(timestampMs = it.timestampMs + shift) },
            zone = utc,
        )
        assertEquals(0, day.samples)
        val night = estimateHeatModel(indoor, outdoor, states, zone = utc)
        // 6 Zustände à 2 h = 72 Werte, je 15 min Einschwingen + Randwerte fallen weg
        assertTrue("${night.samples}", night.samples in 40..60)
    }

    @Test
    fun `vergessener Zustand zaehlt nur 3 h nach dem Einstellen (31)`() {
        // einmal „Heizung an“ gesetzt und dann vergessen: 12 h derselbe Eintrag
        val start = 19 * hour
        val state = VanState(start, heaterKw = 1.5)
        var temp = 10.0
        val indoor = (0 until 12 * 60).mapNotNull { m ->
            temp += (truth.heatPerKw * 1.5 - truth.lossRate(state) * (temp - 5.0)) / 60.0
            if (m % 10 == 0) ClimatePoint(start + m * min, temp, 60.0) else null
        }
        val outdoor = (0..12).map { ClimatePoint(start + it * hour, 5.0, 80.0) }
        val s = estimateHeatModel(indoor, outdoor, listOf(state), zone = utc)
        // 15 min Einschwingen bis 3 h: höchstens ~16 Werte statt ~70
        assertTrue("${s.samples}", s.samples in 10..17)
        // bestätigt alle 2 h (gleiche Einstellung, neuer Eintrag) -> fast alles zählt
        val confirmed = (0 until 6).map { state.copy(timestampMs = start + it * 2 * hour) }
        val c = estimateHeatModel(indoor, outdoor, confirmed, zone = utc)
        assertTrue("${c.samples}", c.samples > 50)
    }

    @Test
    fun `zu wenig Daten - nicht verwendbar`() {
        val (indoor, outdoor, states) = simulate(nights = 1)
        val m = estimateHeatModel(indoor, outdoor, states, zone = utc).model
        assertNotNull(m)
        assertFalse(m!!.usable) // < 144 Werte
    }

    @Test
    fun `ohne Zustand keine Schaetzung`() {
        val (indoor, outdoor, _) = simulate(nights = 2)
        val s = estimateHeatModel(indoor, outdoor, emptyList(), zone = utc)
        assertNull(s.model)
        assertEquals(0, s.samples)
    }

    @Test
    fun `vorhersage zur Zieltemperatur passt zur Exponentialloesung`() {
        val closed = VanState(0)
        // b = 0,1/h, a = 2 K/h je kW: bei 1,5 kW und 5 °C außen Endtemperatur 35 °C
        assertEquals(35.0, truth.equilibrium(5.0, 1.5, closed), 1e-9)
        val h = truth.hoursToTarget(10.0, 20.0, 5.0, 1.5, closed)!!
        val reached = 35.0 + (10.0 - 35.0) * exp(-0.1 * h)
        assertEquals(20.0, reached, 1e-9)
        // Leistung für genau diese Zeit ist wieder 1,5 kW
        assertEquals(1.5, truth.powerToReach(10.0, 20.0, 5.0, h, closed), 1e-9)
        // Halten von 20 °C bei 5 °C: 0,1·15/2 = 0,75 kW
        assertEquals(0.75, truth.holdPower(20.0, 5.0, closed), 1e-9)
        // unerreichbar: 1,1 kW bei offenem Fenster -> Endtemperatur < 20 °C
        assertNull(truth.hoursToTarget(10.0, 30.0, 5.0, 1.1, VanState(0, sideWindow = WindowState.OPEN)))
    }

    @Test
    fun `lueftung erhoeht die Verlustrate`() {
        val open = VanState(0, fanPercent = 50, hatch = HatchState.OPEN, sideWindow = WindowState.SLIGHT)
        assertEquals(0.10 + 0.04 + 0.06 + 0.05, truth.lossRate(open), 1e-9)
        assertEquals(10.0, truth.timeConstantH, 1e-9)
        assertEquals(50.0, truth.lossWattPerK, 1e-9)
    }

    // ---- Heizplan (#22) -------------------------------------------------------

    private val cfg = VanConfig(targetTempC = 20.0, minHeaterKw = 1.1, maxHeaterKw = 2.0, heatUpMinutes = 60.0)

    @Test
    fun `heizplan erreicht das Ziel in der Aufheizzeit`() {
        // 15 -> 20 °C in 3 h bei 5 °C außen, geschlossen: ≈ 1,5 kW (im Stellbereich)
        val slow = cfg.copy(heatUpMinutes = 180.0)
        val plan = truth.heatingPlan(15.0, 5.0, VanState(0), slow)
        val exact = truth.powerToReach(15.0, 20.0, 5.0, 3.0, VanState(0))
        assertTrue("$exact", exact in 1.1..2.0)
        assertEquals(Math.round(exact * 10) / 10.0, plan.kw, 1e-9)
        assertTrue(plan.reason, plan.reason.startsWith("Wärmemodell: ca.") && plan.reason.contains("bis 20 °C"))
        // in 1 h bräuchte es 3,1 kW -> auf Maximum 2,0 kW begrenzt, dauert dann länger
        val fast = truth.heatingPlan(15.0, 5.0, VanState(0), cfg)
        assertEquals(2.0, fast.kw, 1e-9)
        assertTrue(fast.reason, fast.reason.contains("bei 2,0 kW") || fast.reason.contains("bei 2.0 kW"))
    }

    @Test
    fun `heizplan haelt das Ziel oder schaltet ab`() {
        // am Ziel, 5 °C außen: Halten 0,75 kW < 1,1 kW, aber > Hälfte -> kleinste Stufe
        assertEquals(1.1, truth.heatingPlan(20.0, 5.0, VanState(0), cfg).kw, 1e-9)
        // 15 °C außen: Halten 0,25 kW -> aus
        assertEquals(0.0, truth.heatingPlan(20.5, 15.0, VanState(0), cfg).kw, 1e-9)
    }

    @Test
    fun `heizplan meldet unerreichbares Ziel`() {
        val drafty = VanState(0, fanPercent = 100, hatch = HatchState.OPEN, sideWindow = WindowState.OPEN)
        val plan = truth.heatingPlan(5.0, -15.0, drafty, cfg)
        assertEquals(2.0, plan.kw, 1e-9)
        assertTrue(plan.reason, plan.reason.contains("nicht erreichbar"))
    }

    @Test
    fun `recommend uebernimmt den Heizplan`() {
        val plan = HeatingPlan(1.4, "Wärmemodell: Test")
        val rec = recommend(Conditions(15.0, 50.0), Conditions(5.0, 80.0), cfg, plan)
        assertEquals(1.4, rec.heaterKw, 1e-9)
        assertTrue(rec.reasons.contains("Wärmemodell: Test"))
        assertFalse(rec.reasons.any { it.contains("unter dem Ziel") })
    }

    @Test
    fun `lueftungstext stuerzt nicht ab und zeigt Mehrverlust`() {
        // Regression 2026-11-07: „Lüfter 100 %: …“ im Format-String -> Absturz der Einstellungen
        val learned = truth.copy(ventSamples = listOf(10, 0, 10, 0, 10))
        val text = learned.ventEffectSummary()
        assertTrue(text, text.startsWith("Lüfter 100 %: +80 %"))
        assertTrue(text, text.contains("Luke angeklappt: noch keine Daten"))
        assertTrue(text, text.contains("Luke offen: +60 %"))
        assertTrue(text, text.contains("Fenster offen: +120 %"))
        // ohne Daten ebenfalls ohne Absturz
        assertTrue(truth.ventEffectSummary().contains("noch keine Daten"))
    }

    @Test
    fun `ridge liefert Null fuer ungenutzte Spalten`() {
        val x = (1..50).map { doubleArrayOf(it.toDouble(), 0.0) }
        val y = (1..50).map { 3.0 * it }
        val th = ridgeRegression(x, y, lambda = 1e-6)!!
        assertEquals(3.0, th[0], 1e-6)
        assertEquals(0.0, th[1], 1e-12)
    }
}
