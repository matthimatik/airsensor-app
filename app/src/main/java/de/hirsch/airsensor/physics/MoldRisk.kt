package de.hirsch.airsensor.physics

/**
 * Schimmelrisiko-Zusammenfassung (Issue #9): Wie lange war es innen
 * dauerhaft feucht (rF ≥ Schwelle) und wie lange drohte Kondensat?
 */

/** Kennzahlen eines Zeitraums. */
data class MoldStats(
    /** Zeit mit rF ≥ Schwelle. */
    val humidMs: Long,
    /** Zeit mit Kondensatgefahr (aus [assessClimate]). */
    val condensationMs: Long,
    /** Zeit, für die überhaupt Innenwerte vorliegen (Basis für Anteile). */
    val coveredMs: Long,
) {
    val humidShare: Double get() = if (coveredMs > 0) humidMs.toDouble() / coveredMs else 0.0
    val condensationShare: Double get() = if (coveredMs > 0) condensationMs.toDouble() / coveredMs else 0.0
}

/** Aktuelle Woche und Vorwoche zum Vergleich. */
data class MoldSummary(val current: MoldStats, val previous: MoldStats)

/**
 * Kennzahlen für [fromMs, toMs). Jeder Innenpunkt deckt einen
 * Rasterabstand ab (wie in [assessClimate]); Lücken zählen nicht.
 *
 * @param indoor aufsteigend nach Zeit
 */
fun moldStats(
    indoor: List<ClimatePoint>,
    assessment: ClimateAssessment,
    fromMs: Long,
    toMs: Long,
    rhThreshold: Double,
): MoldStats {
    val step = indoor.zipWithNext { a, b -> b.t - a.t }.filter { it > 0 }.minOrNull() ?: 60_000L
    var humid = 0L
    var covered = 0L
    for (p in indoor) {
        if (p.t < fromMs || p.t >= toMs) continue
        covered += step
        if (p.rh >= rhThreshold) humid += step
    }
    return MoldStats(
        humidMs = humid,
        condensationMs = assessment.condensationMs(fromMs, toMs),
        coveredMs = covered,
    )
}

/** Diese 7 Tage gegen die 7 Tage davor. */
fun moldSummary(
    indoor: List<ClimatePoint>,
    outdoor: List<ClimatePoint>,
    config: VanConfig,
    nowMs: Long,
    periodMs: Long = 7 * 24 * 60 * 60_000L,
): MoldSummary {
    val assessment = assessClimate(indoor, outdoor, config)
    val threshold = config.moldRhThreshold
    return MoldSummary(
        current = moldStats(indoor, assessment, nowMs - periodMs, nowMs, threshold),
        previous = moldStats(indoor, assessment, nowMs - 2 * periodMs, nowMs - periodMs, threshold),
    )
}
