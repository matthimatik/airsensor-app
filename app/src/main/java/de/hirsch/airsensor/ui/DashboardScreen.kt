package de.hirsch.airsensor.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Battery3Bar
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Window
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.hirsch.airsensor.DashboardWarning
import de.hirsch.airsensor.IndoorState
import de.hirsch.airsensor.SENSOR_STALE_MS
import de.hirsch.airsensor.UiState
import de.hirsch.airsensor.WarningAction
import de.hirsch.airsensor.WarningLevel
import de.hirsch.airsensor.dashboardWarnings
import de.hirsch.airsensor.data.VanState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import de.hirsch.airsensor.physics.ForecastAdvice
import de.hirsch.airsensor.physics.MoldSummary
import de.hirsch.airsensor.physics.Recommendation
import de.hirsch.airsensor.weather.OutdoorReading
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(
    state: UiState,
    mold: MoldSummary?,
    moldThreshold: Double,
    onRefreshWeather: () -> Unit,
    onBackfill: () -> Unit,
    vanStateSlot: @Composable () -> Unit = {},
    vanState: VanState? = null,
    stateMismatch: String? = null,
    onConfirmState: () -> Unit = {},
) {
    val stateCard = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    // Uhr: Warnungen (Sensor nicht gesehen, Außenwerte veraltet) laufen live mit
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }
    val warnings = dashboardWarnings(state, now, vanState, stateMismatch)
    val indoorStale = state.indoor?.let { now - it.lastSeenMs > SENSOR_STALE_MS } ?: false

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.message?.let { msg ->
            Text(
                text = msg,
                color = Amber,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .background(PanelBg, RoundedCornerShape(8.dp))
                    .padding(10.dp)
                    .fillMaxWidth(),
            )
        }

        warnings.forEach { w ->
            WarningBanner(w) { action ->
                when (action) {
                    WarningAction.BACKFILL_HISTORY -> onBackfill()
                    WarningAction.REFRESH_WEATHER -> onRefreshWeather()
                    WarningAction.CONFIRM_STATE -> onConfirmState()
                    WarningAction.EDIT_STATE -> scope.launch { stateCard.bringIntoView() }
                }
            }
        }

        IndoorCard(state.indoor, stale = indoorStale)

        OutdoorCard(state.outdoor, state.weatherBusy, onRefreshWeather)

        state.recommendation?.let {
            RecommendationCard(
                it,
                advice = state.forecastAdvice,
                outsideMissing = state.outdoor == null,
                indoorStaleSinceMs = state.indoor?.lastSeenMs?.takeIf { indoorStale },
            )
        }

        Box(Modifier.bringIntoViewRequester(stateCard)) { vanStateSlot() }

        mold?.let { MoldCard(it, moldThreshold) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBackfill, enabled = !state.historyBusy) {
                if (state.historyBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text("Historie laden")
            }
            OutlinedButton(onClick = onRefreshWeather, enabled = !state.weatherBusy) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Wetter")
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Farbiger Hinweis oben im Dashboard (#11–#13), optional mit Aktion. */
@Composable
private fun WarningBanner(w: DashboardWarning, onAction: (WarningAction) -> Unit) {
    val color = when (w.level) {
        WarningLevel.CRITICAL -> Danger
        WarningLevel.WARN -> Amber
        WarningLevel.INFO -> SkyBlue
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (w.level == WarningLevel.INFO) Icons.Default.Info else Icons.Default.Warning,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(w.title, color = color, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(w.detail, style = MaterialTheme.typography.bodySmall)
            // zwei Knöpfe passen nicht neben den Text: dann darunter
            if (w.secondaryAction != null) {
                Row {
                    listOfNotNull(w.action, w.secondaryAction).forEach { a ->
                        TextButton(onClick = { onAction(a) }) { Text(a.label, color = color) }
                    }
                }
            }
        }
        if (w.action != null && w.secondaryAction == null) {
            TextButton(onClick = { onAction(w.action) }) { Text(w.action.label, color = color) }
        }
    }
}

@Composable
private fun IndoorCard(indoor: IndoorState?, stale: Boolean) {
    PanelCard(title = "Innen") {
        if (indoor == null) {
            Text(
                "Warte auf den Sensor … (App offen und Bluetooth an)",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            return@PanelCard
        }
        val dim = if (stale) 0.4f else 1f
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "%.1f °C".format(indoor.conditions.tempC),
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                color = Teal.copy(alpha = dim),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "%.0f %%".format(indoor.conditions.relativeHumidity),
                fontSize = 28.sp,
                fontWeight = FontWeight.Medium,
                color = SkyBlue.copy(alpha = dim),
            )
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        when (indoor.batteryPercent) {
                            1 -> Icons.Default.BatteryAlert
                            50 -> Icons.Default.Battery3Bar
                            else -> Icons.Default.BatteryFull
                        },
                        contentDescription = null,
                        tint = when (indoor.batteryPercent) {
                            1 -> Danger
                            50 -> Amber
                            else -> TealDim
                        },
                        modifier = Modifier.width(18.dp),
                    )
                    Text(
                        text = indoor.batteryPercent?.let { "$it %" } ?: "–",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(
                    text = indoor.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        DerivedRow(
            "Absolute Feuchte", "%.1f g/m³".format(indoor.conditions.absoluteHumidity),
            "Taupunkt", "%.1f °C".format(indoor.conditions.dewPoint),
        )
        Text(
            text = "zuletzt gesehen " + SimpleDateFormat(
                "HH:mm:ss", Locale.getDefault()
            ).format(Date(indoor.lastSeenMs)),
            style = MaterialTheme.typography.labelSmall,
            color = if (stale) Amber else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun OutdoorCard(
    outdoor: OutdoorReading?,
    busy: Boolean,
    onRefresh: () -> Unit,
) {
    PanelCard(title = "Außen (Wetter-API am Standort)") {
        if (outdoor == null) {
            Text(
                if (busy) "Frage Open-Meteo ab …" else "Keine Außenwerte – Wetter-Button drücken",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            return@PanelCard
        }
        val conditions = de.hirsch.airsensor.physics.Conditions(
            outdoor.tempC, outdoor.humidityPercent
        )
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "%.1f °C".format(outdoor.tempC),
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold,
                color = Amber,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "%.0f %%".format(outdoor.humidityPercent),
                fontSize = 24.sp,
                color = SkyBlue,
            )
        }
        Spacer(Modifier.height(8.dp))
        DerivedRow(
            "Absolute Feuchte", "%.1f g/m³".format(conditions.absoluteHumidity),
            "Taupunkt", "%.1f °C".format(conditions.dewPoint),
        )
        Text(
            text = "Stand " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(outdoor.fetchedAtMs)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun RecommendationCard(
    rec: Recommendation,
    advice: ForecastAdvice?,
    outsideMissing: Boolean,
    indoorStaleSinceMs: Long?,
) {
    PanelCard(title = "Empfehlung") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RecommendationValue(
                icon = Icons.Default.LocalFireDepartment,
                label = "Heizung",
                value = if (rec.heaterOn) "%.1f kW".format(rec.heaterKw) else "aus",
                active = rec.heaterOn,
            )
            RecommendationValue(
                icon = Icons.Default.Air,
                label = "Dachlüfter",
                value = "${rec.ventPercent} %",
                active = rec.ventPercent > 0,
            )
            RecommendationValue(
                icon = Icons.Default.Window,
                label = "Fenster",
                value = if (rec.openWindow) "auf" else "zu",
                active = rec.openWindow,
            )
        }
        if (outsideMissing) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Ohne Außenwerte ist nur die Heizung gesichert abschätzbar – " +
                    "Lüften und Kondensat sind nicht bewertet.",
                style = MaterialTheme.typography.bodySmall,
                color = Amber,
            )
        }
        if (indoorStaleSinceMs != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Beruht auf Innenwerten von " +
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(indoorStaleSinceMs)) + ".",
                style = MaterialTheme.typography.bodySmall,
                color = Amber,
            )
        }
        Spacer(Modifier.height(10.dp))
        rec.reasons.forEach { reason ->
            Row(modifier = Modifier.padding(bottom = 4.dp)) {
                Text("•  ", color = Teal)
                Text(reason, style = MaterialTheme.typography.bodySmall)
            }
        }
        // ---- Vorausschau aus der Vorhersage (#17) ------------------------
        if (advice != null) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Schedule,
                    contentDescription = null,
                    tint = SkyBlue,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "Vorausschau (Vorhersage, Innenklima unverändert)",
                    style = MaterialTheme.typography.labelMedium,
                    color = SkyBlue,
                )
            }
            Spacer(Modifier.height(4.dp))
            val warn = advice.condensationStartsAt != null || advice.condensationPersists
            advice.reasons.forEach { reason ->
                val isRisk = reason.startsWith("Kondensat") || reason.startsWith("Jetzt lüften")
                Row(modifier = Modifier.padding(bottom = 4.dp)) {
                    Text("•  ", color = if (warn && isRisk) Amber else SkyBlue)
                    Text(
                        reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (warn && isRisk) Amber else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Schimmelrisiko der letzten 7 Tage mit Vergleich zur Vorwoche (#9). */
@Composable
private fun MoldCard(summary: MoldSummary, threshold: Double) {
    PanelCard(title = "Schimmelrisiko · letzte 7 Tage") {
        MoldRow(
            "Über %.0f %% rF".format(threshold),
            summary.current.humidMs, summary.current.humidShare,
            summary.previous.humidMs, summary.previous.coveredMs > 0,
        )
        Spacer(Modifier.height(4.dp))
        MoldRow(
            "Kondensatgefahr",
            summary.current.condensationMs, summary.current.condensationShare,
            summary.previous.condensationMs, summary.previous.coveredMs > 0,
        )
        val days = summary.current.coveredMs / (24 * 60 * 60_000.0)
        if (days < 6.5) {
            Text(
                "Daten für %.1f von 7 Tagen".format(days),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun MoldRow(label: String, ms: Long, share: Double, previousMs: Long, hasPrevious: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            // Text anhängen statt in den Format-String einsetzen (siehe ventEffectSummary)
            formatMoldDuration(ms) + " (%.0f %%)".format(share * 100),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    if (hasPrevious) {
        // weniger als die Vorwoche = besser (grün), mehr = schlechter (orange)
        val diff = ms - previousMs
        val (arrow, color) = when {
            kotlin.math.abs(diff) < 30 * 60_000L -> "→" to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            diff < 0 -> "↓" to Teal
            else -> "↑" to Amber
        }
        Text(
            "$arrow Vorwoche ${formatMoldDuration(previousMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}

private fun formatMoldDuration(ms: Long): String {
    val min = ms / 60_000
    return if (min < 60) "$min min" else "${Math.round(min / 60.0)} h"
}

@Composable
private fun RecommendationValue(
    icon: ImageVector,
    label: String,
    value: String,
    active: Boolean,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (active) Teal else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
        )
        Text(value, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun DerivedRow(labelA: String, valueA: String, labelB: String, valueB: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("$labelA: ", style = MaterialTheme.typography.bodySmall)
        Text(
            valueA,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text("$labelB: ", style = MaterialTheme.typography.bodySmall)
        Text(
            valueB,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun PanelCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = PanelBg),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            content()
        }
    }
}

@Composable
fun Background(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.background(ScreenBg)) { content() }
}
