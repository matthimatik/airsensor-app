package de.hirsch.airsensor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VanStateTest {

    private val states = listOf(
        VanState(100, heaterKw = 1.5),
        VanState(200, fanPercent = 40, hatch = HatchState.SLIGHT),
        VanState(300, sideWindow = WindowState.OPEN),
    )

    @Test
    fun `zustand gilt bis zum naechsten Eintrag`() {
        assertNull(states.stateAt(99))
        assertEquals(1.5, states.stateAt(100)!!.heaterKw, 0.0)
        assertEquals(1.5, states.stateAt(199)!!.heaterKw, 0.0)
        assertEquals(40, states.stateAt(250)!!.fanPercent)
        assertEquals(WindowState.OPEN, states.stateAt(10_000)!!.sideWindow)
    }

    @Test
    fun `gleiche Einstellung ohne Zeitstempel`() {
        assertTrue(VanState(1, 1.2, 30).sameSettings(VanState(2, 1.2, 30)))
        assertFalse(VanState(1, 1.2, 30).sameSettings(VanState(2, 1.2, 40)))
    }
}
