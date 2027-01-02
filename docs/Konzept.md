# Konzept: Kiosk Player für Kiosk Satellite

Stand: 2026-12-31, Stufe 0 bestanden, 0.1.0 läuft am Tablet (Mediathek, Vollbild, DTS-Umwandlung, Untertitel, Sperre), 0.1.3 veröffentlicht, 0.2.1 (Plex-Benutzer je Person) läuft auf allen Geräten, 0.3.0 (YouTube) gebaut.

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
| Name | Kiosk Player, Plugin-ID `kiosk-player` (bis 0.1.1 „Video Player“, ab dem ersten Release fest) |
| Weiterschauen | Liste der Plex-Apps (`/hubs/continueWatching/items`), dort entfernte Titel bleiben weg. Öffnet zuerst die Detailseite, wie in der Plex-App |
| Ton und Untertitel | Auswahl aus dem Plex-Konto. Eine Änderung am Kiosk wird dort gespeichert |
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
| Android-Tablets | je nach Modell, auch hochkant | Raster passt sich der Breite an, Benutzername steht hochkant neben dem Titel, Film füllt die Breite mit Rand oben und unten |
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
- Umsetzung ab 0.3.0: nur freigegebene Kanäle und Wiedergabelisten, keine Suche. Sie kommen aus den öffentlichen Feeds von YouTube (`feeds/videos.xml`), ohne API-Schlüssel, jeweils die neuesten 15 Videos. Shorts erkennt man dort am Link.
- Kanäle nur per Kanal-ID. Aus `@name` ließe sich die ID nur durch Auslesen der Webseite gewinnen, das verbieten die Regeln.
- Regeln für den Player (gelesen am 2026-12-31): nichts darf ihn überlagern, deshalb liegen Titel und Knöpfe in einer Leiste darüber. Die App nennt sich über die Adresse der Seite mit ihrer App-ID.
- „Weitere Videos“ im Player öffnet youtube.com in einem neuen Fenster. Das Plugin blockiert jede Navigation, schließt am Ende des Videos und auch dann, wenn der Player selbst ein anderes Video beginnt.
- **Google-Anmeldung ab 0.4.0** (freiwillig): offizieller Geräte-Code wie bei Plex, nur Leserecht, eigenes Google-Projekt des Benutzers. Bringt Abos, Wiedergabelisten, „Mag ich“, Suche und `@name`. Je erwachsener Person ein Konto, Kinder und Gäste bekommen es nie angeboten.
- Bewusst nicht: Anmeldung per Browser-Cookie wie bei Music Assistant. Sie nutzt undokumentierte Schnittstellen und legt vollen Kontozugang auf jeden Kiosk.
- Suche nur auf Knopfdruck, Google erlaubt 100 am Tag je Projekt. Neue Videos aus den Abos kommen aus den Feeds und kosten kein Kontingent.
- **Offene Abweichung:** Die Entwicklerregeln verlangen, für jedes eingebettete Video nachzusehen, ob es „speziell für Kinder“ ist. Das geht nur mit Google-Projekt. Bis dahin läuft jedes Video im erweiterten Datenschutzmodus (`youtube-nocookie.com`) und ohne Drittanbieter-Cookies. Vor der Aufnahme in die Community-Plugins klären.

## Home Assistant und Kindersicherung

Plugins können über die Fähigkeit `entities` eigene Entitäten veröffentlichen. Kiosk Satellite gibt sie über seine ESPHome-Schnittstelle an Home Assistant weiter, eine eigene Integration ist nicht nötig. Voraussetzung: ESPHome und native Entitäten sind am Kiosk eingeschaltet.

| Entität | Art | Zweck |
|---|---|---|
| Video erlaubt | Schalter | Kindersicherung: sperrt das Abspielen, per Automation schaltbar |
| Video sperren in | Zahl (Minuten) | Vorwarnung: zählt herunter und sperrt dann, 0 bricht ab |
| Wiedergabe | Textsensor | bereit, lädt, läuft, Pause, gesperrt |
| Titel | Textsensor | Was gerade läuft (abschaltbar, landet sonst im Verlauf von Home Assistant) |
| Pause, Stopp | Aktionen | Als ESPHome-Knöpfe freigebbar |

Verhalten der Sperre:

- **Aus** beendet einen laufenden Film und zeigt statt der Mediathek einen Sperrbildschirm. Auch Links und Befehle aus Home Assistant starten dann nichts.
- Der Zustand wird am Gerät gespeichert. Nach einem Neustart oder ohne Verbindung zu Home Assistant gilt der letzte Stand, eine Sperre löst sich also nicht von selbst.
- Entsperrt wird **nur** über Home Assistant. In den Einstellungen gibt es keinen Schalter, denn die PIN von Kiosk Satellite schützt sie nur bei eingeschaltetem Kioskmodus. Eine Änderung auf anderem Weg macht das Plugin rückgängig. Notausgang ohne Home Assistant: Plugin entfernen und neu installieren.
- Zeitfenster und Tageslimit bleiben Automationen in Home Assistant, das Plugin bekommt keinen eigenen Zeitplan.
- **Vorwarnung (0.6.0):** Home Assistant setzt „Video sperren in“ auf bis zu 120 Minuten. Der Player zeigt die Restzeit beim Start des Countdowns, beim Start eines Videos, fünf Minuten vor Schluss und in der letzten Minute, bei YouTube in der Leiste über dem Player. Danach geht „Video erlaubt“ aus. Der Schalter selbst sperrt weiter sofort, Einschalten bricht den Countdown ab. Das Ende ist am Gerät gespeichert und übersteht einen Neustart. Am Kiosk gibt es dafür keine Einstellung.

Grenzen: Der Schalter sperrt nur dieses Plugin, nicht andere Apps oder den Browser am Kiosk. Wer an die Einstellungen kommt, kann ihn umgehen, deshalb gehören Kioskmodus und Rollen dazu (Rechte für Plugin-Ansichten je Rolle gibt es in Kiosk Satellite schon). Welche Filme ein Kind sieht, regelt am besten ein eigener verwalteter Plex-Benutzer mit Altersgrenze.

## Plex-Benutzer je Kiosk-Benutzer

Ein Plex-Konto kann mehrere Home-Benutzer haben, jeder mit eigenem Verlauf, eigenen Mediatheken und Altersgrenze. Der Kiosk Player soll den nehmen, der zum aktiven Kiosk-Benutzer gehört.

**Grundlage**

- Kiosk Satellite meldet den aktiven Benutzer (`getActiveUser`, Ereignis `user.state`) samt seiner Person aus Home Assistant. Eine Liste aller Kiosk-Benutzer bekommen Plugins nicht.
- Plex liefert die Home-Benutzer des Kontos und beim Wechsel einen eigenen Zugang je Benutzer. Dafür braucht das Plugin den Zugang zum Konto, bisher speichert es nur den zum Server. Eine neue Anmeldung ist also einmal nötig.

**Zuordnung** als Liste in den Einstellungen, eine Zeile je Person:

| Feld | Art |
|---|---|
| Person | Auswahl aus den Personen in Home Assistant |
| Plex-Benutzer | Auswahl, die das Plugin aus dem Plex-Konto füllt |
| Sperre gilt | Ob „Video erlaubt“ für diese Person wirkt, Vorgabe an |

Mehrere Personen dürfen denselben Plex-Benutzer haben, sie teilen sich dann auch Fortschritt und „Weiterschauen“.

**Verhalten**

- Gast ist keine Person in Home Assistant und hat deshalb eine eigene Auswahl: ein Plex-Benutzer oder „Keine Videos“. Die Sperre gilt für Gäste immer.
- Oben rechts steht, wessen Mediathek offen ist. Antippen öffnet den Benutzerwechsel von Kiosk Satellite.
- Ohne eine einzige Zuordnung bleibt alles wie bisher, der angemeldete Benutzer gilt für alle.
- Sobald es eine Zuordnung gibt, sehen nicht zugeordnete Benutzer und Gäste nichts. Nie auf das Hauptkonto zurückfallen, sonst sähen Kinder dessen Inhalte.
- Eine gemeinsame Tablet-Person ohne eigenes Profil bekommt am besten den Kinder-Benutzer.
- Wichtig: Kann ein Kind am Kiosk einfach zum Profil eines Erwachsenen wechseln, hilft die Zuordnung nichts. Die Profile der Erwachsenen brauchen eine PIN in Kiosk Satellite oder in Plex.
- Der Wechsel braucht plex.tv, also Internet. Ohne Zuordnung reicht das Heimnetz.
- Hat ein Plex-Benutzer eine PIN, fragt das Plugin sie nach dem Wechsel ab und speichert sie nicht.
- Wechselt der Benutzer während eines Films (z. B. durch Gesichtserkennung), läuft der Film für den weiter, der ihn gestartet hat. Die Mediathek wechselt.
- Bilder und Listen des vorigen Benutzers werden beim Wechsel verworfen, späte Antworten ebenso.

## Nächste Folge

- Nach dem Ende einer Folge bietet eine Karte die nächste an und startet sie nach 10 Sekunden, auch über Staffeln hinweg. Sonderfolgen (Staffel 0) führen nirgends hin.
- Kennt Plex den Beginn des Abspanns (`Marker`, braucht Plex Pass), erscheint dort schon der Knopf „Nächste Folge“.
- **Überspringen:** Im Intro und im Abspann erscheint ein Knopf. Folgt nach dem Abspann noch eine Szene, springt er dorthin, sonst zur nächsten Folge. Automatisch nur, wenn eingeschaltet (Intro und Abspann getrennt), und jede Stelle nur einmal, damit Zurückspringen möglich bleibt.
- Wer im Abspann weitergeht, hat die Folge für Plex ganz gesehen.
- Bremse: Nach 3 von selbst gestarteten Folgen ohne Berührung fragt der Player „Schaust du noch?“. Zahl einstellbar. Die Sperre gilt vor jeder neuen Folge.

## Musik und Video

- Startet ein Video, pausiert das Plugin den Player des Kiosks (`sendspinControl`, auch für einen gesteuerten Lautsprecher in Music Assistant). Wer zuletzt startet, gewinnt: Musik während eines Videos pausiert das Video.
- Wird das Video innerhalb von 15 Minuten geschlossen, geht die Musik weiter. Nach einem langen Film nicht, das käme überraschend.
- Grenze: Steuert der Kiosk gerade einen Lautsprecher in einem anderen Raum oder eine Gruppe, pausiert die Musik auch dort. Abschaltbar in den Einstellungen.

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
1. **0.1 Plex:** Anmeldung, Weiterschauen, Bibliotheken, Details, Suche, Player, Fortschritt, dazu Kindersicherung und Status für Home Assistant.
2. **0.2:** Plex-Benutzer je Kiosk-Benutzer.
3. **0.3:** YouTube mit freigegebenen Kanälen (veröffentlicht, Test am Gerät offen).
4. **0.4:** Google-Anmeldung für YouTube (gebaut, Test am Gerät offen).
5. **0.6:** Vorwarnung vor der Sperre (gebaut, Test am Gerät offen).
6. **0.7:** Titel per Sprache starten (läuft am Tablet, seit 0.7.1 auch bei kleinen Hörfehlern). „Spiele … im Player“ kommt über die Fähigkeit `voice.text`, der Kiosk mit dem Sprachbefehl spielt ab. Nur ein eindeutiger Titel startet, sonst zeigt die Suche die Treffer. Eine Automation in Home Assistant fängt den Satz ab, damit der Assistent nicht selbst antwortet. Kein Start über Home-Assistant-Knöpfe und kein Entfernen aus „Weiterschauen“ (entschieden am 2026-12-31): Das Plugin bleibt ein einfacher Player zur Wiedergabe.
7. **Jellyfin**, falls gewünscht.
8. **Später:** Aufnahme bei den Community-Plugins, Smart Clock.

## Stufe 0: Testablauf

Das Test-Plugin hat die eigene ID `video-player-test`, damit die endgültige ID frei bleibt. Seit 0.0.2 meldet es den Fortschritt an Plex (abschaltbar) und startet an der gespeicherten Stelle.

1. Anmelden, Film auswählen, **Original direkt** abspielen: Bild, Ton, Vor- und Zurückspringen.
2. Denselben Film **umgewandelt** abspielen (720p). Das Plugin probiert drei Arten der Anfrage und notiert, welche klappt.
3. Länger laufen lassen als die Wartezeit des Bildschirmschoners. Danach mit ausgeschalteter Einstellung „Hold off the screensaver“ wiederholen.
4. Bei laufendem Ton das Wakeword sagen, leise und normal laut.
5. Reiter **Bericht** als Screenshot sichern: Startzeit, Decoder, ausgelassene Bilder, Aussetzer, Fehler.

Erstes Ergebnis: Media3 1.5.1 mit HLS braucht verkleinert rund 0,5 MB im Paket (erlaubt sind 4 MB). R8 benennt die Klassen dabei in eigene Paketnamen um, ein eigenes Werkzeug dafür ist nicht nötig.

### Ergebnisse

- **0.0.1, Android-Tablet, Original direkt** (720p, H.264, AC3 in MKV): erstes Bild nach 1,6 s, keine ausgelassenen Bilder, Ton über den Dolby-Decoder des Geräts, kein Bildschirmschoner.
- Nach 11 Minuten Abbruch mit HTTP 503 vom Plex-Server, ohne Springen oder Pause davor. Vermutung: Plex beendet nach rund 10 Minuten eine Wiedergabe, zu der keine Rückmeldung (`/:/timeline`) kommt. Prüfung mit 0.0.2, Gegenprobe über die Einstellung „Report playback to Plex“.
- **0.0.2, gleiches Tablet, Original direkt mit Rückmeldung:** knapp 13 Minuten am Stück, kein Neuverbinden, erstes Bild nach 0,7 s. Das stützt die Vermutung, eine Gegenprobe ohne Rückmeldung fehlt.
- **Umwandlung:** Plex nimmt gleich die erste Anfrageart (`android`) an, erstes Bild nach 1,8 s. Die Quelle lag aber schon unter der gewählten Grenze, deshalb hat Plex das Bild kopiert und nur den Ton nach AAC umgewandelt. Echte Umwandlung des Bildes (1080p mit 10,4 Mbit/s auf 480p) geht auch, samt weitem Vorspringen. Das erste Bild kommt dann erst nach 9,7 s, die Oberfläche braucht dafür eine Ladeanzeige.
- **Pause:** Der Bildschirmschoner startet (gewollt), danach geht es ohne Fehler weiter.
- **HEVC 1080p** läuft über den Hardware-Decoder (kurzer Test).
- **DTS kann das Tablet nicht:** Ein Film nur mit DTS läuft direkt ohne Ton, das Plugin erkennt das vorher. Hat die Datei daneben eine AC3-Tonspur, nimmt der Player von sich aus diese. Folge für 0.1: Eine Tonspur darf nicht stillschweigend gewechselt werden, sonst läuft der Film womöglich in der falschen Sprache. Gibt es die gewünschte Sprache nur in einem Format, das das Gerät nicht kann, wandelt der Server den Ton um und kopiert das Bild.
- **Geräteangaben sind nur ein Hinweis:** Bei demselben Film meldete das Tablet das HEVC-Bild als nicht unterstützt, spielte es aber über die Hardware ohne ausgelassene Bilder (kurzer Test). Die automatische Wahl soll beim Bild erst direkt versuchen und bei Fehlern oder vielen ausgelassenen Bildern umwandeln, beim Ton dagegen der Angabe glauben.
- **Wakeword** wird bei laufendem Film erkannt (ein Versuch), der Film läuft leise weiter, solange der Assistent zuhört und antwortet.
- Unabhängig von der Ursache muss der Player nach Serverfehlern an derselben Stelle neu verbinden.

## Offen

- Bildschirmfotos für die Community-Plugins, ohne fremde Filmplakate und ohne die eigene Mediathek (Icon seit 0.6.1, gezeichnet von `tools/icon.ps1`).
- Eingebettete Untertitel werden bei Umwandlung ins Bild gerechnet, das kostet Serverleistung.
- Test auf den Lenovo-Displays, sobald sie da sind.
