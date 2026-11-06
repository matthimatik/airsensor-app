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
