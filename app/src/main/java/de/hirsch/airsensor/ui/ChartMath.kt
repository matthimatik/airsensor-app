package de.hirsch.airsensor.ui

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Reine Rechenlogik der Verlaufsgraphen (ohne Compose, unit-testbar):
 * sichtbares Zeitfenster, Zoom/Verschieben, Bucket-Größe, Achsen-Ticks.
 */

private const val MINUTE_MS = 60_000L
private const val DAY_MS = 24 * 60 * MINUTE_MS

/** Sichtbarer Zeitausschnitt des Graphen. */
data class TimeWindow(val startMs: Long, val endMs: Long) {
    val spanMs: Long get() = endMs - startMs

    fun fractionOf(ms: Long): Float = (ms - startMs).toFloat() / spanMs.toFloat()

    fun timeAt(fraction: Float): Long = startMs + (fraction.toDouble() * spanMs).toLong()

    /**
     * Zoom um [anchorFraction] (0 = linker, 1 = rechter Rand) plus
     * Verschiebung um [panFraction] Fensterbreiten (positiv = Finger nach
     * rechts = in die Vergangenheit). Das Ergebnis bleibt in
     * [[minStartMs], [maxEndMs]] und ist mindestens [minSpanMs] breit.
     */
    fun zoomPan(
        zoom: Float,
        panFraction: Float,
        anchorFraction: Float,
        minSpanMs: Long,
        minStartMs: Long,
        maxEndMs: Long,
    ): TimeWindow {
        val maxSpan = maxOf(maxEndMs - minStartMs, minSpanMs)
        val newSpan = (spanMs / zoom.toDouble()).toLong().coerceIn(minSpanMs, maxSpan)
        val anchorMs = startMs + anchorFraction.toDouble() * spanMs
        var newStart = (anchorMs - (anchorFraction + panFraction).toDouble() * newSpan).toLong()
        newStart = minOf(newStart, maxEndMs - newSpan)
        newStart = maxOf(newStart, minOf(minStartMs, maxEndMs - newSpan))
        return TimeWindow(newStart, newStart + newSpan)
    }
}

/**
 * Zoom-Ansicht: Breite plus Ende; `endMs == null` = folgt der aktuellen
 * Zeit und endet [futureMs] nach „jetzt“ (Vorlauf für die Vorhersage, #18).
 */
data class ChartViewport(val spanMs: Long, val endMs: Long? = null, val futureMs: Long = 0L) {
    fun window(nowMs: Long): TimeWindow {
        val end = endMs ?: (nowMs + futureMs)
        return TimeWindow(end - spanMs, end)
    }

    companion object {
        /** Endet ein Fenster (±1 min) bei „jetzt + Vorlauf“, gilt es als live. */
        fun of(window: TimeWindow, nowMs: Long, futureMs: Long = 0L): ChartViewport {
            val live = kotlin.math.abs(window.endMs - (nowMs + futureMs)) <= MINUTE_MS
            return ChartViewport(window.spanMs, if (live) null else window.endMs, futureMs)
        }
    }
}

/** Vorlauf in die Zukunft je Zeitraum: 1/6 der Breite, höchstens 24 h. */
fun forecastLeadMs(spanMs: Long): Long = minOf(DAY_MS, spanMs / 6)

private val BUCKET_STEPS_MIN = longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 180, 360, 720, 1440)

/** Bucket-Größe, sodass [spanMs] höchstens [maxPoints] Punkte ergibt. */
fun bucketFor(spanMs: Long, maxPoints: Int = 1500): Long =
    BUCKET_STEPS_MIN.map { it * MINUTE_MS }
        .firstOrNull { spanMs / it <= maxPoints }
        ?: (BUCKET_STEPS_MIN.last() * MINUTE_MS)

/**
 * DB-Abfrage für ein Fenster: eine halbe Fensterbreite Vorrat links und
 * rechts (Verschieben ohne Nachladen), Grenzen auf ein Raster gerundet,
 * damit kleine Bewegungen keine neue Abfrage auslösen.
 */
data class ChartQuery(val fromMs: Long, val toMs: Long, val bucketMs: Long) {
    companion object {
        fun of(window: TimeWindow): ChartQuery {
            val bucket = bucketFor(window.spanMs)
            val chunk = maxOf(bucket, window.spanMs / 4 / bucket * bucket)
            val from = Math.floorDiv(window.startMs - window.spanMs / 2, chunk) * chunk
            val to = (Math.floorDiv(window.endMs + window.spanMs / 2, chunk) + 1) * chunk
            return ChartQuery(from, to, bucket)
        }
    }
}

private val TICK_STEPS_MIN = longArrayOf(
    1, 5, 10, 15, 30, 60, 120, 180, 360, 720,
    1440, 2 * 1440, 7 * 1440, 14 * 1440, 30 * 1440, 61 * 1440, 91 * 1440,
)

/** Zeitachsen-Ticks: Schrittweite (ms) und Tick-Zeitpunkte. */
data class TimeTicks(val stepMs: Long, val ticksMs: List<Long>)

/**
 * Ticks auf „runden“ Ortszeiten (volle Stunden, Mitternacht …), höchstens
 * [maxTicks] Stück im Fenster.
 */
fun timeTicks(window: TimeWindow, maxTicks: Int, zone: TimeZone = TimeZone.getDefault()): TimeTicks {
    val stepMin = TICK_STEPS_MIN.firstOrNull { window.spanMs / (it * MINUTE_MS) <= maxTicks.coerceAtLeast(1) }
        ?: TICK_STEPS_MIN.last()
    val cal = Calendar.getInstance(zone).apply {
        timeInMillis = window.startMs
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    if (stepMin < 1440) {
        // alle Schritte unter einem Tag teilen 1440 → Raster ab Mitternacht
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val aligned = (minuteOfDay / stepMin * stepMin).toInt()
        cal.set(Calendar.HOUR_OF_DAY, aligned / 60)
        cal.set(Calendar.MINUTE, aligned % 60)
    } else {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
    }
    val ticks = mutableListOf<Long>()
    while (cal.timeInMillis <= window.endMs) {
        if (cal.timeInMillis >= window.startMs) ticks += cal.timeInMillis
        if (stepMin < 1440) {
            cal.add(Calendar.MINUTE, stepMin.toInt())
        } else {
            cal.add(Calendar.DAY_OF_MONTH, (stepMin / 1440).toInt())
        }
    }
    return TimeTicks(stepMin * MINUTE_MS, ticks)
}

/** Ist [ms] lokale Mitternacht? */
fun isLocalMidnight(ms: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
    val cal = Calendar.getInstance(zone).apply { timeInMillis = ms }
    return cal.get(Calendar.HOUR_OF_DAY) == 0 && cal.get(Calendar.MINUTE) == 0
}

/** Wertebereich einer Y-Achse mit „runden“ Gitterlinien. */
data class AxisScale(val min: Double, val max: Double, val step: Double) {
    val ticks: List<Double>
        get() {
            val n = Math.round((max - min) / step).toInt()
            return (0..n).map { min + it * step }
        }

    fun fraction(v: Double): Float = ((v - min) / (max - min)).toFloat()

    companion object {
        /**
         * Rundet [lo]..[hi] auf ein Raster aus 1/2/5·10ⁿ mit höchstens
         * [maxTicks] Intervallen; [minRange] verhindert Überzoomen bei
         * fast konstanten Werten.
         */
        fun nice(lo: Double, hi: Double, minRange: Double, maxTicks: Int = 5): AxisScale {
            var a = lo
            var b = hi
            if (b - a < minRange) {
                val mid = (a + b) / 2
                a = mid - minRange / 2
                b = mid + minRange / 2
            }
            val raw = (b - a) / maxTicks
            val mag = 10.0.pow(floor(log10(raw)))
            val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
            return AxisScale(floor(a / step) * step, ceil(b / step) * step, step)
        }

        /**
         * Nebenachse mit genau [intervals] runden Schritten, damit ihre
         * Beschriftung auf die Gitterlinien der Hauptachse fällt. Optional
         * in [[floorLimit], [ceilLimit]] gehalten (z. B. 0…100 % rF).
         */
        fun withIntervals(
            lo: Double,
            hi: Double,
            intervals: Int,
            minRange: Double,
            floorLimit: Double = Double.NEGATIVE_INFINITY,
            ceilLimit: Double = Double.POSITIVE_INFINITY,
        ): AxisScale {
            val n = intervals.coerceAtLeast(1)
            var a = lo
            var b = hi
            if (b - a < minRange) {
                val mid = (a + b) / 2
                a = mid - minRange / 2
                b = mid + minRange / 2
            }
            val raw = (b - a) / n
            var mag = 10.0.pow(floor(log10(raw)))
            while (true) {
                for (m in listOf(1.0, 2.0, 2.5, 5.0)) {
                    val step = m * mag
                    var min = floor(a / step) * step
                    var max = min + n * step
                    if (max < b) continue
                    if (max > ceilLimit && ceilLimit - n * step >= floorLimit) {
                        max = ceilLimit
                        min = ceilLimit - n * step
                    }
                    if (min < floorLimit && floorLimit + n * step <= ceilLimit) {
                        min = floorLimit
                        max = floorLimit + n * step
                    }
                    return AxisScale(min, max, step)
                }
                mag *= 10
            }
        }
    }
}

/** Index des Punkts mit Zeitstempel am nächsten an [ms] (Liste sortiert). */
fun nearestIndex(timesMs: List<Long>, ms: Long): Int {
    if (timesMs.isEmpty()) return -1
    var i = timesMs.binarySearch(ms)
    if (i >= 0) return i
    i = -i - 1
    return when {
        i == 0 -> 0
        i >= timesMs.size -> timesMs.size - 1
        ms - timesMs[i - 1] <= timesMs[i] - ms -> i - 1
        else -> i
    }
}

internal const val CHART_DAY_MS = DAY_MS
