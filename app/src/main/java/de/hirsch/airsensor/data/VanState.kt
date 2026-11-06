package de.hirsch.airsensor.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Dachluke (Issue #20). Bei „zu“ bleibt die Dauerbelüftung offen. */
enum class HatchState(val label: String) {
    CLOSED("zu"),
    SLIGHT("angeklappt"),
    OPEN("offen"),
}

/** Seitenfenster (Issue #20). „zu“ ist dicht, ohne Dauerbelüftung. */
enum class WindowState(val label: String) {
    CLOSED("zu"),
    SLIGHT("spaltbreit"),
    OPEN("offen"),
}

/**
 * Ist-Zustand im Van ab [timestampMs] (gilt bis zum nächsten Eintrag).
 * Wird für das Wärmemodell (#21) und den Vergleich mit der Empfehlung
 * protokolliert.
 */
@Entity(tableName = "van_states")
data class VanState(
    @PrimaryKey val timestampMs: Long,
    /** Heizleistung in kW, 0 = aus. */
    val heaterKw: Double = 0.0,
    /** Dachlüfter-Stufe 0..100 %. */
    val fanPercent: Int = 0,
    val hatch: HatchState = HatchState.CLOSED,
    val sideWindow: WindowState = WindowState.CLOSED,
) {
    val heaterOn: Boolean get() = heaterKw > 0.0

    /** Gleicher Zustand (ohne Zeitstempel)? */
    fun sameSettings(other: VanState): Boolean =
        heaterKw == other.heaterKw && fanPercent == other.fanPercent &&
            hatch == other.hatch && sideWindow == other.sideWindow
}

@Dao
interface VanStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(state: VanState)

    @Query("DELETE FROM van_states WHERE timestampMs = :timestampMs")
    suspend fun delete(timestampMs: Long)

    @Query("SELECT * FROM van_states ORDER BY timestampMs DESC LIMIT 1")
    fun latestFlow(): Flow<VanState?>

    @Query("SELECT * FROM van_states ORDER BY timestampMs DESC LIMIT 1")
    suspend fun latest(): VanState?

    /** Nur Einträge in [fromMs, toMs) – für den CSV-Export. */
    @Query("SELECT * FROM van_states WHERE timestampMs >= :fromMs AND timestampMs < :toMs ORDER BY timestampMs ASC")
    suspend fun between(fromMs: Long, toMs: Long): List<VanState>

    /** Zustände in [fromMs, toMs) plus der davor zuletzt gültige. */
    @Query(
        "SELECT * FROM van_states WHERE timestampMs >= " +
            "COALESCE((SELECT MAX(timestampMs) FROM van_states WHERE timestampMs <= :fromMs), :fromMs) " +
            "AND timestampMs < :toMs ORDER BY timestampMs ASC"
    )
    fun rangeFlow(fromMs: Long, toMs: Long): Flow<List<VanState>>

    @Query(
        "SELECT * FROM van_states WHERE timestampMs >= " +
            "COALESCE((SELECT MAX(timestampMs) FROM van_states WHERE timestampMs <= :fromMs), :fromMs) " +
            "AND timestampMs < :toMs ORDER BY timestampMs ASC"
    )
    suspend fun range(fromMs: Long, toMs: Long): List<VanState>
}

/** Zustand zum Zeitpunkt [t] aus aufsteigend sortierten Snapshots (null = unbekannt). */
fun List<VanState>.stateAt(t: Long): VanState? {
    var lo = 0
    var hi = size - 1
    var found: VanState? = null
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].timestampMs <= t) {
            found = this[mid]
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}
