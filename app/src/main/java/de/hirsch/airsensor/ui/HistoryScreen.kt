package de.hirsch.airsensor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.hirsch.airsensor.AirsensorViewModel
import de.hirsch.airsensor.HistoryRange
import de.hirsch.airsensor.data.HistoryPoint
import de.hirsch.airsensor.physics.absoluteHumidity
import de.hirsch.airsensor.physics.dewPoint
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Violet = Color(0xFFC4B5FD)

/** Darstellbare Kurven; links °C-Achse, rechts Feuchte-Achsen. */
private enum class Series(val label: String, val color: Color, val leftAxis: Boolean) {
    TEMP("Temperatur", Teal, true),
    DEW("Taupunkt", Amber, true),
    RH("rel. Feuchte", SkyBlue, false),
    AH("abs. Feuchte", Violet, false),
}

/** Graphenpunkt mit abgeleiteten Größen (einmal pro Datenstand berechnet). */
private class Sample(val t: Long, val temp: Double, val rh: Double) {
    val dew: Double = if (rh > 0.0) dewPoint(temp, rh) else Double.NaN
    val ah: Double = absoluteHumidity(temp, rh)

    fun value(s: Series): Double = when (s) {
        Series.TEMP -> temp
        Series.DEW -> dew
        Series.RH -> rh
        Series.AH -> ah
    }
}

private fun Series.format(v: Double): String = when (this) {
    Series.TEMP, Series.DEW -> "%.1f °C".format(v)
    Series.RH -> "%.0f %%".format(v)
    Series.AH -> "%.1f g/m³".format(v)
}

/** Kürzeste sichtbare Fensterbreite beim Hineinzoomen. */
private const val MIN_SPAN_MS = 30 * 60_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: AirsensorViewModel) {
    val range by viewModel.historyRangeFlow.collectAsStateWithLifecycle()
    val viewport by viewModel.chartViewport.collectAsStateWithLifecycle()
    val points by viewModel.chartPoints.collectAsStateWithLifecycle()
    val oldestMs by viewModel.chartOldestMs.collectAsStateWithLifecycle()

    // Uhr, damit ein live-Fenster mitwandert
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    var enabled by remember { mutableStateOf(setOf(Series.TEMP, Series.RH)) }
    var selectedMs by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(range) { selectedMs = null }

    val samples = remember(points) {
        points.map { Sample(it.bucketStart + bucketCenterOffset(points), it.tempC, it.humidityPercent) }
    }
    val times = remember(samples) { samples.map { it.t } }
    val window = viewport.window(now)
    val isRangeView = viewport == ChartViewport(range.millis)

    Column(Modifier.padding(16.dp)) {
        // ---- Zeitraum -------------------------------------------------------
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HistoryRange.entries.forEach { r ->
                FilterChip(
                    selected = r == range && isRangeView,
                    onClick = {
                        selectedMs = null
                        viewModel.selectHistoryRange(r)
                    },
                    label = { Text(r.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Teal.copy(alpha = 0.18f),
                        selectedLabelColor = Teal,
                    ),
                )
            }
        }
        Spacer(Modifier.height(4.dp))

        // ---- Ablesezeile ---------------------------------------------------
        val visible = samples.filter { it.t in window.startMs..window.endMs }
        val shown = selectedMs?.let { ms ->
            samples.getOrNull(nearestIndex(times, ms))
        } ?: visible.lastOrNull()
        Readout(shown, isSelection = selectedMs != null, bucketMs = bucketOf(points))
        Spacer(Modifier.height(6.dp))

        if (samples.isEmpty()) {
            Text(
                "Keine Daten im Ausschnitt.\n" +
                    "App offen lassen (Live-Werte) oder „Historie laden“ drücken – " +
                    "der Sensor liefert bis zu 20 Tage rückwirkend.",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(vertical = 24.dp),
            )
        }

        InteractiveChart(
            samples = samples,
            times = times,
            window = window,
            enabled = enabled,
            selectedMs = selectedMs,
            modifier = Modifier.fillMaxWidth().height(280.dp),
            onSelect = { selectedMs = it },
            onWindowChange = { w -> viewModel.setChartViewport(ChartViewport.of(w, System.currentTimeMillis())) },
            onReset = {
                selectedMs = null
                viewModel.selectHistoryRange(range)
            },
            limits = {
                val n = System.currentTimeMillis()
                val minStart = minOf(oldestMs ?: (n - range.millis), n - range.millis)
                minStart to n
            },
        )
        Spacer(Modifier.height(8.dp))

        // ---- Kurven ein-/ausblenden ---------------------------------------
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Series.entries.forEach { s ->
                val on = s in enabled
                FilterChip(
                    selected = on,
                    onClick = {
                        // mindestens eine Kurve bleibt sichtbar
                        if (!on) enabled = enabled + s else if (enabled.size > 1) enabled = enabled - s
                    },
                    label = { Text(s.label) },
                    leadingIcon = {
                        Canvas(Modifier.size(10.dp)) {
                            drawCircle(if (on) s.color else s.color.copy(alpha = 0.3f), size.minDimension / 2)
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = s.color.copy(alpha = 0.15f),
                        selectedLabelColor = s.color,
                    ),
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // ---- Statistik des Ausschnitts + Bedienhinweis --------------------
        if (visible.isNotEmpty()) {
            WindowStats(visible, enabled)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tippen/Ziehen: ablesen · 2 Finger: zoomen & verschieben · Doppeltipp: zurück",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                modifier = Modifier.weight(1f),
            )
            if (!isRangeView) {
                TextButton(onClick = {
                    selectedMs = null
                    viewModel.selectHistoryRange(range)
                }) { Text("Zurücksetzen", color = Teal) }
            }
        }
    }
}

/** Abstand zweier Punkte = Bucket-Größe (für die Anzeige „Ø 10 min“). */
private fun bucketOf(points: List<HistoryPoint>): Long {
    if (points.size < 2) return 60_000L
    var min = Long.MAX_VALUE
    for (i in 1 until minOf(points.size, 50)) {
        min = minOf(min, points[i].bucketStart - points[i - 1].bucketStart)
    }
    return min.coerceAtLeast(60_000L)
}

/** Punkte in der Bucket-Mitte zeichnen (Mittelwert über den Bucket). */
private fun bucketCenterOffset(points: List<HistoryPoint>): Long {
    val b = bucketOf(points)
    return if (b > 60_000L) b / 2 else 0L
}

@Composable
private fun Readout(sample: Sample?, isSelection: Boolean, bucketMs: Long) {
    val dateFormat = remember { SimpleDateFormat("EE dd.MM. HH:mm", Locale.GERMAN) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(PanelBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        // kein return@Column: frühes Return aus einem Inline-Composable
        // bringt mit Compose-Compiler 1.5.8 die Gruppen durcheinander
        // (Absturz in ComposerImpl.exitGroup, 2026-11-06)
        if (sample == null) {
            Text("–", style = MaterialTheme.typography.bodyMedium)
        } else {
            ReadoutValues(sample, isSelection, bucketMs, dateFormat)
        }
    }
}

@Composable
private fun ReadoutValues(sample: Sample, isSelection: Boolean, bucketMs: Long, dateFormat: SimpleDateFormat) {
    Column {
        val avg = if (bucketMs > 60_000L) " · Ø ${formatDuration(bucketMs)}" else ""
        Text(
            (if (isSelection) "" else "zuletzt · ") + dateFormat.format(Date(sample.t)) + avg,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        )
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Series.entries.forEach { s ->
                val v = sample.value(s)
                Text(
                    if (v.isNaN()) "–" else s.format(v),
                    color = s.color,
                    fontWeight = if (s == Series.TEMP) FontWeight.SemiBold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun WindowStats(visible: List<Sample>, enabled: Set<Series>) {
    val lines = Series.entries.filter { it in enabled }.mapNotNull { s ->
        val vals = visible.map { it.value(s) }.filter { !it.isNaN() }
        if (vals.isEmpty()) return@mapNotNull null
        "${s.label}: ${s.format(vals.min())} … ${s.format(vals.max())}  (Ø ${s.format(vals.average())})"
    }
    Column(Modifier.padding(bottom = 4.dp)) {
        Text(
            "Im Ausschnitt",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        )
        lines.forEach {
            Text(it, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun formatDuration(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 60 -> "$min min"
        min % 60 == 0L && min < 1440 -> "${min / 60} h"
        else -> "${min / 1440} d"
    }
}

/**
 * Graph mit Gesten:
 * - 1 Finger tippen/ziehen → Wert ablesen (Fadenkreuz)
 * - 2 Finger → zoomen (Spreizen) und verschieben
 * - Doppeltipp → zurück auf den gewählten Zeitraum
 */
@Composable
private fun InteractiveChart(
    samples: List<Sample>,
    times: List<Long>,
    window: TimeWindow,
    enabled: Set<Series>,
    selectedMs: Long?,
    modifier: Modifier,
    onSelect: (Long) -> Unit,
    onWindowChange: (TimeWindow) -> Unit,
    onReset: () -> Unit,
    limits: () -> Pair<Long, Long>,
) {
    val density = LocalDensity.current
    val padX = with(density) { 8.dp.toPx() }
    val topPad = with(density) { 14.dp.toPx() }
    val bottomPad = with(density) { 22.dp.toPx() }
    val labelPaint = remember(density) {
        android.graphics.Paint().apply {
            color = android.graphics.Color.argb(160, 231, 239, 234)
            textSize = with(density) { 10.sp.toPx() }
            isAntiAlias = true
        }
    }
    val gridColor = Color.White.copy(alpha = 0.08f)
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.GERMAN) }
    val dayFmt = remember { SimpleDateFormat("dd.MM.", Locale.GERMAN) }
    val monthFmt = remember { SimpleDateFormat("MMM yy", Locale.GERMAN) }

    val currentWindow by rememberUpdatedState(window)
    val currentLimits by rememberUpdatedState(limits)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnWindow by rememberUpdatedState(onWindowChange)
    val currentOnReset by rememberUpdatedState(onReset)

    val gestures = Modifier.pointerInput(Unit) {
        var lastTapUpMs = 0L
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val plotW = size.width - 2 * padX
            var win = currentWindow
            fun timeAt(x: Float) = win.timeAt(((x - padX) / plotW).coerceIn(0f, 1f))

            currentOnSelect(timeAt(down.position.x))
            down.consume()
            var multiTouch = false
            var moved = false
            var upTime = down.uptimeMillis
            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    upTime = event.changes.firstOrNull()?.uptimeMillis ?: upTime
                    break
                }
                if (pressed.size >= 2) {
                    multiTouch = true
                    val zoom = event.calculateZoom()
                    val pan = event.calculatePan()
                    val centroid = event.calculateCentroid(useCurrent = true)
                    val (minStart, maxEnd) = currentLimits()
                    win = win.zoomPan(
                        zoom = zoom,
                        panFraction = pan.x / plotW,
                        anchorFraction = ((centroid.x - padX) / plotW).coerceIn(0f, 1f),
                        minSpanMs = MIN_SPAN_MS,
                        minStartMs = minStart,
                        maxEndMs = maxEnd,
                    )
                    currentOnWindow(win)
                } else if (!multiTouch) {
                    val p = pressed.first()
                    if ((p.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        moved = true
                    }
                    currentOnSelect(timeAt(p.position.x))
                }
                event.changes.forEach { it.consume() }
            }
            val isTap = !multiTouch && !moved && upTime - down.uptimeMillis < 300
            if (isTap) {
                if (down.uptimeMillis - lastTapUpMs < 300) {
                    currentOnReset()
                    lastTapUpMs = 0L
                } else {
                    lastTapUpMs = upTime
                }
            }
        }
    }

    Canvas(modifier = modifier.background(PanelBg, RoundedCornerShape(12.dp)).then(gestures)) {
        val plotW = size.width - 2 * padX
        val plotH = size.height - topPad - bottomPad
        fun x(ms: Long) = padX + window.fractionOf(ms) * plotW
        fun y(frac: Float) = topPad + (1f - frac) * plotH

        // --- Zeitachse -----------------------------------------------------
        val labelW = labelPaint.measureText("00.00.") + 28f
        val ticks = timeTicks(window, maxTicks = (plotW / labelW).toInt().coerceAtLeast(2))
        ticks.ticksMs.forEach { t ->
            val px = x(t)
            drawLine(gridColor, Offset(px, topPad), Offset(px, topPad + plotH), 1f)
            val label = when {
                ticks.stepMs >= 28 * CHART_DAY_MS -> monthFmt.format(Date(t))
                ticks.stepMs >= CHART_DAY_MS || isLocalMidnight(t) -> dayFmt.format(Date(t))
                else -> timeFmt.format(Date(t))
            }
            val w = labelPaint.measureText(label)
            val lx = (px - w / 2).coerceIn(2f, size.width - w - 2f)
            drawContext.canvas.nativeCanvas.drawText(label, lx, size.height - 6f, labelPaint)
        }

        val visible = samples.filter { it.t >= window.startMs - window.spanMs / 50 && it.t <= window.endMs + window.spanMs / 50 }
        if (visible.isEmpty()) return@Canvas

        // --- Y-Skalen aus dem sichtbaren Ausschnitt ------------------------
        fun rangeOf(series: List<Series>): Pair<Double, Double>? {
            val vals = series.flatMap { s -> visible.map { it.value(s) } }.filter { !it.isNaN() }
            return if (vals.isEmpty()) null else vals.min() to vals.max()
        }
        val leftSeries = Series.entries.filter { it.leftAxis && it in enabled }
        // Hauptachse bestimmt die Zahl der Gitterintervalle; Nebenachsen
        // bekommen runde Schritte mit derselben Intervallzahl.
        val leftScale = rangeOf(leftSeries)?.let { (lo, hi) -> AxisScale.nice(lo, hi, minRange = 2.0) }
        var intervals = leftScale?.ticks?.size?.minus(1) ?: 4
        val rhScale = if (Series.RH in enabled) {
            rangeOf(listOf(Series.RH))?.let { (lo, hi) ->
                AxisScale.withIntervals(lo, hi, intervals, minRange = 10.0, floorLimit = 0.0, ceilLimit = 100.0)
            }
        } else null
        if (leftScale == null && rhScale != null) intervals = rhScale.ticks.size - 1
        val ahScale = if (Series.AH in enabled) {
            rangeOf(listOf(Series.AH))?.let { (lo, hi) ->
                AxisScale.withIntervals(lo, hi, intervals, minRange = 2.0, floorLimit = 0.0)
            }
        } else null
        val scaleOf: (Series) -> AxisScale? = { s ->
            when (s) {
                Series.TEMP, Series.DEW -> leftScale
                Series.RH -> rhScale
                Series.AH -> ahScale
            }
        }

        // Gitter: Raster der primären Achse; andere Achsen an denselben Linien
        val primary = leftScale ?: rhScale ?: ahScale ?: return@Canvas
        primary.ticks.forEach { tv ->
            val frac = primary.fraction(tv)
            val py = y(frac)
            drawLine(gridColor, Offset(padX, py), Offset(padX + plotW, py), 1f)
            leftScale?.let { ls ->
                val v = ls.min + frac * (ls.max - ls.min)
                drawAxisLabel("%.1f°".format(v), padX + 2f, py - 4f, labelPaint, null)
            }
            var rowY = py - 4f
            listOfNotNull(
                rhScale?.let { "%.0f%%".format(it.min + frac * (it.max - it.min)) to Series.RH.color },
                ahScale?.let { "%.1f g".format(it.min + frac * (it.max - it.min)) to Series.AH.color },
            ).forEach { (text, color) ->
                val w = labelPaint.measureText(text)
                drawAxisLabel(text, padX + plotW - w - 2f, rowY, labelPaint, color)
                rowY += labelPaint.textSize + 2f
            }
        }

        // --- Kurven (Lücken > 2,5 Buckets werden nicht verbunden) ---------
        val gapMs = ((visible.zipWithNext { a, b -> b.t - a.t }.minOrNull() ?: 60_000L) * 2.5).toLong()
            .coerceAtLeast(3 * 60_000L)
        Series.entries.filter { it in enabled }.forEach { s ->
            val scale = scaleOf(s) ?: return@forEach
            val path = Path()
            var prevT = Long.MIN_VALUE
            var started = false
            visible.forEach { p ->
                val v = p.value(s)
                if (v.isNaN()) {
                    started = false
                    return@forEach
                }
                val px = x(p.t)
                val py = y(scale.fraction(v))
                if (!started || p.t - prevT > gapMs) path.moveTo(px, py) else path.lineTo(px, py)
                started = true
                prevT = p.t
            }
            drawPath(
                path,
                s.color,
                style = Stroke(
                    width = if (s == Series.TEMP) 2.5f else 2f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }

        // --- Fadenkreuz ------------------------------------------------------
        selectedMs?.let { ms ->
            val idx = nearestIndex(times, ms)
            val p = samples.getOrNull(idx) ?: return@let
            if (p.t < window.startMs || p.t > window.endMs) return@let
            val px = x(p.t)
            drawLine(
                Color.White.copy(alpha = 0.5f),
                Offset(px, topPad),
                Offset(px, topPad + plotH),
                1.5f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
            )
            Series.entries.filter { it in enabled }.forEach { s ->
                val scale = scaleOf(s) ?: return@forEach
                val v = p.value(s)
                if (!v.isNaN()) {
                    val c = Offset(px, y(scale.fraction(v)))
                    drawCircle(PanelBg, 6f, c)
                    drawCircle(s.color, 4.5f, c)
                }
            }
        }
    }
}

private fun DrawScope.drawAxisLabel(
    text: String,
    x: Float,
    y: Float,
    paint: android.graphics.Paint,
    color: Color?,
) {
    val old = paint.color
    if (color != null) paint.color = color.copy(alpha = 0.8f).toArgb()
    drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
    paint.color = old
}
