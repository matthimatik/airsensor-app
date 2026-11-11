package de.hirsch.airsensor

import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.physics.Conditions
import de.hirsch.airsensor.weather.OutdoorReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardWarningsTest {

    private val now = 1_000_000_000L
    private val min = 60_000L

    private fun indoor(seenAgo: Long = 0, battery: Int? = 100) =
        IndoorState(Conditions(20.0, 50.0), battery, "TP357S (0B85)", now - seenAgo)

    private fun outdoor(ageMs: Long = 0) = OutdoorReading(10.0, 80.0, now - ageMs)

    private fun warnings(state: UiState) = dashboardWarnings(state, now)

    @Test
    fun `alles frisch - keine Warnungen`() {
        assertEquals(emptyList<DashboardWarning>(), warnings(UiState(indoor = indoor(), outdoor = outdoor())))
    }

    @Test
    fun `sensor laenger als 5 min nicht gesehen (11)`() {
        assertTrue(warnings(UiState(indoor = indoor(seenAgo = 4 * min), outdoor = outdoor())).isEmpty())
        val w = warnings(UiState(indoor = indoor(seenAgo = 12 * min), outdoor = outdoor())).single()
        assertEquals(WarningLevel.WARN, w.level)
        assertTrue(w.title, w.title.contains("12 min"))
    }

    @Test
    fun `batterie 50 ist Info, 1 ist kritisch, beide mit Historie laden (12)`() {
        val half = warnings(UiState(indoor = indoor(battery = 50), outdoor = outdoor())).single()
        assertEquals(WarningLevel.INFO, half.level)
        assertEquals(WarningAction.BACKFILL_HISTORY, half.action)
        val empty = warnings(UiState(indoor = indoor(battery = 1), outdoor = outdoor())).single()
        assertEquals(WarningLevel.CRITICAL, empty.level)
        assertEquals(WarningAction.BACKFILL_HISTORY, empty.action)
    }

    @Test
    fun `aussenwerte fehlen mit Grund (13)`() {
        val w = warnings(UiState(indoor = indoor(), outdoorProblem = "Kein GPS-Fix")).single()
        assertTrue(w.detail, w.detail.startsWith("Kein GPS-Fix."))
        assertEquals(WarningAction.REFRESH_WEATHER, w.action)
    }

    @Test
    fun `waehrend der Abfrage keine Fehlt-Warnung`() {
        assertTrue(warnings(UiState(indoor = indoor(), weatherBusy = true)).isEmpty())
    }

    @Test
    fun `aussenwerte aelter als 1 h sind veraltet (13)`() {
        assertTrue(warnings(UiState(indoor = indoor(), outdoor = outdoor(ageMs = 50 * min))).isEmpty())
        val w = warnings(UiState(indoor = indoor(), outdoor = outdoor(ageMs = 70 * min))).single()
        assertTrue(w.title, w.title.startsWith("Außenwerte veraltet"))
    }

    @Test
    fun `kritisch steht vor Warnungen`() {
        val w = warnings(UiState(indoor = indoor(seenAgo = 20 * min, battery = 1)))
        assertEquals(listOf(WarningLevel.CRITICAL, WarningLevel.WARN, WarningLevel.WARN), w.map { it.level })
    }

    @Test
    fun `ist-zustand aelter als 3 h - nachfragen (31)`() {
        val fresh = VanState(now - 2 * 60 * min, heaterKw = 1.5, fanPercent = 30)
        assertTrue(dashboardWarnings(UiState(indoor = indoor(), outdoor = outdoor()), now, fresh).isEmpty())
        val old = fresh.copy(timestampMs = now - 5 * 60 * min)
        val w = dashboardWarnings(UiState(indoor = indoor(), outdoor = outdoor()), now, old).single()
        assertEquals(WarningLevel.INFO, w.level)
        assertEquals(WarningAction.CONFIRM_STATE, w.action)
        assertEquals(WarningAction.EDIT_STATE, w.secondaryAction)
        assertTrue(w.detail, w.detail.startsWith("Heizung 1,5 kW · Lüfter 30 %") || w.detail.startsWith("Heizung 1.5 kW · Lüfter 30 %"))
        assertTrue(w.detail, w.detail.contains("vor 5 h 00 min"))
    }

    @Test
    fun `widerspruch zu den Messwerten hat Vorrang (31)`() {
        val old = VanState(now - 5 * 60 * min, heaterKw = 1.5)
        val w = dashboardWarnings(UiState(indoor = indoor(), outdoor = outdoor()), now, old, "Heizung … Ist sie aus?").single()
        assertEquals(WarningLevel.WARN, w.level)
        assertEquals(WarningAction.EDIT_STATE, w.action)
        assertEquals("Heizung … Ist sie aus?", w.detail)
    }

    @Test
    fun `nie erfasster Zustand - keine Nachfrage`() {
        assertTrue(dashboardWarnings(UiState(indoor = indoor(), outdoor = outdoor()), now, null).isEmpty())
    }

    @Test
    fun `alter wird lesbar formatiert`() {
        assertEquals("7 min", formatAge(7 * min))
        assertEquals("2 h 05 min", formatAge(125 * min))
        assertEquals("3 d", formatAge(3 * 24 * 60 * min))
    }
}
