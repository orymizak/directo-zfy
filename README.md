<p align="center">
  <img src="docs/logo.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Music player for Android TV and Desktop, with a local library and Zotify integration.</b><br>
  Android TV 7.0+ (ARMv7 / ARM64) · macOS (Apple Silicon) · Windows (x64) · Linux (x64)
</p>

<p align="center">
  <b>English</b> · <a href="README.es.md">Español</a> · <a href="README.pt.md">Português</a>
</p>

---

> [!WARNING]
> **The online integration requires an old Spotify Premium account.**
> Searching and browsing your library work with any account, but playing and downloading only work
> with accounts that Spotify still serves audio keys to through this route. Free accounts never get
> them, and many recent accounts don't either, even with Premium. See
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> After you sign in, the app checks your account and shows the result in Settings › Advanced.
> The local library works without any account.

## Overview

Directo Zfy is a music player for Android TV and desktop (macOS, Windows, Linux): it plays your
local library and, for those who turn it on, integrates the [Zotify](https://github.com/Googolplexed0/zotify)
engine through [librespot-java](https://github.com/orymizak/librespot-java). The app always opens on
your local library; nothing online happens until you enable it in Settings › Advanced.

## What's new

- **Desktop app (macOS, Windows, Linux):** native installers (`.dmg`, `.msi`, `.deb`) with Java 17,
  JavaFX 21 and FFmpeg bundled — no extra runtime required.
- **Local | Remote** in the side menu. Remote shows your Spotify account, read-only: search,
  saved songs, playlists and recently played.
- **Downloadable remote playlists:** ⬇ creates (or updates) a linked local copy and downloads its
  songs, without opening the playlist. Songs already downloaded play from the file.
- **Steadier session:** if the connection drops, the app reconnects with the saved credentials
  in the background.
- **Steadier playback:** when a Spotify CDN server answers with an error, the next one is tried
  (fork of librespot-java, see below).
- Downloads are saved as Ogg Vorbis with tags in `Music/directo-zfy`, and are marked with a check.

## Features

- Local and USB library (MediaStore and SAF folders)
- Navigation built for the remote's D-pad, touch also supported
- Queue, history, favorites, playlists and sleep timer
- Full-screen cover art and dynamic cover with artist photos (Wikimedia Commons)
- Interface in English, Spanish and Portuguese; adjustable interface size
- Optional online integration in Settings › Advanced (off by default):
  - sign in from your phone with a QR code, or through Spotify Connect on the same Wi-Fi;
    no typing on the TV
  - credentials encrypted with the Android Keystore
  - search, remote library, playback and downloads with a download manager
- New-version notices inside the app, verified against `SHA256SUMS`

## Requirements

- **Android TV:** 7.0 (API 24) or later; ARMv7 or ARM64 (reference device: Sony BRAVIA VU3, Android 11, 2 GB RAM)
- **Desktop:** macOS (Apple Silicon / arm64), Windows (x64) or Linux (x64, Debian/Ubuntu); Java and FFmpeg are bundled in the installer
- **Optional online integration:** an old Spotify Premium account (see the warning above)

## Installation and updates

### Android TV

Download the `.apk` from [Releases](https://github.com/orymizak/directo-zfy/releases) and check it
against `SHA256SUMS`. On Android TV, allow installs from unknown sources for the file manager or
browser you use. From then on the app tells you when a new version is out and installs it from
Settings › General › *Check for updates now*.

### Desktop (macOS, Windows, Linux)

Download the installer for your OS from [Releases](https://github.com/orymizak/directo-zfy/releases)
and check it against `SHA256SUMS-desktop.txt`:

- **macOS (Apple Silicon):** `Directo-Zfy-*-macos-arm64.dmg`
- **Windows (x64):** `Directo-Zfy-*-windows-x64.msi`
- **Linux (x64):** `Directo-Zfy-*-linux-x64.deb`

> [!NOTE]
> **Unsigned desktop installers:**
> - **macOS (Gatekeeper):** the first time, right-click → *Open* (or run `xattr -cr "/Applications/Directo Zfy.app"`).
> - **Windows (SmartScreen):** click *More info* → *Run anyway*.

## Build

JDK 17 (and Android SDK `compileSdk 34` for `:app`). The project has three modules:

- `core`: pure Java (no Android). Online contracts, Spotify/librespot layer, HTTP client, stores and tagging.
- `app`: the Android TV app.
- `desktop`: the JavaFX desktop app (macOS, Windows, Linux).

```bash
./gradlew assembleDebug              # Android TV debug APK
./gradlew assembleRelease            # Android TV release APK (R8; sign before installing)
./gradlew :desktop:run               # Run desktop app from source
./gradlew :desktop:jpackageInstaller # Native installer for the current OS (.dmg / .msi / .deb)
```

- UI strings come from `scripts/i18n/strings.py`: edit it and run
  `python3 scripts/i18n/strings.py`. Don't edit `res/values*/strings.xml` by hand.
- librespot-java comes from the fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  through JitPack, pinned to a full commit hash. With `librespotLocal=true` in `gradle.properties`
  (or `-PlibrespotLocal=true`) a clone in `./librespot-java/` is used instead, installed with
  `mvn -q -pl lib -am -DskipTests install`.

### Publishing a version

1. Bump `versionName` and `versionCode` in `app/build.gradle`.
2. Sign the release APK, always with the same key.
3. Create the release with tag `vX.Y` (or `vX.Y.Z`) and attach the `.apk` and its `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).
4. Pushing the `v*` tag triggers GitHub Actions (`.github/workflows/desktop-release.yml`), which
   automatically builds and attaches the `.dmg`, `.msi`, `.deb` installers and `SHA256SUMS-desktop.txt`.

## The librespot-java fork

Upstream [librespot-java](https://github.com/librespot-org/librespot-java) is no longer maintained.
Directo Zfy keeps it alive in [orymizak/librespot-java](https://github.com/orymizak/librespot-java)
(branch `dev`) by porting fixes from [librespot](https://github.com/librespot-org/librespot) (Rust).
So far:

- access tokens from Login5 instead of the retired Mercury keymaster endpoint
- spclient hosts taken from apresolve, and Mercury search removed (retired by Spotify)
- `ApiClient` accepts absolute `https://` URLs, so other Spotify services reuse the same tokens
- CDN fallback: if a CDN URL answers with an error, the next one is tried (port of
  [librespot#1722](https://github.com/librespot-org/librespot/pull/1722))

Details in the fork's `CHANGELOG.md`.

## Roadmap

- Cache for the remote library, so large collections load faster.

## Credits and license

Directo Zfy is released under [GPL-3.0](LICENSE). Components and licenses are listed in
[`LICENCIAS.md`](LICENCIAS.md); in particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, zlib license
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork maintained at [orymizak/librespot-java](https://github.com/orymizak/librespot-java))
- [librespot](https://github.com/librespot-org/librespot): librespot-org, MIT (reference for the fork)

## Disclaimer

Directo Zfy is not affiliated with or endorsed by Spotify. The
[Zotify disclaimer](https://github.com/Googolplexed0/zotify#disclaimer) applies to the terms of use
of the integration.
