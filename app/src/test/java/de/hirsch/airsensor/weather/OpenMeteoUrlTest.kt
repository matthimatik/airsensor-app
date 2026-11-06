package de.hirsch.airsensor.weather

import org.junit.After
import org.junit.Assert.assertEquals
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

    @Test
    fun rangeUrlUsesDotsAndUtcDates() {
        Locale.setDefault(Locale.GERMANY)
        // 2026-10-17 23:30 UTC .. 2026-11-06 00:30 UTC
        val from = 1_792_279_800_000L
        val to = 1_793_925_000_000L

        val url = OpenMeteo.buildRangeUrl(52.12345, 13.12345, from, to)

        assertTrue(url, url.contains("latitude=52.12345"))
        assertTrue(url, url.contains("hourly=temperature_2m,relative_humidity_2m"))
        assertTrue(url, url.contains("start_date=2026-10-17"))
        assertTrue(url, url.contains("end_date=2026-11-06"))
        assertTrue(url, url.contains("timeformat=unixtime"))
    }

    @Test
    fun forecastUrlRequestsTwoDaysHourly() {
        Locale.setDefault(Locale.GERMANY)
        val url = OpenMeteo.buildForecastUrl(48.1374, 11.5755)
        assertTrue(url, url.contains("latitude=48.13740"))
        assertTrue(url, url.contains("hourly=temperature_2m,relative_humidity_2m"))
        assertTrue(url, url.contains("forecast_days=2"))
    }

    @Test
    fun forecastReadingsKeepOnlyNext24Hours() {
        val h = 3_600L
        val now = 10 * h * 1000 + 1_000 // kurz nach 10:00
        val times = (0L..40L).map { it * h }
        val out = OpenMeteo.forecastReadings(
            timesSec = times,
            temps = times.map { if (it == 12 * h) null else 5.0 },
            humidities = times.map { 80.0 },
            nowMs = now,
        )
        // 11:00 … 34:00 = 24 Stunden, davon 12:00 ohne Wert
        assertEquals(23, out.size)
        assertEquals(11 * h * 1000, out.first().fetchedAtMs)
        assertEquals(34 * h * 1000, out.last().fetchedAtMs)
    }

    @Test
    fun hourlyReadingsDropFutureHoursAndNulls() {
        val h = 3_600L
        val out = OpenMeteo.hourlyReadings(
            timesSec = listOf(0, h, 2 * h, 3 * h),
            temps = listOf(10.0, null, 12.0, 13.0),
            humidities = listOf(80.0, 81.0, 82.0, 83.0),
            nowMs = 2 * h * 1000,
        )
        assertEquals(listOf(0L, 2 * h * 1000), out.map { it.fetchedAtMs })
        assertEquals(12.0, out[1].tempC, 1e-9)
        assertEquals(82.0, out[1].humidityPercent, 1e-9)
    }
}
