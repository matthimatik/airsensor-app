package de.hirsch.airsensor

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import de.hirsch.airsensor.ble.HistoryClient
import de.hirsch.airsensor.ble.SensorScanner
import de.hirsch.airsensor.data.AirsensorDatabase
import de.hirsch.airsensor.data.Measurement
import de.hirsch.airsensor.data.MeasurementDao
import de.hirsch.airsensor.data.MeasurementKind
import de.hirsch.airsensor.location.LocationProvider
import de.hirsch.airsensor.physics.Conditions
import de.hirsch.airsensor.physics.Recommendation
import de.hirsch.airsensor.physics.recommend
import de.hirsch.airsensor.weather.OpenMeteo
import de.hirsch.airsensor.weather.OutdoorReading
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HistoryRange(val label: String, val millis: Long) {
    HOURS_24("24 h", TimeUnit.DAYS.toMillis(1)),
    DAYS_7("7 Tage", TimeUnit.DAYS.toMillis(7)),
    DAYS_20("20 Tage", TimeUnit.DAYS.toMillis(20)),
}

/** Sensor-Historie wird nach 60 Tagen aus der DB gefegt (Sensor speichert ~20). */
private const val HISTORY_CUTOFF_DAYS = 60L

data class IndoorState(
    val conditions: Conditions,
    val batteryPercent: Int?,
    val name: String,
    val lastSeenMs: Long,
)

data class UiState(
    val indoor: IndoorState? = null,
    val outdoor: OutdoorReading? = null,
    val recommendation: Recommendation? = null,
    val message: String? = null,
    val historyBusy: Boolean = false,
    val weatherBusy: Boolean = false,
)

class AirsensorViewModel(app: Application) : AndroidViewModel(app) {

    private val dao: MeasurementDao = AirsensorDatabaseHolder.get(app).measurementDao()
    private val scanner = SensorScanner(app)
    private val historyClient = HistoryClient(app)
    private val locationProvider = LocationProvider(app)

    private val indoorFlow = MutableStateFlow<IndoorState?>(null)
    private val outdoorFlow = MutableStateFlow<OutdoorReading?>(null)
    private val messageFlow = MutableStateFlow<String?>(null)
    private val historyBusyFlow = MutableStateFlow(false)
    private val weatherBusyFlow = MutableStateFlow(false)

    private var lastStoredIndoorMs = 0L
    private var lastStoredOutdoorMs = 0L
    private var lastSensorAddress: String? = null
    private var scanning = false

    val historyRangeFlow = MutableStateFlow(HistoryRange.DAYS_7)

    val uiState: StateFlow<UiState> = combine(
        indoorFlow,
        outdoorFlow,
        messageFlow,
        historyBusyFlow,
        weatherBusyFlow,
    ) { indoor, outdoor, message, historyBusy, weatherBusy ->
        UiState(
            indoor = indoor,
            outdoor = outdoor,
            recommendation = indoor?.let { buildRecommendation(it, outdoor) },
            message = message,
            historyBusy = historyBusy,
            weatherBusy = weatherBusy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    /**
     * Ohne Außenwerte wird mit "draußen = drinnen" gerechnet: dann stimmt
     * die Heizempfehlung, Lüften wird als "unbekannt" behandelt (Δ AF = 0).
     */
    private fun buildRecommendation(
        indoor: IndoorState,
        outdoor: OutdoorReading?,
    ): Recommendation {
        val out = outdoor?.let { Conditions(it.tempC, it.humidityPercent) }
            ?: indoor.conditions
        return recommend(indoor.conditions, out)
    }

    fun startScanning() {
        if (scanning) return
        if (!scanner.hasPermission()) {
            messageFlow.value = "BLE-Berechtigung fehlt"
            return
        }
        scanning = true
        viewModelScope.launch {
            scanner.readings().collect { reading ->
                val now = System.currentTimeMillis()
                lastSensorAddress = reading.address
                indoorFlow.value = IndoorState(
                    conditions = reading.conditions,
                    batteryPercent = reading.batteryPercent,
                    name = reading.name,
                    lastSeenMs = now,
                )
                // Live-Werte max. 1x pro Minute in die DB (1-Min-Auflösung)
                if (now - lastStoredIndoorMs >= 60_000) {
                    lastStoredIndoorMs = now
                    dao.insert(
                        Measurement(
                            timestampMs = now / 60_000 * 60_000,
                            kind = MeasurementKind.INDOOR_LIVE,
                            tempC = reading.conditions.tempC,
                            humidityPercent = reading.conditions.relativeHumidity,
                            batteryPercent = reading.batteryPercent,
                        )
                    )
                }
            }
        }
    }

    fun refreshWeather() {
        if (weatherBusyFlow.value) return
        weatherBusyFlow.value = true
        viewModelScope.launch {
            try {
                val pos = locationProvider.currentLocation()
                if (pos == null) {
                    messageFlow.value = "Kein GPS-Fix – Außenwerte fehlen"
                    return@launch
                }
                val reading = OpenMeteo.fetch(pos.latitude, pos.longitude)
                outdoorFlow.value = reading
                messageFlow.value = null
                if (System.currentTimeMillis() - lastStoredOutdoorMs >= 10 * 60_000) {
                    lastStoredOutdoorMs = System.currentTimeMillis()
                    dao.insert(
                        Measurement(
                            timestampMs = reading.fetchedAtMs / 60_000 * 60_000,
                            kind = MeasurementKind.OUTDOOR,
                            tempC = reading.tempC,
                            humidityPercent = reading.humidityPercent,
                        )
                    )
                }
            } catch (e: Exception) {
                messageFlow.value = "Wetter-API fehlgeschlagen: ${e.message}"
            } finally {
                weatherBusyFlow.value = false
            }
        }
    }

    /** Lückenschluss: Historie vom Sensor nachladen (nur lesend). */
    fun backfillHistory() {
        if (historyBusyFlow.value) return
        historyBusyFlow.value = true
        viewModelScope.launch {
            try {
                val address = lastSensorAddress
                    ?: throw IllegalStateException("Sensor noch nicht gefunden")
                val btManager = getApplication<Application>()
                    .getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                val device = btManager.adapter.getRemoteDevice(address)

                // Ziel: lückenlose Historie über den gewählten Zeitraum. Das
                // Gerät liefert immer die N neuesten Einträge (kein Paging,
                // s. PROTOCOL.md 3 / pytp357s "No real pagination"). Nach einem
                // abgebrochenen Stream steht newest weiter vorn – nur das Delta
                // zu newest zu holen würde die Lücke darunter nie schließen.
                // Also: wenn die Kette unten nicht bis zum Ziel reicht, das
                // ganze Fenster holen.
                val now = System.currentTimeMillis()
                val desiredStart = now - historyRangeFlow.value.millis
                val oldest = dao.oldestTimestamp(MeasurementKind.INDOOR_HISTORY)
                val newest = dao.newestTimestamp(MeasurementKind.INDOOR_HISTORY)
                // 2 Min Toleranz: Randminuten am Anfang dürfen fehlen
                val covered = oldest != null && oldest <= desiredStart + 120_000
                val fromMs = if (covered) newest ?: desiredStart else desiredStart
                // + 60 Einträge Überlappung, damit Randminuten sicher greifen
                val count = ((now - fromMs) / 60_000 + 60)
                    .coerceIn(1, HistoryClient.MAX_RECORDS.toLong())
                    .toInt()

                messageFlow.value = "Lade Historie ($count Einträge) …"
                val result = historyClient.fetch(device, count)
                val requestTime = result.requestTimeMs
                val records = result.records
                val base = requestTime / 60_000 * 60_000
                val cutoff = now - TimeUnit.DAYS.toMillis(HISTORY_CUTOFF_DAYS)
                val items = records.mapIndexed { index, (tempC, humidity) ->
                    Measurement(
                        timestampMs = base - index * 60_000,
                        kind = MeasurementKind.INDOOR_HISTORY,
                        tempC = tempC,
                        humidityPercent = humidity.toDouble(),
                    )
                }.filter { it.timestampMs >= cutoff && it.timestampMs <= now }
                dao.upsertAll(items)
                dao.deleteOlderThan(MeasurementKind.INDOOR_HISTORY, cutoff)
                messageFlow.value = if (result.complete) {
                    "${items.size} Historie-Einträge übernommen"
                } else {
                    "${items.size} Historie-Einträge (Stream brach ab – Teilstand)"
                }
            } catch (e: Exception) {
                messageFlow.value = "Historie fehlgeschlagen: ${e.message}"
            } finally {
                historyBusyFlow.value = false
            }
        }
    }

    fun clearMessage() {
        messageFlow.value = null
    }

    fun historyFlow(range: HistoryRange) = dao.rangeFor(
        listOf(MeasurementKind.INDOOR_HISTORY, MeasurementKind.INDOOR_LIVE),
        System.currentTimeMillis() - range.millis,
    )
}

/** Einmalige DB-Instanz pro Prozess (kein DI-Framework noetig). */
object AirsensorDatabaseHolder {
    @Volatile private var instance: AirsensorDatabase? = null

    fun get(context: Context): AirsensorDatabase =
        instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AirsensorDatabase::class.java,
                "airsensor.db",
            ).build().also { instance = it }
        }
}
