# Kamera Gedreht

Android-Kamera-App für Geräte mit physisch modifizierter Frontkamera. Korrigiert die Bilddrehung in Vorschau und gespeicherter Datei und bietet mehrere verdeckte Auslösemechanismen für Aufnahmen ohne sichtbare Bedienung.

Entwickelt und getestet auf einem Pixel 7a, dessen Frontkamera-Modul um 45° gedreht und so neu fixiert wurde, dass es zur Oberseite des Geräts blickt statt nach vorne.

## Features

### Kamera-Grundfunktionen
- **Konfigurierbare Bildrotation** — Haupt- und Frontkamera separat einstellbar (0°/90°/180°/270°). Live-Vorschau und gespeicherte Datei werden übereinstimmend gedreht.
- **Echte Pixel-Rotation** — Bilder werden tatsächlich gedreht abgespeichert (nicht nur EXIF-Tag), kompatibel mit jedem Bildbetrachter.
- **Foto- und Videomodus** — Umschalten per Modusleiste.
- **Pinch-to-Zoom**, **Tap-to-Focus**, **Doppeltipp = 1×**
- **Blitzsteuerung** (AUS / AUTO / AN), **Drittel-Raster** einblendbar
- **Speicherort wählbar** über Storage Access Framework

### Makro-Modi (verdeckte Automatik-Aufnahmen)
Alle Modi laufen als Foreground Service weiter, auch bei gesperrtem Bildschirm.

- **Intervall** — automatische Frontkamera-Fotos im wählbaren Abstand (5 Sek. bis 15 Min.), wahlweise begrenzt oder unbegrenzt
- **Tasten-Auslöser** — 1×/2×/3× Lautstärke-runter-Taste löst Foto aus. Funktioniert auch bei gesperrtem Bildschirm über einen eigenen Accessibility Service
- **Bewegungserkennung** — Analyse des Live-Kamerafeeds. Foto wird ausgelöst, sobald sich der Bildinhalt signifikant ändert. Empfindlichkeit Niedrig/Mittel/Hoch einstellbar

### Zusatz-Optionen
- **Burst-Modus** — pro Auslöser 3, 5 oder 10 Fotos in Folge (5 Bilder/Sek.)
- **EXIF-Stripping** — entfernt beim Speichern Standort, Geräteinfo, Zeitstempel und Aufnahme-Parameter aus dem Bild
- **Tarn-Bildschirm** — überdeckt die Kamera-Oberfläche während eines Makros mit schwarzem Display oder Notiz-Optik. Versteckte Geste (5× tippen) blendet das Overlay aus

## Voraussetzungen

- Android 10 (API 29) oder neuer
- Getestet auf Pixel 7a (Stock und GrapheneOS)

## Build

Anforderungen: Android SDK mit Build-Tools 34, Java 17, Gradle 8.2.

```bash
ANDROID_HOME=/path/to/android-sdk ./gradlew assembleDebug
```

APK landet unter `app/build/outputs/apk/debug/app-debug.apk`.

## Installation und Setup

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Damit der Tasten-Auslöser bei gesperrtem Bildschirm funktioniert, muss der Accessibility Service einmalig aktiviert werden:

```
Einstellungen → Bedienungshilfen → Installierte Apps → KameraGedreht → Einschalten
```

Bei sideloaded APK auf Android 13+ vorher unter Apps → KameraGedreht → Menü → „Eingeschränkte Einstellungen zulassen".

Alternativ direkt per ADB:

```bash
adb shell settings put secure enabled_accessibility_services \
    com.example.kameragedreht/com.example.kameragedreht.VolumeKeyAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

## Architektur

```
app/src/main/java/com/example/kameragedreht/
├── MainActivity.kt                     # Hauptoberfläche, Kamera, Tarn-Overlay
├── SettingsActivity.kt                 # Konfiguration aller Modi und Optionen
├── CameraPreferences.kt                # SharedPreferences-Wrapper
├── ImageProcessing.kt                  # EXIF-Stripping
├── GridOverlayView.kt                  # Drittel-Raster
├── VideoRecordingService.kt            # Video-Aufnahme im Hintergrund
├── PhotoMacroService.kt                # Intervall-Foto-Automatik
├── TriggerService.kt                   # Tasten-Auslöser
├── MotionTriggerService.kt             # Bewegungserkennung über ImageAnalysis
└── VolumeKeyAccessibilityService.kt    # System-Tasten-Abfang
```

## Technische Details

- **CameraX 1.3.1** — Preview, ImageCapture, VideoCapture, ImageAnalysis
- **LifecycleService** — Foreground Services besitzen die Kamera-Bindung, sodass Aufnahmen unabhängig vom Activity-Lifecycle weiterlaufen
- **Pixel-Rotation** — `Bitmap` + `Matrix.postRotate()`, anschließend EXIF-Orientierung NORMAL
- **Bewegungserkennung** — 24×24-Helligkeitsraster aus dem Y-Plane der Frames, zähl-basierter Vergleich aufeinanderfolgender Frames
- **Tasten-Erkennung auf Lock Screen** — eigener AccessibilityService mit `FLAG_REQUEST_FILTER_KEY_EVENTS`, fängt `KEYCODE_VOLUME_DOWN` direkt im Input-Dispatcher ab und konsumiert das Event (Lautstärke ändert sich nicht)

## Berechtigungen

| Berechtigung | Zweck |
|---|---|
| `CAMERA` | Kamerazugriff |
| `RECORD_AUDIO` | Ton bei Videoaufnahme (optional) |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Hintergrundaufnahme |
| `WAKE_LOCK` | CPU wachhalten für Tasten- und Bewegungsereignisse |
| `BIND_ACCESSIBILITY_SERVICE` | Lautstärketasten bei gesperrtem Bildschirm abfangen |

## Lizenz

MIT — siehe [LICENSE](LICENSE).
