<div align="center">
    <img width="200" height="200" src="assets/images/logo/logo.png" alt="PiliNara logo">
    <h1>PiliNara</h1>
</div>

<div align="center">

[中文](README.md) | English

![GitHub repo size](https://img.shields.io/github/repo-size/Starfallan/PiliNara)
![GitHub Repo stars](https://img.shields.io/github/stars/Starfallan/PiliNara)
![GitHub all releases](https://img.shields.io/github/downloads/Starfallan/PiliNara/total)

</div>

<div align="center">
    <p>A third-party Bilibili client built with Flutter</p>

<img src="assets/screenshots/510shots_so.png" width="32%" alt="PiliNara mobile screenshot" />
<img src="assets/screenshots/174shots_so.png" width="32%" alt="PiliNara mobile screenshot" />
<img src="assets/screenshots/850shots_so.png" width="32%" alt="PiliNara mobile screenshot" />
<br/>
<img src="assets/screenshots/main_screen.png" width="96%" alt="PiliNara desktop screenshot" />
<br/>
</div>

<br/>

> ### HDR / Dolby Vision fork (hapgam/PiliNara)
>
> This repository is an HDR-playback-enhanced fork of [Starfallan/PiliNara](https://github.com/Starfallan/PiliNara), synced with upstream `main` (base: **2.2.2**).
> It keeps all upstream features and adds **native HDR / Dolby Vision passthrough playback**: on HDR/DV detection, mpv is paused and a native ExoPlayer PlatformView outputs to a SurfaceView; Flutter still provides danmaku, controls and the rest of the UI.
> This release track carries only the HDR changes (plus the existing `majia` app-id switch and self-hosted update source); the private DLB pre-decode implementation used by the maintainer's personal build is not included.
> **Audio note**: under HDR passthrough, Dolby Atmos is decoded by ExoPlayer/FFmpeg and may sound different from the official Bilibili app; an optional `DlbAudioHook` extension point is kept in the source.
> The fork's [Releases](https://github.com/hapgam/PiliNara/releases) are also used as the **in-app update source**.
>
> **Every release ships two arm64 APKs** (same version and signature, only the application ID differs):
> - **Standalone (recommended)**: `com.example.pilinara.hdr` (upstream package name + `.hdr` suffix), asset `..._hdr_standalone_arm64-v8a.apk`; installs alongside Youku and the original PiliNara;
> - **Majia (legacy-compatible)**: `com.youku.phone`, asset `..._hdr_majia_arm64-v8a.apk`; keeps the ColorOS refresh-rate whitelist package name but conflicts with an existing Youku app.
>
> The built-in updater picks the asset for the installed package; legacy majia builds keep receiving the majia asset.
>
> See **[docs/HDR.md](docs/HDR.md)** for the module layout, build notes, DLB hook and known limitations.

## Download

Download a build from this fork's [Releases](https://github.com/hapgam/PiliNara/releases) (also the in-app update source), or clone the repository and build it locally.
Android APK asset names include the channel (`majia` / `standalone`) and `arm64-v8a` so the built-in updater can pick the matching package automatically.

### Third-Party Community Forks

Official builds and maintenance for the following platforms are not provided in this repository. Users may refer to these independently maintained community repositories:

- **HarmonyOS**: [dev4harmony/PiliNara](https://github.com/dev4harmony/PiliNara) — an independently maintained HarmonyOS port by [@dev4harmony](https://github.com/dev4harmony)
- **Linux ARM64**: [Pili++](https://github.com/xiaquwan1001/PiliPlusPlus) — an independently maintained fork by [@xiaquwan1001](https://github.com/xiaquwan1001) targeting Linux ARM64 desktops/tablets

> **Disclaimer**: The projects linked above are developed, built, and maintained independently by third parties and are not officially affiliated with or endorsed by this repository. This repository does not review their source code or release artifacts, provides no technical support for them, and assumes no responsibility or liability for their security, stability, availability, or maintenance. Use them at your own risk, and please direct any issues to the respective repositories.

## Disclaimer

PiliNara is a personal project developed for educational purposes, intended only for learning and testing. Please delete it within 24 hours of downloading.
All APIs used were collected from the official website. This project does not provide any cracked content.

Credit to the original project: [guozhigq/pilipala](https://github.com/guozhigq/pilipala).
Credit to the upstream project: [orz12/PiliPalaX](https://github.com/orz12/PiliPalaX).
Credit to the upstream project: [bggRGjQaUbCoE/PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus)
This repository makes more extensive changes. Thank you to the original authors for sharing their work as open source.

Thank you for using PiliNara.

## Acknowledgements

- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect)
- [flutter_meedu_videoplayer](https://github.com/zezo357/flutter_meedu_videoplayer)
- [media-kit](https://github.com/media-kit/media-kit)
- [dio](https://pub.dev/packages/dio)
- And others

## Star History

<a href="https://star-history.dera.page/#Starfallan/PiliNara">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://star-history.dera.page/svg?repos=Starfallan/PiliNara&theme=dark" />
   <source media="(prefers-color-scheme: light)" srcset="https://star-history.dera.page/svg?repos=Starfallan/PiliNara" />
   <img alt="Star History Chart" src="https://star-history.dera.page/svg?repos=Starfallan/PiliNara" />
 </picture>
</a>
