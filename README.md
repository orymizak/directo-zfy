<p align="center">
  <img src="docs/logo-readme.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Music player for Android TV, with a local/USB library and Zotify integration.</b><br>
  Android 7.0+ (API 24) · ARMv7 / ARM64 · D-pad first
</p>

<p align="center">
  <b>English</b> · <a href="README.es.md">Español</a> · <a href="README.pt.md">Português</a>
</p>

---

> [!WARNING]
> **The online integration requires an old Spotify Premium account.**
> Searching works with any account, but playing and downloading only work with accounts that Spotify
> still serves audio keys to through this route. Free accounts never get them, and many recent
> accounts don't either, even with Premium. See
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> After you sign in, the app checks your account and shows the result in Settings › Advanced.
> The local library works without any account.

## Overview

Directo Zfy is a TV interface for your music: it plays your local library with the remote control
and, for those who turn it on, integrates the [Zotify](https://github.com/Googolplexed0/zotify)
engine through [librespot-java](https://github.com/orymizak/librespot-java).

## Features

- Local and USB library (MediaStore and SAF folders)
- Navigation built for the remote's D-pad, touch also supported
- Queue, history, favorites, playlists and sleep timer
- Full-screen cover art and dynamic cover
- Interface in English, Spanish and Portuguese; adjustable interface size
- Zotify integration, in Settings › Advanced (off by default)
- New-version notices inside the app

## Requirements

- Android TV 7.0 (API 24) or later; ARMv7 or ARM64
- Reference device: Sony BRAVIA VU3 (Android 11)
- For the optional integration: an old Spotify Premium account (see the warning above)

## Installation and updates

Download the `.apk` from [Releases](https://github.com/orymizak/directo-zfy/releases) and check it
against `SHA256SUMS`. On Android TV, allow installs from unknown sources for the file manager or
browser you use. From then on the app tells you when a new version is out and installs it from
Settings › General › *Check for updates now*.

## Build

JDK 17 and Android SDK (compileSdk 34).

```bash
./gradlew assembleDebug
./gradlew assembleRelease   # R8; sign before installing
```

- UI strings come from `scripts/i18n/strings.py`: edit it and run
  `python3 scripts/i18n/strings.py`. Don't edit `res/values*/strings.xml` by hand.
- librespot-java comes from the fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  through JitPack. With `librespotLocal=true` in `gradle.properties` a clone in `./librespot-java/` is
  used instead, installed with `mvn -q -pl lib -am -DskipTests install`.

### Publishing a version

1. Bump `versionName` and `versionCode` in `app/build.gradle`.
2. Sign the release APK, always with the same key.
3. Create the release with tag `vX.Y.Z` and attach the `.apk` and its `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).

## Credits and license

Directo Zfy is released under [GPL-3.0](LICENSE). Components and licenses are listed in
[`LICENCIAS.md`](LICENCIAS.md); in particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, zlib license
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork maintained at [orymizak/librespot-java](https://github.com/orymizak/librespot-java))

## Disclaimer

Directo Zfy is not affiliated with or endorsed by Spotify. The
[Zotify disclaimer](https://github.com/Googolplexed0/zotify#disclaimer) applies to the terms of use
of the integration.
