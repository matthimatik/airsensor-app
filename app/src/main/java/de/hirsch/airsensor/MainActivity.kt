package de.hirsch.airsensor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.hirsch.airsensor.ui.AirsensorTheme
import de.hirsch.airsensor.ui.DashboardScreen
import de.hirsch.airsensor.ui.HistoryScreen
import de.hirsch.airsensor.ui.SettingsScreen
import de.hirsch.airsensor.ui.VanStateCard
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Öffnet das Android-Teilen-Menü für die exportierte CSV (#14). */
private fun shareCsv(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Airsensor-Export ${file.nameWithoutExtension}")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "CSV teilen oder speichern"))
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AirsensorTheme {
                AirsensorApp()
            }
        }
    }
}

private fun requiredPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
    } else {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
    }

@Composable
fun AirsensorApp(viewModel: AirsensorViewModel = viewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            viewModel.startScanning()
            // Standort ist jetzt erlaubt: Wetter nicht erst in 15 min holen
            viewModel.refreshWeather()
        } else {
            viewModel.clearMessage()
        }
    }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions().filter {
            androidx.core.content.ContextCompat.checkSelfPermission(context, it) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            viewModel.startScanning()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    // Außenwerte unabhängig vom Sensor: sofort beim Start, dann alle 15 min.
    // (Vorher erst nach dem ersten Sensorpaket – bis dahin fehlten Außenwerte
    // und die Warnung „Keine Außenwerte“ erschien grundlos.)
    LaunchedEffect(Unit) {
        while (true) {
            viewModel.refreshWeather()
            delay(15 * 60_000)
        }
    }

    // Historie nachladen, sobald der Sensor gefunden ist (Adresse bekannt).
    LaunchedEffect(state.indoor != null) {
        if (state.indoor != null) viewModel.backfillHistory()
    }

    Scaffold(
        containerColor = de.hirsch.airsensor.ui.ScreenBg,
        bottomBar = {
            NavigationBar(containerColor = de.hirsch.airsensor.ui.PanelBg) {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("Dashboard") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("Verlauf") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                    label = { Text("Einstellungen") },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (tab) {
                0 -> DashboardScreen(
                    state = state,
                    mold = viewModel.moldSummary.collectAsStateWithLifecycle().value,
                    moldThreshold = viewModel.vanConfig.collectAsStateWithLifecycle().value.moldRhThreshold,
                    onRefreshWeather = viewModel::refreshWeather,
                    onBackfill = viewModel::backfillHistory,
                    vanState = viewModel.vanState.collectAsStateWithLifecycle().value,
                    stateMismatch = viewModel.stateMismatch.collectAsStateWithLifecycle().value,
                    onConfirmState = viewModel::confirmVanState,
                    vanStateSlot = {
                        val vanState by viewModel.vanState.collectAsStateWithLifecycle()
                        val cfg by viewModel.vanConfig.collectAsStateWithLifecycle()
                        VanStateCard(
                            state = vanState,
                            minKw = cfg.minHeaterKw,
                            maxKw = cfg.maxHeaterKw,
                            canApplyRecommendation = state.recommendation != null,
                            onChange = viewModel::updateVanState,
                            onApplyRecommendation = viewModel::applyRecommendation,
                        )
                    },
                )
                1 -> HistoryScreen(viewModel)
                2 -> {
                    val config by viewModel.vanConfig.collectAsStateWithLifecycle()
                    val range by viewModel.historyRangeFlow.collectAsStateWithLifecycle()
                    var exportStatus by remember { mutableStateOf<String?>(null) }
                    val scope = rememberCoroutineScope()
                    SettingsScreen(
                        state = state,
                        config = config,
                        onChange = viewModel::updateVanConfig,
                        onReset = viewModel::resetVanConfig,
                        exportRangeLabel = "Letzte ${range.label}",
                        exportStatus = exportStatus,
                        heatModel = viewModel.heatModel.collectAsStateWithLifecycle().value,
                        vanStateLogCount = viewModel.vanStateLogCount.collectAsStateWithLifecycle().value,
                        onClearVanStateLog = viewModel::clearVanStateLog,
                        onExport = { all ->
                            scope.launch {
                                exportStatus = "Exportiere …"
                                try {
                                    val from = if (all) null else System.currentTimeMillis() - range.millis
                                    val (file, rows) = viewModel.exportCsv(from)
                                    exportStatus = "$rows Zeilen exportiert"
                                    shareCsv(context, file)
                                } catch (e: Exception) {
                                    exportStatus = "Export fehlgeschlagen: ${e.message}"
                                }
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
