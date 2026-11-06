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

## gatt_debug.py

Wie `gatt_test.py`, aber mit Chunk-Logging (Größe, Zeitstempel, Lücken)
und Stille-Erkennung: `python gatt_debug.py [count] [idle_s]`. Damit wurde
sichtbar, dass der Strom nach einer Weile einfach stehen bleibt.

## gatt_stage.py

Gestaffelter Test in **einer** Verbindung: 120 → 1440 → 28800 Einträge,
mit Chunk-Timing und sauberem Disconnect. Liefert pro Stufe
`OK`/`BRUCH` inkl. empfangener Bytes und maximaler Lücke.

```powershell
.venv\Scripts\python gatt_stage.py 28800
```

## gatt_bisect.py

Findet die größte zuverlässige Anfrage in einer Sitzung: Stufen
60 → 120 → 240 → … → 28800 aufsteigend, bricht nach der ersten misslungenen
Stufe ab. Loggt pro Chunk Größe, Zeitpunkt und Lücken – damit wurde
herausgefunden, dass das Abbrechen **nicht** rein größenabhängig ist
(730 B liefen, 457 B brachen ab), siehe `../../PROTOCOL.md` Abschnitt 4b.

```powershell
.venv\Scripts\python gatt_bisect.py
```

## probe_now.py

Schneller Zustandscheck: Ist die Werbung sichtbar, geht eine Verbindung?
Beantwortet, ob eine manuelle Windows-Verbindung im Weg ist bzw. ob die
ATT-Ebene nach einem abgebrochenen Transfer hängt (Werbung da,
Connect-Timeout).

```powershell
.venv\Scripts\python probe_now.py
```

## connect_probe.py

Verbindungsdiagnose mit Debug-Log: Scannen, Connect, Service-Discovery –
zeigt, ob der Fehler auf Link- oder ATT-Ebene sitzt:

```powershell
.venv\Scripts\python connect_probe.py
```

## Status 2026-11-06

- **Werbedaten:** stabil, Dekodierung in `PROTOCOL.md` verifiziert.
- **GATT-Historie:** Protokoll vollständig verifiziert – Sync, die 3
  Kommandos, Header und Framing stimmen. 60/120/240 Einträge liefen
  komplett durch (auch in `gatt_bisect.py` reproduzierbar); ab 480
  brach der Strom beliebig ab (nicht größenabhängig), Link tot,
  Windows-ATT-Ebene hing danach bis zum Bluetooth-Neustart.
  Details: `../../PROTOCOL.md` Abschnitt 4b.
- Mehrere **Bluetooth-Neustarts** des Users waren nötig, weil nach jedem
  Abbruch nur die ATT-Ebene hing (die Registrierung „TP357S (0B85)" als
  BTHLE-Gerät ist unschädlich, es entsteht kein Pairing).
- **Konsequenz für die App:** kein Windows-Test mehr nötig; die App
  rettet Teil-Erträge (Salvage) und macht bei leerer Antwort einen
  zweiten, kleineren Anlauf. Das Verhalten am Android-Gerät sammelt
  Feedback über den Nutzer.

## Befund zur Byte-Lage (wichtig für die App)

Die "Manufacturer-ID" des Werbe-Frames ist **keine Company-ID**, sondern
Payload: Byte 0 = Opcode `0xc2`, Byte 1 = Temperatur-Low-Byte. Sie ändert
sich bei jedem Temperaturwechsel (beobachtet: `mfrKey` 0xffc2 → 0x06c2
bei 25.5 → 26.2 °C). `ScanRecord.getManufacturerSpecificData()` ist
damit unbrauchbar, die App liest den rohen 0xFF-Eintrag aus dem ScanRecord
(`ThermoProParser.extractManufacturerFrame`).
