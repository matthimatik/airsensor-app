package de.hirsch.airsensor.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationTest {

    private val coldWet = Conditions(tempC = 14.0, relativeHumidity = 75.0)   // drinnen, muffig
    private val coldDry = Conditions(tempC = 2.0, relativeHumidity = 80.0)     // draußen, kalt+trocken

    @Test
    fun `Lohnt sich nicht wenn draussen feuchter ist`() {
        val indoor = Conditions(tempC = 22.0, relativeHumidity = 45.0)
        val outdoor = Conditions(tempC = 24.0, relativeHumidity = 70.0)
        val r = recommend(indoor, outdoor)
        assertFalse(r.ventilationWorthwhile)
        assertEquals(0, r.ventPercent)
        assertFalse(r.openWindow)
    }

    @Test
    fun `Kalte trockene Aussenluft - lueften und heizen`() {
        val r = recommend(coldWet, coldDry)
        assertTrue("Lueften muss sich lohnen", r.ventilationWorthwhile)
        assertTrue("Luefter laeuft", r.ventPercent > 0)
        assertTrue("Heizung laeuft", r.heaterOn)
        assertTrue(r.heaterKw in 1.1..2.0)
        assertTrue("Begruendungen enthalten Zahlen", r.reasons.isNotEmpty())
    }

    @Test
    fun `Heizleistung skaliert mit dem Temperaturdefizit`() {
        val slightlyCold = Conditions(tempC = 19.5, relativeHumidity = 50.0)
        val veryCold = Conditions(tempC = 12.0, relativeHumidity = 50.0)
        val outdoor = Conditions(tempC = 19.0, relativeHumidity = 60.0)

        val mild = recommend(slightlyCold, outdoor).heaterKw
        val strong = recommend(veryCold, outdoor).heaterKw
        assertTrue("19,5 °C braucht weniger Leistung als 12 °C", mild < strong)
        assertTrue("Mindestleistung 1,1 kW", mild >= 1.1)
        assertTrue("Hoechstleistung 2,0 kW", strong <= 2.0)
        assertEquals(2.0, strong, 1e-9)
    }

    @Test
    fun `Warm genug - Heizung aus`() {
        val warm = Conditions(tempC = 23.0, relativeHumidity = 40.0)
        val outdoor = Conditions(tempC = 20.0, relativeHumidity = 45.0)
        val r = recommend(warm, outdoor)
        assertEquals(0.0, r.heaterKw, 1e-9)
        assertFalse(r.heaterOn)
    }

    @Test
    fun `Kondensationsgefahr - heizen und lueften kombinieren`() {
        // Taupunkt innen ~14.5 °C, Außentemperatur (Oberfläche) 5 °C -> Risk
        val indoor = Conditions(tempC = 18.0, relativeHumidity = 85.0)
        val outdoor = Conditions(tempC = 5.0, relativeHumidity = 70.0)
        val r = recommend(indoor, outdoor)
        assertTrue("Kondensationsgefahr muss erkannt werden", r.condensationRisk)
        assertTrue("Heizung laeuft", r.heaterOn)
        assertTrue("Luefter laeuft", r.ventPercent > 0)
    }

    @Test
    fun `Keine Kondensationsgefahr bei warmem Fenster`() {
        val indoor = Conditions(tempC = 22.0, relativeHumidity = 45.0)
        val outdoor = Conditions(tempC = 20.0, relativeHumidity = 50.0)
        val r = recommend(indoor, outdoor)
        assertFalse(r.condensationRisk)
    }

    @Test
    fun `Seitenfenster bleibt bei Frost zu`() {
        val indoor = Conditions(tempC = 16.0, relativeHumidity = 80.0)
        val outdoor = Conditions(tempC = -8.0, relativeHumidity = 70.0)
        val r = recommend(indoor, outdoor)
        assertTrue(r.ventilationWorthwhile)
        assertFalse("Fenster bei -8 °C zu lassen", r.openWindow)
        assertTrue("Luefter laeuft trotzdem", r.ventPercent > 0)
    }

    @Test
    fun `Luefterstufe wachsen mit Feuchtedifferenz`() {
        val outdoor = Conditions(tempC = 10.0, relativeHumidity = 50.0)
        val mild = recommend(Conditions(20.0, 55.0), outdoor).ventPercent
        val strong = recommend(Conditions(24.0, 85.0), outdoor).ventPercent
        assertTrue("groesse Differenz -> groessere Stufe", strong > mild)
        assertTrue("Stufe im Bereich 0..100", strong in 0..100)
    }

    @Test
    fun `Begruendungen enthalten die Kernzahlen`() {
        val r = recommend(coldWet, coldDry)
        val text = r.reasons.joinToString(" ")
        assertTrue("Feuchte in g/m³ erwaehnt: $text", text.contains("g/m³"))
        assertTrue("Kernaussage: $text",
            text.contains("Taupunkt") || text.contains("Heiz"))
    }

    @Test
    fun `Heizleistung bleibt immer im Spezifikationsbereich`() {
        val cases = listOf(
            Conditions(-20.0, 95.0) to Conditions(-30.0, 60.0),
            Conditions(40.0, 10.0) to Conditions(40.0, 10.0),
            Conditions(18.0, 50.0) to Conditions(18.0, 50.0),
        )
        for ((indoor, outdoor) in cases) {
            val kw = recommend(indoor, outdoor).heaterKw
            assertTrue("$kw muss 0 oder 1.1..2.0 sein", kw == 0.0 || kw in 1.1..2.0)
        }
    }

    @Test
    fun `begruendungen enthalten keine unformatierten Platzhalter`() {
        // Regression 2026-11-06: Kondensat-Text zeigte "%.1f" (Format nur am 2. Literal)
        val rec = recommend(Conditions(12.2, 84.0), Conditions(10.0, 94.0))
        assertTrue(rec.condensationRisk)
        rec.reasons.forEach { assertFalse(it, it.contains("%")) }
        val condensation = rec.reasons.first { it.startsWith("Taupunkt innen") }
        assertTrue(condensation, condensation.contains("(Δ -0"))
    }

    @Test
    fun `volllast-schwelle ist einstellbar`() {
        val inside = Conditions(12.0, 60.0) // 9 K unter 21 °C
        val outside = Conditions(12.0, 60.0)
        assertEquals(2.0, recommend(inside, outside).heaterKw, 1e-9)
        // erst ab 17 K Volllast: 9 K -> (9-1)/(17-1) = halbe Spanne -> 1,55 -> 1,6 kW
        val relaxed = recommend(inside, outside, VanConfig(fullPowerDeficitK = 17.0))
        assertEquals(1.6, relaxed.heaterKw, 1e-9)
    }

    @Test
    fun `zieltemperatur steuert die heizung`() {
        val c = Conditions(19.0, 50.0)
        assertTrue(recommend(c, c).heaterOn)
        assertFalse(recommend(c, c, VanConfig(targetTempC = 18.5)).heaterOn)
    }

    @Test
    fun `widerspruechliche werte werden konsistent gemacht`() {
        val n = VanConfig(minHeaterKw = 2.5, maxHeaterKw = 1.5, ventilationDeltaAf = 5.0, fullVentDeltaAf = 2.0, fullPowerDeficitK = 1.0)
            .normalized()
        assertEquals(2.5, n.maxHeaterKw, 1e-9)
        assertTrue(n.fullVentDeltaAf > n.ventilationDeltaAf)
        assertTrue(n.fullPowerDeficitK > 1.0)
        // und recommend() stürzt damit nicht ab
        recommend(Conditions(5.0, 80.0), Conditions(2.0, 90.0), n)
    }
}
