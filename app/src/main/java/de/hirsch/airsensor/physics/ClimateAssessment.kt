package de.hirsch.airsensor.physics

/**
 * Bewertung des Raumklimas über die Zeit (Issue #7): Wann hätte Lüften
 * geholfen, wann drohte Kondensat? Dieselben Kriterien wie [recommend],
 * damit Verlauf und Empfehlung übereinstimmen.
 */

/** Lüften senkt die Feuchte spürbar: innen absolut feuchter als draußen. */
fun isVentilationWorthwhile(indoor: Conditions, outdoor: Conditions, config: VanConfig): Boolean =
    indoor.absoluteHumidity - outdoor.absoluteHumidity >= config.ventilationDeltaAf

/**
 * Kondensat an Fenster/Blech droht: Taupunkt innen erreicht die
 * Oberflächentemperatur (≈ Außentemperatur) bis auf die Marge.
 */
fun isCondensationRisk(indoor: Conditions, outdoor: Conditions, config: VanConfig): Boolean =
    indoor.dewPoint - outdoor.tempC >= -config.condensationMarginK

/** Messpunkt (Zeit, Temperatur, rel. Feuchte). */
data class ClimatePoint(val t: Long, val tempC: Double, val rh: Double) {
    val conditions: Conditions get() = Conditions(tempC, rh)
}

/** Zeitabschnitt [fromMs, toMs). */
data class Interval(val fromMs: Long, val toMs: Long) {
    val durationMs: Long get() = toMs - fromMs
    operator fun contains(t: Long): Boolean = t in fromMs until toMs
}

data class ClimateAssessment(
    val ventilation: List<Interval>,
    val condensation: List<Interval>,
) {
    fun ventilationAt(t: Long) = ventilation.any { t in it }
    fun condensationAt(t: Long) = condensation.any { t in it }

    /** Summierte Dauer, beschnitten auf [fromMs, toMs). */
    fun ventilationMs(fromMs: Long, toMs: Long) = ventilation.overlapMs(fromMs, toMs)
    fun condensationMs(fromMs: Long, toMs: Long) = condensation.overlapMs(fromMs, toMs)

    companion object {
        val EMPTY = ClimateAssessment(emptyList(), emptyList())
    }
}

private fun List<Interval>.overlapMs(fromMs: Long, toMs: Long): Long =
    sumOf { (minOf(it.toMs, toMs) - maxOf(it.fromMs, fromMs)).coerceAtLeast(0) }

/**
 * Bewertet jeden Innenpunkt gegen den nächsten Außenpunkt (höchstens
 * [matchToleranceMs] entfernt). Jeder Punkt deckt ±½ Rasterabstand ab;
 * direkt aneinanderstoßende Punkte gleichen Zustands verschmelzen,
 * Datenlücken werden nicht überbrückt.
 *
 * @param indoor aufsteigend nach Zeit
 * @param outdoor aufsteigend nach Zeit
 */
fun assessClimate(
    indoor: List<ClimatePoint>,
    outdoor: List<ClimatePoint>,
    config: VanConfig,
    matchToleranceMs: Long = 90 * 60_000L,
): ClimateAssessment {
    if (indoor.isEmpty() || outdoor.isEmpty()) return ClimateAssessment.EMPTY
    val cfg = config.normalized()
    val step = indoor.zipWithNext { a, b -> b.t - a.t }.filter { it > 0 }.minOrNull() ?: 60_000L
    val half = step / 2
    val outTimes = outdoor.map { it.t }
    val vent = mutableListOf<Interval>()
    val cond = mutableListOf<Interval>()

    fun MutableList<Interval>.add(from: Long, to: Long) {
        val last = lastOrNull()
        if (last != null && from <= last.toMs) {
            this[size - 1] = last.copy(toMs = maxOf(last.toMs, to))
        } else {
            add(Interval(from, to))
        }
    }

    for (p in indoor) {
        if (p.rh <= 0.0) continue
        val o = outdoor[nearestIndexOf(outTimes, p.t)]
        if (kotlin.math.abs(o.t - p.t) > matchToleranceMs) continue
        val inC = p.conditions
        val outC = o.conditions
        val from = p.t - half
        val to = p.t + (step - half)
        if (isVentilationWorthwhile(inC, outC, cfg)) vent.add(from, to)
        if (isCondensationRisk(inC, outC, cfg)) cond.add(from, to)
    }
    return ClimateAssessment(vent, cond)
}

private fun nearestIndexOf(times: List<Long>, t: Long): Int {
    var i = times.binarySearch(t)
    if (i >= 0) return i
    i = -i - 1
    return when {
        i == 0 -> 0
        i >= times.size -> times.size - 1
        t - times[i - 1] <= times[i] - t -> i - 1
        else -> i
    }
}
