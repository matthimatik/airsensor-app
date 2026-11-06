package de.hirsch.airsensor.data

/**
 * Entscheidet, wie viele Einträge beim Historie-Download angefragt werden.
 *
 * Der Sensor kennt kein Paging, er liefert immer die N neuesten Einträge
 * (PROTOCOL.md 4c). Ziel ist eine lückenlose Kette über das ganze
 * Sensorfenster (max. 20 Tage):
 * - Reicht die DB unten nicht bis an den Fensteranfang → ganzes Fenster.
 * - Klafft in der Kette eine Lücke → ab der jüngsten Lücke neu holen.
 * - Sonst nur das Delta seit dem neuesten Eintrag.
 */
object BackfillPlanner {
    const val MINUTE_MS = 60_000L

    /** Randminuten am Fensteranfang dürfen fehlen. */
    const val EDGE_TOLERANCE_MS = 2 * MINUTE_MS

    /** Abstand zweier Einträge, ab dem eine Lücke vorliegt. */
    const val MAX_STEP_MS = 3 * MINUTE_MS

    /** Überlappung, damit Randminuten sicher greifen. */
    const val OVERLAP_RECORDS = 60

    /**
     * @param windowStartMs ältester Zeitpunkt, den der Sensor noch liefern kann
     * @param oldestMs ältester Historie-Eintrag in der DB
     * @param newestMs neuester Historie-Eintrag in der DB
     * @param gapStartMs Ergebnis von [MeasurementDao.newestGapStart]
     */
    fun recordsToRequest(
        nowMs: Long,
        windowStartMs: Long,
        oldestMs: Long?,
        newestMs: Long?,
        gapStartMs: Long?,
        maxRecords: Int,
    ): Int {
        val covered = oldestMs != null && oldestMs <= windowStartMs + EDGE_TOLERANCE_MS
        val fromMs = when {
            !covered || newestMs == null -> windowStartMs
            gapStartMs != null -> maxOf(gapStartMs, windowStartMs)
            else -> newestMs
        }
        return ((nowMs - fromMs) / MINUTE_MS + OVERLAP_RECORDS)
            .coerceIn(1, maxRecords.toLong())
            .toInt()
    }

    private const val HOUR_MS = 60 * MINUTE_MS

    /**
     * Fehlende Zeiträume der Außenhistorie. Schon geladene Stunden bleiben
     * unangetastet, damit sie nicht mit einem späteren Van-Standort
     * überschrieben werden (Issue #5).
     *
     * @param coveredFromMs bisher geladener Bereich (Anfang), `null` = nichts
     * @param coveredToMs bisher geladener Bereich (Ende), `null` = nichts
     * @return Bereiche [from, to), älteste zuerst
     */
    fun outdoorRanges(
        nowMs: Long,
        oldestIndoorMs: Long,
        coveredFromMs: Long?,
        coveredToMs: Long?,
        maxPastMs: Long,
        refreshEveryMs: Long,
    ): List<Pair<Long, Long>> {
        // auf volle Stunde abrunden: Open-Meteo liefert Stundenwerte
        val earliest = maxOf(oldestIndoorMs, nowMs - maxPastMs) / HOUR_MS * HOUR_MS
        if (coveredFromMs == null || coveredToMs == null) return listOf(earliest to nowMs)
        val ranges = mutableListOf<Pair<Long, Long>>()
        if (earliest < coveredFromMs - HOUR_MS) ranges += earliest to coveredFromMs
        if (nowMs - coveredToMs >= refreshEveryMs) ranges += (coveredToMs - HOUR_MS) to nowMs
        return ranges
    }
}
