package de.hirsch.airsensor.weather

import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * Regression: die URL darf nie den Dezimaltrenner der Default-Locale nutzen.
 * Auf deutschen Handys ergab das "latitude=52,12345" -> Open-Meteo HTTP 400.
 */
class OpenMeteoUrlTest {

    private lateinit var savedLocale: Locale

    @Before
    fun rememberLocale() {
        savedLocale = Locale.getDefault()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun buildUrlUsesDotDecimalSeparatorUnderGermanLocale() {
        Locale.setDefault(Locale.GERMANY)

        val url = OpenMeteo.buildUrl(52.12345, 13.12345)

        assertTrue("Punkt als Dezimaltrenner erwartet: $url", url.contains("latitude=52.12345"))
        assertTrue("Punkt als Dezimaltrenner erwartet: $url", url.contains("longitude=13.12345"))
        assertTrue("kein Komma in den Koordinaten: $url", !url.contains("52,12345"))
    }

    @Test
    fun buildUrlContainsRequiredParameters() {
        Locale.setDefault(Locale.GERMANY)

        val url = OpenMeteo.buildUrl(48.1374, 11.5755)

        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?"))
        assertTrue(url.contains("current=temperature_2m,relative_humidity_2m"))
        assertTrue(url.contains("timezone=auto"))
    }
}
