# tools/ble – Explorations-Skripte (Windows-PC, Python 3.12)

Dienst- und Protokoll-Tests für den ThermoPro **TP357S** (`DC:90:05:CD:0B:85`).
Ergebnisse dieser Skripte sind in `../../PROTOCOL.md` dokumentiert.

Setup:

```powershell
py -3.12 -m venv .venv
.venv\Scripts\pip install -r requirements.txt
```

## scan.py

15–20 s passiv scannen und ThermoPro-Werbedaten dekodieren
(Temperatur/Feuchte/Batterie):

```powershell
.venv\Scripts\python scan.py 20
```

## scan2.py

Rohere Variante: fängt mehrere Pakete hintereinander und zeigt die
Kandidaten-Offsets nebeneinander – damit wurde die Byte-Lage in
`PROTOCOL.md` Abschnitt 1 an echten Daten verifiziert (die
"Manufacturer-ID" ändert sich mit der Temperatur, ist also Payload).

```powershell
.venv\Scripts\python scan2.py 30
```

## gatt_test.py

Zieht die Historie per GATT (0xa5-Datetime-Sync + 0xcccc-Anfrage,
Protokollfolge wie `giovannipizzi/pytp357s`). `count` = angefragte
Einträge (1-Minuten-Auflösung, max. 28800 ≈ 20 Tage):

```powershell
.venv\Scripts\python gatt_test.py 1440   # letzte 24 h
```

## connect_probe.py

Verbindungsdiagnose mit Debug-Log: Scannen, Connect, Service-Discovery –
zeigt, ob der Fehler auf Link- oder ATT-Ebene sitzt:

```powershell
.venv\Scripts\python connect_probe.py
```

## Status 2026-11-06

- **Werbedaten:** stabil, Dekodierung in `PROTOCOL.md` verifiziert.
- **GATT-Historie:** beim ersten Versuch lief der Stream (Header meldete
  28713 Einträge = volle 20-Tage-Puffer), brach aber nach ~600 Einträgen ab
  und lief danach in Timeouts. `connect_probe.py` zeigt: der **Link kommt
  zustande** (GattSession ACTIVE), die **Service-Discovery bleibt tot**
  ("device unreachable when getting services") – der Sensor antwortet nicht
  auf ATT-Anfragen und hängt wohl noch im abgebrochenen Transfer.
- Erholung: abwarten oder Batteriezieher (löscht laut pasky/tp357 die
  Historie – nicht ohne Rücksprache!).

## Befund zur Byte-Lage (wichtig für die App)

Die "Manufacturer-ID" des Werbe-Frames ist **keine Company-ID**, sondern
Payload: Byte 0 = Opcode `0xc2`, Byte 1 = Temperatur-Low-Byte. Sie ändert
sich bei jedem Temperaturwechsel (beobachtet: `mfrKey` 0xffc2 → 0x06c2
bei 25.5 → 26.2 °C). `ScanRecord.getManufacturerSpecificData()` ist
damit unbrauchbar, die App liest den rohen 0xFF-Eintrag aus dem ScanRecord
(`ThermoProParser.extractManufacturerFrame`).
