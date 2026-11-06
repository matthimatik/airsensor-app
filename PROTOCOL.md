# BLE-Protokoll TP357 / TP357S

Quellen:

- Live-Parsing: `Bluetooth-Devices/thermopro-ble` → `src/thermopro_ble/parser.py`
  (selbst aus `Ernst79/bleparser`, `package/bleparser/thermopro.py`)
- GATT: `pasky/tp357` → `tp357tool.py`
- GATT (S-Variante): `giovannipizzi/pytp357s` → `PROTOCOL.md`
- **Echter Scan am 2026-11-06 verifiziert** (siehe „Echte Messdaten")

## Status

- **Unser Gerät: `TP357S (0B85)`, MAC `DC:90:05:CD:0B:85`** → S-Variante,
  also GATT-Historie = 0xa5-Handshake + 0xcccc-Rahmen (Abschnitt 3b).
- Abschnitt 1 (Advertising) ist an echten Paketen verifiziert.
- Abschnitt 3b am **echten GATT-Transfer** verifiziert (2026-11-06):
  Sync, die 3 Kommandos, Header, Längenangabe und Framing stimmen –
  60/120/240 Einträge komplett dekodiert. Ergebnisse und Windows-Befund:
  Abschnitt 4b.

## 1. Live-Werte per Advertising (passiv, kein Pairing) — VERIFIZIERT

Gerätename muss mit `TP35`, `TP39`, `TP59`, `TP96` oder `TP97` beginnen,
z. B. `TP357 (XXXX)` oder `TP357S (XXXX)`.

Der komplette Herstellerdaten-Frame (AD-Type 0xFF) ist der Payload — es
gibt **keine echte Company-ID**: das erste Byte ist der Live-Opcode `0xc2`,
und Byte 1 (das zur Company-ID "gehört") ist das niederwertige
Temperaturbyte. Deshalb in Android: `ScanRecord.getManufacturerSpecificData()`
reicht **nicht** (Key = interpretierte Company-ID, die bei jedem Temperatur-
wechsel anders ist) — es muss der **rohe** Manufacturer-Part aus dem
ScanRecord gelesen werden, sofern verfügbar; sonst rekonstruieren wie
thermopro-ble: `key.toBytes(LE) + payload`.

| Offset | Inhalt | Verify |
|--------|--------|--------|
| 0 | `0xc2` Live-Opcode | ✓ (2/2 Pakete) |
| 1–2 | Temperatur, **int16 little-endian, signed**, ÷10 → °C | ✓ (255→25.5, 262→26.2) |
| 3 | rel. Feuchte, uint8, % | ✓ (49, 48) |
| 4 | untere 2 Bits (`& 3`) = Batterie: `0`→1 %, `1`→50 %, `2`→100 % | ✓ (0x22→2→100 %) |
| 5–6 | unbekannt, in beiden Paketen konstant `0b 01` | offen |
| ≥6 | mindestens 6 Bytes nötig (`data_length >= 6`) | |

Filter: Bytes 1–3 == `FF FF FF` verwerfen (ungültiger Messwert).

Der Rahmen gilt für `TP357S`, `TP397`, `TP393` und `TP59` (laut
thermopro-ble identisch).

## 2. GATT-Verbindung

Service:  `00010203-0405-0607-0809-0a0b0c0d1910`
Write:    `00010203-0405-0607-0809-0a0b0c0d2b11`
Notify:   `00010203-0405-0607-0809-0a0b0c0d2b10`

Live-Lesen am Notify-Charakteristikum (opcode `0xc2`):

```
c2 00 00 TL TH HH XX
```

TL TH = int16 LE ÷10 °C, HH = Feuchte %, XX = unbekannt (vermutlich
Batterie, Formel unbewiesen).

## 3a. Historie: originale TP357-Variante

Write-Charakteristikum bekommt `a7 01 00 7a` (Tag), `a6 01 00 6a`
(Woche), `a8 01 00 8a` (Jahr). Antworten kommen als Notification-Pakete:

- Byte 0 = Opcode (`a6`/`a7`/`a8`), Bytes 1–2 = Zeitstempel (uint16 LE),
  Byte 3 = Flag
- danach 5 Einträge à 3 Bytes: int16 LE ÷10 °C + uint8 Feuchte;
  `FF FF` = kein Wert → NaN
- Ende: Paket mit anderem Opcode

## 3b. Historie: TP357S-Variante (andere Protokollfamilie!)

Erkennung am Namen: `TP357S` im Advertised Name. `0xa6/0xa7/0xa8`
liefern hier **nur einen Live-Echo**, keine Historie.

Reihenfolge pro Verbindung:

1. CCCD `01 00` schreiben (bleak `start_notify`)
2. **Datetime-Sync (Pflicht-Handshake)**, sonst keine History-Antwort:

   ```
   a5 YY MM DD HH MM SS DOW CS
   ```

   YY = Jahr − 2000, DOW 1=Sonntag…7=Samstag, CS = `sum(vorheriger Bytes) & 0xFF`.
   Antwort: `0xc2`-Livepaket, dann `a5 01 13 5a`.
3. Drei Writes, ~200 ms Abstand:

   ```
   cc cc 02 01 00 00 01 04 66 66          # Session-Init
   cc cc 04 00 00 00 00 04 66 66          # Offset (vom Firmware ignoriert)
   cc cc 01 09 00 00 00 YY MM DD HH MM SS NL NH CS 66 66   # Datenanfrage
   ```

   NL NH = Anzahl Einträge, **uint16 little-endian** (max 65535).
   CS = `sum(Bytes ab 0x01 bis vor CS) & 0xFF`.

Antwort-Strom (viele Chunks à ~50 Bytes, zwischen ~1500–2000 Einträgen/s):

```
cc cc 01 [N2 N1 N0] 00 [RRR][RRR]... [CS] 66 66
```

- `N2 N1 N0` = 3 Byte LE = `(records * 3) + 1`
- Eintrag: int16 LE ÷10 °C + uint8 Feuchte
- Reihenfolge: **neuester zuerst**, Intervall 1 Minute
- CS = unbekannte Prüfsumme; ihre Formel ist nie bestätigt worden, auch
  `pytp357s` prüft sie nicht (`decode_history_response` ignoriert sie).
  Die App prüft deshalb stattdessen Rahmen, Längenangabe und
  Wertplausibilität (−40…85 °C, 0…100 %)
- Chunks zwischen `cc cc` und `66 66` einfach konkatenieren;
  `0xc2`-Pakete (7 Bytes) können dazwischen eingeschoben werden

Grenzen: Firmware ignoriert Anfragen > 28800 Einträge (= 20 Tage). Ein
Batteriewechsel löscht die Historie vermutlich. Der Sync muss **jede
neue Verbindung** wiederholt werden.

## 4. Echte Messdaten (Scan 2026-11-06, Windows/Bleak)

```
c2 ff 00 31 22 0b 01   ->  T=25.5 °C  rH=49 %  Batt=100 %  (mfrKey=0xffc2)
c2 06 01 30 22 0b 01   ->  T=26.2 °C  rH=48 %  Batt=100 %  (mfrKey=0x06c2)
```

Die "Company-ID" ändert sich mit der Temperatur (Byte 1 = Temp-Low-Byte),
was beweist, dass der ganze Frame ab Byte 0 Payload ist.

## 4b. GATT-Transfertest (2026-11-06, Windows/Bleak)

Durchgeführt mit `tools/ble/gatt_stage.py` und `gatt_bisect.py`
(eine Verbindung, Stufen aufsteigend, Chunk-Timing mitprotokolliert):

| angefordert | Ergebnis |
|---|---|
| 60, 120, 240 Einträge | komplett (190/370/730 B, 2–5 Chunks, Lücken 26–105 ms) |
| 480 | nach 3 Chunks (457 B) Stille, Link tot |
| 1440 | nach ~2 KB Stille, Link tot |
| 28800 | nach ~38 Chunks Stille, Link tot |

- Header und Framing stimmen: deklarierte Länge = Einträge × 3 + 1,
  erste Werte plausibel (z. B. 18,3 °C / 58 %), Reihenfolge neueste zuerst.
- Das Abbrechen ist **nicht** rein größenabhängig (730 B gingen,
  457 B nicht). Nach der Stille meldet sich der Sensor nicht mehr, und die
  Windows-ATT-Ebene hängt dann bis zum Bluetooth-Neustart – Verdacht:
  Funkverbindung/Stack unter Dauerlast, nicht Firmware-Limit.
- `pytp357s` fährt volle Transfers auf Linux/BlueZ durch und kennt in
  seinen Troubleshooting-Notizen dasselbe Symptom (nach abgebrochenen
  Transfers hängt der Stack; `systemctl restart bluetooth` hilft).
- **Windows-Befund ist ein Stack-Artefakt, kein Sensor-Limit.** Am
  Android-Gerät (Pixel 8) lief der 7-Tage-Transfer ohne Abbruch, sobald
  die MTU stimmte (Abschnitt 4c).

## 4c. Android-Transfertest (2026-11-06, Pixel 8)

| Lauf | MTU | Ergebnis |
|---|---|---|
| ohne `requestMtu` | 23 (Default) | 1500 angefordert → nach **214 B / 69 Einträgen** Stille, 15-s-Idle-Timeout |
| mit `requestMtu(247)` + `requestConnectionPriority(HIGH)` | **512 verhandelt** | 10140 angefordert → **30430 B in 4797 ms, komplett**, 10141 Einträge lückenlos über 7 Tage |

- Ursache des Windows-Abbruchs war damit höchstwahrscheinlich dasselbe
  Phänomen in anderer Form: **Drain-Rate < Sensor-Datenrate**.
  Der Sensor pumpt ~4,5–6 kB/s (Abschnitt 3). Mit MTU 23 bleiben 20 B
  pro Notification, zusammen mit `interval=12, latency=10` (~165 ms/Event)
  sind das ~121 B/s – der Sensor-Puffer läuft über, der Strom stirbt.
  Windows hatte per Stack eine größere MTU, scheiterte aber trotzdem
  unter Dauerlast.
- Deshalb in der App zwingend: `requestMtu()` **vor** der Service-Discovery
  plus `requestConnectionPriority(CONNECTION_PRIORITY_HIGH)`.
  Ohne beide bricht der Stream auch auf Android nach wenigen hundert
  Bytes ab. Die App fordert 247 an (verhandelt wurden 512) und loggt
  Ergebnis sowie Stream-Statistik unter Tag `HistoryClient`.
- **28800 Einträge (voller Speicher) gehen ebenfalls durch:** 86410 B in
  13,6 s, erstes Byte ~0,6 s nach der Anfrage. Der erste Versuch scheiterte
  mit „deklariert 86401, erhalten 86251“: Es fehlte genau ein 150-B-Chunk.
  Ursache war der Filter für eingestreute Live-Pakete: Er verwarf jeden
  Chunk mit erstem Byte `0xc2`, aber `0xc2` ist auch das Temperatur-Low-Byte
  von 19,4 °C. Live-Pakete werden jetzt nur bei **Opcode `0xc2` und genau
  7 Bytes Länge** verworfen.
- **Kein Paging:** Das Gerät liefert immer die *N neuesten* Einträge
  (Abschnitt 3). Eine Teilstand-Lücke heilt deshalb nie von selbst –
  die App prüft, ob die Kette unten bis zum Ziel reicht, und holt bei
  Bedarf das ganze Fenster neu.

## 5. Offen / zu verifizieren am echten Gerät

- Byte 5–6 (`0b 01`) der Advertising-Daten: Funktion unbekannt
- Historie nach Batteriewechsel evtl. leer (laut pasky löscht ein
  Batteriewechsel den Puffer)
- ~~Am Android-Gerät: läuft der volle 28800-Einträge-Download?~~ Ja (4c).
  7 Tage/10140 liefen in 4,8 s komplett (Abschnitt 4c); die App begrenzt
  auf `MAX_RECORDS = 28800`.
- Batterie-Formel der GATT-Benachrichtigung `0xc2 ... XX` (Byte 6) unbekannt
