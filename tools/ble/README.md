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

Stand 2026-11-06: Werbedaten funktionieren stabil, GATT-Connect nach
einem abgebrochenen Groß-Transfer (28800) schlug mehrfach Timeout –
Verbindung zuletzt instabil, Retry-Logik im Skript.
