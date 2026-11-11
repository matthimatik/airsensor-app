package de.hirsch.airsensor.physics

import de.hirsch.airsensor.data.VanState
import java.util.Calendar
import java.util.TimeZone

/**
 * Plausibilitätsprüfung des Ist-Zustands (Issue #31): passt der erfasste
 * Heizungszustand zur Temperaturtendenz der letzten Stunde?
 *
 * - Heizung als **an** erfasst, aber innen fällt es deutlich (und draußen
 *   ist es kälter) → vermutlich aus.
 * - Heizung als **aus** erfasst, aber nachts steigt es deutlich (Sonne
 *   scheidet aus) → vermutlich an.
 *
 * Die ersten 30 min nach dem Einstellen wird nicht geprüft (Anlauf und
 * Nachlauf der Standheizung).
 *
 * @param indoor Innenwerte der letzten gut 60 min, aufsteigend
 * @return Hinweistext oder null, wenn alles plausibel ist
 */
fun checkStateAgainstTemperature(
    state: VanState?,
    indoor: List<ClimatePoint>,
    outdoorC: Double?,
    nowMs: Long,
    zone: TimeZone = TimeZone.getDefault(),
): String? {
    if (state == null || state.timestampMs <= 0L) return null
    if (nowMs - state.timestampMs < GRACE_MS) return null
    val recent = indoor.filter { it.t in (nowMs - WINDOW_MS)..nowMs }
    if (recent.size < 6 || recent.last().t - recent.first().t < 45 * 60_000L) return null
    val slope = slopePerHour(recent)
    val tIn = recent.last().tempC
    val colderOutside = outdoorC != null && outdoorC < tIn - 3.0

    if (state.heaterOn && slope <= -THRESHOLD_K_PER_H && colderOutside) {
        return "Heizung ist mit %.1f kW erfasst, aber innen fiel die Temperatur in der letzten Stunde um %.1f K. Ist sie aus?"
            .format(state.heaterKw, -slope)
    }
    if (!state.heaterOn && slope >= THRESHOLD_K_PER_H && isNight(nowMs, zone) && (outdoorC == null || outdoorC < tIn)) {
        return "Heizung ist als aus erfasst, aber innen stieg die Temperatur in der letzten Stunde um %.1f K. Läuft sie?"
            .format(slope)
    }
    return null
}

/** Ab dieser Änderung pro Stunde gilt die Tendenz als deutlich (K/h). */
const val THRESHOLD_K_PER_H = 1.5

private const val GRACE_MS = 30 * 60_000L
private const val WINDOW_MS = 60 * 60_000L

/** Steigung der Ausgleichsgeraden in K/h. */
internal fun slopePerHour(points: List<ClimatePoint>): Double {
    val t0 = points.first().t
    val xs = points.map { (it.t - t0) / 3_600_000.0 }
    val ys = points.map { it.tempC }
    val mx = xs.average()
    val my = ys.average()
    var num = 0.0
    var den = 0.0
    for (i in xs.indices) {
        num += (xs[i] - mx) * (ys[i] - my)
        den += (xs[i] - mx) * (xs[i] - mx)
    }
    return if (den > 0) num / den else 0.0
}

private fun isNight(ms: Long, zone: TimeZone): Boolean {
    val h = Calendar.getInstance(zone).apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)
    return h >= 19 || h < 7
}
