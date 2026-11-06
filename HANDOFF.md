# HANDOFF – Airsensor-App (Campervan-Klima)

Stand: 2026-11-06. Bisher gibt es **keinen Code**. Der Ordner enthält nur diese Datei und ist kein Git-Repo.

## Ziel
Eine eigene Android-App für das Bluetooth-Thermo-Hygrometer im Campervan:
- **Sensor:** „TempPro Bluetooth Thermo-Hygrometer Innen“ (Ex-ThermoPro), Amazon-ASIN B093PT1NL1. Vermutlich ThermoPro **TP357** (noch nicht bestätigt). Die Original-App ist `com.ihunuo.ykr_hn_2005a_tlw66` und zeigt nur Temperatur, rel. Feuchte und einen Verlaufsgraphen.
- **Funktionen:**
  - Innen: Temperatur und rel. Feuchte, dazu berechnet **absolute Feuchte** (g/m³) und **Taupunkt**.
  - Außen: Temperatur und Feuchte von einer Wetter-API am GPS-Standort. Vorschlag: Open-Meteo, kostenlos und ohne Key.
  - **Heiz- und Lüftungsempfehlung**, abgestimmt auf die Ausstattung im Van:
    - Diesel-Standheizung, 1,1–2,0 kW stufenlos
    - Dachlüfter 0–100 %
    - Seitenfenster
  - **Historische Daten** als Graphen.
- **Plattform:** Android. Geplant ist Kotlin mit Jetpack Compose und Room als Datenbank. Der Tech-Stack ist noch nicht mit dem User abgestimmt, das ist nur meine Empfehlung.

## Entscheidungen des Users
- **Messwerte nur bei offener App** sammeln: kein Foreground-Service, kein WorkManager. Lücken sollen möglichst über den internen Speicher des Sensors gefüllt werden (GATT-Historie, falls das machbar ist).
- **Empfehlungen nur in der App anzeigen**, keine Push-Benachrichtigungen. Gedacht ist etwas wie „Heizung 1,4 kW, Dachlüfter 30 %, Fenster zu“, jeweils mit Begründung über absolute Feuchte und Taupunkt.
- **Der Sensor ist in BLE-Reichweite des PCs.** Ein Testscan war geplant, aber der User hat ihn abgelehnt und dann abgebrochen. Vor einem erneuten Scan also erst fragen.

## Umgebung (Windows 11)
- **Android Studio** liegt unter `C:\Program Files\Android\Android Studio`. Es ist ein alter Build (223.x, ca. Flamingo), der neue AGP-Versionen nicht öffnen kann. Dem User ein Update empfehlen.
- **JDK 17:** `C:\Program Files\Android\Android Studio\jbr`. `java` ist nicht im PATH und `JAVA_HOME` ist nicht gesetzt, also beim Build explizit setzen.
- **Android SDK:** `C:\Users\Matthias\AppData\Local\Android\Sdk`. Vorhanden sind die Platforms 33 und 34 sowie die Build-Tools 30.0.3, 33.0.1 und 34.0.0. `ANDROID_HOME` ist nicht gesetzt, deshalb `local.properties` mit `sdk.dir` anlegen.
- **Gradle:** Im Cache liegt nur 8.5. Den Wrapper per Download nutzen.
- **adb:** Aktuell ist kein Gerät verbunden.
- **Python:** 3.8 bis 3.12 sind installiert (`py -3.12`). Im Scratchpad der letzten Session liegen ein venv mit `bleak` und ein Scan-Skript (`scan.py`). Beides ist temporär und eventuell schon gelöscht.

## BLE-Protokoll (aus Quellcode recherchiert, nicht am echten Gerät getestet)
Quellen:
- [thermopro-ble parser.py](https://github.com/Bluetooth-Devices/thermopro-ble/blob/main/src/thermopro_ble/parser.py)
- [pasky/tp357](https://github.com/pasky/tp357)
- [alexpacini/tpy357](https://github.com/alexpacini/tpy357) (GPLv3)
- [giovannipizzi/pytp357s PROTOCOL.md](https://github.com/giovannipizzi/pytp357s/blob/main/PROTOCOL.md)

**Modell:** Es ist entweder TP357 oder TP357S, und die beiden brauchen **unterschiedliche Historien-Protokolle**. Das Modell lässt sich zur Laufzeit am Namen erkennen.
- Name: `"TP357 (XXXX)"` bzw. `"TP357S (XXXX)"`, wobei XXXX die letzten 2 Bytes der MAC sind.
- Pairing oder Bonding ist nicht nötig.

### Live-Werte per Advertising (passiv)
- Das Gerät hat keine echte Company-ID. Die 2 Bytes an dieser Stelle gehören zum Payload, deshalb wechselt der Key bei jeder Messung.
- Unter Android am einfachsten `scanRecord.getBytes()` selbst parsen und den AD-Typ 0xFF roh nehmen: `data`.
- Layout:
  - `[0]` Header, meist 0xC2 (wird nicht geprüft)
  - `[1..2]` Temperatur, int16 little-endian, signed, /10 °C
  - `[3]` rel. Feuchte in %
  - `[4] & 3` Batterie: 0 → 1 %, 1 → 50 %, 2 → 100 %
  - Wenn `[1..3]` = `FF FF FF`, ist die Messung ungültig.
- Testvektor: `c2 f1 00 1d 02 2c` ergibt 24,1 °C, 29 % und 100 % Batterie.

### GATT
- UUIDs:
  - Service `00010203-0405-0607-0809-0a0b0c0d1910`
  - Write `…0a0b0c0d2b11` (ohne Response)
  - Notify `…0a0b0c0d2b10` (CCCD auf `01 00` setzen)
- Live-Werte kommen auch per Notify: `c2 00 00 TL TH HH XX`. Die Temperatur ist int16 LE /10.

### Historie TP357
- Befehle:
  - `a7 00 00 00 00 7a`: Tag, 1-Minuten-Werte
  - `a6 00 00 00 00 6a`: Woche, stündlich
  - `a8 00 00 00 00 8a`: Jahr, stündlich
  - pasky nutzt stattdessen `a7 01 00 7a`.
- Antwort: 19-Byte-Notifies.
  - `[0]` Opcode, `[1..2]` Paketindex LE, `[3]` Flag
  - Danach 5 Datensätze à 3 Bytes (int16 LE Temp×10, uint8 Feuchte). `FF FF` steht für einen leeren Slot.
- Das Ende erkennt man am ersten 0xC2-Paket.
- Es gibt keine Zeitstempel. Die Werte kommen vom ältesten zum neuesten, also vom letzten Wert ausgehend rückwärts mit der Request-Zeit verankern.

### Historie TP357S
1. Zuerst die Uhrzeit synchronisieren, und zwar bei jeder Verbindung: `[A5, YY, MM, DD, hh, mm, ss, Wochentag (Mo=1), sum & 0xFF]`. Danach etwa 1 s warten.
2. Dann 3 Writes mit je etwa 200 ms Abstand:
   - `cc cc 02 01 00 00 01 04 66 66`
   - `cc cc 04 00 00 00 04 66 66`
   - `cc cc 01 09 00 00 00 YY MM DD hh mm ss NL NH CS 66 66`
   - Dabei ist N die Anzahl der Datensätze (uint16 LE) und CS die Summe der Bytes zwischen `cc cc` und CS, & 0xFF.
3. Antwort: Die Chunks werden gepuffert, beginnend bei `cc cc` und endend bei `66 66`. Eingestreute 0xC2-Pakete ignorieren.
   - Aufbau: `cc cc 01 [len 3B LE] 00 [T_lo T_hi H]… CS 66 66`
   - Reihenfolge: neueste zuerst, im 1-Minuten-Raster.
   - Maximal 28800 Datensätze (20 Tage). Die Übertragung schafft etwa 1500–2000 Datensätze pro Sekunde.

### Offen
- Welches Modell genau verbaut ist
- Das Intervall der GATT-Live-Notifies
- Die Bedeutung von Byte 0 und vom letzten Byte

## Nächste Schritte
1. Mit OK des Users einen echten Scan am PC machen. Ziel: Modell (TP357/TP357S) und Advertising-Format bestätigen.
2. `git init` und ein Android-Projekt anlegen: Kotlin, Compose, Room, compileSdk 34 (oder 35 nachladen), minSdk ≥ 26.
3. Die BLE-Berechtigungen umsetzen: `BLUETOOTH_SCAN` und `BLUETOOTH_CONNECT`, dazu Location für GPS.
4. Die Physik implementieren und mit Unit-Tests absichern:
   - Magnus-Formel für den Taupunkt
   - Absolute Feuchte: AF = 216,7 · (rF/100 · 6,112 · e^(17,62·T/(243,12+T))) / (273,15+T)
5. Die Empfehlungslogik bauen:
   - Lüften lohnt sich, wenn die absolute Feuchte draußen klar unter der absoluten Feuchte drinnen liegt.
   - Wenn der Innen-Taupunkt nahe an die Oberflächentemperatur kommt (≈ Außentemperatur an Fenster und Blech), droht Kondensat. Dann heizen und lüften kombinieren.
   - Die Heizleistung (1,1–2,0 kW) und die Lüfterstufe aus der Differenz zum Komfortbereich ableiten.
6. UI bauen: Dashboard (innen/außen/Empfehlung) und Verlaufsgraphen. Für die Graphen z. B. die Bibliothek Vico.
7. Den Debug-Build mit der JBR als `JAVA_HOME` testen.
