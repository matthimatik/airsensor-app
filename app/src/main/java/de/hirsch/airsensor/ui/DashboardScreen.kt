package de.hirsch.airsensor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Window
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.hirsch.airsensor.IndoorState
import de.hirsch.airsensor.UiState
import de.hirsch.airsensor.physics.Recommendation
import de.hirsch.airsensor.weather.OutdoorReading
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(state: UiState, onRefreshWeather: () -> Unit, onBackfill: () -> Unit) {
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

        IndoorCard(state.indoor)

        OutdoorCard(state.outdoor, state.weatherBusy, onRefreshWeather)

        state.recommendation?.let { RecommendationCard(it, state.outdoor == null) }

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

@Composable
private fun IndoorCard(indoor: IndoorState?) {
    PanelCard(title = "Innen") {
        if (indoor == null) {
            Text(
                "Warte auf den Sensor … (App offen und Bluetooth an)",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            return@PanelCard
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "%.1f °C".format(indoor.conditions.tempC),
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                color = Teal,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "%.0f %%".format(indoor.conditions.relativeHumidity),
                fontSize = 28.sp,
                fontWeight = FontWeight.Medium,
                color = SkyBlue,
            )
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.BatteryFull,
                        contentDescription = null,
                        tint = TealDim,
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
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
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
    }
}

@Composable
private fun RecommendationCard(rec: Recommendation, outsideMissing: Boolean) {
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
                "Ohne Außenwerte ist nur die Heizung gesichert abschätzbar.",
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
    }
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
