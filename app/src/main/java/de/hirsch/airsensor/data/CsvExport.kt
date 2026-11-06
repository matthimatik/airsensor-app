package de.hirsch.airsensor.data

import de.hirsch.airsensor.physics.absoluteHumidity
import de.hirsch.airsensor.physics.dewPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * CSV-Format des Exports (Issue #14), ausgelegt auf deutsches Excel:
 * Semikolon als Trenner, Dezimalkomma, UTF-8 mit BOM. Jede Zeile ist
 * ein Messwert oder ein Standort, chronologisch sortiert.
 */
class CsvFormat(zone: TimeZone = TimeZone.getDefault()) {

    private val local = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).apply { timeZone = zone }
    private val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    fun header(): String =
        "zeit;zeit_utc;art;temperatur_c;rel_feuchte_pct;abs_feuchte_g_m3;taupunkt_c;batterie_pct;breite;laenge;" +
            "heizung_kw;luefter_pct;dachluke;seitenfenster"

    fun row(m: Measurement): String {
        val rh = m.humidityPercent
        return listOf(
            local.format(Date(m.timestampMs)),
            utc.format(Date(m.timestampMs)),
            kindName(m.kind),
            num(m.tempC, 1),
            num(rh, 0),
            num(absoluteHumidity(m.tempC, rh), 2),
            if (rh > 0.0) num(dewPoint(m.tempC, rh), 1) else "",
            m.batteryPercent?.toString() ?: "",
            "", "",
            "", "", "", "",
        ).joinToString(SEP)
    }

    fun row(fix: LocationFix): String = listOf(
        local.format(Date(fix.timestampMs)),
        utc.format(Date(fix.timestampMs)),
        "standort",
        "", "", "", "", "",
        num(fix.latitude, 5),
        num(fix.longitude, 5),
        "", "", "", "",
    ).joinToString(SEP)

    /** Ist-Zustand im Van (#20); gilt bis zur nächsten „zustand“-Zeile. */
    fun row(s: VanState): String = listOf(
        local.format(Date(s.timestampMs)),
        utc.format(Date(s.timestampMs)),
        "zustand",
        "", "", "", "", "", "", "",
        num(s.heaterKw, 1),
        s.fanPercent.toString(),
        s.hatch.label,
        s.sideWindow.label,
    ).joinToString(SEP)

    private fun num(v: Double, decimals: Int): String = "%.${decimals}f".format(Locale.GERMANY, v)

    companion object {
        const val SEP = ";"

        /** Byte-Order-Mark, damit Excel UTF-8 (Umlaute) erkennt. */
        const val BOM = "\uFEFF"

        fun kindName(kind: MeasurementKind): String = when (kind) {
            MeasurementKind.INDOOR_HISTORY -> "innen_sensor"
            MeasurementKind.INDOOR_LIVE -> "innen_live"
            MeasurementKind.OUTDOOR -> "aussen"
            MeasurementKind.OUTDOOR_FORECAST -> "aussen_vorhersage"
        }
    }
}

/**
 * Mischt Messwerte, Standorte und Ist-Zustände eines Abschnitts
 * chronologisch zu CSV-Zeilen (stabil: bei gleicher Zeit Messwerte zuerst).
 */
fun CsvFormat.rows(
    measurements: List<Measurement>,
    fixes: List<LocationFix>,
    states: List<VanState> = emptyList(),
): List<String> =
    (measurements.map { it.timestampMs to row(it) } +
        fixes.map { it.timestampMs to row(it) } +
        states.map { it.timestampMs to row(it) })
        .sortedBy { it.first }
        .map { it.second }
