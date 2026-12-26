# ShelfWatch 2.0.0

## Neu

- Uhr: neue Oberfläche mit Wear Material 3
- Sleep-Timer (15/30/45/60 min oder Kapitelende), blendet zum Schluss aus
- Kapitelliste und Restzeit des Kapitels
- Suche in der Bibliothek per Sprache oder Tastatur, weitere Bücher laden beim Scrollen nach
- Kachel und Komplikation für das zuletzt gehörte Buch; Tippen spielt weiter
- Startseite erscheint sofort und ist auch offline nutzbar
- Kopfhörertasten Weiter/Zurück springen; Abspielen setzt das letzte Buch auch nach beendeter App fort
- Downloads setzen nach einem Netzausfall an derselben Stelle fort. Nach 30 min ohne Fortschritt pausieren sie und laufen beim Öffnen der App oder im WLAN weiter
- Unvollständige Downloads sind sichtbar, fortsetzbar und löschbar; klare Meldung bei vollem Speicher
- Hörfortschritt ist an das Konto gebunden
- Eigene Dateien lassen sich auf der Uhr löschen
- Windows-App neu aufgebaut: Upload mit Fortschritt und Abbrechen, Drag & Drop, Auswahl bei mehreren Uhren

## Behoben

- Hörfortschritt ging beim Buchwechsel, bei falsch gehender Uhr oder beim Kontowechsel verloren oder überschrieb einen neueren Stand vom Handy
- Gelöschte Bücher blieben für immer „ausstehend“
- PC-Verbindung und WLAN blieben nach einem gescheiterten Download an
- Voller Speicher führte zu 30 Minuten Wiederholungen
- Die Uhrzeit im Always-on-Modus blieb bei Pause stehen
- Das Abbrechen eines wartenden Downloads wirkte erst nach Minuten

## Wichtig

- **Windows-App 1.1.0** speicherte ABS-Passwort und Uhr-Code zusätzlich im Klartext in `%APPDATA%\ShelfWatchCompanion\settings.json`. 2.0.0 behebt das und bereinigt die Datei beim ersten Start. Wer Sicherungen dieser Datei hat oder sie weitergegeben hat, sollte das Passwort ändern.
- **Zurück auf 1.1.0 geht nicht ohne Verlust:** Die alte Version kann den neu gespeicherten Hörfortschritt nicht lesen (auf dem Server bleibt er).
- Uhr- und Windows-App in den Versionen 1.1.0 und 2.0.0 arbeiten in beiden Richtungen zusammen. Empfohlen ist, beide zu aktualisieren.

## Hinweise

- Update auf der Uhr mit `adb install -r ShelfWatch-2.0.0.apk`. Die App nicht vorher deinstallieren, sonst gehen Downloads und Hörfortschritt verloren.
