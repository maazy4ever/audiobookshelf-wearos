# ShelfWatch

Wear-OS-App (Kotlin, Compose) zum Hören von Hörbüchern eines Audiobookshelf-Servers, auch offline.
Dazu eine Windows-Companion-App (C#, WPF), die die Uhr im WLAN einrichtet und Dateien überträgt.

## Projektkarte
- `app/src/main/java/dev/shelfwatch/`
  - `Graph.kt`, `ShelfWatchApp.kt`: Service-Locator und App-Start
  - `data/`: Server-API, Login/Token, Einstellungen, Hörfortschritt, Synchronisierung
  - `download/`: Download-Dienst und Ablage der Bücher
  - `playback/`: Wiedergabedienst (Media3), Player-Anbindung, eigene Audiodateien
  - `companion/`: HTTP-Schnittstelle der Uhr für die Windows-App
  - `net/`: gemeinsame WLAN-Anforderung
  - `surface/`: Kachel und Komplikation
  - `ui/`: Oberfläche (Compose), ein Ordner je Bereich mit eigenem ViewModel, Gemeinsames in `common/`
- `app/src/main/res/`: Texte (`values/` Englisch, `values-de/` Deutsch), Symbole
- `app/src/test/`: Unit-Tests (JUnit 4, Robolectric auf SDK 34, MockWebServer)
- `gradle/libs.versions.toml`: alle Bibliotheks- und Plugin-Versionen
- `companion-windows/ShelfWatchCompanion/`: Windows-App
- `companion-windows/ShelfWatchCompanion.Tests/`: Tests der Windows-App
- `.github/workflows/build.yml`: CI für beide Teile

## Befehle (JDK 17)
- Tests: `./gradlew testDebugUnitTest`
- Einzelne Tests: `./gradlew testDebugUnitTest --tests "dev.shelfwatch.data.*"`
- Lint: `./gradlew lintDebug`
- Debug-APK: `./gradlew assembleDebug`
- Release-Build prüfen (R8): `./gradlew assembleRelease -PdebugSigned`
- Windows-App bauen: `dotnet build companion-windows/ShelfWatchCompanion`
- Windows-App testen: `dotnet test companion-windows/ShelfWatchCompanion.Tests`

## Regeln
- Neue Texte immer in `values/strings.xml` und `values-de/strings.xml` eintragen.
- Diese Daten und Schnittstellen müssen kompatibel bleiben:
  - Schlüssel der SharedPreferences (`settings`, `progress`)
  - `downloads/<id>/meta.json` und `local-audio/`
  - Companion-API zwischen Uhr und Windows-App
- Auf die echte Uhr nur debug-signierte Builds, per `adb install -r`. Nie deinstallieren,
  sonst gehen Downloads und Hörfortschritt verloren.
- `keystore.properties` und Schlüssel nie einchecken oder ausgeben.
- Versionen nur im Version Catalog ändern, keine alpha/beta/rc.
- `minSdk` 30 und `targetSdk` 35; `compileSdk` richtet sich nach den Bibliotheken.
- Kommentare auf Deutsch, wie im Bestand.
