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

    @Test
    fun `nach Batteriewechsel genuegt der Bestand ab dem Sensorboden`() {
        val floor = now - 2 * 1440 * min
        val n = BackfillPlanner.recordsToRequest(now, floor, floor, now - 10 * min, null, max)
        assertEquals(10 + BackfillPlanner.OVERLAP_RECORDS, n)
    }
}
