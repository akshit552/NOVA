<div align="center">

<img width="160" height="160" alt="Nova Logo" src="desktopApp/packaging/icons/AppIcon.png" />

<br>

<h1>Nova Desktop — YouTube Music Client</h1>


**A desktop YouTube Music Client, with aesthetics inspired by Apple Music.**

**Nova** is a cross-platform YouTube Music client for Windows, Linux, and Android, featuring unified Nova branding, restored native Windows caption animations and minimize/maximize controls, and a polished desktop and mobile listening experience.


<br/>

[![Latest release](https://img.shields.io/github/v/release/akshit552/Nova?label=release&style=for-the-badge&labelColor=0d1117&color=7C3AED)](https://github.com/akshit552/Nova/releases/latest)
[![Platforms](https://img.shields.io/badge/platform-Windows%20%C2%B7%20Linux%20%C2%B7%20Android-7C3AED?style=for-the-badge&labelColor=0d1117)](https://github.com/akshit552/Nova/releases)
[![GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-7C3AED?style=for-the-badge&labelColor=0d1117)](LICENSE)



[**Downloads**](#downloads) · [**Features**](#features) · [**Build**](#building-from-source) · [**Credits**](#credits--upstream)

</div>

> [!IMPORTANT]
> Nova (`1.10.4`) is maintained by Akshit Uikey at [github.com/akshit552/Nova](https://github.com/akshit552/Nova). You can find source code and pre-built builds on the [Releases](https://github.com/akshit552/Nova/releases) page.




<div align="center">

<h2 id="features">✨ Highlights</h2>



<table>
  <tr>
    <td width="50%" valign="top">

#### 🎵 Playback & Audio
- **YouTube Music streaming** — search, browse, and play music directly from YouTube Music.
- **Lossless & Hi-Res audio** — enjoy FLAC and ALAC from supported module sources.
- **Next-Generation AutoMix** — AI-assisted beat and vocal analysis for intelligent song transitions.
- **Gapless playback & Crossfade** — seamless transitions between tracks.
- **Advanced audio controls** — equalizer, playback settings, and customizable audio output.
- **Music Videos** — switch between audio and music video playback.
- **Offline downloads** — download individual tracks and entire playlists.
- **Local music library** — play and organize music stored on your device.
- **Best Part** — jump directly to the most replayed section of a song.

#### 🔗 Connectivity & Synchronization
- **Cross Control** — remotely control and transfer playback between desktop and Android Nova / Connect clients.
- **Secure device pairing** — encrypted communication, automatic discovery, PIN and QR pairing.
- **Google Drive Backup & Restore** — synchronize listening history, statistics, and Replay data across desktop and Android clients.
- **Local Backup & Restore** — export and import your data through portable JSON files.
- **Google account integration** — access personalized YouTube Music content.
- **Spotify integration** — access your Spotify library and import playlists.
- **Last.fm & ListenBrainz scrobbling** — keep track of your listening activity (including custom ListenBrainz-compatible endpoints).
- **Extensible module sources** — customize supported music sources and integrations.

    </td>
    <td width="50%" valign="top">

#### 🎨 Design & Listening Experience
- **Apple Music-inspired interface** — a refined desktop experience inspired by Apple Music for macOS.
- **Immersive Artist Motion** — animated artist backgrounds, adaptive colors, and artist wordmarks.
- **Animated album artwork & Spotify Canvas** — bring your music to life with motion visuals.
- **Advanced synchronized lyrics** — animated word-level lyrics, translation, and romanization.
- **Classic & Centered Player layouts** — customize your fullscreen listening experience.
- **Dynamic mesh gradients** — immersive backgrounds generated from artwork colors.
- **Floating Player** — elegant playback controls with integrated lyrics and queue access.
- **Picture-in-Picture** — enjoy supported music visuals while using other applications.
- **Appearance customization** — light and dark themes, typography, blur, and visual effects.

#### 💻 Desktop & Library Experience
- **Designed for Windows & Linux** — desktop-focused layouts and platform integrations.
- **Native Windows title bar** — integrated window controls with restored Windows minimize/maximize animations and modern desktop styling.
- **Personalized Radio & Supermix** — discover music through personalized stations and recommendations.
- **Nova Replay** — explore listening history, top songs, artists, albums, genres, and statistics.
- **Organized music library** — dedicated tabs for playlists, albums, artists, and subscriptions.
- **Quick Search** — instantly find music with `Ctrl+K`.
- **Keyboard shortcuts** — access playback and navigation controls, with `Ctrl+/` for the shortcut guide.
- **Native media controls** — control playback through your operating system.
- **Unified Video Engine** — shared rendering architecture for animated artwork, Canvas, music videos, and Picture-in-Picture.
- **Smart Memory Management** — adaptive cache management and native resource optimizations.
- **Free & Open Source** — transparent, community-driven development under GPLv3.

    </td>
  </tr>
</table>

</div>

<div align="center">

<h2 id="downloads">Downloads &amp; Installation</h2>

</div>

Check the [Releases](https://github.com/akshit552/Nova/releases) page (or jump straight to the [Latest Release](https://github.com/akshit552/Nova/releases/latest)) for pre-built installers and APKs:

| Platform | File | Notes |
| --- | --- | --- |
| **Windows 10 / 11 (64-bit)** | `Nova-Windows-Setup-1.10.4.exe` | Per-user Windows installer (no admin required) |
| **Android (Most Phones — Recommended)** | `Nova-Android-Modern-Phones-64bit-1.10.4.apk` | Smaller & faster APK for modern 64-bit phones/tablets |
| **Android (All Devices)** | `Nova-Android-All-Devices-1.10.4.apk` | Universal APK — works on every Android device |
| **Android (Older 32-bit Phones)** | `Nova-Android-Older-Phones-32bit-1.10.4.apk` | For older 32-bit ARM phones |
| **Android (Chromebooks / Emulators)** | `Nova-Android-PC-Emulator-x86_64-1.10.4.apk` | For Android emulators, WSA, and x86_64 Chromebooks |
| **Android TV / Google TV** | `Nova-Android-TV-1.9.apk` | Dedicated Android TV / Google TV build (v1.9) |

<div align="center">

<h2 id="building-from-source">⚙️ Build from source</h2>

</div>

**Requirements:** Java 21 and Git.

Windows (PowerShell):

```powershell
.\gradlew.bat :desktopApp:run
```

Linux:

```bash
./gradlew :desktopApp:run
```

</div>
<div align="center">

<h2 id="credits--upstream">📜 Credits and license</h2>

</div>

**Nova** is maintained by **Akshit Uikey** ([github.com/akshit552](https://github.com/akshit552)) with **Akshat Sharma**, together with contributors from the open-source community.

<div align="center">

<h2 id="license">License</h2>
<div align="center">

<div align="left">
Nova is distributed under the **[GNU General Public License v3.0](LICENSE)**.

You are free to use, study, modify, and redistribute the GPL-covered source code under the terms of the license. Distributed modifications must comply with the applicable GPL requirements.

Third-party libraries, fonts, artwork, and other assets may be subject to their own licenses and usage restrictions.

<div align="left">

<div align="center">
<h2 id="features">Disclaimer & Legal Notice</h2>
<div align="left">

Nova is an independent, community-driven third-party audio player and client. It is **not** associated with Google LLC, YouTube Music, Deezer, Telegram, or any of their parent companies.

* **No Media Hosting:** Nova does not host, upload, or store copyrighted music files. It operates strictly as an interface to scan local device storage or stream media directly from public, public-facing, or user-authenticated APIs.
* **Fair Use & API Usage:** This software is created solely for personal research, educational, and fair-use purposes. The user is entirely responsible for ensuring their usage aligns with their local copyright laws and YouTube Terms of Service.
* **No Ad-Blocking Guarantee:** While Nova focuses on providing a clean listening environment, it does not guarantee permanent bypasses or modifications to commercial third-party platform conditions.
* **Copyleft:** Nova is free software under the GPLv3. The license does not let anyone forbid others from selling or redistributing copies, but any distribution must come with the Corresponding Source under the same license
