<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme/hero-dark.png">
  <img src=".github/readme/hero-light.png" alt="Hotaru: your library, on a giant screen. The home screen shows a featured episode with Resume and Details, and Continue Watching below.">
</picture>

<p align="center">
  <a href="https://github.com/Anthonyy232/Hotaru/releases/latest"><img src="https://img.shields.io/github/v/release/Anthonyy232/Hotaru?style=flat-square" alt="Latest release"></a>
  <a href="https://github.com/Anthonyy232/Hotaru/releases"><img src="https://img.shields.io/github/downloads/Anthonyy232/Hotaru/total?style=flat-square" alt="Total downloads"></a>
  <a href="https://github.com/Anthonyy232/Hotaru/actions/workflows/checks.yml"><img src="https://img.shields.io/github/actions/workflow/status/Anthonyy232/Hotaru/checks.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Anthonyy232/Hotaru?style=flat-square" alt="License"></a>
</p>

<p align="center">
  <a href="https://www.meta.com/experiences/hotaru/1500675923122825/"><img src="https://img.shields.io/badge/Meta%20Horizon%20Store-111111?style=for-the-badge&logo=meta&logoColor=white" alt="Meta Horizon Store"></a>
  <a href="https://github.com/Anthonyy232/Hotaru/releases/latest"><img src="https://img.shields.io/badge/GitHub%20Releases-111111?style=for-the-badge&logo=github&logoColor=white" alt="GitHub Releases"></a>
  <a href="https://anthonyy232.github.io/Hotaru/"><img src="https://img.shields.io/badge/Website-111111?style=for-the-badge" alt="Website"></a>
</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme/feature-browse-dark.png">
  <img src=".github/readme/feature-browse-light.png" alt="01. Browse in a window. A Movies library as a grid of posters, with a sort button and Unplayed and Favorites filters, and the tab bar beside the window.">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme/feature-player-dark.png">
  <img src=".github/readme/feature-player-light.png" alt="02. Every track, in reach. The player's control bar with a seek bar and chapter marks, and above it a panel for audio tracks, subtitle tracks, speed and subtitle delay.">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme/feature-cinema-dark.png">
  <img src=".github/readme/feature-cinema-light.png" alt="03. A cinema to yourself. A large screen with subtitles in a dimmed room, and under it a Cinema panel with Recenter, a screen size slider at 6.0 m, and Surroundings set to Dimmed.">
</picture>

The images above are renders drawn from the app's own colours and layout, with invented titles.

## Connecting a server

Hotaru lists the Jellyfin servers it finds on your network, and you can add one by address, such as `192.168.1.10:8096` or `https://jellyfin.example.com`. Plain `http` works, as does `https` with a certificate authority you have installed on the headset.

Sign in by picking a user and entering the password, or with **Quick Connect**: Hotaru shows a code, and you enter it in Jellyfin on your phone or computer. Sign-ins are stored encrypted on the headset.

## Watching

Home features one item to resume or play, then Continue Watching, Next Up and the latest additions to each library. Movies, shows, home videos, music videos, collections, playlists and mixed folders each get a tab; music, books, photos and live TV are not shown. Everything works with hands or controllers.

Files play directly when the headset can decode them, and the server converts the rest. Styled ASS subtitles keep their fonts, positioning and animation. Intros, credits, recaps and previews can be skipped automatically, offered as a button, or left alone. Playback pauses when you take the headset off, progress is reported to the server, and other Jellyfin clients can cast to Hotaru. The next episode starts after a short countdown you can skip or cancel, and after three in a row with no input Hotaru asks whether you are still watching.

## The cinema

**Watch in immersive** moves what is playing from the window to the cinema without restarting it, and **Watch in window** brings it back. Grab the screen to move and resize it; it stays where you leave it, even after Hotaru restarts, and **Recenter** puts it back in front of you, tilted to face you when you are lying down.

In the sideloaded APK the headset's boundary stays out of the cinema, so in **Dark** nothing warns you before you walk into something; the Store version shows the boundary as you near it. Side-by-side and top-and-bottom 3D plays in stereo. 180° and 360° videos surround you when the file name marks them, as with `vr180`, `360°` or `_180_sbs`, or has a plain `180` or `360` and the picture is square or one side is twice the other. **Watch in window** shows one flat if it was not meant to surround you.

## Install

**Updating from Hotaru 0.x to 1.0?** Connect to your server and sign in again. Hotaru 1.0 starts with default settings. Your library and watch history stay on your Jellyfin server.

Hotaru needs a Meta Quest 3 or 3S on Horizon OS v69 or newer, and a Jellyfin server on 12.0 or newer. Install it from the [Meta Horizon Store](https://www.meta.com/experiences/hotaru/1500675923122825/).

To sideload instead, download `hotaru-<version>.apk` from the [latest release](https://github.com/Anthonyy232/Hotaru/releases/latest). With developer mode on and the headset connected over USB, install it with `adb install -r hotaru-<version>.apk`, or use a sideloading tool such as SideQuest.

## Feedback

Report bugs in [issues](https://github.com/Anthonyy232/Hotaru/issues) and suggest features in [Discussions](https://github.com/Anthonyy232/Hotaru/discussions).

## License

Copyright (c) 2026 Anthony La.

Hotaru is licensed under the [Mozilla Public License 2.0](LICENSE), as every release has been, and comes with no warranty. It is an independent project, not affiliated with Jellyfin or Meta.
