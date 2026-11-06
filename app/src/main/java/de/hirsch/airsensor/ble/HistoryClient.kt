package de.hirsch.airsensor.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Lädt die Historie vom TP357S (0xa5-Datetime-Sync + 0xcccc-Rahmen).
 *
 * Protokoll: giovannipizzi/pytp357s (PROTOCOL.md), verifiziert gegen
 * pasky/tp357. **Noch nicht am Gerät getestet** – PC-Test siehe
 * `tools/ble/gatt_test.py`.
 *
 * Spezifikation:
 * - Write-Char:  ...0a0b0c0d2b11, Notify-Char: ...0a0b0c0d2b10
 * - Sync:  `a5 YY MM DD HH MM SS DOW CS` (Pflicht pro Verbindung!)
 * - Danach 3 Writes (~200 ms Abstand), Antwort als Stream:
 *   `cc cc 01 len(3 Byte LE) 00` + je 3 Bytes Temperatur/Feuchte +
 *   Prüfsumme + `66 66`
 */
class HistoryClient(private val context: Context) {

    data class HistoryRecord(val timestampMs: Long, val tempC: Double, val humidityPercent: Int)

    companion object {
        val UUID_SERVICE: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d1910")
        val UUID_WRITE: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b11")
        val UUID_NOTIFY: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b10")
        val UUID_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val MAX_RECORDS = 28800 // Firmware-Grenze: 20 Tage à 1 Minute
    }

    private val appContext = context.applicationContext

    /**
     * Zieht die Historie vom Gerät.
     *
     * @param count angefragte Einträge (1-Minuten-Auflösung, neueste zuerst)
     * @param timeoutSeconds Gesamt-Timeout
     * @return Einträge neueste zuerst, ohne Zeitstempel (der Anfragezeitpunkt
     * legt das jüngste Datum fest)
     */
    @SuppressLint("MissingPermission")
    suspend fun fetch(
        device: BluetoothDevice,
        count: Int = MAX_RECORDS,
        timeoutSeconds: Long = 90,
    ): Pair<Long, List<Pair<Double, Int>>> = withTimeoutOrNull(timeoutSeconds * 1000) {
        connectAndFetch(device, count.coerceIn(1, MAX_RECORDS))
    } ?: throw HistoryException("Historie-Download nach ${timeoutSeconds}s nicht fertig")

    @SuppressLint("MissingPermission")
    private suspend fun connectAndFetch(
        device: BluetoothDevice,
        count: Int,
    ): Pair<Long, List<Pair<Double, Int>>> {
        stream.reset()
        servicesDiscovered = CompletableDeferred()
        connected = CompletableDeferred()

        val gatt = device.connectGatt(
            appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE
        )
        try {
            connected.await()
            gatt.discoverServices()
            servicesDiscovered.await()

            val writeChar = characteristic(gatt, UUID_WRITE)
            val notifyChar = characteristic(gatt, UUID_NOTIFY)

            gatt.setCharacteristicNotification(notifyChar, true)
            notifyChar.getDescriptor(UUID_CCCD)?.let {
                writeDescriptor(gatt, it, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }

            // 1) Pflicht-Handshake: Datetime-Sync
            writeChar(gatt, writeChar, datetimeCommand())
            kotlinx.coroutines.delay(1000)

            // 2) Drei History-Kommandos, ~200 ms Abstand
            val requestTime = System.currentTimeMillis()
            for (cmd in historyCommands(count)) {
                writeChar(gatt, writeChar, cmd)
                kotlinx.coroutines.delay(200)
            }

            // 3) Stream einsammeln bis 66 66
            val buf = stream.awaitCompletion()
            return requestTime to decodeHistory(buf)
        } finally {
            gatt.disconnect()
            gatt.close()
        }
    }

    // ----------------------------------------------------------------- Protokoll

    private fun datetimeCommand(): ByteArray {
        val cal = Calendar.getInstance()
        val body = byteArrayOf(
            0xA5.toByte(),
            (cal.get(Calendar.YEAR) % 100).toByte(),
            (cal.get(Calendar.MONTH) + 1).toByte(),
            cal.get(Calendar.DAY_OF_MONTH).toByte(),
            cal.get(Calendar.HOUR_OF_DAY).toByte(),
            cal.get(Calendar.MINUTE).toByte(),
            cal.get(Calendar.SECOND).toByte(),
            ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1).toByte(), // Mo=1 … So=7
        )
        return body + checksum(body)
    }

    private fun historyCommands(count: Int): List<ByteArray> {
        val cal = Calendar.getInstance()
        val body = byteArrayOf(
            0x01, 0x09, 0x00, 0x00, 0x00,
            (cal.get(Calendar.YEAR) % 100).toByte(),
            (cal.get(Calendar.MONTH) + 1).toByte(),
            cal.get(Calendar.DAY_OF_MONTH).toByte(),
            cal.get(Calendar.HOUR_OF_DAY).toByte(),
            cal.get(Calendar.MINUTE).toByte(),
            cal.get(Calendar.SECOND).toByte(),
            (count and 0xFF).toByte(),
            ((count shr 8) and 0xFF).toByte(),
        )
        val cmd3 = byteArrayOf(0xCC.toByte(), 0xCC.toByte()) +
            body + checksum(body) + byteArrayOf(0x66, 0x66)
        return listOf(
            hex("cccc0201000001046666"),
            hex("cccc04000000046666"),
            cmd3,
        )
    }

    private fun checksum(bytes: ByteArray): ByteArray =
        byteArrayOf(
            (bytes.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) } and 0xFF).toByte()
        )

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /**
     * Dekodiert den vollständigen Rahmen. Wirft [HistoryException] bei
     * defekter Länge/Prüfsumme – lieber abbrechen als kaputte Historie
     * speichern.
     */
    internal fun decodeHistory(buf: ByteArray): List<Pair<Double, Int>> {
        if (buf.size < 10 || buf[0] != 0xCC.toByte() || buf[1] != 0xCC.toByte() ||
            buf[2] != 0x01.toByte()
        ) {
            throw HistoryException("Unerwarteter Rahmen: ${buf.take(6).toByteArray().toHex()}")
        }
        if (buf[buf.size - 2] != 0x66.toByte() || buf[buf.size - 1] != 0x66.toByte()) {
            throw HistoryException("Rahmen endet nicht mit 66 66")
        }
        val inner = buf.copyOfRange(2, buf.size - 2)
        val declared = (inner[1].toInt() and 0xFF) or
            ((inner[2].toInt() and 0xFF) shl 8) or
            ((inner[3].toInt() and 0xFF) shl 16)
        val pairs = inner.copyOfRange(5, inner.size - 1)
        if (pairs.size % 3 != 0 || declared != pairs.size + 1) {
            throw HistoryException(
                "Laengenbruch: deklariert $declared, erhalten ${pairs.size + 1}"
            )
        }
        val sum = inner.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) } and 0xFF
        if (sum != (inner[inner.size - 1].toInt() and 0xFF)) {
            throw HistoryException("Pruefsumme stimmt nicht")
        }
        return (0 until pairs.size / 3).map { i ->
            val off = i * 3
            val raw = (pairs[off].toInt() and 0xFF) or (pairs[off + 1].toInt() shl 8)
            Pair(raw.toShort().toInt() / 10.0, pairs[off + 2].toInt() and 0xFF)
        }
    }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02x".format(it) }

    // ------------------------------------------------------------------- GATT

    private class HistoryException(message: String) : Exception(message)

    /** Sammelt Notify-Pakete, ignoriert 0xc2-Liveteles und wartet auf 66 66. */
    private class NotificationStream {
        private val buf = ByteArrayOutputStream()
        private var started = false
        private var done = false
        private var waiter: kotlinx.coroutines.CompletableDeferred<ByteArray>? = null

        fun reset() {
            buf.reset()
            started = false
            done = false
            waiter = kotlinx.coroutines.CompletableDeferred()
        }

        fun onNotification(data: ByteArray) {
            if (done) return
            when {
                data.size >= 2 && data[0] == 0xCC.toByte() && data[1] == 0xCC.toByte() -> {
                    buf.reset()
                    started = true
                    buf.write(data)
                }
                started -> {
                    if (data.isNotEmpty() && data[0] == 0xC2.toByte()) return
                    buf.write(data)
                }
                else -> return // Live-Geplapper vor dem Stream
            }
            if (buf.size() >= 4 &&
                buf.toByteArray()[buf.size() - 2] == 0x66.toByte() &&
                buf.toByteArray()[buf.size() - 1] == 0x66.toByte()
            ) {
                done = true
                waiter?.complete(buf.toByteArray())
            }
        }

        suspend fun awaitCompletion(): ByteArray {
            val w = waiter ?: throw HistoryException("Stream nicht initialisiert")
            return w.await()
        }
    }

    private val stream = NotificationStream()
    private var connected = CompletableDeferred<Unit>()
    private var servicesDiscovered = CompletableDeferred<Unit>()

    // Einziges Callback-Objekt: Android liefert alle Events an das in
    // connectGatt() registrierte Objekt.
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                connected.complete(Unit)
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED && !connected.isCompleted) {
                connected.completeExceptionally(
                    HistoryException("Verbindung abgebrochen (status $status)")
                )
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                servicesDiscovered.complete(Unit)
            } else {
                servicesDiscovered.completeExceptionally(
                    HistoryException("Service-Discovery fehlgeschlagen: $status")
                )
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == UUID_NOTIFY) stream.onNotification(value)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (characteristic.uuid == UUID_NOTIFY) {
                @Suppress("DEPRECATION")
                val v = characteristic.value ?: return
                stream.onNotification(v)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun characteristic(gatt: BluetoothGatt, uuid: UUID): BluetoothGattCharacteristic =
        gatt.getService(UUID_SERVICE)?.getCharacteristic(uuid)
            ?: throw HistoryException("Charakteristikum $uuid nicht gefunden")

    private suspend fun writeDescriptor(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Unit = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        // Prüfung des Ergebnisses wird bewusst vereinfacht (App-kontext)
        cont.resume(Unit)
    }

    private suspend fun writeChar(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Unit = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            )
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
        cont.resume(Unit)
    }
}
