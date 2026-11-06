package de.hirsch.airsensor

import android.Manifest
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.hirsch.airsensor.ui.AirsensorTheme
import de.hirsch.airsensor.ui.DashboardScreen
import de.hirsch.airsensor.ui.HistoryScreen
import de.hirsch.airsensor.ui.SettingsScreen
import kotlinx.coroutines.delay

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

    // Außenwerte holen, sobald der Sensor liefert; danach alle 15 Minuten.
    LaunchedEffect(state.indoor != null) {
        if (state.indoor != null) {
            viewModel.refreshWeather()
            viewModel.backfillHistory()
            while (true) {
                delay(15 * 60_000)
                viewModel.refreshWeather()
            }
        }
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
                    onRefreshWeather = viewModel::refreshWeather,
                    onBackfill = viewModel::backfillHistory,
                )
                1 -> HistoryScreen(viewModel)
                2 -> {
                    val config by viewModel.vanConfig.collectAsStateWithLifecycle()
                    SettingsScreen(
                        state = state,
                        config = config,
                        onChange = viewModel::updateVanConfig,
                        onReset = viewModel::resetVanConfig,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
