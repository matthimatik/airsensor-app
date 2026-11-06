package de.hirsch.airsensor.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicsTest {

    private fun assertClose(expected: Double, actual: Double, tol: Double, msg: String = "") {
        assertEquals(msg, expected, actual, tol)
    }

    @Test
    fun `saturierungsdampfdruck bei 0 und 20 Grad`() {
        // WMO-Referenzwerte (über Wasser)
        assertClose(6.11, saturationVaporPressure(0.0), 0.02)
        assertClose(23.37, saturationVaporPressure(20.0), 0.05)
    }

    @Test
    fun `taupunkt 20 Grad 50 Prozent`() {
        assertClose(9.26, dewPoint(20.0, 50.0), 0.1)
    }

    @Test
    fun `taupunkt 100 Prozent ist die Lufttemperatur`() {
        assertClose(20.0, dewPoint(20.0, 100.0), 1e-9)
        assertClose(-5.0, dewPoint(-5.0, 100.0), 1e-9)
    }

    @Test
    fun `absolute Feuchte 20 Grad 50 Prozent`() {
        // Referenz: ~8.6 g/m³
        assertClose(8.62, absoluteHumidity(20.0, 50.0), 0.05)
    }

    @Test
    fun `absolute Feuchte bei kalter Trockenluft`() {
        // 0 °C, 50 % -> 216.7 * (0.5 * 6.112) / 273.15 = 2.42 g/m³
        assertClose(2.42, absoluteHumidity(0.0, 50.0), 0.05)
    }

    @Test
    fun `absolute Feuchte steigt mit Temperatur bei gleicher rF`() {
        val cold = absoluteHumidity(5.0, 60.0)
        val warm = absoluteHumidity(25.0, 60.0)
        assertTrue("25 °C muss feuchter sein als 5 °C", warm > cold)
    }

    @Test
    fun `Taupunkt nie ueber der Lufttemperatur`() {
        for (ti in -20..45 step 5) {
            val t = ti.toDouble()
            for (rhi in 10..100 step 10) {
                val rh = rhi.toDouble()
                assertTrue(
                    "Td($t,$rh) muss <= $t sein",
                    dewPoint(t, rh) <= t + 1e-6
                )
            }
        }
    }

    @Test
    fun `Conditions leitet Werte ab`() {
        val c = Conditions(tempC = 20.0, relativeHumidity = 50.0)
        assertClose(8.62, c.absoluteHumidity, 0.05)
        assertClose(9.26, c.dewPoint, 0.1)
    }
}
