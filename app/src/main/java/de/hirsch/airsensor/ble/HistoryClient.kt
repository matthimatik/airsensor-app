package de.hirsch.airsensor.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.UUID

/** Fehler beim Historie-Download (Rahmen, Länge, Timeout, GATT). */
internal class HistoryException(message: String) : Exception(message)

/**
 * Lädt die Historie vom TP357S (0xa5-Datetime-Sync + 0xcccc-Rahmen).
 *
 * Protokoll: giovannipizzi/pytp357s (PROTOCOL.md), verifiziert gegen echte
 * PC-Transfers (60/120/240 Einträge komplett dekodiert). Am Android-Gerät
 * noch nicht getestet (v0.1).
 *
 * Robustheit gegenüber abbrechenden Datenströmen:
 * - Kommen die Daten nicht vollständig an, werden die vollständig
 *   angekommenen Datensätze (neueste zuerst) trotzdem ausgewertet (Salvage).
 * - Kommen gar keine Daten, gibt es einen zweiten Anlauf mit kleinerer
 *   Eintragszahl (SMALL_RETRY_COUNT).
 * - Die Response-Prüfsumme wird bewusst nicht geprüft: ihre Formel ist
 *   unbekannt, auch die Referenz pytp357s prüft sie nicht. Maßstab sind
 *   Rahmen, Längenangabe und Plausibilität der Werte.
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

    /** Ergebnis eines Historie-Downloads, Datensätze neueste zuerst. */
    data class FetchResult(
        val requestTimeMs: Long,
        val records: List<Pair<Double, Int>>,
        val complete: Boolean,
    )

    companion object {
        private const val TAG = "HistoryClient"

        val UUID_SERVICE: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d1910")
        val UUID_WRITE: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b11")
        val UUID_NOTIFY: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b10")
        val UUID_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val MAX_RECORDS = 28800 // Firmware-Grenze: 20 Tage à 1 Minute

        /** Zweiter Anlauf, wenn gar keine Daten kamen (größere Ströme brechen ab). */
        private const val SMALL_RETRY_COUNT = 1440

        /** Ohne neue Notification gilt der Strom als verloren. */
        private const val STALL_IDLE_MS = 15_000L

        private const val WRITE_ACK_TIMEOUT_MS = 1_000L
        private const val CCCD_ACK_TIMEOUT_MS = 5_000L

        /**
         * Gewuenschte ATT-MTU. Androids Default ist 23 (20 B Payload pro
         * Notification); der Sensor pumpt aber mit ~4.5-6 kB/s (PROTOCOL.md 4)
         * heraus, sodass der Puffer bei 20-B-Chunks ueberlaeuft und der Strom
         * nach ~200 B stirbt. Groessere Chunks = weniger Events noetig.
         * Der Wert wird verhandelt; das Ergebnis steht in logcat.
         */
        private const val PREFERRED_MTU = 247

        private const val MTU_ACK_TIMEOUT_MS = 3_000L

        /**
         * Dekodiert einen Antwort-Rahmen des Sensors.
         *
         * @param buf roher, konkatenierter Notify-Strom (ab `cc cc`)
         * @param allowPartial liefert bei abgebrochenem Stream die
         *   vollständig angekommenen Datensätze statt eines Fehlers
         * @return Datensätze neueste zuerst als Paare aus Temperatur in °C und
         *   Feuchte in Prozent
         * @throws HistoryException bei defektem Rahmen, unplausiblen Werten
         *   oder wenn nichts Verwertbares ankommen ist
         */
        internal fun decodeHistory(
            buf: ByteArray,
            allowPartial: Boolean = false,
        ): List<Pair<Double, Int>> {
            if (buf.size < 7 || buf[0] != 0xCC.toByte() || buf[1] != 0xCC.toByte() ||
                buf[2] != 0x01.toByte()
            ) {
                throw HistoryException("Unerwarteter Rahmen: ${buf.take(8).toByteArray().toHex()}")
            }
            val declared = (buf[3].toInt() and 0xFF) or
                ((buf[4].toInt() and 0xFF) shl 8) or
                ((buf[5].toInt() and 0xFF) shl 16)
            if (declared <= 0 || declared % 3 != 1) {
                throw HistoryException("Unsinnige Laengenangabe: $declared")
            }

            val payload = if (hasTerminator(buf)) {
                // Rahmen vollständig: harte Laengenpruefung
                val recordBytes = buf.size - 10 // Header (7) + CS (1) + 66 66
                if (recordBytes % 3 != 0 || declared != recordBytes + 1) {
                    throw HistoryException(
                        "Laengenbruch: deklariert $declared, erhalten ${recordBytes + 1}"
                    )
                }
                buf.copyOfRange(7, 7 + recordBytes)
            } else {
                if (!allowPartial) throw HistoryException("Rahmen endet nicht mit 66 66")
                // Abgebrochener Stream: nur vollstaendige 3-Byte-Tupel
                // uebernehmen; Trailer (CS, 66 66) ist dann ggf. unvollstaendig.
                val recordBytes = (buf.size - 7) / 3 * 3
                if (recordBytes == 0) {
                    throw HistoryException("Abgebrochener Stream ohne verwertbare Eintraege")
                }
                buf.copyOfRange(7, 7 + recordBytes)
            }

            val records = (0 until payload.size / 3).map { i ->
                val off = i * 3
                val raw = (payload[off].toInt() and 0xFF) or
                    ((payload[off + 1].toInt() and 0xFF) shl 8)
                Pair(raw.toShort().toInt() / 10.0, payload[off + 2].toInt() and 0xFF)
            }.filter { (tempC, humidity) -> tempC in -40.0..85.0 && humidity in 0..100 }
            if (records.isEmpty()) {
                throw HistoryException("Keine plausiblen Werte im Rahmen")
            }
            return records
        }

        private fun hasTerminator(buf: ByteArray): Boolean =
            buf.size >= 10 &&
                buf[buf.size - 2] == 0x66.toByte() &&
                buf[buf.size - 1] == 0x66.toByte()

        private fun ByteArray.toHex(): String = joinToString(" ") { "%02x".format(it) }
    }

    private val appContext = context.applicationContext

    /**
     * Zieht die Historie vom Gerät.
     *
     * @param count angefragte Einträge (1-Minuten-Auflösung, neueste zuerst)
     * @param timeoutSeconds Timeout pro Anlauf
     * @return Ergebnis mit Anfragezeitpunkt (Maßstab für Zeitstempel),
     *   Datensätzen neueste zuerst und Kennzeichnung, ob der Rahmen
     *   vollständig war
     * @throws HistoryException wenn nach allen Anläufen keine Daten da sind
     */
    @SuppressLint("MissingPermission")
    suspend fun fetch(
        device: BluetoothDevice,
        count: Int = MAX_RECORDS,
        timeoutSeconds: Long = 90,
    ): FetchResult {
        val wanted = count.coerceIn(1, MAX_RECORDS)
        // Versuch 1: gewuenschte Anzahl. Versuch 2 mit kleinerer Anzahl, wenn
        // der erste Anlauf gar keine oder nur einen Teil geliefert hat: ein
        // vollstaendiger 24-h-Rahmen ist fuer die Lueckenrechnung wertvoller
        // als ein abgebrochener 7-Tage-Rahmen (gleiches Fenster von hinten).
        val attempts = if (wanted > SMALL_RETRY_COUNT) {
            listOf(wanted, SMALL_RETRY_COUNT)
        } else {
            listOf(wanted)
        }
        var lastFailure: Exception? = null
        var best: FetchResult? = null
        for (attempt in attempts) {
            try {
                val result = withTimeoutOrNull(timeoutSeconds * 1000) {
                    connectAndFetch(device, attempt)
                } ?: throw HistoryException("Historie nach ${timeoutSeconds}s nicht fertig")
                if (result.records.isEmpty()) {
                    lastFailure = HistoryException("Leere Antwort des Sensors")
                    continue
                }
                // Ohne Paging liefern alle Anfragen die N neuesten Eintraege:
                // nur die Anzahl zaehlt, komplett bricht bei gleichem Stand ab.
                if (result.complete && (best == null || result.records.size >= best.records.size)) {
                    return result
                }
                if (best == null || result.records.size > best.records.size) {
                    best = result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
            }
        }
        // Teilstand ist besser als ein Fehler: Daten uebernehmen
        best?.let { return it }
        throw lastFailure ?: HistoryException("Historie-Download fehlgeschlagen")
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectAndFetch(
        device: BluetoothDevice,
        count: Int,
    ): FetchResult {
        stream.reset()
        connected = CompletableDeferred()
        servicesDiscovered = CompletableDeferred()

        val gatt = device.connectGatt(
            appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE
        )
        try {
            connected.await()

            // Groessere Chunks und kurze Verbindungsintervalle: ohne beides
            // reicht die Drain-Rate nicht fuer den ~6 kB/s-Stream des Sensors.
            requestMtu(gatt, PREFERRED_MTU)
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)

            if (!gatt.discoverServices()) {
                throw HistoryException("Service-Discovery nicht angenommen")
            }
            servicesDiscovered.await()

            val writeChar = characteristic(gatt, UUID_WRITE)
            val notifyChar = characteristic(gatt, UUID_NOTIFY)

            if (!gatt.setCharacteristicNotification(notifyChar, true)) {
                throw HistoryException("Notifications nicht aktivierbar")
            }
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

            // 3) Stream einsammeln bis 66 66; bei Stille oder Link-Abbruch
            //    den Teilstand liefern (Salvage), statt alles zu verlieren.
            val startedAt = System.currentTimeMillis()
            val buf = stream.awaitCompletion(STALL_IDLE_MS)
            val records = decodeHistory(buf, allowPartial = true)
            val complete = hasTerminator(buf)
            Log.i(
                TAG,
                "Stream: ${buf.size} B in ${System.currentTimeMillis() - startedAt} ms, " +
                    "${records.size} Eintraege (von $count angefragt), komplett=$complete"
            )
            return FetchResult(requestTime, records, complete)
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

    // ------------------------------------------------------------------- GATT

    /**
     * Sammelt Notify-Pakete bis `66 66`, überspringt 0xc2-Liveteles und
     * ignoriert die Sync-Quittierung. Bei Stille oder Link-Abbruch liefert
     * [awaitCompletion] den bisherigen Teilstand (Salvage).
     */
    private class NotificationStream {
        private val buf = ByteArrayOutputStream()
        private var started = false
        private var done = false
        private var lastByte = 0.toByte()
        private var secondLastByte = 0.toByte()

        @Volatile
        private var lastRxAt = 0L
        private var wakeups: Channel<Unit>? = null

        fun reset() {
            buf.reset()
            started = false
            done = false
            lastByte = 0
            secondLastByte = 0
            lastRxAt = System.currentTimeMillis()
            wakeups = Channel(Channel.UNLIMITED)
        }

        fun onNotification(data: ByteArray) {
            val ch = wakeups ?: return
            lastRxAt = System.currentTimeMillis()
            val append = when {
                data.size >= 2 && data[0] == 0xCC.toByte() &&
                    data[1] == 0xCC.toByte() -> {
                    buf.reset()
                    started = true
                    true
                }
                started -> data.isEmpty() || data[0] != 0xC2.toByte()
                else -> false // Sync-Quittierung / Live vor dem Stream
            }
            if (!append) return
            buf.write(data)
            when (data.size) {
                0 -> Unit
                1 -> {
                    secondLastByte = lastByte
                    lastByte = data[0]
                }
                else -> {
                    secondLastByte = data[data.size - 2]
                    lastByte = data[data.size - 1]
                }
            }
            if (buf.size() >= 4 && secondLastByte == 0x66.toByte() && lastByte == 0x66.toByte()) {
                done = true
            }
            ch.trySend(Unit)
        }

        /** Verbindungsabbruch: Teilstand sofort freigeben statt auf Stille warten. */
        fun onDisconnect() {
            wakeups?.close()
        }

        suspend fun awaitCompletion(idleMs: Long): ByteArray {
            val ch = wakeups ?: throw HistoryException("Stream nicht initialisiert")
            while (!done) {
                val remaining = idleMs - (System.currentTimeMillis() - lastRxAt)
                if (remaining <= 0) break // Stille -> Teilstand liefern
                val woke = withTimeoutOrNull(remaining) { ch.receiveCatching().getOrNull() }
                if (woke == null) break // Timeout oder Link weg
            }
            return buf.toByteArray()
        }
    }

    private val stream = NotificationStream()
    private var connected = CompletableDeferred<Unit>()
    private var servicesDiscovered = CompletableDeferred<Unit>()
    private var mtuChanged = CompletableDeferred<Int>()
    private var writeAck = CompletableDeferred<Unit>()
    private var descriptorAck = CompletableDeferred<Unit>()

    // Einziges Callback-Objekt: Android liefert alle Events an das in
    // connectGatt() registrierte Objekt.
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothGatt.STATE_CONNECTED -> connected.complete(Unit)
                BluetoothGatt.STATE_DISCONNECTED -> {
                    // Teilstand freigeben, damit nicht bis Stille-Timeout gewartet wird
                    stream.onDisconnect()
                    if (!connected.isCompleted) {
                        connected.completeExceptionally(
                            HistoryException("Verbindung abgebrochen (status $status)")
                        )
                    }
                    if (!servicesDiscovered.isCompleted) {
                        servicesDiscovered.completeExceptionally(
                            HistoryException("Verbindung vor Service-Discovery verloren")
                        )
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtuChanged.complete(mtu)
            } else {
                mtuChanged.complete(-1)
                Log.w(TAG, "onMtuChanged status=$status")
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

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != UUID_CCCD) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                descriptorAck.complete(Unit)
            } else {
                descriptorAck.completeExceptionally(HistoryException("CCCD-Write: $status"))
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid != UUID_WRITE) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeAck.complete(Unit)
            } else {
                writeAck.completeExceptionally(HistoryException("Write: $status"))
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

    /**
     * Hebt die ATT-MTU an. Scheitert oder antwortet das Geraet nicht, wird
     * mit der Default-MTU weitergearbeitet – nur langsamer.
     */
    @SuppressLint("MissingPermission")
    private suspend fun requestMtu(gatt: BluetoothGatt, mtu: Int) {
        mtuChanged = CompletableDeferred()
        if (!gatt.requestMtu(mtu)) {
            Log.w(TAG, "requestMtu($mtu) nicht angenommen")
            return
        }
        val negotiated = withTimeoutOrNull(MTU_ACK_TIMEOUT_MS) { mtuChanged.await() }
        Log.i(TAG, "MTU: angefragt $mtu, verhandelt ${negotiedOrFallback(negotiated)}")
    }

    private fun negotiedOrFallback(negotiated: Int?): String =
        negotiated?.toString() ?: "keine Antwort (Default 23)"

    @SuppressLint("MissingPermission")
    private suspend fun writeDescriptor(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ) {
        val ack = CompletableDeferred<Unit>()
        descriptorAck = ack
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        if (!accepted) throw HistoryException("CCCD-Write nicht angenommen")
        withTimeoutOrNull(CCCD_ACK_TIMEOUT_MS) { ack.await() }
            ?: throw HistoryException("CCCD-Write nicht quittiert")
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeChar(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        val ack = CompletableDeferred<Unit>()
        writeAck = ack
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
        if (!accepted) throw HistoryException("Write nicht angenommen")
        // Quittung abwarten; wenn keine kommt, reichen die Pausen zwischen
        // den Kommandos (200 ms / 1 s), damit nichts GATT_BUSY verliert.
        withTimeoutOrNull(WRITE_ACK_TIMEOUT_MS) { ack.await() }
    }
}
