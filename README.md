# Sonora

An Android-first, offline-capable local music player starter project. The project is intentionally independent of JARVIS.

## Features
- Kotlin + Jetpack Compose interface (dark, glass-inspired)
- Local audio discovery through Android MediaStore (rescans on every app resume)
- Playback through AndroidX Media3 ExoPlayer, hosted in a `MediaSessionService`
  (background playback, notification and lock-screen controls, audio focus,
  pause when headphones are unplugged)
- Play/pause, next/previous, **seek bar**, **shuffle**, **repeat (off / all / one)**
- **Search** by title, artist or album
- **Favourites**, **playlists** (create, add, remove, delete) and **recently played**,
  stored locally on the device
- **Play next / Add to queue** from each song's menu, plus a **queue screen** to reorder, remove, jump to a song or clear what's upcoming
- **Equalizer** with presets, per-band sliders and bass boost (the Tune button at the top)
- **Add files from storage to a playlist** (the + button inside a playlist)
- **Native playback of Opus, M4A/AAC, OGG, FLAC, WAV and MP3** (including voice notes and recordings)
- **Convert to MP3** (128–320 kbps) from your library or any picked file; results are saved to `Music/Sonora`
- **Immersive Now Playing**: big cover art on top; scroll down for the player controls, the visualizer and a lyrics card
- **Light, dark and system themes** with a green-on-grey look: signature green (#1DB954 / #1ED760) for active controls and buttons, #121212 screens with #181818 cards and #282828 bars in dark mode, and white screens in light mode. Choose it with the appearance button at the top of the library. The full-screen player stays dark and takes its colours from the album art
- **Artwork themes**: the Now Playing background, glows and accent colours are taken from the current album art and fade smoothly when the track changes. Text and accent colours are kept at WCAG AA contrast (4.5:1); tracks without artwork use a built-in indigo theme
- **Real-time audio visualizer**: spectrum bars, waveform or circular style, driven by the audio that is actually playing (no microphone permission). Switch it on or off and pick the style on the Now Playing screen; it only runs while visible and playing
- **Live lyrics**: synchronized, scrolling lyrics (tap a line to jump to it). Look them up once online (LRCLIB) or import a `.lrc` file; they are stored on the phone and work offline
- **Media notification and lock screen**: title, artist, album art, previous / play-pause / next and a progress bar (Android 13+) in the notification shade and on the lock screen, all from one Media3 notification. Tapping it opens Now Playing. Playback and controls keep working with the app minimized or the screen off
- **Gapless playback and crossfade**: tracks play back to back with no added silence (always on, handled by ExoPlayer). Optionally turn on **Crossfade** in Settings (gear icon at the top of the library) and set it from 1 to 12 seconds: the end of a track fades out while the next one fades in. Crossfade takes priority for the transitions it can handle; Repeat one, the last track, very short tracks and anything not ready in time stay gapless
- **Sort and rearrange playlists**: use the sort button on a playlist to order its songs by name, recently added, or your own custom order, where you drag the grip on each row to rearrange (the order is saved, and playing the playlist follows it). The Playlists list can be sorted the same way. Existing playlists keep their current order as the custom order
- **Sleep timer** (15–90 min) that keeps working even if the app is closed
- Unplayable or missing files are skipped instead of stalling playback
- **Album artwork** in the list and now-playing bar (Android 10+) and in the notification

## New in 0.16.0

- A Search tab on Android and Windows: search for a song online, play it straight away, or press Save to keep it. It uses yt-dlp, so downloads must be set up first. Only save what you are allowed to keep.

## New in 0.15.0

- Android: one FFmpeg now does both downloading and MP3 conversion, so the app is much smaller.
- Windows: FFmpeg can update itself like yt-dlp (asks first, or automatically if "Update yt-dlp and FFmpeg automatically" is on).

## New in 0.11.0
- **Resume**: the queue, song, position, shuffle, repeat and speed come back after the app is closed
- **Albums, Artists, Folders** and **Most played** tabs
- **Playlist backup**: save and restore playlists, favourites and play counts (Settings)
- **Home screen widget** with previous, play/pause and next
- **Open with Sonora** for audio files in other apps
- **Playback speed** from 0.5x to 2x (crossfade pauses at speeds other than 1x)
- **Even out volume** (ReplayGain, turns loud songs down; Settings)

## New in 0.12.0
- **8D audio**: the sound circles your head on headphones (8D button on Now Playing; rotation speed in Settings)

## New in 0.13.0
- **Better home screen widget**: cover art, a background colour taken from the cover, shortcuts to Favourites,
  playlists, Most played and Recent, and a preview in the widget list. Make it shorter to hide the shortcuts.

## New in 0.14.1
- Downloads show how much is done (for example "4 MB of 34 MB") and carry on from where they stopped when the connection changes, for example Wi-Fi to mobile data

## New in 0.14.0
- **Download from a link** (Download tab): paste or share a link and save it as MP3 or MP4, using yt-dlp.
  Sonora asks before updating yt-dlp, or does it itself if you turn that on in Settings. Downloads that come out
  empty (0 seconds) are reported as failed. DRM-protected services can't be downloaded. Only save what you are allowed to.
- **About** in Settings: GitHub page and a button to share the app
- **Windows app rebuilt in Rust** (Tauri): much smaller. Playlists carry over

## Windows app
The `desktop` folder is the Windows version: the screens are HTML, CSS and JavaScript (`renderer`), and everything
behind them is Rust (`src-tauri`). The GitHub build adds `Sonora-portable.exe` and `Sonora-Setup.exe` to the same
release as the APK. It needs Microsoft's WebView2, which Windows 10 and 11 normally have.
FFmpeg (for converting) and yt-dlp and Deno (for downloading) are fetched from their official releases the first
time you use those features, after asking. To run from source: install Rust, then `cd desktop`, `npm ci`, `npm start`.
Playlist backups move between the phone and the computer (music files do not).

## Licence
GPL-3.0 (see `LICENSE`). The Android app includes [youtubedl-android](https://github.com/yausername/youtubedl-android),
which is GPL-3.0.

## Planned next
1. More playback-engine options
2. Room-backed storage if playlists grow large
3. Spotify playlist/account companion integration (subject to Spotify API eligibility and playback restrictions)

## Build
1. Install Android Studio with a compatible Android SDK.
2. Open this folder in Android Studio.
3. Allow Gradle sync to finish (Android Studio will offer to create the Gradle wrapper).
4. Connect an Android device or start an emulator.
5. Run the `app` configuration.

The project uses Android Gradle Plugin 8.9.2 and Kotlin 2.0.21. Android Studio may recommend a compatible Gradle/JDK setup during import.

## Permissions
The app requests access to audio files so it can list and play music stored on the device. It does not upload local music.

## Privacy
Your music stays on your device. Sonora goes online only when you ask it to: looking up lyrics (the song title is
sent to lrclib.net), downloading from a link you paste, and, once you have used downloads, a daily check on GitHub
for a newer yt-dlp. The Windows app also fetches its helper programs from GitHub when you agree.

## Updating without losing data
Builds are signed with the fixed debug key in `app/debug.keystore`, so a new APK installs over the old one as an update and keeps playlists and favourites. (It is a debug key, so don't use it for the Play Store.)

## GitHub
Create an empty GitHub repository, then upload/push the contents of this folder. Do not commit `local.properties`, signing keys, or secrets.

## Important
This is the first runnable source milestone, not a finished commercial player. Test on a real Android device and add the remaining playlist, library-rescan, accessibility, and edge-case handling before release.

## Continuous integration
A GitHub Actions workflow is included at `.github/workflows/android-build.yml`. Run it from the **Actions** tab (or push to `main` / `master`) to build a debug APK. When the build succeeds, the APK is published as `sonora-debug.apk` under **Releases** (tag `latest`).

A second workflow, `.github/workflows/main.yml` ("Replace with new version"), replaces the project files with the contents of a `sonora.zip` uploaded to the repo root. The zip must contain a single top-level `sonora` folder. Pushes made by this workflow don't trigger the build automatically, so run **Android debug build** manually afterwards.
