# HANDOFF – Airsensor-App (Campervan-Klima)

Stand: 2026-11-06, **v0.1 fertig**: Kotlin/Compose/Room-Projekt baut grün
(`testDebugUnitTest` + `assembleDebug`, 37 Unit-Tests), APK liegt unter
`app/build/outputs/apk/debug/app-debug.apk`. Git-Repo mit den
Explorationsskripten in `tools/ble/`. Protokollstand in `PROTOCOL.md`.
**Nächster Schritt: App aufs Handy und Feedback des Users** (siehe
„Nächste Schritte").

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
- **Der Sensor ist in BLE-Reichweite des PCs.** Scans und GATT-Tests am
  PC wurden vom User freigegeben und durchgeführt (Ergebnisse in
  `PROTOCOL.md` Abschnitt 4b). Vor weiteren BLE-Tests am PC erst fragen –
  die Windows-Seite ist als erledigt abgeschlossen, entscheidend ist das
  Verhalten am Android-Gerät.

## Umgebung (Windows 11)
- **Android Studio** liegt unter `C:\Program Files\Android\Android Studio`. Es ist ein alter Build (223.x, ca. Flamingo), der neue AGP-Versionen nicht öffnen kann. Dem User ein Update empfehlen.
- **JDK 17:** `C:\Program Files\Android\Android Studio\jbr`. `java` ist nicht im PATH und `JAVA_HOME` ist nicht gesetzt, also beim Build explizit setzen.
- **Android SDK:** `C:\Users\Matthias\AppData\Local\Android\Sdk`. Vorhanden sind die Platforms 33 und 34 sowie die Build-Tools 30.0.3, 33.0.1 und 34.0.0. `ANDROID_HOME` ist nicht gesetzt, deshalb `local.properties` mit `sdk.dir` anlegen.
- **Gradle:** Im Cache liegt nur 8.5. Den Wrapper per Download nutzen.
- **adb:** Aktuell ist kein Gerät verbunden.
- **Python:** 3.8 bis 3.12 sind installiert (`py -3.12`). Im Scratchpad der letzten Session liegen ein venv mit `bleak` und ein Scan-Skript (`scan.py`). Beides ist temporär und eventuell schon gelöscht.

## BLE-Protokoll (Quellen + am PC verifiziert, siehe PROTOCOL.md)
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

## Nächste Schritte (v0.1 → Handy-Test → Feedback)

Alles bis hierher ist erledigt (Scan/Protokoll verifiziert, Projekt,
Rechte, Physik, Empfehlung, UI, Build grün). Offen:

1. **App installieren:** Handy per USB, dann
   `adb install -r app\build\outputs\apk\debug\app-debug.apk`
   (oder APK-Datei aufs Gerät kopieren und „Unbekannte Apps zulassen").
   Verbunden: Pixel 8, `3B171FDJH005L1`.
2. **Permissions** akzeptieren: Standort (GPS für die Wetter-API),
   „Geräte in der Nähe finden" (BLE-Scan), ggf. genauere Standortangabe.
3. **Dashboard prüfen:** Innen-/Außenwerte, absolute Feuchte, Taupunkt,
   Heiz-/Lüftungsempfehlung mit Begründung.
4. **Historie nachladen** (Button im Verlauf) – **erledigt**: 7 Tage /
   10140 Einträge kamen 2026-11-06 in 4,8 s komplett und lückenlos
   (10141 Einträge in der DB). Ursache der vorherigen Abbrüche war die
   fehlende MTU-Anhebung; Details in `PROTOCOL.md` Abschnitt 4c.
   Range-Selector (24 h/7/20 Tage) steuert das Nachlauffenster.
   **v0.2 (2026-11-06):** Der Download zielt jetzt immer auf den ganzen
   Sensorspeicher (20 Tage), unabhängig vom angezeigten Zeitraum
   (`BackfillPlanner`: volles Fenster, ab jüngster Lücke oder nur Delta).
   Die DB behält die Historie 2 Jahre, sodass sie über die 20 Tage
   hinaus wächst. Holt ein kompletter Rahmen weniger Einträge als
   angefragt, merkt sich die App den „Sensorboden“ (Prefs
   `sensorHistoryFloorMs`).
   Verlauf: Zeiträume 24 h/7/30/90 Tage/1 Jahr. Die Daten werden
   per SQL in Buckets gemittelt, je nach Zoom mit 1 min bis 6 h
   Auflösung. Gesten: Tippen/Ziehen liest Werte ab, zwei Finger
   zoomen und verschieben, Doppeltipp setzt zurück. Kurven
   (Temperatur, Taupunkt, rF, AF) lassen sich einzeln schalten, dazu
   kommt eine Min/Max/Ø-Statistik des Ausschnitts.
   **Am Pixel 8 verifiziert:** 28800 Einträge (20 Tage, Sensor läuft seit
   17.10.2026) in 13,6 s komplett. Vorher scheiterte der Transfer am
   Live-Paket-Filter (PROTOCOL.md 4c). Pinch-Zoom und Doppeltipp
   hat der User selbst getestet, beides funktioniert.
5. **v0.3 (2026-11-06, Issues #1–#5 auf GitHub):**
   - **#1:** Ausreißer in der Sensor-Historie bleiben als `null`-Slot
     erhalten, damit sich ältere Zeitstempel nicht verschieben.
   - **#2:** Flamme als Heizungs-Icon.
   - **#3:** Außenwerte im Verlauf, gestrichelt und per Chip „Außen“
     schaltbar. Stündliche Open-Meteo-Werte werden für den Zeitraum der
     Sensor-Historie nachgeladen.
   - **#4:** Tab „Einstellungen“ mit Schiebereglern für alle
     `VanConfig`-Werte, inklusive Volllast-Schwelle (vorher fest 8 K),
     Live-Vorschau und „Standard wiederherstellen“.
   - **#5:** Standortverlauf (Tabelle `locations`, DB v2) bei jedem
     Wetter-Update. Die Außenhistorie nutzt je Stunde den Ort, an dem der
     Van zuletzt gesehen wurde, und überschreibt schon geladene Stunden
     nicht.
   - **Grenze #5:** Für die Zeit vor dem 06.11.2026 kennt die App nur
     den Standort vom 06.11.
   - Alles am Pixel 8 verifiziert, inklusive DB-Migration 1→2 auf dem
     bestehenden Bestand.
6. **Roadmap auf GitHub (Milestones v0.4 / v0.5 / v0.6 / Backlog,
   Epics mit Sub-Issues #6–#28).** Erledigt aus v0.4:
   - **#10 (#11–#13):** Dashboard-Warnungen für „Sensor nicht gesehen“,
     Batterie und fehlende/veraltete Außenwerte.
   - **#6 (#7, #8):** Lüftungsfenster und Kondensatgefahr als Leisten
     im Verlauf. Es gelten dieselben Kriterien wie in `recommend()`
     (`isVentilationWorthwhile` / `isCondensationRisk`).
   - **Befund 31.10.–06.11.:** Kondensatgefahr in 68 % der Zeit,
     Lüften hätte in 38 % geholfen. Die Kondensat-Marge mit dem User
     prüfen.
   - **#9:** Dashboard-Karte „Schimmelrisiko · letzte 7 Tage“: Zeit
     über der rF-Schwelle (einstellbar, Standard 70 %) und mit
     Kondensatgefahr, jeweils mit Vergleich zur Vorwoche
     (`moldSummary`).
   - **#14:** CSV-Export in den Einstellungen (Zeitraum des Verlaufs
     oder alles) über das Teilen-Menü.
     - Format: Semikolon, Dezimalkomma, UTF-8 mit BOM.
     - Inhalt: Innen-, Außen- und Standortzeilen chronologisch.
     - Technik: in 7-Tage-Abschnitten gelesen, FileProvider auf
       `cache/exports`.
   - **v0.4 ist damit komplett.**
   - **v0.5 (Epic #15) erledigt:**
     - #16: 24-h-Vorhersage als `OUTDOOR_FORECAST`, wird bei jedem
       Wetter-Update ersetzt.
     - #17: `forecastAdvice()` ergänzt die Empfehlung um eine
       „Vorausschau“: kommende oder endende Kondensatgefahr, bestes
       Lüftungsfenster, „jetzt lüften, bevor es kritisch wird“.
     - #18: Die Vorhersage erscheint gepunktet im Verlauf, mit
       Vorlauf über `ChartViewport.futureMs`.
     - Fix: Das Wetter wird jetzt unabhängig vom Sensor geladen.
   - **v0.6 (Epic #19) umgesetzt, wartet auf Daten:**
     - **#20:** Der Ist-Zustand wird erfasst: Heizung (kW), Dachlüfter
       0–100 %, Dachluke (zu mit Dauerbelüftung / angeklappt / offen) und
       Seitenfenster (zu / spaltbreit / offen). Gespeichert wird das in
       der Tabelle `van_states` (DB v3).
     - **#21:** `estimateHeatModel()` ist ein Ein-Kapazitäts-Modell mit
       Lüftungstermen, geschätzt per Ridge-Regression.
       - Datengrundlage: nur Nachtstunden, 15 min Einschwingzeit nach
         jedem Zustandswechsel.
       - Verwendet wird es ab 24 h Nachtdaten mit 6 h Heizung und
         R² ≥ 0,4.
       - Lernstand und Kennwerte stehen in den Einstellungen.
     - **#22:** Mit verwendbarem Modell kommt die Heizleistung aus
       `heatingPlan()`, im aktuell erfassten Lüftungszustand. Grundlage
       ist die neue Einstellung „Aufheizzeit bis Ziel“.
     - **Offen:** #30 (Sonneneinstrahlung, damit auch Tagesstunden
       zählen).
     - **Wichtig:** Das Modell lernt nur, wenn der User den Ist-Zustand im
       Dashboard pflegt, während der Sensor im Van ist.
7. **Später (vom User zurückgestellt):** Sensorboden-Logik nach einem
   Batteriewechsel am Gerät testen, GitHub Actions für die Unit-Tests,
   offene Protokolldetails (`PROTOCOL.md` Abschnitt 5), Performance mit
   1 Jahr Daten (erst testbar, wenn die Daten angesammelt sind).

Bekannte Einschränkungen von v0.1 (bewusst so):
- Kein automatischer Lückenschluss im Hintergrund (User-Entscheid:
  Messung nur bei offener App; Historie wird beim Öffnen per Button
  nachgeladen).
- Die Response-Prüfsumme wird nicht geprüft (Formel unbekannt, s.
  `PROTOCOL.md` Abschnitt 3b) – Maßstab sind Rahmen, Länge und
  Wertplausibilität.
- Windows brach große Transfers ab (Stack-Artefakt, `PROTOCOL.md` 4b);
  auf Android läuft alles durch, sobald `requestMtu()` + Connection-Priority
  greifen (4c). Die App behält beide Absicherungen: rettet Teil-Erträge,
  wiederholt bei leerer Antwort mit 1440 Einträgen und holt bei Lücke das
  ganze Fenster neu.
