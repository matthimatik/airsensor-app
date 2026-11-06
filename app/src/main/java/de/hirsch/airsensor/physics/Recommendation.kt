package de.hirsch.airsensor.physics

import kotlin.math.roundToInt

/**
 * Empfehlungslogik für Diesel-Standheizung (1,1–2,0 kW stufenlos),
 * Dachlüfter (0–100 %) und Seitenfenster.
 *
 * Kernideen (aus HANDOFF):
 * - Lüften lohnt sich, wenn die absolute Feuchte draußen klar unter der
 *   drinnen liegt.
 * - Taupunkt innen nahe an der Oberflächentemperatur (≈ Außentemperatur an
 *   Fenster/Blech) → Kondensationsgefahr → heizen UND lüften kombinieren.
 * - Heizleistung und Lüfterstufe aus dem Abstand zum Komfortbereich.
 */

/**
 * Schwellwerte der Empfehlung; in der App unter „Einstellungen“ änderbar
 * (gespeichert über VanConfigStore).
 */
data class VanConfig(
    /** Zieltemperatur im Van (°C). */
    val targetTempC: Double = 21.0,
    /** Temperaturdefizit, ab dem die Heizung auf Volllast läuft (K); ab 1 K linear. */
    val fullPowerDeficitK: Double = 8.0,
    /** Minimale Heizleistung (kW). */
    val minHeaterKw: Double = 1.1,
    /** Maximale Heizleistung (kW). */
    val maxHeaterKw: Double = 2.0,
    /** Δ (AF_innen − AF_draußen) ab dem Lüften überhaupt Sinn ergibt (g/m³). */
    val ventilationDeltaAf: Double = 2.0,
    /** Δ AF, bei dem die volle Lüfterstufe sinnvoll ist (g/m³). */
    val fullVentDeltaAf: Double = 8.0,
    /** Abstand Taupunkt innen ↔ Oberflächentemperatur, ab dem Kondensat droht (K). */
    val condensationMarginK: Double = 1.0,
    /** Unterschreitet die Außentemperatur diesen Wert, bleibt das Fenster zu. */
    val minOpenWindowTempC: Double = 8.0,
    /** Ab dieser rel. Feuchte zählt eine Phase fürs Schimmelrisiko (%, #9). */
    val moldRhThreshold: Double = 70.0,
    /** In dieser Zeit soll das Wärmemodell die Zieltemperatur erreichen (min, #22). */
    val heatUpMinutes: Double = 60.0,
) {
    /**
     * Macht widersprüchliche Kombinationen konsistent: max. Heizleistung ≥
     * min., volle Lüfterstufe oberhalb der Lüftungsschwelle, Volllast-
     * Defizit über 1 K (sonst Division durch 0).
     */
    fun normalized(): VanConfig = copy(
        maxHeaterKw = maxOf(maxHeaterKw, minHeaterKw),
        fullVentDeltaAf = maxOf(fullVentDeltaAf, ventilationDeltaAf + 0.5),
        fullPowerDeficitK = maxOf(fullPowerDeficitK, 1.5),
        condensationMarginK = maxOf(condensationMarginK, 0.0),
    )
}

data class Recommendation(
    /** Heizleistung in kW, 0.0 = aus; sonst zwischen config.minHeaterKw und maxHeaterKw. */
    val heaterKw: Double,
    /** Dachlüfter in Prozent (0..100). */
    val ventPercent: Int,
    /** Seitenfenster öffnen empfohlen? */
    val openWindow: Boolean,
    /** Kondensationsgefahr am Fenster/Blech. */
    val condensationRisk: Boolean,
    /** Lüften senkt die absolute Feuchte spürbar. */
    val ventilationWorthwhile: Boolean,
    /** Begründungen mit Zahlen, z. B. "Innen 8.6 g/m³, draußen 5.2 g/m³ …". */
    val reasons: List<String>,
) {
    val heaterOn: Boolean get() = heaterKw > 0.0
}

fun recommend(
    indoor: Conditions,
    outdoor: Conditions,
    config: VanConfig = VanConfig(),
    /** Heizplan aus dem Wärmemodell (#22); null = lineare Regel. */
    heating: HeatingPlan? = null,
): Recommendation {
    @Suppress("NAME_SHADOWING")
    val config = config.normalized()
    val afIn = indoor.absoluteHumidity
    val afOut = outdoor.absoluteHumidity
    val tdIn = indoor.dewPoint
    val reasons = mutableListOf<String>()

    // --- Kondensationsgefahr: Oberflächentemperatur ≈ Außentemperatur -------
    val surfaceTempC = outdoor.tempC
    val margin = tdIn - surfaceTempC
    val condensationRisk = isCondensationRisk(indoor, outdoor, config)
    if (condensationRisk) {
        // Klammern nötig: .format bindet sonst nur an das zweite Literal
        reasons += (
            "Taupunkt innen %.1f °C liegt an der Oberflächentemperatur %.1f °C " +
                "(Δ %.1f K) – Kondensat am Fenster/Blech droht: heizen und lüften kombinieren."
            ).format(tdIn, surfaceTempC, margin)
    }

    // --- Heizleistung aus dem Temperaturdefizit ----------------------------
    val deficitK = config.targetTempC - indoor.tempC
    val heaterKw: Double
    if (heating != null) {
        // Wärmemodell (#22) statt linearer Regel
        heaterKw = heating.kw
        reasons += heating.reason
    } else {
        heaterKw = when {
            deficitK <= 0.0 -> 0.0
            // volle Leistung ab fullPowerDeficitK, linear dazwischen ab 1 K
            else -> {
                val t = ((deficitK - 1.0) / (config.fullPowerDeficitK - 1.0)).coerceIn(0.0, 1.0)
                val kw = config.minHeaterKw + t * (config.maxHeaterKw - config.minHeaterKw)
                (kw * 10).roundToInt() / 10.0
            }
        }
        when {
            heaterKw <= 0.0 ->
                reasons += "Innen %.1f °C erreicht den Zielwert %.0f °C – Heizung aus."
                    .format(indoor.tempC, config.targetTempC)
            heaterKw >= config.maxHeaterKw ->
                reasons += "Innen %.1f °C, %.1f K unter dem Ziel %.0f °C – Heizung auf Volllast %.1f kW."
                    .format(indoor.tempC, deficitK, config.targetTempC, heaterKw)
            else ->
                reasons += "Innen %.1f °C, %.1f K unter dem Ziel %.0f °C – Heizleistung %.1f kW."
                    .format(indoor.tempC, deficitK, config.targetTempC, heaterKw)
        }
    }

    // --- Lüften: absolute Feuchte vergleichen -------------------------------
    val deltaAf = afIn - afOut
    val worthwhile = isVentilationWorthwhile(indoor, outdoor, config)
    when {
        deltaAf >= config.ventilationDeltaAf ->
            reasons += "Innen %.1f g/m³, draußen %.1f g/m³ – Lüften senkt die Feuchte um %.1f g/m³."
                .format(afIn, afOut, deltaAf)
        deltaAf <= -config.ventilationDeltaAf ->
            reasons += "Draußen ist es feuchter (%.1f g/m³ als innen %.1f g/m³) – Fenster zu."
                .format(afOut, afIn)
        else ->
            reasons += "Feuchte ähnlich innen (%.1f g/m³) und draußen (%.1f g/m³) – Lüften bringt wenig."
                .format(afIn, afOut)
    }

    // --- Lüfterstufe ---------------------------------------------------------
    val ventFromDelta = ((deltaAf / config.fullVentDeltaAf) * 100).coerceIn(0.0, 100.0)
    var ventPercent = when {
        condensationRisk && worthwhile -> maxOf(ventFromDelta, 50.0)
        condensationRisk -> maxOf(ventFromDelta, 30.0)
        else -> ventFromDelta
    }
    // Sehr kalte Luft nicht durch den Dachlüfter ziehen, wenn geheizt wird:
    if (!condensationRisk && heaterKw > 0.0 && outdoor.tempC < 5.0) {
        ventPercent = minOf(ventPercent, 30.0)
    }
    if (!worthwhile && !condensationRisk) ventPercent = 0.0

    // --- Fenster -------------------------------------------------------------
    val openWindow = worthwhile &&
        deltaAf >= config.fullVentDeltaAf / 2 &&
        outdoor.tempC >= config.minOpenWindowTempC
    if (openWindow) {
        reasons += "Außen %.1f °C und deutlich trockener – Seitenfenster auf."
            .format(outdoor.tempC)
    } else if (worthwhile) {
        reasons += "Außen %.1f °C – lieber Dachlüfter statt Fenster, damit die Wärme bleibt."
            .format(outdoor.tempC)
    }

    return Recommendation(
        heaterKw = heaterKw,
        ventPercent = ventPercent.roundToInt().coerceIn(0, 100),
        openWindow = openWindow,
        condensationRisk = condensationRisk,
        ventilationWorthwhile = worthwhile,
        reasons = reasons,
    )
}
