package de.hirsch.airsensor.physics

import de.hirsch.airsensor.data.HatchState
import de.hirsch.airsensor.data.STATE_VALID_MS
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.WindowState
import de.hirsch.airsensor.data.stateAt
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Wärmemodell des Vans (Issue #21): eine Wärmekapazität, Verluste nach
 * außen, zusätzliche Verluste je Lüftungszustand.
 *
 *   dT/dt = a·P − (b0 + bFan·Lüfter + bLuke·… + bFenster·…)·(T_innen − T_außen)
 *
 * a = 1/C (K/h je kW), b = Verlustrate (1/h). Geschätzt per linearer
 * Regression aus Nachtphasen mit bekanntem Ist-Zustand (#20).
 */
data class HeatModel(
    /** Erwärmung je kW Heizleistung (K/h je kW) = 1/C. */
    val heatPerKw: Double,
    /** Verlustrate bei geschlossenem Van (Luke zu mit Dauerbelüftung, Fenster zu), 1/h. */
    val lossClosed: Double,
    /** Zusätzliche Verlustrate bei Lüfter 100 % (linear in der Stufe). */
    val lossFan100: Double,
    val lossHatchSlight: Double,
    val lossHatchOpen: Double,
    val lossWindowSlight: Double,
    val lossWindowOpen: Double,
    /** Bestimmtheitsmaß der Regression. */
    val r2: Double,
    /** Verwendete 10-min-Werte. */
    val samples: Int,
    /** Davon mit laufender Heizung. */
    val heatingSamples: Int,
    /** Werte je Lüftungsmerkmal: Lüfter, Luke angeklappt/offen, Fenster spaltbreit/offen. */
    val ventSamples: List<Int> = listOf(0, 0, 0, 0, 0),
) {
    /** Verlustrate im Zustand [s] (1/h). */
    fun lossRate(s: VanState?): Double {
        if (s == null) return lossClosed
        var b = lossClosed + lossFan100 * s.fanPercent / 100.0
        b += when (s.hatch) {
            HatchState.CLOSED -> 0.0
            HatchState.SLIGHT -> lossHatchSlight
            HatchState.OPEN -> lossHatchOpen
        }
        b += when (s.sideWindow) {
            WindowState.CLOSED -> 0.0
            WindowState.SLIGHT -> lossWindowSlight
            WindowState.OPEN -> lossWindowOpen
        }
        return b.coerceAtLeast(lossClosed * 0.5)
    }

    /** Wärmekapazität C in kWh/K. */
    val capacityKwhPerK: Double get() = 1.0 / heatPerKw

    /** Wärmeverlust bei geschlossenem Van in W/K (UA). */
    val lossWattPerK: Double get() = lossClosed / heatPerKw * 1000.0

    /** Zeitkonstante bei geschlossenem Van in Stunden. */
    val timeConstantH: Double get() = 1.0 / lossClosed

    /** Genug Daten und plausible Werte, um Empfehlungen darauf zu stützen? */
    val usable: Boolean
        get() = samples >= MIN_SAMPLES && heatingSamples >= MIN_HEATING_SAMPLES &&
            r2 >= MIN_R2 && heatPerKw > 0.0 && lossClosed > 0.0

    /** Endtemperatur bei Dauerleistung [kw] (°C). */
    fun equilibrium(outdoorC: Double, kw: Double, state: VanState?): Double =
        outdoorC + heatPerKw * kw / lossRate(state)

    /** Leistung, die [targetC] dauerhaft hält (kW, kann < 0 sein = Heizung unnötig). */
    fun holdPower(targetC: Double, outdoorC: Double, state: VanState?): Double =
        lossRate(state) * (targetC - outdoorC) / heatPerKw

    /**
     * Zeit (h), bis [targetC] von [indoorC] aus bei [kw] erreicht ist;
     * null, wenn die Endtemperatur darunter liegt.
     */
    fun hoursToTarget(indoorC: Double, targetC: Double, outdoorC: Double, kw: Double, state: VanState?): Double? {
        if (indoorC >= targetC) return 0.0
        val eq = equilibrium(outdoorC, kw, state)
        if (eq <= targetC) return null
        return ln((indoorC - eq) / (targetC - eq)) / lossRate(state)
    }

    /** Leistung, mit der [targetC] nach [hours] erreicht ist (kW). */
    fun powerToReach(indoorC: Double, targetC: Double, outdoorC: Double, hours: Double, state: VanState?): Double {
        val b = lossRate(state)
        val e = exp(-b * hours)
        val eq = (targetC - indoorC * e) / (1 - e)
        return (eq - outdoorC) * b / heatPerKw
    }

    companion object {
        /** 24 h Nachtwerte im 10-min-Raster. */
        const val MIN_SAMPLES = 144
        /** 6 h mit laufender Heizung. */
        const val MIN_HEATING_SAMPLES = 36
        const val MIN_R2 = 0.4
    }
}

/**
 * Mehrverlust je Lüftungszustand gegenüber geschlossen, z. B.
 * „Lüfter 100 %: +80 % · Luke offen: noch keine Daten“.
 *
 * Achtung: Die Namen enthalten „%“ und werden deshalb angehängt, nicht in
 * den Format-String eingesetzt – „Lüfter 100 %: …“ als Format ließ die App
 * beim Öffnen der Einstellungen abstürzen (UnknownFormatConversion ':').
 */
fun HeatModel.ventEffectSummary(): String {
    val names = listOf("Lüfter 100 %", "Luke angeklappt", "Luke offen", "Fenster spaltbreit", "Fenster offen")
    val losses = listOf(lossFan100, lossHatchSlight, lossHatchOpen, lossWindowSlight, lossWindowOpen)
    return names.indices.joinToString(" · ") { i ->
        val value = if (ventSamples.getOrElse(i) { 0 } < 6 || lossClosed <= 0.0) {
            "noch keine Daten"
        } else {
            "%+.0f %%".format(100 * losses[i] / lossClosed)
        }
        names[i] + ": " + value
    }
}

/** Heizempfehlung aus dem Modell (#22). */
data class HeatingPlan(val kw: Double, val reason: String)

/**
 * Wählt die Leistung so, dass [VanConfig.targetTempC] in
 * [VanConfig.heatUpMinutes] erreicht und danach gehalten wird – im
 * aktuellen Lüftungszustand [state]. Die Heizung kann nicht unter
 * [VanConfig.minHeaterKw] modulieren.
 */
fun HeatModel.heatingPlan(indoorC: Double, outdoorC: Double, state: VanState?, config: VanConfig): HeatingPlan {
    val cfg = config.normalized()
    val target = cfg.targetTempC
    fun round(kw: Double) = Math.round(kw.coerceIn(cfg.minHeaterKw, cfg.maxHeaterKw) * 10) / 10.0
    val hold = holdPower(target, outdoorC, state)
    if (indoorC >= target) {
        return if (hold < cfg.minHeaterKw * 0.5) {
            HeatingPlan(0.0, "Wärmemodell: Zum Halten von %.0f °C reichen %.1f kW – unter der kleinsten Stufe, Heizung aus.".format(target, hold.coerceAtLeast(0.0)))
        } else {
            val kw = round(hold)
            HeatingPlan(kw, "Wärmemodell: %.1f kW halten %.0f °C bei %.1f °C außen.".format(kw, target, outdoorC))
        }
    }
    val reach = powerToReach(indoorC, target, outdoorC, cfg.heatUpMinutes / 60.0, state)
    val kw = round(maxOf(reach, hold))
    val hours = hoursToTarget(indoorC, target, outdoorC, kw, state)
    return if (hours == null) {
        HeatingPlan(
            kw,
            "Wärmemodell: %.0f °C sind mit %.1f kW in diesem Lüftungszustand nicht erreichbar (Endtemperatur ca. %.1f °C) – Lüftung reduzieren."
                .format(target, kw, equilibrium(outdoorC, kw, state)),
        )
    } else {
        HeatingPlan(kw, "Wärmemodell: ca. %d min bis %.0f °C bei %.1f kW.".format(Math.round(hours * 60), target, kw))
    }
}

/** Datenstand für die Anzeige, auch wenn noch kein Modell geschätzt werden kann. */
data class HeatModelStatus(val model: HeatModel?, val samples: Int, val heatingSamples: Int)

private const val MIN_MS = 60_000L
private const val HOUR_MS = 60 * MIN_MS

/**
 * Schätzt das Modell.
 *
 * @param indoor Innenwerte im 10-min-Raster, aufsteigend
 * @param outdoor Außenwerte (stündlich), aufsteigend; linear interpoliert
 * @param states Ist-Zustände, aufsteigend
 * @param nightOnly nur 19–7 Uhr Ortszeit (Sonne nicht im Modell, #30)
 */
fun estimateHeatModel(
    indoor: List<ClimatePoint>,
    outdoor: List<ClimatePoint>,
    states: List<VanState>,
    nightOnly: Boolean = true,
    zone: TimeZone = TimeZone.getDefault(),
    settleMs: Long = 15 * MIN_MS,
    /** Zustände gelten nur so lange nach Einstellen/Bestätigen (#31). */
    stateValidMs: Long = STATE_VALID_MS,
): HeatModelStatus {
    val rows = ArrayList<DoubleArray>()
    val ys = ArrayList<Double>()
    var heating = 0
    val vent = IntArray(5)
    val cal = Calendar.getInstance(zone)
    for (i in 1 until indoor.size - 1) {
        val prev = indoor[i - 1]
        val cur = indoor[i]
        val next = indoor[i + 1]
        val span = next.t - prev.t
        if (span <= 0 || span > 25 * MIN_MS) continue // Lücke
        if (nightOnly) {
            cal.timeInMillis = cur.t
            val h = cal.get(Calendar.HOUR_OF_DAY)
            if (h in 7 until 19) continue
        }
        val st = states.stateAt(cur.t) ?: continue
        // Einschwingen nach Zustandswechsel und Wechsel im Ableitungsfenster auslassen
        if (cur.t - st.timestampMs < settleMs) continue
        // vergessene Zustände: nur kurz nach Einstellen/Bestätigen verlässlich
        if (next.t - st.timestampMs > stateValidMs) continue
        if (states.stateAt(next.t) !== st || states.stateAt(prev.t) !== st) continue
        val tOut = interpolate(outdoor, cur.t, 2 * HOUR_MS) ?: continue
        val dT = cur.tempC - tOut
        val y = (next.tempC - prev.tempC) / (span.toDouble() / HOUR_MS)
        rows += doubleArrayOf(
            st.heaterKw,
            -dT,
            -dT * st.fanPercent / 100.0,
            if (st.hatch == HatchState.SLIGHT) -dT else 0.0,
            if (st.hatch == HatchState.OPEN) -dT else 0.0,
            if (st.sideWindow == WindowState.SLIGHT) -dT else 0.0,
            if (st.sideWindow == WindowState.OPEN) -dT else 0.0,
        )
        ys += y
        if (st.heaterOn) heating++
        if (st.fanPercent > 0) vent[0]++
        if (st.hatch == HatchState.SLIGHT) vent[1]++
        if (st.hatch == HatchState.OPEN) vent[2]++
        if (st.sideWindow == WindowState.SLIGHT) vent[3]++
        if (st.sideWindow == WindowState.OPEN) vent[4]++
    }
    val n = rows.size
    if (n < 20) return HeatModelStatus(null, n, heating)
    val theta = ridgeRegression(rows, ys, lambda = 1e-3 * n) ?: return HeatModelStatus(null, n, heating)
    val mean = ys.average()
    var ssTot = 0.0
    var ssRes = 0.0
    for (k in 0 until n) {
        val pred = rows[k].indices.sumOf { rows[k][it] * theta[it] }
        ssRes += (ys[k] - pred) * (ys[k] - pred)
        ssTot += (ys[k] - mean) * (ys[k] - mean)
    }
    val r2 = if (ssTot > 0) 1 - ssRes / ssTot else 0.0
    val model = HeatModel(
        heatPerKw = theta[0],
        lossClosed = theta[1],
        lossFan100 = theta[2],
        lossHatchSlight = theta[3],
        lossHatchOpen = theta[4],
        lossWindowSlight = theta[5],
        lossWindowOpen = theta[6],
        r2 = r2,
        samples = n,
        heatingSamples = heating,
        ventSamples = vent.toList(),
    )
    return HeatModelStatus(model, n, heating)
}

/** Linear interpoliert; null, wenn der nächste Stützpunkt weiter als [maxGapMs] weg ist. */
internal fun interpolate(points: List<ClimatePoint>, t: Long, maxGapMs: Long): Double? {
    if (points.isEmpty()) return null
    var i = points.binarySearchBy(t) { it.t }
    if (i >= 0) return points[i].tempC
    i = -i - 1
    val a = points.getOrNull(i - 1)
    val b = points.getOrNull(i)
    return when {
        a != null && b != null && b.t - a.t <= 2 * maxGapMs ->
            a.tempC + (b.tempC - a.tempC) * (t - a.t).toDouble() / (b.t - a.t)
        a != null && t - a.t <= maxGapMs -> a.tempC
        b != null && b.t - t <= maxGapMs -> b.tempC
        else -> null
    }
}

/**
 * Löst (XᵀX + λI)θ = Xᵀy per Gauß-Elimination. Spalten ohne Daten
 * (nur Nullen) ergeben θ = 0 statt einer singulären Matrix.
 */
internal fun ridgeRegression(x: List<DoubleArray>, y: List<Double>, lambda: Double): DoubleArray? {
    val p = x.first().size
    val a = Array(p) { DoubleArray(p + 1) }
    for (k in x.indices) {
        val row = x[k]
        for (i in 0 until p) {
            for (j in 0 until p) a[i][j] += row[i] * row[j]
            a[i][p] += row[i] * y[k]
        }
    }
    for (i in 0 until p) a[i][i] += lambda
    // Gauß mit Spaltenpivot
    for (col in 0 until p) {
        var piv = col
        for (r in col + 1 until p) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
        if (abs(a[piv][col]) < 1e-12) return null
        val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
        for (r in 0 until p) {
            if (r == col) continue
            val f = a[r][col] / a[col][col]
            if (f == 0.0) continue
            for (c in col..p) a[r][c] -= f * a[col][c]
        }
    }
    return DoubleArray(p) { a[it][p] / a[it][it] }
}
