# Airsensor – Klima-App für den Campervan

Android-App für das Bluetooth-Thermo-Hygrometer **ThermoPro TP357S** im
Campervan. Sie zeigt Temperatur und Feuchte innen und außen, warnt vor
Kondensat und Schimmelrisiko und empfiehlt, wie Standheizung, Dachlüfter
und Seitenfenster eingestellt werden sollten. Die Heizempfehlung stützt
sich dabei auf ein Wärmemodell, das die App aus den eigenen Daten lernt.

## Funktionen

**Dashboard**
- Innenwerte live per Bluetooth: Temperatur, rel. Feuchte, absolute
  Feuchte, Taupunkt, Batterie.
- Außenwerte von [Open-Meteo](https://open-meteo.com) am GPS-Standort,
  ohne API-Key.
- **Empfehlung:** Heizleistung, Dachlüfter-Stufe und Seitenfenster, jeweils
  mit Begründung.
- **Vorausschau aus der 24-h-Vorhersage:** wann Kondensatgefahr droht,
  wann das beste Lüftungsfenster ist, ob man jetzt noch lüften sollte.
- **Ist-Zustand im Van:** Heizung, Dachlüfter mit Dachluke und
  Seitenfenster per Fingertipp erfassen oder die Empfehlung übernehmen.
- **Warnungen:** Sensor nicht gesehen, Batterie schwach, Außenwerte fehlen
  oder sind veraltet.
- **Schimmelrisiko** der letzten 7 Tage im Vergleich zur Vorwoche.

**Verlauf**
- **Historie vom Sensor:** bis zu 20 Tage im 1-Minuten-Raster, danach
  laufend ergänzt; die App speichert bis zu 2 Jahre.
- **Interaktiver Graph:** Zeiträume von 24 h bis 1 Jahr. Tippen oder
  Ziehen zeigt die Werte an, zwei Finger zoomen und verschieben, ein
  Doppeltipp setzt die Ansicht zurück.
- **Kurven:** Temperatur, Taupunkt, rel. und abs. Feuchte, außen
  gestrichelt, Vorhersage gepunktet.
- **Leisten am Graphen:** wann Lüften geholfen hätte, wann Kondensat
  drohte und wie Heizung, Lüfter, Luke und Fenster standen.
- **Standort:** Außenwerte der Vergangenheit kommen vom Ort, an dem der
  Van damals stand. Dafür merkt sich die App den Standort.

**Einstellungen**
- **Schwellwerte der Empfehlung:** Zieltemperatur, Heizleistung,
  Lüftungsgrenzen, Kondensat-Marge, Schimmel-Schwelle, Aufheizzeit.
- **Lernstand des Wärmemodells** und seine Kennwerte: Zeitkonstante,
  Wärmeverlust, Effekt der Lüftungszustände.
- **CSV-Export** für Excel (Semikolon, Dezimalkomma) über das
  Teilen-Menü.

## Hardware und Voraussetzungen

- **Sensor:** ThermoPro TP357S, als „TempPro Bluetooth Thermo-Hygrometer“
  verkauft.
  - Die App erkennt den Sensor am Namen `TP357S (XXXX)`.
  - Pairing ist nicht nötig.
- **Handy:** Android 8.0 oder neuer (minSdk 26) mit Bluetooth LE.
  Getestet auf einem Pixel 8.
- **Berechtigungen:**
  - „Geräte in der Nähe“ für den BLE-Scan und die Verbindung
  - Standort für Wetter und Standortverlauf
- Die App misst nur, solange sie geöffnet ist (es gibt keinen
  Hintergrunddienst). Was dazwischen fehlt, lädt sie beim nächsten Öffnen
  aus dem Speicher des Sensors nach.

## Bauen und installieren

Benötigt werden JDK 17 und das Android SDK 34. Die JBR von Android Studio
genügt als JDK.

```bash
# local.properties mit sdk.dir anlegen, falls ANDROID_HOME nicht gesetzt ist
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Unter Windows ohne `java` im PATH:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
```

Tests (reine JVM-Unit-Tests, kein Gerät nötig):

```bash
./gradlew testDebugUnitTest
```

## Aufbau

Kotlin, Jetpack Compose (Material 3), Room, Coroutines/Flow. Es gibt kein
DI-Framework: Ein `AndroidViewModel` hält den Zustand.

| Paket | Inhalt |
|---|---|
| `ble/` | BLE-Scan und Live-Werte aus dem Advertising (`SensorScanner`, `ThermoProParser`), GATT-Historie-Download (`HistoryClient`) |
| `data/` | Room-Datenbank: Messwerte, Standorte, Ist-Zustände. Nachladeplanung (`BackfillPlanner`), CSV-Export, Einstellungen |
| `physics/` | Psychrometrie (Taupunkt, absolute Feuchte), Empfehlung, Vorausschau, Lüftungs- und Kondensatbewertung, Schimmelrisiko, Wärmemodell |
| `weather/` | Open-Meteo: aktuelle Werte, Historie je Standortabschnitt, 24-h-Vorhersage |
| `location/` | aktueller GPS-Standort |
| `ui/` | Dashboard, Verlauf mit eigenem Canvas-Graphen (`ChartMath` als testbare Logik), Einstellungen, Ist-Zustand |

Die Fachlogik liegt als reine Funktionen in `physics/`, `data/` und
`ui/ChartMath.kt`. So ist sie ohne Android-Laufzeit testbar.

## Daten und Datenschutz

- **Ablage:** Alle Messwerte, Standorte und Einstellungen liegen nur
  lokal auf dem Handy, in einer Room-DB und den SharedPreferences.
- **Netzwerk:** Die App schickt nur den Standort an Open-Meteo, um
  Wetterdaten abzufragen. Ein Konto ist nicht nötig.
- **Export:** Der CSV-Export enthält auch die Standortverläufe. Beim
  Teilen bitte darauf achten.

## Weitere Dokumentation

- **[PROTOCOL.md](PROTOCOL.md):** das entschlüsselte BLE-Protokoll des
  TP357/TP357S (Advertising, GATT, Historie) mit den Befunden aus den
  Gerätetests.
- **[HANDOFF.md](HANDOFF.md):** Projektstand, Entscheidungen und
  Umgebung, als Übergabe zwischen Arbeitssitzungen.
- **[tools/ble/](tools/ble/README.md):** Python-Skripte (`bleak`), mit
  denen das Protokoll am PC untersucht wurde.
- **Roadmap:** die Milestones und Issues im GitHub-Repository.

## Danksagung

Das Protokollwissen stammt aus diesen Projekten und wurde an echten
Geräten nachgeprüft:

- [Bluetooth-Devices/thermopro-ble](https://github.com/Bluetooth-Devices/thermopro-ble)
- [pasky/tp357](https://github.com/pasky/tp357)
- [giovannipizzi/pytp357s](https://github.com/giovannipizzi/pytp357s)
- [alexpacini/tpy357](https://github.com/alexpacini/tpy357)

Wetterdaten liefert [Open-Meteo](https://open-meteo.com) (CC BY 4.0).
