package de.hirsch.airsensor.physics

/**
 * Vorausschau der Empfehlung (Issue #17): was die Wettervorhersage für
 * die nächsten Stunden bedeutet – bei unverändertem Innenklima. Gleiche
 * Kriterien wie [recommend] ([isCondensationRisk], [isVentilationWorthwhile]).
 */
data class ForecastAdvice(
    /** Erste Stunde mit Kondensatgefahr, wenn jetzt (noch) keine besteht. */
    val condensationStartsAt: Long?,
    /** Erste Stunde ohne Kondensatgefahr, wenn jetzt eine besteht. */
    val condensationEndsAt: Long?,
    /** Jetzt besteht Gefahr und sie hält über den ganzen Horizont an. */
    val condensationPersists: Boolean,
    /** Stunde mit dem größten Feuchtegefälle innen → außen (lohnendes Lüften). */
    val bestVentilationAt: Long?,
    val bestVentilationDeltaAf: Double?,
    /** Jetzt lüften, bevor die vorhergesagte Kondensatgefahr beginnt. */
    val ventilateNowBeforeRisk: Boolean,
    /** Begründungen für die Anzeige. */
    val reasons: List<String>,
)

/** Vorhersagehorizont der Vorausschau. */
const val ADVICE_HORIZON_MS = 12 * 60 * 60_000L

/**
 * @param outdoorNow aktueller Außenwert (null = unbekannt)
 * @param forecast künftige Außenwerte (Stundenraster), beliebig sortiert
 * @param formatTime Uhrzeit für die Begründungen, z. B. „22:00“
 * @return null, wenn im Horizont keine Vorhersage vorliegt
 */
fun forecastAdvice(
    indoor: Conditions,
    outdoorNow: Conditions?,
    forecast: List<ClimatePoint>,
    config: VanConfig,
    nowMs: Long,
    formatTime: (Long) -> String,
    horizonMs: Long = ADVICE_HORIZON_MS,
): ForecastAdvice? {
    val cfg = config.normalized()
    val hours = forecast.filter { it.t > nowMs && it.t <= nowMs + horizonMs && it.rh > 0.0 }
        .sortedBy { it.t }
    if (hours.isEmpty()) return null
    val horizonH = horizonMs / (60 * 60_000L)
    val reasons = mutableListOf<String>()

    // --- Kondensat --------------------------------------------------------
    val riskNow = outdoorNow?.let { isCondensationRisk(indoor, it, cfg) } ?: false
    var startsAt: Long? = null
    var endsAt: Long? = null
    var persists = false
    if (!riskNow) {
        hours.firstOrNull { isCondensationRisk(indoor, it.conditions, cfg) }?.let { h ->
            startsAt = h.t
            reasons += "Kondensatgefahr ab ca. %s erwartet: außen %.1f °C, Taupunkt innen %.1f °C."
                .format(formatTime(h.t), h.tempC, indoor.dewPoint)
        }
    } else {
        val end = hours.firstOrNull { !isCondensationRisk(indoor, it.conditions, cfg) }
        if (end != null) {
            endsAt = end.t
            reasons += "Kondensatgefahr lässt voraussichtlich ab ca. %s nach (außen %.1f °C)."
                .format(formatTime(end.t), end.tempC)
        } else {
            persists = true
            reasons += "Kondensatgefahr hält laut Vorhersage die nächsten $horizonH h an – " +
                "heizen und lüften hilft nur, wenn der Taupunkt innen sinkt."
        }
    }

    // --- Lüftungsfenster ----------------------------------------------------
    val afIn = indoor.absoluteHumidity
    val deltaNow = outdoorNow?.let { afIn - it.absoluteHumidity }
    val worthwhileNow = outdoorNow?.let { isVentilationWorthwhile(indoor, it, cfg) } ?: false
    val best = hours.filter { isVentilationWorthwhile(indoor, it.conditions, cfg) }
        .maxByOrNull { afIn - it.conditions.absoluteHumidity }
    val bestDelta = best?.let { afIn - it.conditions.absoluteHumidity }
    val ventNowBeforeRisk = startsAt != null && worthwhileNow
    when {
        ventNowBeforeRisk ->
            reasons += "Jetzt lüften, solange es draußen trockener ist (%.1f g/m³ Unterschied) – ab ca. %s wird es kritisch."
                .format(deltaNow, formatTime(startsAt!!))
        best != null && worthwhileNow && deltaNow!! >= bestDelta!! - 0.5 ->
            reasons += "Jetzt ist das beste Lüftungsfenster der nächsten $horizonH h (%.1f g/m³ Unterschied)."
                .format(deltaNow)
        best != null ->
            reasons += "Bestes Lüftungsfenster: ca. %s (draußen %.1f g/m³ trockener als innen)."
                .format(formatTime(best.t), bestDelta)
        else ->
            reasons += "In den nächsten $horizonH h lohnt Lüften laut Vorhersage kaum."
    }

    return ForecastAdvice(
        condensationStartsAt = startsAt,
        condensationEndsAt = endsAt,
        condensationPersists = persists,
        bestVentilationAt = best?.t,
        bestVentilationDeltaAf = bestDelta,
        ventilateNowBeforeRisk = ventNowBeforeRisk,
        reasons = reasons,
    )
}
