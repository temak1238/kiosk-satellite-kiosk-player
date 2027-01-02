<img src="assets/icon.png" alt="" width="96" height="96">

# Kiosk Player for Kiosk Satellite

A plugin for [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite) to browse and watch the movies and TV shows on your Plex server and the YouTube channels you choose, right on your wall panel.

> **Early version.** Tested on one Android tablet so far.

## Install

1. In Kiosk Satellite (2026.12.29 or newer), open **Settings > Plugin Manager** and turn on **Enable Plugins**.
2. Choose **Add plugin** and paste `https://github.com/temak1238/kiosk-satellite-kiosk-player`.
3. Review the plugin, choose **Trust and install** and turn it on.
4. Open **Kiosk Player** from Quick Controls, or link to `ks://view/kiosk-player/library` from a dashboard. Sign in with the code shown, at plex.tv/link on your phone or computer.

## Features

- Continue watching, new titles, movie and show libraries, seasons and episodes, search
- Full-screen player with audio track, subtitle and quality selection. Your choices are saved in Plex
- Plays the original file when the device can. Otherwise the server converts only what is needed, such as DTS audio
- Watch progress goes back to Plex. After a network problem the video goes on at the same place
- Skips intros and credits with a button, or by itself if you like. Your Plex server has to detect them, which takes Plex Pass
- Starts the next episode, across seasons, and offers it during the credits. After three episodes without a touch it asks first
- Pauses the music of the kiosk when a video starts and goes on with it afterwards
- Holds off the screensaver while a video plays and lowers the volume while the voice assistant talks
- Plays a movie or show by voice
- English and German

## A Plex user for each person

With a Plex Home, every person can see their own library, progress and age limit:

1. In Kiosk Satellite, link each user to their Home Assistant person under **Settings > Users & Roles**.
2. Open the settings of the plugin and press **Sign in**. Use the main account of your Plex Home.
3. Under **People**, add a row for each person and pick their Plex user. Several people can share one.
4. Pick a Plex user for **Guest**, or leave guests without videos.

The name at the top right shows whose library is open. Tap it to switch the user. When another user becomes active on the kiosk, the library changes with them. A video that already plays goes on for the person who started it. If the Plex user has a PIN, the plugin asks for it after each change and never saves it.

While the list is empty, everyone uses the signed-in account. **Once it has a row, everyone who is not in it sees no videos.** The same goes for guests without a Plex user. Turn off **Parental lock applies** for adults, so they can watch while videos are locked.

Give the profiles of adults a PIN in Kiosk Satellite or in Plex. Otherwise a child can switch to them on the kiosk.

## YouTube channels and playlists

Add the channels and playlists you want under **YouTube** in the settings. A YouTube tab then shows their latest videos. It needs no Google account, no API key, and works without Plex too.

- **Channel:** open it in YouTube, choose **more > Share channel > Copy channel ID**. A link with `@name` works once somebody signed in with Google
- **Playlist:** paste the link of a public or unlisted playlist
- Without a Google sign-in there is no search. Links inside the player lead nowhere, so the kiosk stays with your selection. A video closes when it ends
- **Adults only** hides a row from guests and from everyone the parental lock applies to
- **Adults can sign in with Google** to see their subscriptions, playlists and liked videos and to search. Children and guests never get this. It needs your own free Google project: [how to set it up](docs/google-sign-in.md)
- YouTube only names the latest 15 videos of a channel or playlist. Shorts are hidden unless you want them

Videos play in YouTube's own embedded player, with its ads, in the privacy-enhanced mode. Channels can forbid that for single videos. By using this part you agree to the [YouTube Terms of Service](https://www.youtube.com/t/terms) and the [Google Privacy Policy](https://policies.google.com/privacy). The plugin does not look up whether YouTube marks a video as made for kids.

## Parental lock and Home Assistant

With ESPHome and native entities turned on in Kiosk Satellite, the plugin adds these entities:

| Entity | What it does |
| --- | --- |
| **Video allowed** (switch) | Off stops a running video and locks the library, for everyone the lock applies to |
| **Lock videos in** (number) | Minutes until the lock closes, up to 120. Counts down and then turns **Video allowed** off. 0 calls it off |
| **Video state** (text sensor) | `ready`, `loading`, `playing`, `paused`, `error` or `locked` |
| **Video title** (text sensor) | What is playing. Can be turned off in the settings |

**Play or pause the video** and **Stop the video** are plugin actions. They can be shown as buttons in Home Assistant.

An example that announces the lock ten minutes before bedtime. Your entity ID may differ:

```yaml
- triggers:
    - trigger: time
      at: "18:50:00"
  actions:
    - action: number.set_value
      target:
        entity_id: number.kitchen_kiosk_lock_videos_in
      data:
        value: 10
```

The player shows the time left when the countdown starts, when a video starts, five minutes before the end and during the last minute. During a YouTube video it is in the bar above the player, and YouTube's full screen closes for it. A restart does not stop the countdown. Turning **Video allowed** off still locks at once, and turning it on calls the countdown off.

The lock is stored on the kiosk, so it stays after a restart and while Home Assistant is away. Only Home Assistant can change it. The settings of the plugin have no switch for it on purpose. If Home Assistant is gone for good, remove the plugin and install it again.

The lock only covers this plugin, not other apps or the browser. Turn on Kiosk Mode with a PIN as well: without it, anyone at the kiosk can open the settings and turn off or remove plugins. A managed Plex user with an age limit chooses what children can see.

## Voice

Say *"Play Sintel on the player"* or *"Spiele Sintel im Player"* to a kiosk with Voice Satellite, and the title starts on that kiosk. *"Play the show ..."* and *"Play the movie ..."* narrow it down.

- A show goes on with the next episode, a movie where you stopped
- A word that was slightly misheard is fine. When it is not clear which title you mean, the kiosk shows what it found
- It plays from the library of the person active on the kiosk. The parental lock and the **Plugin views** permission of their role apply as usual
- YouTube videos cannot be started by voice

Home Assistant has to know the sentence, or its assistant answers that it did not understand. Add this automation once, for all kiosks:

```yaml
alias: Kiosk Player by voice
triggers:
  - trigger: conversation
    command:
      - "(play|start|watch) {title} (on|in) [the] [kiosk] player"
      - "(spiel|spiele|starte) {title} (im|auf dem) [kiosk] player [ab]"
actions:
  - set_conversation_response: "Okay"
```

**Show what you said** has to be on under **Voice Satellite > Conversation**, since the plugin gets the words from there. Realtime conversations skip the automation, so their model may answer something else.

The plugin sees everything that is said to the assistant on this kiosk. It drops whatever is not a sentence like the ones above, and saves and logs none of it. Only the title goes to your Plex server, as a search. Turn it off with **Play titles by voice**.

## Planned

- Jellyfin as another source

Music is out of scope. Kiosk Satellite already covers it through Music Assistant.

The design document is in German: [docs/Konzept.md](docs/Konzept.md).

## Build

Needs Python 3.9 or newer, JDK 17 or newer (`JAVA_HOME`) and an Android SDK with platform 36 and build-tools 36.0.0 (`ANDROID_HOME`).

```
python tools/build.py
```

This runs the tests and writes the ZIP to `dist/`. Install it in Kiosk Satellite under **Settings > Plugin Manager > Developer Tools > Install from ZIP**.

## License

[Apache-2.0](LICENSE)

This project is not affiliated with, endorsed by or sponsored by Kiosk Satellite, Plex, Jellyfin, YouTube or Lenovo. All trademarks belong to their respective owners.
