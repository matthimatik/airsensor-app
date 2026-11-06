package de.hirsch.airsensor.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** Herkunft eines Messwerts. */
enum class MeasurementKind {
    /** Live-Wert aus dem Advertising. */
    INDOOR_LIVE,

    /** Zurückgeladene Historie des Sensors (GATT, 1-Minuten-Auflösung). */
    INDOOR_HISTORY,

    /** Wetter-API am GPS-Standort. */
    OUTDOOR,

    /**
     * Vorhersage der nächsten 24 h am aktuellen Standort (#16). Wird bei
     * jedem Wetter-Update komplett ersetzt, überschreibt nie [OUTDOOR].
     */
    OUTDOOR_FORECAST,
}

@Entity(
    tableName = "measurements",
    primaryKeys = ["timestampMs", "kind"],
)
data class Measurement(
    /** Epoch-Millis, auf volle Minute gerundet für Historiewerte. */
    val timestampMs: Long,
    val kind: MeasurementKind,
    val tempC: Double,
    val humidityPercent: Double,
    val batteryPercent: Int? = null,
)

class Converters {
    @TypeConverter
    fun fromKind(kind: MeasurementKind): String = kind.name

    @TypeConverter
    fun toKind(value: String): MeasurementKind = MeasurementKind.valueOf(value)

    @TypeConverter
    fun fromHatch(v: HatchState): String = v.name

    @TypeConverter
    fun toHatch(v: String): HatchState = HatchState.valueOf(v)

    @TypeConverter
    fun fromWindow(v: WindowState): String = v.name

    @TypeConverter
    fun toWindow(v: String): WindowState = WindowState.valueOf(v)
}

@Dao
interface MeasurementDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(measurement: Measurement)

    @Upsert
    suspend fun upsertAll(measurements: List<Measurement>)

    @Query("SELECT * FROM measurements WHERE kind = :kind ORDER BY timestampMs DESC LIMIT 1")
    fun latest(kind: MeasurementKind): Flow<Measurement?>

    @Query(
        "SELECT * FROM measurements WHERE kind = :kind AND timestampMs >= :fromMs " +
            "ORDER BY timestampMs ASC"
    )
    fun range(kind: MeasurementKind, fromMs: Long): Flow<List<Measurement>>

    @Query(
        "SELECT * FROM measurements WHERE kind IN (:kinds) AND timestampMs >= :fromMs " +
            "ORDER BY timestampMs ASC"
    )
    fun rangeFor(kinds: List<MeasurementKind>, fromMs: Long): Flow<List<Measurement>>

    @Query("SELECT MAX(timestampMs) FROM measurements WHERE kind = :kind")
    suspend fun newestTimestamp(kind: MeasurementKind): Long?

    @Query("SELECT MIN(timestampMs) FROM measurements WHERE kind = :kind")
    suspend fun oldestTimestamp(kind: MeasurementKind): Long?

    @Query("DELETE FROM measurements WHERE kind = :kind AND timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(kind: MeasurementKind, cutoffMs: Long)

    @Query("DELETE FROM measurements WHERE kind = :kind")
    suspend fun deleteKind(kind: MeasurementKind)

    /**
     * Messwerte gemittelt pro Zeit-Bucket – hält die Punktzahl der Graphen
     * unabhängig vom Zeitraum klein (1 Jahr = 525 600 Minutenwerte).
     * Live- und Historiewerte derselben Minute fallen dabei zusammen.
     */
    @Query(
        "SELECT (timestampMs / :bucketMs) * :bucketMs AS bucketStart, " +
            "AVG(tempC) AS tempC, AVG(humidityPercent) AS humidityPercent " +
            "FROM measurements WHERE kind IN (:kinds) " +
            "AND timestampMs >= :fromMs AND timestampMs < :toMs " +
            "GROUP BY bucketStart ORDER BY bucketStart ASC"
    )
    fun buckets(
        kinds: List<MeasurementKind>,
        fromMs: Long,
        toMs: Long,
        bucketMs: Long,
    ): Flow<List<HistoryPoint>>

    @Query("SELECT MIN(timestampMs) FROM measurements WHERE kind IN (:kinds)")
    fun oldestFlow(kinds: List<MeasurementKind>): Flow<Long?>

    /** Alle Messwerte in [fromMs, toMs), für den CSV-Export (#14). */
    @Query(
        "SELECT * FROM measurements WHERE timestampMs >= :fromMs AND timestampMs < :toMs " +
            "ORDER BY timestampMs ASC, kind ASC"
    )
    suspend fun between(fromMs: Long, toMs: Long): List<Measurement>

    @Query("SELECT MIN(timestampMs) FROM measurements")
    suspend fun oldestAny(): Long?

    /**
     * Jüngster Eintrag ab [fromMs], hinter dem eine Lücke von mehr als
     * [maxStepMs] klafft (der allerjüngste Eintrag zählt nicht). `null`, wenn
     * die Kette ab [fromMs] bis zum neuesten Wert lückenlos ist.
     */
    @Query(
        "SELECT MAX(a.timestampMs) FROM measurements a WHERE a.kind = :kind " +
            "AND a.timestampMs >= :fromMs " +
            "AND a.timestampMs < (SELECT MAX(timestampMs) FROM measurements WHERE kind = :kind) " +
            "AND NOT EXISTS (SELECT 1 FROM measurements b WHERE b.kind = :kind " +
            "AND b.timestampMs > a.timestampMs AND b.timestampMs <= a.timestampMs + :maxStepMs)"
    )
    suspend fun newestGapStart(kind: MeasurementKind, fromMs: Long, maxStepMs: Long): Long?
}

/** Ein gemittelter Graphenpunkt (Beginn des Buckets, Mittelwerte). */
data class HistoryPoint(
    val bucketStart: Long,
    val tempC: Double,
    val humidityPercent: Double,
)

@Database(entities = [Measurement::class, LocationFix::class, VanState::class], version = 3, exportSchema = false)
@TypeConverters(Converters::class)
abstract class AirsensorDatabase : RoomDatabase() {
    abstract fun measurementDao(): MeasurementDao
    abstract fun locationDao(): LocationDao
    abstract fun vanStateDao(): VanStateDao

    companion object {
        /** v2: Standortverlauf des Vans für die Außenhistorie (Issue #5). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `locations` (`timestampMs` INTEGER NOT NULL, " +
                        "`latitude` REAL NOT NULL, `longitude` REAL NOT NULL, PRIMARY KEY(`timestampMs`))"
                )
            }
        }

        /** v3: Ist-Zustand Heizung/Dachlüfter/Luke/Fenster (Issue #20). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `van_states` (`timestampMs` INTEGER NOT NULL, " +
                        "`heaterKw` REAL NOT NULL, `fanPercent` INTEGER NOT NULL, `hatch` TEXT NOT NULL, " +
                        "`sideWindow` TEXT NOT NULL, PRIMARY KEY(`timestampMs`))"
                )
            }
        }
    }
}
