<div align="center">

# YTXTube

<img src="docs/icon.png" width="200" alt="YTXTube Icon" />

<br/>

**A lightweight (~4.25 MB) YouTube client for Android with a clean, YouTube-style interface, ad-free playback, Shorts, SponsorBlock, downloads, and background play.**

[![Version](https://img.shields.io/badge/Version-2.3.6.37-E50914?style=flat-square&logo=android&logoColor=white)](https://github.com/karimslimany/YTXTube/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/karimslimany/YTXTube/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPLv3-blue.svg?style=flat-square)](LICENSE)

<br/>

[**Download Latest APK**](https://github.com/karimslimany/YTXTube/releases/latest)

</div>

---

This is Karim's personal fork of [YTXTube](https://github.com/Koustubh12345/YTXTube), reshaped around the original YouTube look and feel: a flat bottom bar, an uncluttered player, and Shorts that match YouTube's own layout and icons.

## Features

- **YouTube-style UI** - Flat, simple design matching the original app, including the Shorts player and icon column
- **Original audio** - Videos play in their original language, never an automatic English dub
- **Account sign-in & history** - Watch history saved to your YouTube account, not only on the device
- **Speed & quality pills** - Dynamic rounded controls in the player; speeds 1×, 1.5×, 2×, 2.5×, 2.7×, 3×, plus long-press for 2×
- **Smart quality** - Best quality on Wi-Fi, optional 480p cap on mobile data, adaptive bitrate for videos and Shorts
- **Shorts** - Full-screen vertical feed with likes, comments sheet, save, share, and background audio
- **SponsorBlock** - Automatic skipping of sponsored segments
- **Downloads** - Video and audio downloads with a Play Next queue
- **Background & PiP** - Background playback and Picture-in-Picture
- **Battery & heat saver** - Always-on efficiency measures for long sessions
- **In-app updater** - Updates straight from this fork's [releases](https://github.com/karimslimany/YTXTube/releases/latest), with release notes and SHA-256 verification
- **Search & explore** - Search, channels, playlists, community posts, and suggested videos

---

## Download

[**Download Latest APK**](https://github.com/karimslimany/YTXTube/releases/latest)

> **Version 2.3.6.37** · Android 7.0+ · ~4.25 MB · One universal APK for phones and tablets.

Release builds are signed with a private key held only in GitHub Secrets; no keystore or passwords are committed to this repository. Each release publishes the APK's SHA-256 checksum in its notes.

---

## Build

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/`. Release signing reads four environment variables (`YTXTUBE_KEYSTORE_BASE64`, `YTXTUBE_KEYSTORE_PASSWORD`, `YTXTUBE_KEY_ALIAS`, `YTXTUBE_KEY_PASSWORD`); without them the release build fails by design. Debug builds need no secrets:

```bash
./gradlew :app:assembleDebug
```

---

## Credits

- Upstream project: [YTXTube](https://github.com/Koustubh12345/YTXTube)
- Extraction: [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)
- Some ideas and techniques were adapted from [FlashTube](https://github.com/JustaThinker/FlashTube)

---

## Disclaimer

YTXTube is an independent, open-source project and is **not affiliated with or endorsed by Google LLC or YouTube**. All content is streamed directly from YouTube's servers for personal, educational use. Provided "as is" under the GPL-3.0 license without warranty; users are responsible for complying with YouTube's Terms of Service and applicable copyright laws.

---

## License

Licensed under GPLv3. See [LICENSE](LICENSE).
