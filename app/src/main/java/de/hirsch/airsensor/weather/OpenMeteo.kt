package de.hirsch.airsensor.weather

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class OutdoorReading(
    val tempC: Double,
    val humidityPercent: Double,
    val fetchedAtMs: Long,
)

/**
 * Außenwerte über Open-Meteo (kostenlos, ohne API-Key).
 *
 * Dokumentation: https://open-meteo.com/en/docs
 */
object OpenMeteo {

    // Locale.US zwingt Punkt als Dezimaltrenner – die deutsche Default-Locale
    // des Handys würde "52,12345" liefern und Open-Meteo antwortet HTTP 400.
    fun buildUrl(latitude: Double, longitude: Double): String =
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=%.5f&longitude=%.5f".format(Locale.US, latitude, longitude) +
            "&current=temperature_2m,relative_humidity_2m" +
            "&timezone=auto"

    /** Stündliche Vorhersage ab heute (2 Kalendertage decken immer 24 h ab). */
    fun buildForecastUrl(latitude: Double, longitude: Double): String =
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=%.5f&longitude=%.5f".format(Locale.US, latitude, longitude) +
            "&hourly=temperature_2m,relative_humidity_2m" +
            "&forecast_days=2&timeformat=unixtime&timezone=GMT"

    /** Vorhersagehorizont (#16). */
    const val FORECAST_HORIZON_MS = 24 * 60 * 60_000L

    /**
     * Nur künftige Stunden in (nowMs, nowMs + horizonMs], ohne `null`-Werte.
     */
    internal fun forecastReadings(
        timesSec: List<Long>,
        temps: List<Double?>,
        humidities: List<Double?>,
        nowMs: Long,
        horizonMs: Long = FORECAST_HORIZON_MS,
    ): List<OutdoorReading> =
        timesSec.indices.mapNotNull { i ->
            val t = timesSec[i] * 1000
            val temp = temps.getOrNull(i)
            val hum = humidities.getOrNull(i)
            if (t <= nowMs || t > nowMs + horizonMs || temp == null || hum == null) null
            else OutdoorReading(tempC = temp, humidityPercent = hum, fetchedAtMs = t)
        }

    /**
     * Holt die stündliche Vorhersage der nächsten 24 h.
     *
     * @throws IOException bei Netzwerk- oder Parse-Fehlern
     */
    suspend fun fetchForecast(latitude: Double, longitude: Double): List<OutdoorReading> =
        withContext(Dispatchers.IO) {
            val hourly = JSONObject(get(buildForecastUrl(latitude, longitude))).getJSONObject("hourly")
            val time = hourly.getJSONArray("time")
            fun doubles(a: org.json.JSONArray) =
                (0 until a.length()).map { if (a.isNull(it)) null else a.getDouble(it) }
            forecastReadings(
                timesSec = (0 until time.length()).map { time.getLong(it) },
                temps = doubles(hourly.getJSONArray("temperature_2m")),
                humidities = doubles(hourly.getJSONArray("relative_humidity_2m")),
                nowMs = System.currentTimeMillis(),
            )
        }

    /** Maximale Rückschau des Forecast-Endpunkts (Tage). */
    const val MAX_PAST_DAYS = 92

    /**
     * Stündliche Außenwerte für einen Datumsbereich (UTC-Kalendertage) –
     * für Abschnitte, in denen der Van an einem Ort stand.
     */
    fun buildRangeUrl(latitude: Double, longitude: Double, fromMs: Long, toMs: Long): String {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        return "https://api.open-meteo.com/v1/forecast" +
            "?latitude=%.5f&longitude=%.5f".format(Locale.US, latitude, longitude) +
            "&hourly=temperature_2m,relative_humidity_2m" +
            "&start_date=${day.format(java.util.Date(fromMs))}" +
            "&end_date=${day.format(java.util.Date(toMs))}" +
            "&timeformat=unixtime&timezone=GMT"
    }

    /**
     * Fügt die stündlichen Arrays zusammen: nur vollständige Stunden bis
     * [nowMs] (die Antwort enthält auch Vorhersagestunden), `null`-Werte
     * werden übersprungen.
     */
    internal fun hourlyReadings(
        timesSec: List<Long>,
        temps: List<Double?>,
        humidities: List<Double?>,
        nowMs: Long,
    ): List<OutdoorReading> =
        timesSec.indices.mapNotNull { i ->
            val t = timesSec[i] * 1000
            val temp = temps.getOrNull(i)
            val hum = humidities.getOrNull(i)
            if (t > nowMs || temp == null || hum == null) null
            else OutdoorReading(tempC = temp, humidityPercent = hum, fetchedAtMs = t)
        }

    /**
     * Holt die stündlichen Außenwerte in [[fromMs], [toMs]) an einem Ort
     * (nur vergangene Stunden).
     *
     * @throws IOException bei Netzwerk- oder Parse-Fehlern
     */
    suspend fun fetchRange(latitude: Double, longitude: Double, fromMs: Long, toMs: Long): List<OutdoorReading> =
        withContext(Dispatchers.IO) {
            val hourly = JSONObject(get(buildRangeUrl(latitude, longitude, fromMs, toMs)))
                .getJSONObject("hourly")
            val time = hourly.getJSONArray("time")
            fun doubles(a: org.json.JSONArray) =
                (0 until a.length()).map { if (a.isNull(it)) null else a.getDouble(it) }
            hourlyReadings(
                timesSec = (0 until time.length()).map { time.getLong(it) },
                temps = doubles(hourly.getJSONArray("temperature_2m")),
                humidities = doubles(hourly.getJSONArray("relative_humidity_2m")),
                nowMs = System.currentTimeMillis(),
            ).filter { it.fetchedAtMs >= fromMs && it.fetchedAtMs < toMs }
        }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Open-Meteo HTTP ${connection.responseCode}")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Holt den aktuellen Außenwert.
     *
     * @throws IOException bei Netzwerk- oder Parse-Fehlern
     */
    suspend fun fetch(latitude: Double, longitude: Double): OutdoorReading =
        withContext(Dispatchers.IO) {
            val connection = URL(buildUrl(latitude, longitude)).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IOException("Open-Meteo HTTP ${connection.responseCode}")
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val current = JSONObject(body).getJSONObject("current")
                OutdoorReading(
                    tempC = current.getDouble("temperature_2m"),
                    humidityPercent = current.getDouble("relative_humidity_2m"),
                    fetchedAtMs = System.currentTimeMillis(),
                )
            } finally {
                connection.disconnect()
            }
        }
}
