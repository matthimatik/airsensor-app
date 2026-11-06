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
import kotlinx.coroutines.flow.Flow

/** Herkunft eines Messwerts. */
enum class MeasurementKind {
    /** Live-Wert aus dem Advertising. */
    INDOOR_LIVE,

    /** Zurückgeladene Historie des Sensors (GATT, 1-Minuten-Auflösung). */
    INDOOR_HISTORY,

    /** Wetter-API am GPS-Standort. */
    OUTDOOR,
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
}

@Database(entities = [Measurement::class], version = 1, exportSchema = false)
@TypeConverters(Converters::class)
abstract class AirsensorDatabase : RoomDatabase() {
    abstract fun measurementDao(): MeasurementDao
}
