package de.hirsch.airsensor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.hirsch.airsensor.UiState
import de.hirsch.airsensor.physics.VanConfig
import kotlin.math.roundToInt

/** Ein einstellbarer Schwellwert: Bereich, Raster, Zugriff auf [VanConfig]. */
private class Setting(
    val label: String,
    val help: String,
    val unit: String,
    val min: Double,
    val max: Double,
    val step: Double,
    val get: (VanConfig) -> Double,
    val set: (VanConfig, Double) -> VanConfig,
)

private val SETTINGS = listOf(
    Setting(
        "Zieltemperatur", "Darüber bleibt die Heizung aus.", "°C",
        15.0, 25.0, 0.5, { it.targetTempC }, { c, v -> c.copy(targetTempC = v) },
    ),
    Setting(
        "Volllast ab", "So weit unter dem Ziel läuft die Heizung auf Maximum; dazwischen linear ab 1 K.", "K",
        2.0, 15.0, 0.5, { it.fullPowerDeficitK }, { c, v -> c.copy(fullPowerDeficitK = v) },
    ),
    Setting(
        "Heizleistung min.", "Kleinste Stufe der Standheizung.", "kW",
        0.5, 3.0, 0.1, { it.minHeaterKw }, { c, v -> c.copy(minHeaterKw = v) },
    ),
    Setting(
        "Heizleistung max.", "Größte Stufe der Standheizung.", "kW",
        0.5, 3.0, 0.1, { it.maxHeaterKw }, { c, v -> c.copy(maxHeaterKw = v) },
    ),
    Setting(
        "Lüften ab ΔAF", "Innen so viel feuchter (absolut) als draußen, damit Lüften lohnt.", "g/m³",
        0.5, 5.0, 0.5, { it.ventilationDeltaAf }, { c, v -> c.copy(ventilationDeltaAf = v) },
    ),
    Setting(
        "Dachlüfter 100 % ab ΔAF", "Ab diesem Unterschied volle Lüfterstufe; Fenster ab der Hälfte.", "g/m³",
        2.0, 15.0, 0.5, { it.fullVentDeltaAf }, { c, v -> c.copy(fullVentDeltaAf = v) },
    ),
    Setting(
        "Kondensat-Marge", "Warnung, wenn der Taupunkt innen so nah an der Außentemperatur liegt (Fenster/Blech).", "K",
        0.0, 5.0, 0.5, { it.condensationMarginK }, { c, v -> c.copy(condensationMarginK = v) },
    ),
    Setting(
        "Fenster erst ab", "Darunter bleibt das Seitenfenster zu, gelüftet wird über den Dachlüfter.", "°C",
        0.0, 20.0, 1.0, { it.minOpenWindowTempC }, { c, v -> c.copy(minOpenWindowTempC = v) },
    ),
    Setting(
        "Schimmelrisiko ab", "Ab dieser rel. Feuchte zählt die Zeit in der Schimmelrisiko-Übersicht.", "%",
        55.0, 90.0, 1.0, { it.moldRhThreshold }, { c, v -> c.copy(moldRhThreshold = v) },
    ),
)

private fun Setting.format(v: Double): String =
    (if (step < 1.0) "%.1f" else "%.0f").format(v) + " " + unit

@Composable
fun SettingsScreen(
    state: UiState,
    config: VanConfig,
    onChange: (VanConfig) -> Unit,
    onReset: () -> Unit,
    exportRangeLabel: String,
    onExport: (allData: Boolean) -> Unit,
    exportStatus: String?,
) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Schwellwerte der Empfehlung",
            style = MaterialTheme.typography.titleMedium,
        )
        RecommendationPreview(state)

        SETTINGS.forEach { s ->
            SettingRow(s, s.get(config)) { v -> onChange(s.set(config, v)) }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onReset, enabled = config != VanConfig()) {
                Text("Standard wiederherstellen")
            }
        }

        // ---- CSV-Export (#14) -------------------------------------------
        Spacer(Modifier.height(8.dp))
        Text("Daten exportieren", style = MaterialTheme.typography.titleMedium)
        Text(
            "Innen-, Außen- und Standortdaten als CSV (Semikolon, Dezimalkomma – passt für Excel), " +
                "zum Speichern oder Teilen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onExport(false) }) { Text(exportRangeLabel) }
            OutlinedButton(onClick = { onExport(true) }) { Text("Alles") }
        }
        exportStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Teal)
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Zeigt, was die aktuellen Werte gerade empfehlen – ändert sich beim Schieben. */
@Composable
private fun RecommendationPreview(state: UiState) {
    val rec = state.recommendation
    Column(
        Modifier
            .fillMaxWidth()
            .background(PanelBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            "Aktuelle Empfehlung" + (state.indoor?.let { " bei %.1f °C innen".format(it.conditions.tempC) } ?: ""),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        )
        if (rec == null) {
            Text("– (warte auf den Sensor)", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(
                listOf(
                    if (rec.heaterOn) "Heizung %.1f kW".format(rec.heaterKw) else "Heizung aus",
                    "Dachlüfter ${rec.ventPercent} %",
                    if (rec.openWindow) "Fenster auf" else "Fenster zu",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = Teal,
            )
            if (rec.condensationRisk) {
                Text("Kondensatgefahr", style = MaterialTheme.typography.bodySmall, color = Amber)
            }
        }
    }
}

@Composable
private fun SettingRow(s: Setting, value: Double, onValue: (Double) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(PanelBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(s.format(value), style = MaterialTheme.typography.bodyMedium, color = Teal, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { raw ->
                val snapped = ((raw - s.min) / s.step).roundToInt() * s.step + s.min
                val v = (snapped * 10).roundToInt() / 10.0 // Rundungsrauschen weg
                if (v != value) onValue(v)
            },
            valueRange = s.min.toFloat()..s.max.toFloat(),
            steps = (((s.max - s.min) / s.step).roundToInt() - 1).coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = Teal,
                activeTrackColor = Teal,
                activeTickColor = Teal.copy(alpha = 0f),
                inactiveTickColor = Teal.copy(alpha = 0f),
            ),
        )
        Text(
            s.help,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        )
    }
}
