package de.hirsch.airsensor.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BackfillPlannerTest {

    private val min = BackfillPlanner.MINUTE_MS
    private val max = 28800
    private val now = 100_000 * min
    private val windowStart = now - max * min

    private fun plan(oldest: Long?, newest: Long?, gap: Long? = null) =
        BackfillPlanner.recordsToRequest(now, windowStart, oldest, newest, gap, max)

    @Test
    fun `leere DB holt den ganzen Sensorspeicher`() {
        assertEquals(max, plan(null, null))
    }

    @Test
    fun `nur 7 Tage in der DB holt trotzdem 20 Tage`() {
        assertEquals(max, plan(now - 7 * 1440 * min, now - 5 * min))
    }

    @Test
    fun `lueckenlose DB holt nur das Delta plus Ueberlappung`() {
        assertEquals(30 + BackfillPlanner.OVERLAP_RECORDS, plan(windowStart, now - 30 * min))
    }

    @Test
    fun `luecke wird ab ihrem Beginn neu geholt`() {
        val gap = now - 3 * 1440 * min
        assertEquals(3 * 1440 + BackfillPlanner.OVERLAP_RECORDS, plan(windowStart - 10 * min, now - 2 * min, gap))
    }

    @Test
    fun `luecke vor dem Fensteranfang zaehlt nicht`() {
        assertEquals(max, plan(windowStart - 10 * min, now - 2 * min, windowStart - 5 * min))
    }

    // ---- Außenhistorie (Issue #5) -------------------------------------------

    private val hour = 60 * min
    private val day = 24 * hour

    private fun outdoor(oldestIndoor: Long, from: Long?, to: Long?) =
        BackfillPlanner.outdoorRanges(now, oldestIndoor, from, to, maxPastMs = 92 * day, refreshEveryMs = 3 * hour)

    @Test
    fun `aussen - erster Lauf holt alles ab voller Stunde`() {
        val oldest = now - 20 * day + 17 * min
        val r = outdoor(oldest, null, null)
        assertEquals(1, r.size)
        assertEquals(oldest / hour * hour, r[0].first)
        assertEquals(now, r[0].second)
    }

    @Test
    fun `aussen - aktueller Bestand holt nichts`() {
        val from = (now - 20 * day) / hour * hour
        assertEquals(emptyList<Pair<Long, Long>>(), outdoor(now - 20 * day, from, now - hour))
    }

    @Test
    fun `aussen - nach 3 h nur die juengsten Stunden, alte bleiben`() {
        val from = (now - 20 * day) / hour * hour
        val r = outdoor(now - 20 * day, from, now - 5 * hour)
        assertEquals(listOf((now - 6 * hour) to now), r)
    }

    @Test
    fun `aussen - aeltere Innenhistorie holt nur den fehlenden Anfang`() {
        val from = now - 7 * day
        val r = outdoor(now - 20 * day, from, now - hour)
        assertEquals(listOf(((now - 20 * day) / hour * hour) to from), r)
    }

    @Test
    fun `aussen - nicht weiter als 92 Tage zurueck`() {
        val r = outdoor(now - 400 * day, null, null)
        assertEquals((now - 92 * day) / hour * hour, r[0].first)
    }

    @Test
    fun `nach Batteriewechsel genuegt der Bestand ab dem Sensorboden`() {
        val floor = now - 2 * 1440 * min
        val n = BackfillPlanner.recordsToRequest(now, floor, floor, now - 10 * min, null, max)
        assertEquals(10 + BackfillPlanner.OVERLAP_RECORDS, n)
    }
}
