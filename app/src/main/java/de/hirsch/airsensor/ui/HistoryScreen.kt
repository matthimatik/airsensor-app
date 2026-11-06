package de.hirsch.airsensor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.hirsch.airsensor.AirsensorViewModel
import de.hirsch.airsensor.HistoryRange
import de.hirsch.airsensor.data.Measurement
import de.hirsch.airsensor.data.MeasurementKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(viewModel: AirsensorViewModel) {
    val range by viewModel.historyRangeFlow.collectAsStateWithLifecycle()
    val measurements by viewModel.historyFlow(range)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    Column(Modifier.padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            HistoryRange.entries.forEach { r ->
                TextButton(
                    onClick = { viewModel.historyRangeFlow.value = r },
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = r.label,
                        color = if (r == range) Teal else MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.6f
                        ),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        if (measurements.isEmpty()) {
            Text(
                "Noch keine Daten im Zeitraum ${range.label}.\n" +
                    "App offen lassen (Live-Werte) oder „Historie laden“ drücken.",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        } else {
            Text(
                "Temperatur (°C) und rel. Feuchte (%) – ${measurements.size} Werte",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            Spacer(Modifier.height(8.dp))
            HistoryChart(measurements, Modifier.fillMaxWidth().height(240.dp))
            Spacer(Modifier.height(8.dp))
            ChartLegend(measurements)
        }
    }
}

@Composable
private fun HistoryChart(measurements: List<Measurement>, modifier: Modifier) {
    val tempColor = Teal
    val humColor = SkyBlue
    val gridColor = Color.White.copy(alpha = 0.08f)
    val labelPaint = android.graphics.Paint().apply {
        color = android.graphics.Color.argb(160, 231, 239, 234)
        textSize = with(LocalDensity.current) { 10.sp.toPx() }
        isAntiAlias = true
    }
    val dateFormat = SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault())

    val temps = measurements.map { it.tempC.toFloat() }
    val hums = measurements.map { it.humidityPercent.toFloat() }
    val tMin = temps.min() - 1f
    val tMax = temps.max() + 1f
    val hMin = (hums.min() - 5f).coerceAtLeast(0f)
    val hMax = (hums.max() + 5f).coerceAtMost(100f).let { if (it <= hMin) hMin + 10f else it }

    val t0 = measurements.first().timestampMs.toFloat()
    val t1 = measurements.last().timestampMs.toFloat()
    val timeSpan = (t1 - t0).coerceAtLeast(1f)

    Canvas(modifier = modifier.background(PanelBg, RoundedCornerShape(12.dp))) {
        val labelRoom = 44f
        val topPad = 16f
        val bottomPad = 28f
        val chartW = size.width - labelRoom - 12f
        val chartH = size.height - topPad - bottomPad

        fun x(ms: Long) = 12f + (ms - t0) / timeSpan * chartW
        fun yTemp(v: Float) = topPad + (1f - (v - tMin) / (tMax - tMin)) * chartH
        fun yHum(v: Float) = topPad + (1f - (v - hMin) / (hMax - hMin)) * chartH

        // horizontale Gitterlinien + Achsenbeschriftung
        for (i in 0..4) {
            val frac = i / 4f
            val y = topPad + frac * chartH
            drawLine(gridColor, Offset(12f, y), Offset(12f + chartW, y), 1f)
            val tLabel = "%.1f".format(tMax - frac * (tMax - tMin))
            drawContext.canvas.nativeCanvas.drawText(
                tLabel, 14f, y - 4f, labelPaint
            )
            val hLabel = "%.0f".format(hMax - frac * (hMax - hMin))
            drawContext.canvas.nativeCanvas.drawText(
                hLabel, size.width - 10f - labelPaint.measureText(hLabel), y - 4f, labelPaint
            )
        }

        // Zeitachsen-Labels
        val steps = 4
        for (i in 0..steps) {
            val ms = t0 + i / steps.toFloat() * timeSpan
            val label = dateFormat.format(Date(ms.toLong()))
            val px = x(ms.toLong())
            drawContext.canvas.nativeCanvas.drawText(
                label,
                px - labelPaint.measureText(label) / 2,
                size.height - 8f,
                labelPaint,
            )
        }

        fun path(values: List<Float>, yOf: (Float) -> Float): Path =
            Path().apply {
                measurements.forEachIndexed { i, m ->
                    val px = x(m.timestampMs)
                    val py = yOf(values[i])
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
            }

        drawPath(path(temps, ::yTemp), tempColor, style = Stroke(2.5f, cap = StrokeCap.Round))
        drawPath(path(hums, ::yHum), humColor, style = Stroke(2f, cap = StrokeCap.Round))

        // letzte Werte markieren
        drawCircle(tempColor, 4f, Offset(x(measurements.last().timestampMs), yTemp(temps.last())))
        drawCircle(humColor, 3.5f, Offset(x(measurements.last().timestampMs), yHum(hums.last())))
    }
}

@Composable
private fun ChartLegend(measurements: List<Measurement>) {
    val last = measurements.last()
    val indoorOnly = measurements.all { it.kind == MeasurementKind.INDOOR_HISTORY }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        LegendDot(Teal, "T %.1f °C".format(last.tempC))
        LegendDot(SkyBlue, "rF %.0f %%".format(last.humidityPercent))
        Text(
            text = if (indoorOnly) "Sensorhistorie" else "Sensor + Live",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Canvas(Modifier.height(10.dp).padding(end = 4.dp)) {
            drawCircle(color, size.minDimension / 2)
        }
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}
