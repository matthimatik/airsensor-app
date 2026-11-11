package de.hirsch.airsensor

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import de.hirsch.airsensor.ble.HistoryClient
import de.hirsch.airsensor.ble.SensorScanner
import de.hirsch.airsensor.data.AirsensorDatabase
import de.hirsch.airsensor.data.BackfillPlanner
import de.hirsch.airsensor.data.CsvFormat
import de.hirsch.airsensor.data.rows
import de.hirsch.airsensor.data.HatchState
import de.hirsch.airsensor.data.STATE_VALID_MS
import de.hirsch.airsensor.data.HistoryPoint
import de.hirsch.airsensor.data.VanState
import de.hirsch.airsensor.data.WindowState
import de.hirsch.airsensor.data.LocationDao
import de.hirsch.airsensor.data.LocationFix
import de.hirsch.airsensor.data.LocationTimeline
import de.hirsch.airsensor.data.Measurement
import de.hirsch.airsensor.data.VanConfigStore
import de.hirsch.airsensor.data.MeasurementDao
import de.hirsch.airsensor.data.MeasurementKind
import de.hirsch.airsensor.location.LocationProvider
import de.hirsch.airsensor.physics.Conditions
import de.hirsch.airsensor.physics.ClimatePoint
import de.hirsch.airsensor.physics.checkStateAgainstTemperature
import de.hirsch.airsensor.physics.ForecastAdvice
import de.hirsch.airsensor.physics.HeatModel
import de.hirsch.airsensor.physics.HeatModelStatus
import de.hirsch.airsensor.physics.estimateHeatModel
import de.hirsch.airsensor.physics.heatingPlan
import de.hirsch.airsensor.physics.forecastAdvice
import de.hirsch.airsensor.physics.MoldSummary
import de.hirsch.airsensor.physics.Recommendation
import de.hirsch.airsensor.physics.moldSummary
import de.hirsch.airsensor.physics.VanConfig
import de.hirsch.airsensor.physics.recommend
import de.hirsch.airsensor.ui.ChartQuery
import de.hirsch.airsensor.ui.ChartViewport
import de.hirsch.airsensor.ui.forecastLeadMs
import de.hirsch.airsensor.weather.OpenMeteo
import de.hirsch.airsensor.weather.OutdoorReading
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HistoryRange(val label: String, val millis: Long) {
    HOURS_24("24 h", TimeUnit.DAYS.toMillis(1)),
    DAYS_7("7 Tage", TimeUnit.DAYS.toMillis(7)),
    DAYS_30("30 Tage", TimeUnit.DAYS.toMillis(30)),
    DAYS_90("90 Tage", TimeUnit.DAYS.toMillis(90)),
    YEAR_1("1 Jahr", TimeUnit.DAYS.toMillis(365)),
}

/**
 * Der Sensor hält nur ~20 Tage; die App sammelt bei jedem Download weiter
 * und behält die Historie 2 Jahre (≈ 1 Mio. Zeilen, einige 10 MB).
 */
private const val HISTORY_RETENTION_DAYS = 730L

/** Ältester vom Sensor nachweislich lieferbarer Zeitpunkt (nach Batteriewechsel). */
private const val PREF_SENSOR_FLOOR_MS = "sensorHistoryFloorMs"

private val CHART_KINDS = listOf(MeasurementKind.INDOOR_HISTORY, MeasurementKind.INDOOR_LIVE)
private val OUTDOOR_KINDS = listOf(MeasurementKind.OUTDOOR)
private val FORECAST_KINDS = listOf(MeasurementKind.OUTDOOR_FORECAST)

/** Bereich, für den die Außenhistorie (Open-Meteo) schon geladen ist. */
private const val PREF_OUTDOOR_RANGE_FROM_MS = "outdoorRangeFromMs"
private const val PREF_OUTDOOR_RANGE_TO_MS = "outdoorRangeToMs"

/** Obergrenze Open-Meteo-Anfragen pro Nachladen (viele Ortswechsel). */
private const val MAX_OUTDOOR_REQUESTS = 100

/** Außenhistorie höchstens so oft neu holen (stündliche Modellwerte). */
private const val OUTDOOR_HISTORY_INTERVAL_MS = 3 * 60 * 60_000L

/** Raster der Schimmelrisiko-Auswertung. */
private const val MOLD_BUCKET_MS = 10 * 60_000L

/** Bucket-Mittelwerte als Klimapunkte in der Bucket-Mitte. */
private fun List<HistoryPoint>.toClimatePoints(): List<ClimatePoint> =
    map { ClimatePoint(it.bucketStart + MOLD_BUCKET_MS / 2, it.tempC, it.humidityPercent) }

/** Innen- und Außenpunkte für den sichtbaren Ausschnitt. */
data class ChartData(
    val indoor: List<HistoryPoint> = emptyList(),
    val outdoor: List<HistoryPoint> = emptyList(),
    /** 24-h-Vorhersage (#18). */
    val forecast: List<HistoryPoint> = emptyList(),
    /** Bucket-Größe der Abfrage (für die Punktlage und „Ø 10 min“). */
    val bucketMs: Long = 60_000L,
    /** Ist-Zustände im Ausschnitt inkl. des davor gültigen (#20). */
    val vanStates: List<VanState> = emptyList(),
)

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
    /** Warum Außenwerte fehlen oder veraltet sind (kein GPS, API-Fehler), sonst null. */
    val outdoorProblem: String? = null,
    /** Vorausschau aus der Wettervorhersage (#17), null ohne Vorhersage. */
    val forecastAdvice: ForecastAdvice? = null,
)

/** Eingänge der Empfehlung (gebündelt, weil combine() typisiert max. 5 Flows nimmt). */
private data class AdviceInputs(
    val indoor: IndoorState?,
    val outdoor: OutdoorReading?,
    val config: VanConfig,
    val forecast: List<ClimatePoint>,
    val heat: Pair<HeatModelStatus?, VanState?>,
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class AirsensorViewModel(app: Application) : AndroidViewModel(app) {

    private val database = AirsensorDatabaseHolder.get(app)
    private val dao: MeasurementDao = database.measurementDao()
    private val vanStateDao = database.vanStateDao()

    /** Noch nicht gespeicherte Bedienung: sofort sichtbar, gespeichert nach kurzer Ruhe. */
    private val vanStateEdit = MutableStateFlow<VanState?>(null)

    /** Aktueller Ist-Zustand im Van (#20), null = noch nie erfasst. */
    val vanState: StateFlow<VanState?> = combine(vanStateDao.latestFlow(), vanStateEdit) { saved, edit ->
        edit ?: saved
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Anzahl erfasster Ist-Zustände (Einstellungen, #31). */
    val vanStateLogCount: StateFlow<Int> = vanStateDao.countFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Nach „Stimmt“ fragt die Plausibilitätsprüfung so lange nicht erneut. */
    private val mismatchSnoozeUntil = MutableStateFlow(0L)

    init {
        // Schieberegler erzeugen viele Zwischenwerte: erst nach 1,5 s Ruhe speichern
        viewModelScope.launch {
            vanStateEdit.filterNotNull().debounce(1_500).collect { persistVanState(it) }
        }
    }
    private val locationDao: LocationDao = AirsensorDatabaseHolder.get(app).locationDao()
    private val scanner = SensorScanner(app)
    private val historyClient = HistoryClient(app)
    private val locationProvider = LocationProvider(app)
    private val prefs = app.getSharedPreferences("airsensor", Context.MODE_PRIVATE)
    private val configStore = VanConfigStore(prefs)

    /** Schwellwerte der Empfehlung (Einstellungen); Änderungen wirken sofort. */
    val vanConfig = MutableStateFlow(configStore.load())

    private val indoorFlow = MutableStateFlow<IndoorState?>(null)
    private val outdoorFlow = MutableStateFlow<OutdoorReading?>(null)
    private val messageFlow = MutableStateFlow<String?>(null)
    private val historyBusyFlow = MutableStateFlow(false)
    private val weatherBusyFlow = MutableStateFlow(false)
    private val outdoorProblemFlow = MutableStateFlow<String?>(null)

    private var lastStoredIndoorMs = 0L
    private var lastStoredOutdoorMs = 0L
    private var lastSensorAddress: String? = null
    private var scanning = false

    val historyRangeFlow = MutableStateFlow(HistoryRange.DAYS_7)

    /** Vorhersage im Verlauf zeigen (#18). */
    val chartShowForecast = MutableStateFlow(true)

    /** Aktueller Zoom-Ausschnitt des Verlaufs (bleibt beim Tab-Wechsel erhalten). */
    val chartViewport = MutableStateFlow(
        ChartViewport(HistoryRange.DAYS_7.millis, futureMs = forecastLeadMs(HistoryRange.DAYS_7.millis))
    )

    /** Uhr für live mitwandernde Fenster. */
    private val minuteTicker = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(60_000)
        }
    }

    /** Graphenpunkte für den sichtbaren Ausschnitt, Auflösung passend zum Zoom. */
    val chartData: StateFlow<ChartData> = combine(
        chartViewport.debounce(150),
        minuteTicker,
    ) { viewport, now -> ChartQuery.of(viewport.window(now)) }
        .distinctUntilChanged()
        .flatMapLatest { q ->
            combine(
                dao.buckets(CHART_KINDS, q.fromMs, q.toMs, q.bucketMs),
                dao.buckets(OUTDOOR_KINDS, q.fromMs, q.toMs, q.bucketMs),
                dao.buckets(FORECAST_KINDS, q.fromMs, q.toMs, q.bucketMs),
                vanStateDao.rangeFlow(q.fromMs, q.toMs),
            ) { indoor, outdoor, forecast, states -> ChartData(indoor, outdoor, forecast, q.bucketMs, states) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChartData())

    /**
     * Schimmelrisiko (#9): diese 7 Tage gegen die Vorwoche, aus 10-min-
     * Mitteln; alle 10 min neu verankert, rechnet bei neuen Daten und
     * geänderten Einstellungen sofort neu.
     */
    val moldSummary: StateFlow<MoldSummary?> = flow {
        while (true) {
            emit(System.currentTimeMillis() / MOLD_BUCKET_MS * MOLD_BUCKET_MS)
            delay(MOLD_BUCKET_MS)
        }
    }.flatMapLatest { now ->
        val from = now - TimeUnit.DAYS.toMillis(14)
        combine(
            dao.buckets(CHART_KINDS, from, now + MOLD_BUCKET_MS, MOLD_BUCKET_MS),
            dao.buckets(OUTDOOR_KINDS, from - 2 * 60 * 60_000L, now + 60 * 60_000L, MOLD_BUCKET_MS),
            vanConfig,
        ) { indoor, outdoor, config ->
            if (indoor.isEmpty()) null
            else moldSummary(indoor.toClimatePoints(), outdoor.toClimatePoints(), config, now + MOLD_BUCKET_MS)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Ältester Innenwert in der DB – linke Grenze beim Verschieben. */
    val chartOldestMs: StateFlow<Long?> = dao.oldestFlow(CHART_KINDS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectHistoryRange(range: HistoryRange) {
        historyRangeFlow.value = range
        chartViewport.value = rangeViewport(range)
    }

    /** Standardansicht eines Zeitraums: live, mit Vorlauf, falls Vorhersage an. */
    fun rangeViewport(range: HistoryRange): ChartViewport =
        ChartViewport(range.millis, futureMs = if (chartShowForecast.value) forecastLeadMs(range.millis) else 0L)

    fun setShowForecast(show: Boolean) {
        chartShowForecast.value = show
        val vp = chartViewport.value
        if (vp.endMs == null) {
            chartViewport.value = vp.copy(futureMs = if (show) forecastLeadMs(vp.spanMs) else 0L)
        }
    }

    fun setChartViewport(viewport: ChartViewport) {
        chartViewport.value = viewport
    }

    /**
     * Wärmemodell (#21) aus den letzten 60 Tagen; stündlich und bei jeder
     * Änderung des Ist-Zustands neu geschätzt.
     */
    val heatModel: StateFlow<HeatModelStatus?> = combine(
        flow {
            while (true) {
                emit(System.currentTimeMillis())
                delay(60 * 60_000L)
            }
        },
        vanStateDao.latestFlow(),
    ) { now, _ -> now }
        .mapLatest { now ->
            val from = now - TimeUnit.DAYS.toMillis(60)
            estimateHeatModel(
                indoor = dao.buckets(CHART_KINDS, from, now, MOLD_BUCKET_MS).first().toClimatePoints(),
                outdoor = dao.buckets(OUTDOOR_KINDS, from - 2 * 60 * 60_000L, now, MOLD_BUCKET_MS).first().toClimatePoints(),
                states = vanStateDao.range(from, now),
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Plausibilitätsprüfung des Ist-Zustands (#31) gegen die
     * Temperaturtendenz der letzten Stunde (5-min-Mittel), minütlich.
     */
    val stateMismatch: StateFlow<String?> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(60_000L)
        }
    }.flatMapLatest { now ->
        combine(
            dao.buckets(CHART_KINDS, now - 70 * 60_000L, now + 60_000L, 5 * 60_000L),
            vanState,
            outdoorFlow,
            mismatchSnoozeUntil,
        ) { indoor, st, outdoor, snooze ->
            if (now < snooze) {
                null
            } else {
                checkStateAgainstTemperature(
                    st,
                    indoor.map { ClimatePoint(it.bucketStart + 150_000L, it.tempC, it.humidityPercent) },
                    outdoor?.tempC,
                    now,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Gespeicherte 24-h-Vorhersage (#16) als Klimapunkte. */
    private val forecastPoints = dao.range(MeasurementKind.OUTDOOR_FORECAST, 0L)
        .map { list -> list.map { ClimatePoint(it.timestampMs, it.tempC, it.humidityPercent) } }

    private val adviceClock = SimpleDateFormat("HH:mm", Locale.GERMAN)

    val uiState: StateFlow<UiState> = combine(
        combine(indoorFlow, outdoorFlow, vanConfig, forecastPoints, combine(heatModel, vanState, ::Pair), ::AdviceInputs),
        messageFlow,
        historyBusyFlow,
        weatherBusyFlow,
        outdoorProblemFlow,
    ) { (indoor, outdoor, config, forecast, heat), message, historyBusy, weatherBusy, outdoorProblem ->
        UiState(
            indoor = indoor,
            outdoor = outdoor,
            recommendation = indoor?.let { buildRecommendation(it, outdoor, config, heat.first?.model, heat.second) },
            forecastAdvice = indoor?.let {
                forecastAdvice(
                    indoor = it.conditions,
                    outdoorNow = outdoor?.let { o -> Conditions(o.tempC, o.humidityPercent) },
                    forecast = forecast,
                    config = config,
                    nowMs = System.currentTimeMillis(),
                    formatTime = { t -> adviceClock.format(Date(t)) },
                )
            },
            message = message,
            historyBusy = historyBusy,
            weatherBusy = weatherBusy,
            outdoorProblem = outdoorProblem,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    /**
     * Ohne Außenwerte wird mit "draußen = drinnen" gerechnet: dann stimmt
     * die Heizempfehlung, Lüften wird als "unbekannt" behandelt (Δ AF = 0).
     */
    private fun buildRecommendation(
        indoor: IndoorState,
        outdoor: OutdoorReading?,
        config: VanConfig,
        model: HeatModel? = null,
        state: VanState? = null,
    ): Recommendation {
        val out = outdoor?.let { Conditions(it.tempC, it.humidityPercent) }
            ?: indoor.conditions
        // Wärmemodell (#22) nur mit echten Außenwerten und genug Daten
        val plan = if (outdoor != null && model?.usable == true) {
            model.heatingPlan(indoor.conditions.tempC, outdoor.tempC, state, config)
        } else null
        return recommend(indoor.conditions, out, config, plan)
    }

    /**
     * Schreibt alle Messwerte und Standorte ab [fromMs] (null = alles) als
     * CSV in den Cache (#14). Liest in 7-Tage-Abschnitten, damit ein Jahr
     * Minutenwerte nicht auf einmal im Speicher liegt.
     *
     * @return Datei und Anzahl Datenzeilen
     */
    suspend fun exportCsv(fromMs: Long?): Pair<File, Int> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val start = fromMs ?: (dao.oldestAny() ?: now)
        val dir = File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // alte Exporte aufräumen
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(now))
        val file = File(dir, "airsensor_$stamp.csv")
        val csv = CsvFormat()
        var rows = 0
        file.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write(CsvFormat.BOM)
            w.write(csv.header())
            w.newLine()
            val chunk = TimeUnit.DAYS.toMillis(7)
            var from = start
            while (from <= now) {
                val to = from + chunk
                val measured = dao.between(from, to).filter { it.kind != MeasurementKind.OUTDOOR_FORECAST }
                csv.rows(measured, locationDao.between(from, to), vanStateDao.between(from, to)).forEach {
                    w.write(it)
                    w.newLine()
                    rows++
                }
                from = to
            }
        }
        file to rows
    }

    /** Ändert den Ist-Zustand (#20); gespeichert wird nach kurzer Ruhe. */
    fun updateVanState(transform: (VanState) -> VanState) {
        val base = vanState.value ?: VanState(timestampMs = 0L)
        vanStateEdit.value = transform(base)
    }

    /**
     * Bestätigt den Ist-Zustand (#31): neuer Eintrag mit gleicher
     * Einstellung, damit er fürs Wärmemodell wieder 3 h gilt; die
     * Plausibilitätsprüfung pausiert so lange.
     */
    fun confirmVanState() {
        val s = vanState.value ?: return
        val now = System.currentTimeMillis()
        mismatchSnoozeUntil.value = now + STATE_VALID_MS
        viewModelScope.launch {
            vanStateEdit.value = null
            vanStateDao.insert(s.copy(timestampMs = now))
        }
    }

    /** Löscht das ganze Ist-Zustand-Protokoll (Einstellungen, mit Rückfrage, #31). */
    fun clearVanStateLog() {
        viewModelScope.launch {
            vanStateEdit.value = null
            vanStateDao.deleteAll()
        }
    }

    /**
     * Übernimmt die aktuelle Empfehlung als Ist-Zustand. Läuft der
     * Dachlüfter, muss die Luke mindestens angeklappt sein.
     */
    fun applyRecommendation() {
        val rec = uiState.value.recommendation ?: return
        updateVanState { s ->
            s.copy(
                heaterKw = rec.heaterKw,
                fanPercent = rec.ventPercent,
                hatch = if (rec.ventPercent > 0 && s.hatch == HatchState.CLOSED) HatchState.SLIGHT else s.hatch,
                sideWindow = if (rec.openWindow) WindowState.OPEN else WindowState.CLOSED,
            )
        }
    }

    /**
     * Speichert einen Snapshot, wenn er sich vom letzten unterscheidet.
     * Eine Korrektur innerhalb 1 min ersetzt den letzten Eintrag, damit
     * kurzes Hin-und-her-Schieben das Protokoll nicht zumüllt.
     */
    private suspend fun persistVanState(edit: VanState) {
        val now = System.currentTimeMillis()
        val last = vanStateDao.latest()
        if (last == null || !last.sameSettings(edit)) {
            if (last != null && now - last.timestampMs < 60_000L) vanStateDao.delete(last.timestampMs)
            vanStateDao.insert(edit.copy(timestampMs = now))
        }
        if (vanStateEdit.value == edit) vanStateEdit.value = null
    }

    fun updateVanConfig(config: VanConfig) {
        val normalized = config.normalized()
        configStore.save(normalized)
        vanConfig.value = normalized
    }

    fun resetVanConfig() {
        configStore.reset()
        vanConfig.value = VanConfig()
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
                    outdoorProblemFlow.value = "Kein GPS-Fix"
                    return@launch
                }
                val reading = OpenMeteo.fetch(pos.latitude, pos.longitude)
                outdoorFlow.value = reading
                outdoorProblemFlow.value = null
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
                rememberLocation(pos.latitude, pos.longitude)
                refreshForecast(pos.latitude, pos.longitude)
                backfillOutdoorHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                outdoorProblemFlow.value = "Wetter-API fehlgeschlagen: ${e.message}"
            } finally {
                weatherBusyFlow.value = false
            }
        }
    }

    /**
     * Ersetzt die gespeicherte 24-h-Vorhersage am aktuellen Standort (#16).
     * Fehler sind nicht fatal: dann bleibt die alte Vorhersage stehen.
     */
    private suspend fun refreshForecast(latitude: Double, longitude: Double) {
        try {
            val readings = OpenMeteo.fetchForecast(latitude, longitude)
            if (readings.isEmpty()) return
            database.withTransaction {
                dao.deleteKind(MeasurementKind.OUTDOOR_FORECAST)
                dao.upsertAll(
                    readings.map {
                        Measurement(
                            timestampMs = it.fetchedAtMs,
                            kind = MeasurementKind.OUTDOOR_FORECAST,
                            tempC = it.tempC,
                            humidityPercent = it.humidityPercent,
                        )
                    }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Outdoor", "Vorhersage fehlgeschlagen: ${e.message}")
        }
    }

    /**
     * Merkt sich den Standort (≈ Van), wenn er neu ist: frühestens alle
     * 10 min oder sofort bei > 500 m Ortswechsel.
     */
    private suspend fun rememberLocation(latitude: Double, longitude: Double) {
        val now = System.currentTimeMillis()
        val last = locationDao.latest()
        val isNew = last == null ||
            now - last.timestampMs >= 10 * 60_000L ||
            LocationTimeline.distanceMeters(last.latitude, last.longitude, latitude, longitude) > 500.0
        if (isNew) locationDao.insert(LocationFix(now, latitude, longitude))
    }

    /**
     * Stündliche Außenwerte für den Zeitraum der Sensor-Historie nachladen
     * (Open-Meteo, max. 92 Tage) – je Stunde für den Ort, an dem der Van
     * damals zuletzt gesehen wurde (Issue #5). Nur fehlende Bereiche:
     * älter als der Bestand, und alle 3 h die jüngsten Stunden.
     */
    private suspend fun backfillOutdoorHistory() {
        val now = System.currentTimeMillis()
        val oldestIndoor = dao.oldestTimestamp(MeasurementKind.INDOOR_HISTORY)
            ?: (now - TimeUnit.DAYS.toMillis(1))
        val coveredFrom = prefs.getLong(PREF_OUTDOOR_RANGE_FROM_MS, -1L).takeIf { it >= 0 }
        val coveredTo = prefs.getLong(PREF_OUTDOOR_RANGE_TO_MS, -1L).takeIf { it >= 0 }
        val ranges = BackfillPlanner.outdoorRanges(
            nowMs = now,
            oldestIndoorMs = oldestIndoor,
            coveredFromMs = coveredFrom,
            coveredToMs = coveredTo,
            maxPastMs = TimeUnit.DAYS.toMillis(OpenMeteo.MAX_PAST_DAYS.toLong()) - 60 * 60_000L,
            refreshEveryMs = OUTDOOR_HISTORY_INTERVAL_MS,
        )
        if (ranges.isEmpty()) return
        try {
            val fixes = locationDao.all()
            val segments = ranges.flatMap { (from, to) -> LocationTimeline.segments(fixes, from, to) }
                .take(MAX_OUTDOOR_REQUESTS)
            for (seg in segments) {
                val readings = OpenMeteo.fetchRange(seg.latitude, seg.longitude, seg.fromMs, seg.toMs)
                dao.upsertAll(
                    readings.map {
                        Measurement(
                            timestampMs = it.fetchedAtMs,
                            kind = MeasurementKind.OUTDOOR,
                            tempC = it.tempC,
                            humidityPercent = it.humidityPercent,
                        )
                    }
                )
            }
            Log.i("Outdoor", "Aussenhistorie: ${ranges.size} Bereich(e), ${segments.size} Standort-Abschnitt(e)")
            prefs.edit()
                .putLong(PREF_OUTDOOR_RANGE_FROM_MS, minOf(coveredFrom ?: Long.MAX_VALUE, ranges.first().first))
                .putLong(PREF_OUTDOOR_RANGE_TO_MS, now)
                .apply()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Außenhistorie ist ein Extra – aktuelle Werte bleiben gültig;
            // der Bereich bleibt offen und wird beim nächsten Update erneut versucht
            messageFlow.value = "Außenhistorie fehlgeschlagen: ${e.message}"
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

                // Ziel: lückenlose Historie über den ganzen Sensorspeicher
                // (20 Tage), unabhängig vom angezeigten Zeitraum. Das Gerät
                // liefert immer die N neuesten Einträge (kein Paging,
                // PROTOCOL.md 4c) – BackfillPlanner wählt N so, dass Lücken
                // und ein zu kurzer Bestand geschlossen werden.
                val now = System.currentTimeMillis()
                val sensorFloor = prefs.getLong(PREF_SENSOR_FLOOR_MS, 0L)
                val windowStart = maxOf(
                    now - HistoryClient.MAX_RECORDS * BackfillPlanner.MINUTE_MS,
                    sensorFloor,
                )
                val kind = MeasurementKind.INDOOR_HISTORY
                val count = BackfillPlanner.recordsToRequest(
                    nowMs = now,
                    windowStartMs = windowStart,
                    oldestMs = dao.oldestTimestamp(kind),
                    newestMs = dao.newestTimestamp(kind),
                    gapStartMs = dao.newestGapStart(kind, windowStart, BackfillPlanner.MAX_STEP_MS),
                    maxRecords = HistoryClient.MAX_RECORDS,
                )

                messageFlow.value = "Lade Historie ($count Einträge) …"
                val result = historyClient.fetch(device, count)
                val requestTime = result.requestTimeMs
                val records = result.records
                val base = requestTime / 60_000 * 60_000
                val cutoff = now - TimeUnit.DAYS.toMillis(HISTORY_RETENTION_DAYS)
                // Index = Minute; Lücken (null) überspringen, ohne zu verschieben
                val items = records.mapIndexedNotNull { index, record ->
                    val (tempC, humidity) = record ?: return@mapIndexedNotNull null
                    Measurement(
                        timestampMs = base - index * 60_000,
                        kind = kind,
                        tempC = tempC,
                        humidityPercent = humidity.toDouble(),
                    )
                }.filter { it.timestampMs >= cutoff && it.timestampMs <= now }
                dao.upsertAll(items)
                dao.deleteOlderThan(kind, cutoff)
                // Kompletter Rahmen, aber weniger als angefragt: mehr hat der
                // Sensor nicht (z. B. nach Batteriewechsel). Merken, damit
                // nicht bei jedem Start das volle Fenster erneut kommt.
                if (result.complete && records.isNotEmpty() && records.size < result.requested) {
                    val floor = base - (records.size - 1) * 60_000L
                    prefs.edit().putLong(PREF_SENSOR_FLOOR_MS, floor).apply()
                }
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
            ).addMigrations(AirsensorDatabase.MIGRATION_1_2, AirsensorDatabase.MIGRATION_2_3)
                .build().also { instance = it }
        }
}
