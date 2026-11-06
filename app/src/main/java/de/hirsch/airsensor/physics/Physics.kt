package de.hirsch.airsensor.physics

import kotlin.math.exp
import kotlin.math.ln

/**
 * Psychrometrie für das Campervan-Klima.
 *
 * Formeln:
 * - Sättigungsdampfdruck (über Wasser, WMO/Sonntag-Magnus):
 *   es(T) = 6.112 · e^(17.62·T / (243.12+T))  in hPa
 * - Taupunkt: inverse Magnus-Formel
 * - Absolute Feuchte (laut HANDOFF):
 *   AF = 216,7 · (rF/100 · 6,112 · e^(17,62·T/(243,12+T))) / (273,15+T)
 *   in g/m³
 */

/** Sättigungsdampfdruck in hPa bei Temperatur [tempC] in °C. */
fun saturationVaporPressure(tempC: Double): Double =
    6.112 * exp(17.62 * tempC / (243.12 + tempC))

/**
 * Taupunkt in °C.
 *
 * @param tempC Lufttemperatur in °C
 * @param relativeHumidity relative Feuchte in Prozent (0..100)
 */
fun dewPoint(tempC: Double, relativeHumidity: Double): Double {
    require(relativeHumidity > 0.0) { "relativeHumidity muss > 0 sein" }
    val gamma = ln(relativeHumidity / 100.0) + 17.62 * tempC / (243.12 + tempC)
    return 243.12 * gamma / (17.62 - gamma)
}

/**
 * Absolute Feuchte in g/m³.
 *
 * @param tempC Lufttemperatur in °C
 * @param relativeHumidity relative Feuchte in Prozent (0..100)
 */
fun absoluteHumidity(tempC: Double, relativeHumidity: Double): Double {
    val vaporPressure = relativeHumidity / 100.0 * saturationVaporPressure(tempC)
    return 216.7 * vaporPressure / (273.15 + tempC)
}

/**
 * Volldampfdruck in hPa, benötigt z. B. um Feuchtegehalt zu vergleichen
 * ohne Temperaturabhängigkeit.
 */
fun vaporPressure(tempC: Double, relativeHumidity: Double): Double =
    relativeHumidity / 100.0 * saturationVaporPressure(tempC)

/** Klimazustand (Temperatur + rel. Feuchte) mit abgeleiteten Größen. */
data class Conditions(val tempC: Double, val relativeHumidity: Double) {
    val absoluteHumidity: Double get() = absoluteHumidity(tempC, relativeHumidity)
    val dewPoint: Double get() = dewPoint(tempC, relativeHumidity)
}
