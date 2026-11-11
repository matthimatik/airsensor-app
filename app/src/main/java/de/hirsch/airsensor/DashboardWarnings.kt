package de.hirsch.airsensor

import de.hirsch.airsensor.data.STATE_VALID_MS
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.summary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wie dringend ein Hinweis ist (bestimmt Farbe und Reihenfolge). */
enum class WarningLevel { CRITICAL, WARN, INFO }

/** Optionale Aktion zum Hinweis (Knopf im Dashboard). */
enum class WarningAction(val label: String) {
    BACKFILL_HISTORY("Historie laden"),
    REFRESH_WEATHER("Erneut"),
    CONFIRM_STATE("Stimmt"),
    EDIT_STATE("Ändern"),
}

data class DashboardWarning(
    val level: WarningLevel,
    val title: String,
    val detail: String,
    val action: WarningAction? = null,
    val secondaryAction: WarningAction? = null,
)

/** Ohne Advertising seit dieser Zeit gilt der Sensor als „nicht gesehen“ (#11). */
const val SENSOR_STALE_MS = 5 * 60_000L

/** Außenwerte älter als das gelten als veraltet (#13). */
const val OUTDOOR_STALE_MS = 60 * 60_000L

/**
 * Hinweise für das Dashboard (Issues #11–#13, #31), dringendste zuerst.
 * Reine Funktion: Zustand + aktuelle Zeit → Liste.
 *
 * @param vanState erfasster Ist-Zustand (null = nie erfasst)
 * @param stateMismatch Ergebnis der Plausibilitätsprüfung (#31)
 */
fun dashboardWarnings(
    state: UiState,
    nowMs: Long,
    vanState: VanState? = null,
    stateMismatch: String? = null,
): List<DashboardWarning> {
    val out = mutableListOf<DashboardWarning>()
    val clock = SimpleDateFormat("HH:mm", Locale.GERMAN)

    // #31 Ist-Zustand: passt nicht zu den Messwerten / länger nicht bestätigt
    if (stateMismatch != null) {
        out += DashboardWarning(
            WarningLevel.WARN,
            "Ist-Zustand passt nicht zu den Messwerten",
            stateMismatch,
            WarningAction.EDIT_STATE,
            WarningAction.CONFIRM_STATE,
        )
    } else if (vanState != null && vanState.timestampMs > 0L && nowMs - vanState.timestampMs > STATE_VALID_MS) {
        out += DashboardWarning(
            WarningLevel.INFO,
            "Ist-Zustand noch aktuell?",
            vanState.summary() + " – eingestellt vor ${formatAge(nowMs - vanState.timestampMs)}. " +
                "Das Wärmemodell lernt nur aus bestätigten Zuständen.",
            WarningAction.CONFIRM_STATE,
            WarningAction.EDIT_STATE,
        )
    }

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
