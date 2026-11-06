package de.hirsch.airsensor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.hirsch.airsensor.data.HatchState
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.WindowState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Ist-Zustand im Van erfassen (Issue #20): Heizung, Dachlüfter + Luke,
 * Seitenfenster. Jede Änderung wird protokolliert (Grundlage für das
 * Wärmemodell #21).
 */
@Composable
fun VanStateCard(
    state: VanState?,
    minKw: Double,
    maxKw: Double,
    canApplyRecommendation: Boolean,
    onChange: ((VanState) -> VanState) -> Unit,
    onApplyRecommendation: () -> Unit,
) {
    val s = state ?: VanState(timestampMs = 0L)
    PanelCard(title = "Ist-Zustand im Van") {
        // ---- Heizung ------------------------------------------------------
        LabeledRow("Heizung", if (s.heaterOn) "%.1f kW".format(s.heaterKw) else "aus", s.heaterOn) {
            Segmented(
                options = listOf("aus", "an"),
                selected = if (s.heaterOn) 1 else 0,
                onSelect = { i ->
                    onChange { it.copy(heaterKw = if (i == 1) maxOf(it.heaterKw, minKw).coerceAtMost(maxKw) else 0.0) }
                },
            )
        }
        if (s.heaterOn) {
            StepSlider(
                value = s.heaterKw, min = minKw, max = maxKw, step = 0.1,
                onValue = { v -> onChange { it.copy(heaterKw = v) } },
            )
        }
        Spacer(Modifier.height(6.dp))

        // ---- Dachlüfter + Luke ---------------------------------------------
        LabeledRow("Dachlüfter", "${s.fanPercent} %", s.fanPercent > 0) {}
        StepSlider(
            value = s.fanPercent.toDouble(), min = 0.0, max = 100.0, step = 10.0,
            onValue = { v ->
                onChange {
                    // Lüfter an braucht eine offene Luke
                    val hatch = if (v > 0 && it.hatch == HatchState.CLOSED) HatchState.SLIGHT else it.hatch
                    it.copy(fanPercent = v.roundToInt(), hatch = hatch)
                }
            },
        )
        LabeledRow("Dachluke", if (s.hatch == HatchState.CLOSED) "zu (Dauerbelüftung)" else s.hatch.label, s.hatch != HatchState.CLOSED) {}
        Segmented(
            options = HatchState.entries.map { it.label },
            selected = s.hatch.ordinal,
            onSelect = { i -> onChange { it.copy(hatch = HatchState.entries[i]) } },
        )
        Spacer(Modifier.height(6.dp))

        // ---- Seitenfenster ------------------------------------------------
        LabeledRow("Seitenfenster", s.sideWindow.label, s.sideWindow != WindowState.CLOSED) {}
        Segmented(
            options = WindowState.entries.map { it.label },
            selected = s.sideWindow.ordinal,
            onSelect = { i -> onChange { it.copy(sideWindow = WindowState.entries[i]) } },
        )

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state == null || state.timestampMs == 0L) {
                    "noch nicht erfasst"
                } else {
                    "eingestellt seit " + SimpleDateFormat("dd.MM. HH:mm", Locale.GERMAN).format(Date(state.timestampMs))
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = onApplyRecommendation, enabled = canApplyRecommendation) {
                Text("Empfehlung übernehmen")
            }
        }
    }
}

@Composable
private fun LabeledRow(label: String, value: String, active: Boolean, trailing: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(110.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (active) Teal else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label ->
            FilterChip(
                selected = i == selected,
                onClick = { onSelect(i) },
                label = { Text(label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Teal.copy(alpha = 0.18f),
                    selectedLabelColor = Teal,
                ),
            )
        }
    }
}

@Composable
private fun StepSlider(value: Double, min: Double, max: Double, step: Double, onValue: (Double) -> Unit) {
    Slider(
        value = value.toFloat().coerceIn(min.toFloat(), max.toFloat()),
        onValueChange = { raw ->
            val snapped = ((raw - min) / step).roundToInt() * step + min
            val v = (snapped * 10).roundToInt() / 10.0
            if (v != value) onValue(v)
        },
        valueRange = min.toFloat()..max.toFloat(),
        steps = (((max - min) / step).roundToInt() - 1).coerceAtLeast(0),
        colors = SliderDefaults.colors(
            thumbColor = Teal,
            activeTrackColor = Teal,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
        ),
    )
}
