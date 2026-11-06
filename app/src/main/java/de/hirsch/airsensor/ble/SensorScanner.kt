package de.hirsch.airsensor.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import de.hirsch.airsensor.physics.Conditions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Passives Mitlesen der ThermoPro-Werbung – keine Verbindung, kein Pairing.
 *
 * Liefert nur Werte, wenn die App offen ist (Entscheidung aus dem HANDOFF:
 * kein Foreground-Service, kein WorkManager).
 */
class SensorScanner(context: Context) {

    private val appContext = context.applicationContext
    private val adapter =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    data class SensorReading(
        val address: String,
        val name: String,
        val conditions: Conditions,
        val batteryPercent: Int?,
        val rssi: Int,
    )

    fun hasPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_SCAN
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun readings(): Flow<SensorReading> = callbackFlow {
        if (!hasPermission()) {
            close(SecurityException("BLE-Scan-Berechtigung fehlt"))
            return@callbackFlow
        }
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth deaktiviert oder kein BLE"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val name = record.deviceName ?: result.device.name ?: return
                if (!ThermoProParser.isThermoProName(name)) return
                // Roher Frame noetig: Androids Manufacturer-Map parst die
                // "Company-ID" falsch (sie ist in Wahrheit Payload).
                val frame = record.bytes?.let {
                    ThermoProParser.extractManufacturerFrame(it)
                } ?: return
                val reading = ThermoProParser.parseFrame(name, frame) ?: return
                trySend(
                    SensorReading(
                        address = result.device.address,
                        name = name,
                        conditions = Conditions(reading.tempC, reading.humidityPercent.toDouble()),
                        batteryPercent = reading.batteryPercent,
                        rssi = result.rssi,
                    )
                )
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("BLE-Scan fehlgeschlagen: $errorCode"))
            }
        }

        scanner.startScan(callback)
        awaitClose { scanner.stopScan(callback) }
    }
        .conflate()
        .distinctUntilChanged { a, b ->
            a.address == b.address &&
                a.conditions.tempC == b.conditions.tempC &&
                a.conditions.relativeHumidity == b.conditions.relativeHumidity
        }
}
