# Video Player for Kiosk Satellite

A planned plugin for [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite) to browse and play movies and TV shows on your wall panel, starting with Plex.

> **Status: feasibility test.** The current code only checks whether Plex video plays well inside a plugin. There is no release yet.

## Planned

- Continue watching, libraries, seasons and episodes, search
- Full-screen player with audio track and subtitle selection
- Watch progress reported back to the media server
- Playback control from Home Assistant
- More sources after Plex: Jellyfin, then YouTube through its official embedded player

Music is out of scope. Kiosk Satellite already covers it through Music Assistant.

The design document is in German: [docs/Konzept.md](docs/Konzept.md).

## Build

Needs Python 3.9 or newer, JDK 17 or newer (`JAVA_HOME`) and an Android SDK with a platform and build-tools (`ANDROID_HOME`).

```
python tools/build.py
```

This runs the tests and writes the ZIP to `dist/`. Install it in Kiosk Satellite under **Settings > Plugin Manager > Developer Tools > Install from ZIP**.

## License

[Apache-2.0](LICENSE)

This project is not affiliated with, endorsed by or sponsored by Kiosk Satellite, Plex, Jellyfin, YouTube or Lenovo. All trademarks belong to their respective owners.
