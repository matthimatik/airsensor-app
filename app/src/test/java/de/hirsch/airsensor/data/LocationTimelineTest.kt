package de.hirsch.airsensor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationTimelineTest {

    private val h = 3_600_000L

    // Berlin, ~1 km daneben, München
    private val berlin = 52.5200 to 13.4050
    private val berlinNear = 52.5290 to 13.4050
    private val munich = 48.1374 to 11.5755

    private fun fix(t: Long, p: Pair<Double, Double>) = LocationFix(t, p.first, p.second)

    @Test
    fun `ohne Standorte keine Abschnitte`() {
        assertTrue(LocationTimeline.segments(emptyList(), 0, 10 * h).isEmpty())
    }

    @Test
    fun `ein Standort gilt fuer den ganzen Zeitraum auch davor`() {
        val s = LocationTimeline.segments(listOf(fix(5 * h, berlin)), 0, 10 * h)
        assertEquals(1, s.size)
        assertEquals(0L, s[0].fromMs)
        assertEquals(10 * h, s[0].toMs)
        assertEquals(berlin.first, s[0].latitude, 1e-9)
    }

    @Test
    fun `ortswechsel teilt den Zeitraum beim neuen Fix`() {
        val s = LocationTimeline.segments(listOf(fix(1 * h, berlin), fix(6 * h, munich)), 0, 10 * h)
        assertEquals(2, s.size)
        assertEquals(LocationSegment(0, 6 * h, berlin.first, berlin.second), s[0])
        assertEquals(LocationSegment(6 * h, 10 * h, munich.first, munich.second), s[1])
    }

    @Test
    fun `nahe Standorte werden zusammengefasst`() {
        val fixes = listOf(fix(1 * h, berlin), fix(3 * h, berlinNear), fix(6 * h, munich))
        val s = LocationTimeline.segments(fixes, 0, 10 * h)
        assertEquals(2, s.size)
        assertEquals(6 * h, s[0].toMs)
    }

    @Test
    fun `abschnitte ausserhalb des Zeitraums fallen weg`() {
        val fixes = listOf(fix(1 * h, berlin), fix(6 * h, munich))
        val s = LocationTimeline.segments(fixes, 7 * h, 9 * h)
        assertEquals(listOf(LocationSegment(7 * h, 9 * h, munich.first, munich.second)), s)
    }

    @Test
    fun `abstand berlin muenchen etwa 504 km`() {
        val d = LocationTimeline.distanceMeters(berlin.first, berlin.second, munich.first, munich.second)
        assertEquals(504_000.0, d, 3_000.0)
    }
}
