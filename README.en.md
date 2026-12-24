[简体中文](README.md) | [English](README.en.md)

# saki-PocketKit

<p align="center"><img src="docs/brand/saki-pocketkit-logo.png" width="720" alt="saki-PocketKit"></p>

One app with four tools: **VideoCut (video)**, **FileGet (files)**, **Livehub (live)**, and **PicLab (images)**. Switch modes from the top bar; each mode has its own tabs, history, and appearance settings. All data stays on the device.

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-3DDC84.svg)](docs/developer-guide.md)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey.svg)](docs/developer-guide.md)
[![Release](https://img.shields.io/github/v/release/cysakiovo/saki-PocketKit?label=Release&color=ff69b4)](https://github.com/cysakiovo/saki-PocketKit/releases)

- App name / application ID: `saki-PocketKit` / `com.saki.pocketkit` (source namespace remains `com.saki.videocut`)
- Runtime: Android 7.0 (API 24) and above, `arm64-v8a` only
- Stack: Kotlin + Jetpack Compose + Media3 + OkHttp + Gson + ncnn

## Four modes

| Mode | Tabs | What it does |
| --- | --- | --- |
| VideoCut | Home / Local / History | Video link parsing, image-text post extraction (dedicated page / save images), online preview, complete MP4 download, subtitles, editing, frame interpolation, enhancement |
| FileGet | Extract / Downloads / History | Extract direct links, queued downloads, pause/resume/retry, resumable transfer, download history |
| Livehub | Discover / Favorites / History | 34 live sources with recommendations / search / areas; official web login, Cookie and OAuth accounts; M3U import and m3u8 / flv playback |
| PicLab | Gallery / Edit / Batch | Crop, rotate, flip, resize, convert, clear EXIF, batch processing |

See the [user guide (Chinese)](docs/user-guide.md) for details, boundaries, and unsupported cases.

## Current release and signing migration (read first)

The current official release is **2.4.1** (versionCode 13; fixes the back hierarchy and first-back behavior on Settings / Personalize / Account / Profile, fixes the Huya / Douyin web-login pages and sign-in popups, and ships kernel 1.2.0 after an online audit with fixes for Tencent short-video URLs and Huya areas / search; the login expansion and image-text extraction remain experimental). The previous official release is **2.4.0** (versionCode 12); 2.1.3 was the transition release for the signing migration. See [CHANGELOG.md](CHANGELOG.md) for the full history.

- Releases up to 2.1.2 were signed with a publicly known debug test key. **Do not trust that legacy signing identity**; do not install old builds or modified packages from group chats, file-sharing sites, or third-party mirrors.
- Starting with 2.1.3, in-app updates verify an offline-signed update manifest and recognise the new release certificate. 2.1.3 itself is still signed by the legacy key so that it can overwrite 2.1.2.
- **2.2.0** is signed by the new release key and includes Android 9+ APK v3 key rotation. Android 9+ can update in-app from 2.1.3 and switch to the new signing identity at the OS level. Android 7/8 do not support v3 rotation; to keep working on those systems, 2.2.0 still carries a v2 signature made with the legacy certificate, so the OS-level signing identity there remains legacy (the signed update manifest from 2.1.3 onward still applies).
- The default update source is still a mirror; integrity now comes from the signed manifest and SHA-256. **Download only from the [official Releases](https://github.com/cysakiovo/saki-PocketKit/releases)** and verify the published SHA-256.

## Download and install

1. Open [Releases](https://github.com/cysakiovo/saki-PocketKit/releases), download the latest APK, and verify its SHA-256.
2. The APK contains `arm64-v8a` only (64-bit ARM phones). Allow installation from unknown sources on first install.
3. Users on 2.1.2 or earlier should follow the Release instructions to install 2.1.3 first, then 2.2.0. Android 7/8 signing limitations apply as above.
4. Source builds, CI, and tests are described in the [developer guide (Chinese)](docs/developer-guide.md). Builds are performed in GitHub Actions only.

## Support scope

- Video mode: 20 dedicated parser implementations: **14 verified mainland-China platforms** plus **6 experimental overseas platforms** (YouTube, X, TikTok, Instagram, Facebook, Vimeo; all require your own proxy).
- Live mode: 34 live sources (32 in-app + 2 browser-only), with recommendations, search, areas, M3U import and direct streams. The Accounts page offers official web login for Bilibili / Douyu / Huya / Douyin / Kuaishou / YY (Bilibili keeps native QR), Google OAuth for YouTube and Twitch OAuth for Twitch when the maintainer configures OAuth clients, and pasted Cookies as fallback. See [Live account login (Chinese)](docs/live-login.md) for capabilities, configuration and limits; newly added platforms remain experimental.
- YouTube's `n` parameter and PO token are not implemented; overseas parsers have not been verified on real-device networks. Do not treat experimental parsers as verified features.
- See the [support matrix (Chinese)](docs/support-matrix.md) and [FAQ (Chinese)](docs/faq.md).

## Screenshots

Real-device screenshots from 2.1.2 (UI unchanged in 2.1.3); taken with a plain light background and no personal settings.

| Splash | App icon |
| --- | --- |
| ![Splash](docs/screenshots/2.1.2/splash-strip.jpg) | ![Icon](docs/screenshots/2.1.2/icon.jpg) |
| VideoCut | FileGet |
| ![VideoCut](docs/screenshots/2.1.2/video.jpg) | ![FileGet](docs/screenshots/2.1.2/fileget.jpg) |
| Livehub | PicLab |
| ![Livehub](docs/screenshots/2.1.2/livehub.jpg) | ![PicLab](docs/screenshots/2.1.2/piclab.jpg) |

More screenshots are in [docs/screenshots](docs/screenshots/).

## Privacy and security

- Everything stays on-device: SESSDATA, history, appearance settings, and downloaded or exported media are not uploaded or measured. See [PRIVACY.md](PRIVACY.md).
- Report vulnerabilities privately as described in [SECURITY.md](SECURITY.md); do not post exploit details or credentials in public issues.
- Platform logos and trademarks belong to their respective owners and are used only to identify sources.

## Documentation

- [User guide (Chinese)](docs/user-guide.md)
- [Platform support matrix (Chinese)](docs/support-matrix.md)
- [FAQ (Chinese)](docs/faq.md)
- [Developer guide (Chinese)](docs/developer-guide.md)
- [Update manifest format](docs/update-manifest.md)
- [Release and signing migration process](docs/release-process.md)
- [Changelog](CHANGELOG.md) · [Third-party licenses](THIRD_PARTY_LICENSES.md) · [Borrowed sources](docs/BORROWED.md)

## License

Original source code is licensed under GNU General Public License v3.0 (SPDX: `GPL-3.0-only`) since 1.8.0: free to use, modify, and distribute, including commercial use; modified distributions must be released under the same terms. Versions up to 1.0.1 remain under the MIT license they were released with. Third-party licenses are in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

Found a bug or want a feature? Open an [issue](https://github.com/cysakiovo/saki-PocketKit/issues) or read [CONTRIBUTING.md](CONTRIBUTING.md).
