package de.hirsch.airsensor

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wie dringend ein Hinweis ist (bestimmt Farbe und Reihenfolge). */
enum class WarningLevel { CRITICAL, WARN, INFO }

/** Optionale Aktion zum Hinweis (Knopf im Dashboard). */
enum class WarningAction { BACKFILL_HISTORY, REFRESH_WEATHER }

data class DashboardWarning(
    val level: WarningLevel,
    val title: String,
    val detail: String,
    val action: WarningAction? = null,
)

/** Ohne Advertising seit dieser Zeit gilt der Sensor als „nicht gesehen“ (#11). */
const val SENSOR_STALE_MS = 5 * 60_000L

/** Außenwerte älter als das gelten als veraltet (#13). */
const val OUTDOOR_STALE_MS = 60 * 60_000L

/**
 * Hinweise für das Dashboard (Issues #11–#13), dringendste zuerst.
 * Reine Funktion: Zustand + aktuelle Zeit → Liste.
 */
fun dashboardWarnings(state: UiState, nowMs: Long): List<DashboardWarning> {
    val out = mutableListOf<DashboardWarning>()
    val clock = SimpleDateFormat("HH:mm", Locale.GERMAN)

    // #11 Sensor länger nicht gesehen
    state.indoor?.let { indoor ->
        val age = nowMs - indoor.lastSeenMs
        if (age > SENSOR_STALE_MS) {
            out += DashboardWarning(
                WarningLevel.WARN,
                "Sensor seit ${formatAge(age)} nicht gesehen",
                "Innenwerte und Empfehlung zeigen den Stand von ${clock.format(Date(indoor.lastSeenMs))}. " +
                    "Bluetooth an und Sensor in Reichweite?",
            )
        }
    }

    // #12 Batterie (der Sensor meldet nur 1 / 50 / 100 %)
    when (state.indoor?.batteryPercent) {
        1 -> out += DashboardWarning(
            WarningLevel.CRITICAL,
            "Sensor-Batterie fast leer – jetzt wechseln",
            "Vorher die Historie laden: Ein Batteriewechsel löscht vermutlich den Sensorspeicher.",
            WarningAction.BACKFILL_HISTORY,
        )
        50 -> out += DashboardWarning(
            WarningLevel.INFO,
            "Sensor-Batterie bei 50 % – bald wechseln",
            "Vor dem Wechsel die Historie laden: Ein Batteriewechsel löscht vermutlich den Sensorspeicher.",
            WarningAction.BACKFILL_HISTORY,
        )
    }

    // #13 Außenwerte fehlen oder sind veraltet
    val outdoor = state.outdoor
    when {
        outdoor == null && !state.weatherBusy -> out += DashboardWarning(
            WarningLevel.WARN,
            "Keine Außenwerte",
            (state.outdoorProblem?.let { "$it. " } ?: "") +
                "Lüften und Kondensatgefahr lassen sich so nicht bewerten.",
            WarningAction.REFRESH_WEATHER,
        )
        outdoor != null && nowMs - outdoor.fetchedAtMs > OUTDOOR_STALE_MS -> out += DashboardWarning(
            WarningLevel.WARN,
            "Außenwerte veraltet (${clock.format(Date(outdoor.fetchedAtMs))})",
            (state.outdoorProblem?.let { "$it. " } ?: "") +
                "Lüftungs- und Kondensatbewertung beruhen auf dem alten Stand.",
            WarningAction.REFRESH_WEATHER,
        )
    }
    return out.sortedBy { it.level.ordinal }
}

/** „7 min“, „2 h 05 min“, „3 d“. */
fun formatAge(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 60 -> "$min min"
        min < 24 * 60 -> "%d h %02d min".format(min / 60, min % 60)
        else -> "${min / (24 * 60)} d"
    }
}
