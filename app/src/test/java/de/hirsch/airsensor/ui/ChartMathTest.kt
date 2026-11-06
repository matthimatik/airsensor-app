package de.hirsch.airsensor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ChartMathTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val berlin = TimeZone.getTimeZone("Europe/Berlin")

    @Test
    fun `zoom um die Mitte halbiert das Fenster symmetrisch`() {
        val w = TimeWindow(0, 10 * day)
        val z = w.zoomPan(2f, 0f, 0.5f, 30 * min, -100 * day, 100 * day)
        assertEquals(5 * day, z.spanMs)
        assertEquals(5 * day / 2, z.startMs)
    }

    @Test
    fun `zoom am rechten Rand haelt das Ende fest`() {
        val w = TimeWindow(0, 10 * day)
        val z = w.zoomPan(2f, 0f, 1f, 30 * min, -100 * day, 10 * day)
        assertEquals(10 * day, z.endMs)
        assertEquals(5 * day, z.spanMs)
    }

    @Test
    fun `verschieben in die Zukunft endet bei jetzt`() {
        val w = TimeWindow(0, day)
        val z = w.zoomPan(1f, -5f, 0.5f, 30 * min, -10 * day, 2 * day)
        assertEquals(2 * day, z.endMs)
        assertEquals(day, z.spanMs)
    }

    @Test
    fun `verschieben in die Vergangenheit stoppt am aeltesten Wert`() {
        val w = TimeWindow(0, day)
        val z = w.zoomPan(1f, 50f, 0.5f, 30 * min, -3 * day, 2 * day)
        assertEquals(-3 * day, z.startMs)
    }

    @Test
    fun `zoom ist nach innen und aussen begrenzt`() {
        val w = TimeWindow(0, day)
        assertEquals(30 * min, w.zoomPan(1000f, 0f, 0.5f, 30 * min, -10 * day, 10 * day).spanMs)
        val out = w.zoomPan(0.001f, 0f, 0.5f, 30 * min, -2 * day, 3 * day)
        assertEquals(TimeWindow(-2 * day, 3 * day), out)
    }

    @Test
    fun `fenster am jetzt-Rand ist live`() {
        val now = 1_000 * day
        assertNull(ChartViewport.of(TimeWindow(now - day, now - 30_000), now).endMs)
        assertEquals(now - hour, ChartViewport.of(TimeWindow(now - day, now - hour), now).endMs)
        assertEquals(TimeWindow(now - day, now), ChartViewport(day).window(now))
    }

    @Test
    fun `live fenster mit Vorlauf in die Zukunft`() {
        val now = 1_000 * day
        val lead = 4 * hour
        val vp = ChartViewport(day, futureMs = lead)
        assertEquals(TimeWindow(now - day + lead, now + lead), vp.window(now))
        // Geste endet am Vorlauf-Rand -> bleibt live mit Vorlauf
        assertEquals(vp, ChartViewport.of(TimeWindow(now - day + lead + 20_000, now + lead + 20_000), now, lead))
        // verschoben in die Zukunft -> festes Ende
        assertEquals(now + 10 * hour, ChartViewport.of(TimeWindow(now, now + 10 * hour), now, lead).endMs)
    }

    @Test
    fun `vorlauf ist ein Sechstel, hoechstens 24 h`() {
        assertEquals(4 * hour, forecastLeadMs(day))
        assertEquals(day, forecastLeadMs(7 * day))
        assertEquals(day, forecastLeadMs(365 * day))
    }

    @Test
    fun `bucket waechst mit dem Zeitraum`() {
        assertEquals(min, bucketFor(day))
        assertEquals(10 * min, bucketFor(7 * day))
        assertEquals(30 * min, bucketFor(30 * day))
        assertEquals(6 * hour, bucketFor(365 * day))
        assertTrue(365 * day / bucketFor(365 * day) <= 1500)
    }

    @Test
    fun `abfrage hat Vorrat und ist am Bucket ausgerichtet`() {
        val w = TimeWindow(1_000 * day + 1234, 1_007 * day + 1234)
        val q = ChartQuery.of(w)
        assertEquals(0L, q.fromMs % q.bucketMs)
        assertEquals(0L, q.toMs % q.bucketMs)
        assertTrue(q.fromMs <= w.startMs - w.spanMs / 2)
        assertTrue(q.toMs >= w.endMs + w.spanMs / 2)
        // kleine Verschiebung -> gleiche Abfrage (kein Nachladen)
        val shifted = TimeWindow(w.startMs + 5 * min, w.endMs + 5 * min)
        assertEquals(q, ChartQuery.of(shifted))
    }

    @Test
    fun `ticks liegen auf runden Ortszeiten`() {
        val cal = Calendar.getInstance(berlin).apply {
            set(2026, Calendar.NOVEMBER, 6, 13, 17, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val ticks = timeTicks(TimeWindow(start, start + day), maxTicks = 5, zone = berlin)
        assertEquals(6 * hour, ticks.stepMs)
        val hours = ticks.ticksMs.map {
            Calendar.getInstance(berlin).apply { timeInMillis = it }.get(Calendar.HOUR_OF_DAY)
        }
        assertEquals(listOf(18, 0, 6, 12), hours)
        assertTrue(isLocalMidnight(ticks.ticksMs[1], berlin))
    }

    @Test
    fun `tagesticks bleiben ueber die Zeitumstellung auf Mitternacht`() {
        val cal = Calendar.getInstance(berlin).apply {
            set(2026, Calendar.OCTOBER, 20, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val ticks = timeTicks(TimeWindow(start, start + 20 * day), maxTicks = 6, zone = berlin)
        assertTrue(ticks.ticksMs.isNotEmpty())
        ticks.ticksMs.forEach { assertTrue(isLocalMidnight(it, berlin)) }
    }

    @Test
    fun `achse rundet auf glatte Schritte`() {
        val s = AxisScale.nice(17.3, 21.8, minRange = 2.0)
        assertEquals(1.0, s.step, 1e-9)
        assertEquals(17.0, s.min, 1e-9)
        assertEquals(22.0, s.max, 1e-9)
        val flat = AxisScale.nice(20.0, 20.0, minRange = 2.0)
        assertTrue(flat.max - flat.min >= 2.0)
    }

    @Test
    fun `nebenachse hat runde Schritte und dieselbe Intervallzahl`() {
        // Feuchte 37…88 % neben einer °C-Achse mit 3 Intervallen
        val rh = AxisScale.withIntervals(37.0, 88.0, 3, minRange = 10.0, floorLimit = 0.0, ceilLimit = 100.0)
        assertEquals(listOf(25.0, 50.0, 75.0, 100.0), rh.ticks)
        // wird oben auf 100 % begrenzt, ohne Werte abzuschneiden
        val high = AxisScale.withIntervals(81.0, 99.0, 4, minRange = 10.0, floorLimit = 0.0, ceilLimit = 100.0)
        assertEquals(100.0, high.max, 1e-9)
        assertTrue(high.min <= 81.0)
        assertEquals(4, high.ticks.size - 1)
    }

    @Test
    fun `naechster Punkt per Binaersuche`() {
        val t = listOf(0L, 10L, 20L, 30L)
        assertEquals(0, nearestIndex(t, -5))
        assertEquals(1, nearestIndex(t, 14))
        assertEquals(2, nearestIndex(t, 16))
        assertEquals(3, nearestIndex(t, 99))
        assertEquals(-1, nearestIndex(emptyList(), 5))
    }
}
