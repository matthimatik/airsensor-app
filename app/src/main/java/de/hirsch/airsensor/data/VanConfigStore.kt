package de.hirsch.airsensor.data

import android.content.SharedPreferences
import de.hirsch.airsensor.physics.VanConfig

/**
 * Speichert die Schwellwerte der Empfehlung in SharedPreferences.
 * Fehlende Schlüssel fallen auf die Standardwerte von [VanConfig] zurück.
 */
class VanConfigStore(private val prefs: SharedPreferences) {

    fun load(): VanConfig {
        val d = VanConfig()
        fun get(key: String, default: Double) =
            if (prefs.contains(key)) prefs.getFloat(key, default.toFloat()).toDouble() else default
        return VanConfig(
            targetTempC = get(K_TARGET, d.targetTempC),
            fullPowerDeficitK = get(K_FULL_POWER, d.fullPowerDeficitK),
            minHeaterKw = get(K_MIN_KW, d.minHeaterKw),
            maxHeaterKw = get(K_MAX_KW, d.maxHeaterKw),
            ventilationDeltaAf = get(K_VENT, d.ventilationDeltaAf),
            fullVentDeltaAf = get(K_FULL_VENT, d.fullVentDeltaAf),
            condensationMarginK = get(K_CONDENSATION, d.condensationMarginK),
            minOpenWindowTempC = get(K_WINDOW, d.minOpenWindowTempC),
            moldRhThreshold = get(K_MOLD, d.moldRhThreshold),
            heatUpMinutes = get(K_HEATUP, d.heatUpMinutes),
        ).normalized()
    }

    fun save(c: VanConfig) {
        prefs.edit()
            .putFloat(K_TARGET, c.targetTempC.toFloat())
            .putFloat(K_FULL_POWER, c.fullPowerDeficitK.toFloat())
            .putFloat(K_MIN_KW, c.minHeaterKw.toFloat())
            .putFloat(K_MAX_KW, c.maxHeaterKw.toFloat())
            .putFloat(K_VENT, c.ventilationDeltaAf.toFloat())
            .putFloat(K_FULL_VENT, c.fullVentDeltaAf.toFloat())
            .putFloat(K_CONDENSATION, c.condensationMarginK.toFloat())
            .putFloat(K_WINDOW, c.minOpenWindowTempC.toFloat())
            .putFloat(K_MOLD, c.moldRhThreshold.toFloat())
            .putFloat(K_HEATUP, c.heatUpMinutes.toFloat())
            .apply()
    }

    fun reset() {
        prefs.edit().apply { ALL_KEYS.forEach { remove(it) } }.apply()
    }

    private companion object {
        const val K_TARGET = "cfg.targetTempC"
        const val K_FULL_POWER = "cfg.fullPowerDeficitK"
        const val K_MIN_KW = "cfg.minHeaterKw"
        const val K_MAX_KW = "cfg.maxHeaterKw"
        const val K_VENT = "cfg.ventilationDeltaAf"
        const val K_FULL_VENT = "cfg.fullVentDeltaAf"
        const val K_CONDENSATION = "cfg.condensationMarginK"
        const val K_WINDOW = "cfg.minOpenWindowTempC"
        const val K_MOLD = "cfg.moldRhThreshold"
        const val K_HEATUP = "cfg.heatUpMinutes"
        val ALL_KEYS = listOf(K_TARGET, K_FULL_POWER, K_MIN_KW, K_MAX_KW, K_VENT, K_FULL_VENT, K_CONDENSATION, K_WINDOW, K_MOLD, K_HEATUP)
    }
}
