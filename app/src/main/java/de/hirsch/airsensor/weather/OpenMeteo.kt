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

    /** Maximale Rückschau des Forecast-Endpunkts (`past_days`). */
    const val MAX_PAST_DAYS = 92

    /**
     * Stündliche Außenwerte der letzten [pastDays] Tage (Modellwerte am
     * Standort, Zeit als Unix-Sekunden in UTC).
     */
    fun buildHistoryUrl(latitude: Double, longitude: Double, pastDays: Int): String =
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=%.5f&longitude=%.5f".format(Locale.US, latitude, longitude) +
            "&hourly=temperature_2m,relative_humidity_2m" +
            "&past_days=${pastDays.coerceIn(1, MAX_PAST_DAYS)}&forecast_days=1" +
            "&timeformat=unixtime&timezone=GMT"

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
     * Holt die stündliche Außenhistorie (für den Verlauf).
     *
     * @throws IOException bei Netzwerk- oder Parse-Fehlern
     */
    suspend fun fetchHistory(latitude: Double, longitude: Double, pastDays: Int): List<OutdoorReading> =
        withContext(Dispatchers.IO) {
            val body = get(buildHistoryUrl(latitude, longitude, pastDays))
            val hourly = JSONObject(body).getJSONObject("hourly")
            val time = hourly.getJSONArray("time")
            val temp = hourly.getJSONArray("temperature_2m")
            val hum = hourly.getJSONArray("relative_humidity_2m")
            fun doubles(a: org.json.JSONArray) =
                (0 until a.length()).map { if (a.isNull(it)) null else a.getDouble(it) }
            hourlyReadings(
                timesSec = (0 until time.length()).map { time.getLong(it) },
                temps = doubles(temp),
                humidities = doubles(hum),
                nowMs = System.currentTimeMillis(),
            )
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
