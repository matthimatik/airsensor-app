package de.hirsch.airsensor.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Standort des Handys (≈ Van) zu einem Zeitpunkt. Wird bei jedem
 * Wetter-Update gespeichert, damit die Außenhistorie später für den
 * Ort geholt werden kann, an dem der Van damals stand.
 */
@Entity(tableName = "locations")
data class LocationFix(
    @PrimaryKey val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
)

@Dao
interface LocationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(fix: LocationFix)

    @Query("SELECT * FROM locations ORDER BY timestampMs DESC LIMIT 1")
    suspend fun latest(): LocationFix?

    @Query("SELECT * FROM locations ORDER BY timestampMs ASC")
    suspend fun all(): List<LocationFix>

    @Query("SELECT * FROM locations WHERE timestampMs >= :fromMs AND timestampMs < :toMs ORDER BY timestampMs ASC")
    suspend fun between(fromMs: Long, toMs: Long): List<LocationFix>
}

/** Zeitabschnitt [fromMs, toMs), in dem der Van an einem Ort stand. */
data class LocationSegment(
    val fromMs: Long,
    val toMs: Long,
    val latitude: Double,
    val longitude: Double,
)

object LocationTimeline {

    /** Großkreisabstand in Metern. */
    fun distanceMeters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(bLat - aLat)
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }

    /**
     * Teilt [fromMs, toMs) in Abschnitte gleichen Standorts.
     *
     * - Jeder Zeitpunkt gehört zum zuletzt davor gesehenen Standort.
     * - Vor dem ersten Fix gilt der erste Fix (älteste bekannte Position).
     * - Standorte näher als [mergeMeters] am Abschnittsanker werden
     *   zusammengefasst (Wettermodell-Raster ist ohnehin grob).
     *
     * @param fixes aufsteigend nach Zeit sortiert
     */
    fun segments(
        fixes: List<LocationFix>,
        fromMs: Long,
        toMs: Long,
        mergeMeters: Double = 5_000.0,
    ): List<LocationSegment> {
        if (fixes.isEmpty() || toMs <= fromMs) return emptyList()
        // Startzeitpunkte der Abschnitte über die ganze Zeitachse
        val starts = mutableListOf(Triple(Long.MIN_VALUE, fixes[0].latitude, fixes[0].longitude))
        for (fix in fixes.drop(1)) {
            val (_, lat, lon) = starts.last()
            if (distanceMeters(lat, lon, fix.latitude, fix.longitude) > mergeMeters) {
                starts += Triple(fix.timestampMs, fix.latitude, fix.longitude)
            }
        }
        return starts.indices.mapNotNull { i ->
            val (start, lat, lon) = starts[i]
            val end = starts.getOrNull(i + 1)?.first ?: Long.MAX_VALUE
            val a = maxOf(start, fromMs)
            val b = minOf(end, toMs)
            if (a < b) LocationSegment(a, b, lat, lon) else null
        }
    }
}
