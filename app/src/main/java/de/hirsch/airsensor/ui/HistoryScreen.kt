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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.drawscope.clipRect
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
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.stateAt
import de.hirsch.airsensor.physics.ClimateAssessment
import de.hirsch.airsensor.physics.ClimatePoint
import de.hirsch.airsensor.physics.Interval
import de.hirsch.airsensor.physics.absoluteHumidity
import de.hirsch.airsensor.physics.assessClimate
import de.hirsch.airsensor.physics.dewPoint
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Violet = Color(0xFFC4B5FD)

/** Bänder der Bewertung (#8). */
private val VentilationColor = Color(0xFF34D399)

/** Leisten des Ist-Zustands (#20). */
private val HeaterColor = Color(0xFFF87171)
private val FanColor = Color(0xFF60A5FA)
private val OpeningColor = Color(0xFFE5E7EB)
private val CondensationColor = Color(0xFFFB923C)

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

/** Außenwerte sind stündlich: so weit darf der nächste Außenpunkt entfernt sein. */
private const val OUTDOOR_MATCH_MS = 90 * 60_000L

/** Stündliche Außenwerte bis zu dieser Lücke verbinden. */
private const val OUTDOOR_GAP_MS = 3 * 60 * 60_000L

private val OutdoorDash = PathEffect.dashPathEffect(floatArrayOf(10f, 7f))

/**
 * Punkte in die Mitte ihres Abfrage-Buckets legen. Die Mitte kommt aus der
 * Bucket-Größe, nicht aus dem Punktabstand – sonst landeten stündliche
 * Außenwerte bei feinen Buckets 30 min zu spät.
 */
private fun List<HistoryPoint>.toSamples(bucketMs: Long): List<Sample> {
    val offset = if (bucketMs > 60_000L) bucketMs / 2 else 0L
    return map { Sample(it.bucketStart + offset, it.tempC, it.humidityPercent) }
}

private val ForecastDots = PathEffect.dashPathEffect(floatArrayOf(1f, 7f))

/** Vorhersage nur bis so weit voraus zeigen (#16: 24 h). */
private const val FORECAST_HORIZON_MS = 24 * 60 * 60_000L

/** Nächster Punkt zu [ms], aber nur wenn höchstens [toleranceMs] entfernt. */
private fun List<Sample>.nearestWithin(times: List<Long>, ms: Long, toleranceMs: Long): Sample? =
    getOrNull(nearestIndex(times, ms))?.takeIf { kotlin.math.abs(it.t - ms) <= toleranceMs }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: AirsensorViewModel) {
    val range by viewModel.historyRangeFlow.collectAsStateWithLifecycle()
    val viewport by viewModel.chartViewport.collectAsStateWithLifecycle()
    val chartData by viewModel.chartData.collectAsStateWithLifecycle()
    val points = chartData.indoor
    val oldestMs by viewModel.chartOldestMs.collectAsStateWithLifecycle()

    // Uhr, damit ein live-Fenster mitwandert
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    var enabled by remember { mutableStateOf(setOf(Series.TEMP, Series.RH)) }
    var showOutdoor by remember { mutableStateOf(true) }
    var showBands by remember { mutableStateOf(true) }
    var showVanState by remember { mutableStateOf(true) }
    val config by viewModel.vanConfig.collectAsStateWithLifecycle()
    var selectedMs by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(range) { selectedMs = null }

    val samples = remember(points) { points.toSamples(chartData.bucketMs) }
    val times = remember(samples) { samples.map { it.t } }
    val outdoor = remember(chartData.outdoor) { chartData.outdoor.toSamples(chartData.bucketMs) }
    val outdoorTimes = remember(outdoor) { outdoor.map { it.t } }
    val showForecast by viewModel.chartShowForecast.collectAsStateWithLifecycle()
    val forecast = remember(chartData.forecast) { chartData.forecast.toSamples(chartData.bucketMs) }
    val forecastTimes = remember(forecast) { forecast.map { it.t } }
    // #8: Lüftungsfenster / Kondensatgefahr, gleiche Regeln wie die Empfehlung
    val assessment = remember(samples, outdoor, config) {
        assessClimate(
            samples.map { ClimatePoint(it.t, it.temp, it.rh) },
            outdoor.map { ClimatePoint(it.t, it.temp, it.rh) },
            config,
        )
    }
    val window = viewport.window(now)
    val isRangeView = viewport == viewModel.rangeViewport(range)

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
        val inFuture = selectedMs != null && selectedMs!! > now && showForecast
        val shown = if (inFuture) null else selectedMs?.let { ms ->
            samples.getOrNull(nearestIndex(times, ms))
        } ?: visible.lastOrNull()
        val shownOutdoor = when {
            inFuture -> forecast.nearestWithin(forecastTimes, selectedMs!!, OUTDOOR_MATCH_MS)
            showOutdoor && shown != null -> outdoor.nearestWithin(outdoorTimes, shown.t, OUTDOOR_MATCH_MS)
            else -> null
        }
        val shownState = if (showBands && shown != null && shownOutdoor != null) {
            when {
                assessment.condensationAt(shown.t) && assessment.ventilationAt(shown.t) ->
                    "Kondensatgefahr · Lüften hätte geholfen"
                assessment.condensationAt(shown.t) -> "Kondensatgefahr"
                assessment.ventilationAt(shown.t) -> "Lüften hätte geholfen"
                else -> "unauffällig"
            }
        } else null
        val shownVan = if (showVanState && shown != null) chartData.vanStates.stateAt(shown.t) else null
        Readout(
            shown, shownOutdoor, shownState, shownVan,
            isSelection = selectedMs != null,
            isForecast = inFuture,
            bucketMs = chartData.bucketMs,
        )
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
            vanStates = if (showVanState) chartData.vanStates else emptyList(),
            maxHeaterKw = config.maxHeaterKw,
            assessment = if (showBands) assessment else ClimateAssessment.EMPTY,
            samples = samples,
            times = times,
            outdoor = if (showOutdoor) outdoor else emptyList(),
            outdoorTimes = if (showOutdoor) outdoorTimes else emptyList(),
            forecast = if (showForecast) forecast else emptyList(),
            forecastTimes = if (showForecast) forecastTimes else emptyList(),
            nowMs = now,
            window = window,
            enabled = enabled,
            selectedMs = selectedMs,
            modifier = Modifier.fillMaxWidth().height(280.dp),
            onSelect = { selectedMs = it },
            onWindowChange = { w ->
                viewModel.setChartViewport(ChartViewport.of(w, System.currentTimeMillis(), viewport.futureMs))
            },
            onReset = {
                selectedMs = null
                viewModel.selectHistoryRange(range)
            },
            limits = {
                val n = System.currentTimeMillis()
                val minStart = minOf(oldestMs ?: (n - range.millis), n - range.millis)
                val maxEnd = if (showForecast && forecast.isNotEmpty()) n + FORECAST_HORIZON_MS else n
                minStart to maxEnd
            },
        )
        Spacer(Modifier.height(8.dp))

        // ---- Kurven ein-/ausblenden ---------------------------------------
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = showOutdoor,
                onClick = { showOutdoor = !showOutdoor },
                label = { Text("Außen") },
                leadingIcon = {
                    Canvas(Modifier.size(width = 16.dp, height = 10.dp)) {
                        drawLine(
                            Color.White.copy(alpha = if (showOutdoor) 0.85f else 0.3f),
                            Offset(0f, size.height / 2),
                            Offset(size.width, size.height / 2),
                            strokeWidth = 2.5f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 5f)),
                        )
                    }
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color.White.copy(alpha = 0.12f),
                    selectedLabelColor = Color.White,
                ),
            )
            FilterChip(
                selected = showForecast,
                onClick = { viewModel.setShowForecast(!showForecast) },
                label = { Text("Vorhersage") },
                leadingIcon = {
                    Canvas(Modifier.size(width = 16.dp, height = 10.dp)) {
                        drawLine(
                            Color.White.copy(alpha = if (showForecast) 0.9f else 0.3f),
                            Offset(1f, size.height / 2),
                            Offset(size.width, size.height / 2),
                            strokeWidth = 3f,
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 6f)),
                        )
                    }
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color.White.copy(alpha = 0.12f),
                    selectedLabelColor = Color.White,
                ),
            )
            FilterChip(
                selected = showVanState,
                onClick = { showVanState = !showVanState },
                label = { Text("Ist-Zustand") },
                leadingIcon = {
                    Canvas(Modifier.size(width = 16.dp, height = 10.dp)) {
                        val a = if (showVanState) 1f else 0.35f
                        val h = size.height / 3 - 1f
                        listOf(HeaterColor, FanColor, OpeningColor).forEachIndexed { i, c ->
                            drawRect(
                                c.copy(alpha = a),
                                topLeft = Offset(0f, i * (h + 1.5f)),
                                size = androidx.compose.ui.geometry.Size(size.width, h),
                            )
                        }
                    }
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color.White.copy(alpha = 0.12f),
                    selectedLabelColor = Color.White,
                ),
            )
            FilterChip(
                selected = showBands,
                onClick = { showBands = !showBands },
                label = { Text("Bewertung") },
                leadingIcon = {
                    Canvas(Modifier.size(width = 16.dp, height = 10.dp)) {
                        val a = if (showBands) 1f else 0.35f
                        val h = size.height / 2 - 1f
                        drawRect(VentilationColor.copy(alpha = a), size = androidx.compose.ui.geometry.Size(size.width, h))
                        drawRect(
                            CondensationColor.copy(alpha = a),
                            topLeft = Offset(0f, h + 2f),
                            size = androidx.compose.ui.geometry.Size(size.width, h),
                        )
                    }
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color.White.copy(alpha = 0.12f),
                    selectedLabelColor = Color.White,
                ),
            )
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
        val visibleOutdoor = if (showOutdoor) {
            outdoor.filter { it.t in window.startMs..window.endMs }
        } else emptyList()
        if (visible.isNotEmpty() || visibleOutdoor.isNotEmpty()) {
            WindowStats(visible, visibleOutdoor, enabled)
        }
        if (showBands && assessment != ClimateAssessment.EMPTY) {
            val v = assessment.ventilationMs(window.startMs, window.endMs)
            val c = assessment.condensationMs(window.startMs, window.endMs)
            Column(Modifier.padding(bottom = 4.dp)) {
                Row {
                    Text("Lüften hätte geholfen: ", style = MaterialTheme.typography.labelMedium)
                    Text(formatShare(v, window.spanMs), style = MaterialTheme.typography.labelMedium, color = VentilationColor)
                }
                Row {
                    Text("Kondensatgefahr: ", style = MaterialTheme.typography.labelMedium)
                    Text(formatShare(c, window.spanMs), style = MaterialTheme.typography.labelMedium, color = CondensationColor)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tippen/Ziehen: ablesen · 2 Finger: zoomen & verschieben · Doppeltipp: zurück" +
                    (if (showOutdoor) " · gestrichelt: außen (Open-Meteo)" else "") +
                    (if (showForecast) " · gepunktet: Vorhersage" else "") +
                    (if (showVanState) " · Leisten oben: Heizung, Lüfter, Luke/Fenster" else ""),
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

@Composable
private fun Readout(
    sample: Sample?,
    outdoor: Sample?,
    state: String?,
    van: VanState?,
    isSelection: Boolean,
    isForecast: Boolean,
    bucketMs: Long,
) {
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
        if (sample == null && outdoor == null) {
            Text("–", style = MaterialTheme.typography.bodyMedium)
        } else {
            ReadoutValues(sample, outdoor, state, van, isSelection, isForecast, bucketMs, dateFormat)
        }
    }
}

@Composable
private fun ReadoutValues(
    sample: Sample?,
    outdoor: Sample?,
    state: String?,
    van: VanState?,
    isSelection: Boolean,
    isForecast: Boolean,
    bucketMs: Long,
    dateFormat: SimpleDateFormat,
) {
    Column {
        val avg = if (bucketMs > 60_000L && !isForecast) " · Ø ${formatDuration(bucketMs)}" else ""
        val t = sample?.t ?: outdoor!!.t
        val prefix = when {
            isForecast -> "Vorhersage · "
            isSelection -> ""
            else -> "zuletzt · "
        }
        Text(
            prefix + dateFormat.format(Date(t)) + avg,
            style = MaterialTheme.typography.labelMedium,
            color = if (isForecast) SkyBlue else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        )
        Spacer(Modifier.height(2.dp))
        if (sample != null) ReadoutRow("innen", sample, alpha = 1f)
        if (outdoor != null) ReadoutRow("außen", outdoor, alpha = 0.7f)
        if (van != null) {
            Text(
                listOf(
                    if (van.heaterOn) "Heizung %.1f kW".format(van.heaterKw) else "Heizung aus",
                    "Lüfter ${van.fanPercent} %",
                    "Luke ${van.hatch.label}",
                    "Fenster ${van.sideWindow.label}",
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
            )
        }
        if (state != null) {
            Text(
                state,
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    state.startsWith("Kondensat") -> CondensationColor
                    state.startsWith("Lüften") -> VentilationColor
                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                },
            )
        }
    }
}

/** Eine Wertezeile; Spalten per weight, damit innen/außen untereinander stehen. */
@Composable
private fun ReadoutRow(label: String, sample: Sample, alpha: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            modifier = Modifier.width(36.dp),
        )
        Series.entries.forEach { s ->
            val v = sample.value(s)
            Text(
                if (v.isNaN()) "–" else s.format(v),
                color = s.color.copy(alpha = alpha),
                fontWeight = if (s == Series.TEMP && alpha == 1f) FontWeight.SemiBold else FontWeight.Normal,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun WindowStats(visible: List<Sample>, visibleOutdoor: List<Sample>, enabled: Set<Series>) {
    fun line(prefix: String, list: List<Sample>, s: Series): String? {
        val vals = list.map { it.value(s) }.filter { !it.isNaN() }
        if (vals.isEmpty()) return null
        return "$prefix${s.label}: ${s.format(vals.min())} … ${s.format(vals.max())}  (Ø ${s.format(vals.average())})"
    }
    val lines = Series.entries.filter { it in enabled }.flatMap { s ->
        listOfNotNull(line("", visible, s), line("Außen ", visibleOutdoor, s))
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

/** Dauer und Anteil am Ausschnitt: „45 min (3 %)“, „63 h (38 %)“. */
private fun formatShare(ms: Long, spanMs: Long): String {
    val min = ms / 60_000
    val duration = when {
        min < 60 -> "$min min"
        min < 600 -> "%d h %02d min".format(min / 60, min % 60)
        else -> "${Math.round(min / 60.0)} h"
    }
    val pct = if (spanMs > 0) Math.round(100.0 * ms / spanMs) else 0
    return "$duration ($pct %)"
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
    vanStates: List<VanState>,
    maxHeaterKw: Double,
    assessment: ClimateAssessment,
    samples: List<Sample>,
    times: List<Long>,
    outdoor: List<Sample>,
    outdoorTimes: List<Long>,
    forecast: List<Sample>,
    forecastTimes: List<Long>,
    nowMs: Long,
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

        // --- Bewertung (#8): leichte Schattierung + zwei Leisten unten -----
        val strip = 5.dp.toPx()
        fun band(list: List<Interval>, color: Color, row: Int) {
            list.forEach { iv ->
                if (iv.toMs < window.startMs || iv.fromMs > window.endMs) return@forEach
                val x0 = x(iv.fromMs).coerceIn(padX, padX + plotW)
                val x1 = x(iv.toMs).coerceIn(padX, padX + plotW)
                if (x1 - x0 < 0.5f) return@forEach
                drawRect(color.copy(alpha = 0.06f), Offset(x0, topPad), androidx.compose.ui.geometry.Size(x1 - x0, plotH))
                val y0 = topPad + plotH - (row + 1) * (strip + 1f)
                drawRect(color.copy(alpha = 0.85f), Offset(x0, y0), androidx.compose.ui.geometry.Size(x1 - x0, strip))
            }
        }
        band(assessment.ventilation, VentilationColor, row = 1)
        band(assessment.condensation, CondensationColor, row = 0)

        // --- Ist-Zustand (#20): drei Leisten oben, Deckkraft = Stärke --------
        vanStates.forEachIndexed { i, st ->
            val from = maxOf(st.timestampMs, window.startMs)
            val to = minOf(vanStates.getOrNull(i + 1)?.timestampMs ?: nowMs, window.endMs)
            if (to <= from) return@forEachIndexed
            val x0 = x(from).coerceIn(padX, padX + plotW)
            val x1 = x(to).coerceIn(padX, padX + plotW)
            if (x1 - x0 < 0.5f) return@forEachIndexed
            fun row(r: Int, color: Color, strength: Float) {
                if (strength <= 0f) return
                drawRect(
                    color.copy(alpha = 0.25f + 0.65f * strength.coerceIn(0f, 1f)),
                    Offset(x0, topPad + r * (strip + 1f)),
                    androidx.compose.ui.geometry.Size(x1 - x0, strip),
                )
            }
            row(0, HeaterColor, if (st.heaterOn) (st.heaterKw / maxHeaterKw).toFloat() else 0f)
            row(1, FanColor, st.fanPercent / 100f)
            val opening = maxOf(st.hatch.ordinal, st.sideWindow.ordinal) / 2f
            row(2, OpeningColor, opening)
        }

        val margin = window.spanMs / 50
        fun inView(p: Sample) = p.t >= window.startMs - margin && p.t <= window.endMs + margin
        val visible = samples.filter(::inView)
        // Außen: einen Punkt über den Rand hinaus, damit die Linie bis an den Rand reicht
        val visibleOut = outdoor.filter { it.t >= window.startMs - OUTDOOR_GAP_MS && it.t <= window.endMs + OUTDOOR_GAP_MS }
        val visibleFc = forecast.filter { it.t >= window.startMs - OUTDOOR_GAP_MS && it.t <= window.endMs + OUTDOOR_GAP_MS }

        // --- „jetzt“ + Zukunft leicht getönt (#18) ---------------------------
        if (nowMs in window.startMs..window.endMs && window.endMs > nowMs + 60_000L) {
            val nx = x(nowMs)
            drawRect(
                Color.White.copy(alpha = 0.035f),
                Offset(nx, topPad),
                androidx.compose.ui.geometry.Size(padX + plotW - nx, plotH),
            )
            drawLine(Color.White.copy(alpha = 0.3f), Offset(nx, topPad), Offset(nx, topPad + plotH), 1.5f)
            val label = "jetzt"
            drawContext.canvas.nativeCanvas.drawText(
                label, (nx + 4f).coerceAtMost(padX + plotW - labelPaint.measureText(label)), topPad + labelPaint.textSize, labelPaint,
            )
        }

        if (visible.isEmpty() && visibleOut.isEmpty() && visibleFc.isEmpty()) return@Canvas

        // --- Y-Skalen aus dem sichtbaren Ausschnitt (innen + außen) --------
        fun rangeOf(series: List<Series>): Pair<Double, Double>? {
            val vals = series.flatMap { s ->
                visible.map { it.value(s) } + visibleOut.filter(::inView).map { it.value(s) } +
                    visibleFc.filter(::inView).map { it.value(s) }
            }.filter { !it.isNaN() }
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
        fun pathOf(list: List<Sample>, s: Series, scale: AxisScale, maxGapMs: Long): Path {
            val path = Path()
            var prevT = Long.MIN_VALUE
            var started = false
            list.forEach { p ->
                val v = p.value(s)
                if (v.isNaN()) {
                    started = false
                    return@forEach
                }
                val px = x(p.t)
                val py = y(scale.fraction(v))
                if (!started || p.t - prevT > maxGapMs) path.moveTo(px, py) else path.lineTo(px, py)
                started = true
                prevT = p.t
            }
            return path
        }
        // Plotbereich beschneiden: Außenlinien reichen über den Rand hinaus
        clipRect(padX, topPad, padX + plotW, topPad + plotH) {
            Series.entries.filter { it in enabled }.forEach { s ->
                val scale = scaleOf(s) ?: return@forEach
                if (visibleOut.isNotEmpty()) {
                    drawPath(
                        pathOf(visibleOut, s, scale, maxOf(OUTDOOR_GAP_MS, gapMs)),
                        s.color.copy(alpha = 0.7f),
                        style = Stroke(width = 2f, cap = StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = OutdoorDash),
                    )
                }
                if (visibleFc.isNotEmpty()) {
                    drawPath(
                        pathOf(visibleFc, s, scale, OUTDOOR_GAP_MS),
                        s.color.copy(alpha = 0.85f),
                        style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = ForecastDots),
                    )
                }
                drawPath(
                    pathOf(visible, s, scale, gapMs),
                    s.color,
                    style = Stroke(
                        width = if (s == Series.TEMP) 2.5f else 2f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }

        // --- Fadenkreuz ------------------------------------------------------
        selectedMs?.takeIf { it > nowMs && forecast.isNotEmpty() }?.let { ms ->
            val p = forecast.nearestWithin(forecastTimes, ms, OUTDOOR_MATCH_MS) ?: return@let
            if (p.t < window.startMs || p.t > window.endMs) return@let
            val px = x(p.t)
            drawLine(
                SkyBlue.copy(alpha = 0.6f),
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
                    drawCircle(PanelBg, 5f, c)
                    drawCircle(s.color, 4f, c, style = Stroke(2f))
                }
            }
        }
        selectedMs?.takeIf { it <= nowMs || forecast.isEmpty() }?.let { ms ->
            val idx = nearestIndex(times, ms)
            val p = samples.getOrNull(idx) ?: return@let
            if (p.t < window.startMs || p.t > window.endMs) return@let
            val px = x(p.t)
            val out = outdoor.nearestWithin(outdoorTimes, p.t, OUTDOOR_MATCH_MS)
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
                val ov = out?.value(s) ?: Double.NaN
                if (!ov.isNaN()) {
                    val c = Offset(x(out!!.t), y(scale.fraction(ov)))
                    drawCircle(PanelBg, 5f, c)
                    drawCircle(s.color.copy(alpha = 0.7f), 4f, c, style = Stroke(2f))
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
