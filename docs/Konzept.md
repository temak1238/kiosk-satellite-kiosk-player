# Konzept: Video Player für Kiosk Satellite

Stand: 2026-12-31, Stufe 0: Test-Plugin 0.0.1 gebaut, Test am Gerät steht aus.

## Ziel

Filme und Serien direkt am Kiosk aussuchen und abspielen. Plex ist die erste Quelle, weitere folgen über dieselbe Schnittstelle.

## Entscheidungen

| Thema | Entscheidung |
|---|---|
| Umfang | Nur Filme, Serien und Videos. Keine Musik (läuft über Music Assistant) |
| Quellen | Plex, dann Jellyfin, dann YouTube |
| Hauptgeräte | Lenovo Smart Display 8/10 (in Planung), dazu Android-Tablets |
| Lenovo Smart Clock | Wünschenswert, kein Muss |
| Repo | Öffentlich, Apache-2.0, damit die Installation über die Plugin-Verwaltung geht |
| Sprache | Oberfläche Englisch und Deutsch, README Englisch |

## Rahmen durch Kiosk Satellite

- Plugin in Java, eigene Vollbildansichten über `view`, erreichbar per `ks://view/<Plugin>/<Ansicht>`.
- Paket, entpackter Inhalt und DEX jeweils höchstens 4 MB. Media3 muss daher verkleinert und in eigene Paketnamen verschoben werden.
- Mindestversion: 2026.12.29 (Plugin-Ansichten).
- Anwendungscode von Kiosk Satellite darf nicht übernommen werden, nur das SDK (Apache-2.0).

## Geräte

| Gerät | Annahme | Folge |
|---|---|---|
| Lenovo Smart Display 8/10 | LineageOS 18.1 (Android 11), laut Image-Projekt Hardware-Dekodierung bis 1080p | Grenze 1080p, wenig Speicher: kein großer Zwischenspeicher |
| Android-Tablets | je nach Modell, auch hochkant | Raster passt sich der Breite an |
| Lenovo Smart Clock | sehr kleines Bild, schwacher Prozessor | Eigene kompakte Ansicht, niedrige Auflösung, erst nach Messung |

Was ein Gerät dekodieren kann, wird zur Laufzeit abgefragt und nicht je Modell hinterlegt.

## Aufbau

```
Oberfläche (Start, Bibliothek, Details, Suche, Player)
        |
Gemeinsames Modell (Titel, Staffel, Folge, Fortschritt, Tonspur, Untertitel)
        |
Quelle (Schnittstelle)
  |- Plex      -> ExoPlayer
  |- Jellyfin  -> ExoPlayer
  `- YouTube   -> eingebetteter YouTube-Player (WebView)
```

Eine Quelle meldet, was sie kann (Bibliothek, Suche, Weiterschauen, Fortschritt), und liefert zum Abspielen entweder eine Stream-Adresse oder eine einbettbare Seite. Diese Trennung ist von Anfang an nötig, weil YouTube nicht über ExoPlayer läuft.

### Plex

- Anmeldung per Code über plex.tv, Token bleibt auf dem Gerät und erscheint nie im Protokoll.
- Reihenfolge: Original direkt abspielen, sonst Umwandlung durch den Server (HLS, passende Auflösung).
- Fortschritt und „gesehen“ gehen zurück an den Server.

### Jellyfin

- Offene, dokumentierte Schnittstelle, gleiches Abspielen wie bei Plex.
- Anmeldung per Quick Connect oder API-Schlüssel, bei der Umsetzung prüfen.

### YouTube

- Nur über den offiziellen eingebetteten Player. Werbung und Bedienung bleiben, wie YouTube sie vorgibt.
- Kein Auslesen der Videoadressen: verstößt gegen die Nutzungsbedingungen, bricht häufig und würde die Aufnahme bei den Community-Plugins gefährden.
- Manche Videos erlauben kein Einbetten und laufen dann nicht.
- Der Player verlangt eine Referer-Kennung, sonst kommt Fehler 153.
- Suche braucht einen eigenen API-Schlüssel des Benutzers. Einfacher Einstieg: Links aus Home Assistant und feste Wiedergabelisten.
- Nutzungsbedingungen vor der Umsetzung im Original prüfen.

## Risiken

| Risiko | Umgang |
|---|---|
| Plex-Umwandlung lehnt fremde Player ab | Zuerst testen (Stufe 0) |
| Wakeword reagiert schlecht bei laufendem Film, weil die Echounterdrückung den Ton nicht kennt | Am Gerät messen, notfalls bei erkanntem Wakeword leiser stellen |
| Bildschirmschoner startet während des Films | Ereignis `screensaver.state` nutzen, in Stufe 0 prüfen |
| Paketgröße | Größe bei jedem Build prüfen, Abbruch über 4 MB |
| Ton AC3/DTS fehlt auf dem Gerät | Server wandelt nur den Ton um |

## Stufen

0. **Machbarkeit:** Ein Plex-Film direkt und umgewandelt, Paketgröße, Bildschirmschoner, Wakeword. Test auf einem vorhandenen Tablet.
1. **0.1 Plex:** Anmeldung, Weiterschauen, Bibliotheken, Details, Suche, Player, Fortschritt.
2. **0.2 Steuerung:** Befehle und Status für Home Assistant, nächste Folge automatisch.
3. **0.3 Jellyfin.**
4. **0.4 YouTube.**
5. **Danach:** Aufnahme bei den Community-Plugins, Smart Clock.

## Stufe 0: Testablauf

Das Test-Plugin hat die eigene ID `video-player-test`, damit die endgültige ID frei bleibt. Es ändert den Fortschritt in Plex nicht.

1. Anmelden, Film auswählen, **Original direkt** abspielen: Bild, Ton, Vor- und Zurückspringen.
2. Denselben Film **umgewandelt** abspielen (720p). Das Plugin probiert drei Arten der Anfrage und notiert, welche klappt.
3. Länger laufen lassen als die Wartezeit des Bildschirmschoners. Danach mit ausgeschalteter Einstellung „Hold off the screensaver“ wiederholen.
4. Bei laufendem Ton das Wakeword sagen, leise und normal laut.
5. Reiter **Bericht** als Screenshot sichern: Startzeit, Decoder, ausgelassene Bilder, Aussetzer, Fehler.

Erstes Ergebnis: Media3 1.5.1 mit HLS braucht verkleinert rund 0,5 MB im Paket (erlaubt sind 4 MB). R8 benennt die Klassen dabei in eigene Paketnamen um, ein eigenes Werkzeug dafür ist nicht nötig.

## Offen

- Endgültiger Name und Plugin-ID vor der ersten Veröffentlichung (danach nicht mehr änderbar, ohne dass Benutzer neu installieren).
- Test auf den Lenovo-Displays, sobald sie da sind.
