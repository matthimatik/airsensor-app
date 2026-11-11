package de.hirsch.airsensor.physics

import de.hirsch.airsensor.data.VanState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class StateCheckTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val utc = TimeZone.getTimeZone("UTC")
    private val night = (10 * 24 + 22) * hour // 22:00 UTC
    private val day = (10 * 24 + 13) * hour // 13:00 UTC

    /** 5-min-Werte der letzten Stunde mit Steigung [kPerH], Endwert [end]. */
    private fun trend(now: Long, kPerH: Double, end: Double = 18.0) =
        (0..12).map { i ->
            val t = now - (12 - i) * 5 * min
            ClimatePoint(t, end - kPerH * (now - t) / hour.toDouble(), 50.0)
        }

    private val heaterOn = VanState(0, heaterKw = 1.5)
    private val heaterOff = VanState(0)

    private fun check(state: VanState, indoor: List<ClimatePoint>, now: Long, outdoor: Double? = 5.0) =
        checkStateAgainstTemperature(state.copy(timestampMs = now - 2 * hour), indoor, outdoor, now, utc)

    @Test
    fun `steigung der Ausgleichsgeraden`() {
        assertEquals(-2.0, slopePerHour(trend(night, -2.0)), 1e-9)
    }

    @Test
    fun `heizung an, aber es wird deutlich kaelter`() {
        val msg = check(heaterOn, trend(night, -2.0), night)
        assertNotNull(msg)
        assertTrue(msg!!, msg.contains("Ist sie aus?") && msg.contains("2,0 K") || msg.contains("2.0 K"))
    }

    @Test
    fun `heizung an und es wird waermer - plausibel`() {
        assertNull(check(heaterOn, trend(night, 1.0), night))
        // leichtes Abkühlen (Thermostat-Pendeln) ist noch kein Widerspruch
        assertNull(check(heaterOn, trend(night, -1.0), night))
    }

    @Test
    fun `heizung aus, nachts deutlich waermer - laeuft sie`() {
        val msg = check(heaterOff, trend(night, 2.5), night)
        assertNotNull(msg)
        assertTrue(msg!!, msg.contains("Läuft sie?"))
    }

    @Test
    fun `heizung aus, tagsueber waermer - Sonne, kein Hinweis`() {
        assertNull(check(heaterOff, trend(day, 2.5), day))
    }

    @Test
    fun `keine Pruefung kurz nach dem Einstellen`() {
        val justSet = heaterOn.copy(timestampMs = night - 20 * min)
        assertNull(checkStateAgainstTemperature(justSet, trend(night, -3.0), 5.0, night, utc))
    }

    @Test
    fun `zu wenige Werte oder draussen nicht kaelter - kein Hinweis`() {
        assertNull(check(heaterOn, trend(night, -3.0).takeLast(4), night))
        assertNull(check(heaterOn, trend(night, -3.0), night, outdoor = 17.0))
    }
}
