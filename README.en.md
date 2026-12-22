[简体中文](README.md) | [English](README.en.md)

# saki-PocketKit

<p align="center"><img src="docs/brand/saki-pocketkit-logo.png" width="720" alt="saki-PocketKit"></p>


One app (display name **saki-PocketKit** since 1.8.0), four modes: **VideoCut (video)**, **FileGet (files)**, **Livehub (live)**, **PicLab (images)**. Switch modes from the top bar; each mode has its own three bottom tabs, and every file and setting stays on the device.

The source is public under the GNU General Public License v3.0 (SPDX: GPL-3.0-only): you may use, modify and redistribute it, including commercially; if you distribute a modified version, you must publish its source under the same terms.

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-3DDC84.svg)](docs/developer-guide.md)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey.svg)](docs/developer-guide.md)
[![Release](https://img.shields.io/github/v/release/cysakiovo/saki-PocketKit?label=Release&color=ff69b4)](https://github.com/cysakiovo/saki-PocketKit/releases)

- App name / package: `saki-PocketKit` / `com.saki.videocut` (same package id as 1.7.0, upgrade in place)
- Runs on: Android 7.0 (API 24) and above, `arm64-v8a` only
- Stack: Kotlin + Jetpack Compose + Media3 1.5.1 + OkHttp + Gson + ncnn (native inference layer)

## Four modes

| Mode | Title | Three tabs | What it does |
| --- | --- | --- | --- |
| Video | VideoCut | Home / Local / History | Paste a link to parse, preview online, download a complete MP4, extract subtitles, edit locally, interpolate and upscale |
| Files | FileGet | Extract / Downloads / History | Paste a share link or a direct link to extract files, queue downloads, review download history |
| Live | Livehub | Discover / Favorites / History | Browse and favorite live channels, replay watch history |
| Images | PicLab | Gallery / Retouch / Batch | Crop, rotate, flip, resize, convert format, strip EXIF, batch processing |

The order is fixed: Video → Files → Live → Images. Switching modes does not restart the app or clear any history, and background tasks keep running.

## Table of contents

- [Four modes](#four-modes)
- [Highlights](#highlights)
- [Screenshots](#screenshots)
- [Supported platforms](#supported-platforms)
- [Installation](#installation)
- [How to use (four modes)](#how-to-use-four-modes)
- [Not yet tested on a device (1.8.0)](#not-yet-tested-on-a-device-180)
- [FAQ](#faq)
- [Privacy and statements](#privacy-and-statements)
- [Project structure](#project-structure)
- [Build from source](#build-from-source)
- [Credits](#credits)
- [Changelog summary](#changelog-summary)
- [License](#license)
- [Looking for feedback](#looking-for-feedback)
- [Give it a Star](#give-it-a-star)

## Highlights

1. **One-tap parsing**: paste a link and the platform is detected automatically — 20 dedicated platform parsers + generic web parsing + WebView fallback.
2. **Multi-part and quality**: every available quality is listed; multi-part videos can be picked one by one or ticked and downloaded in batch.
3. **Online preview**: play right after parsing, no need to download first.
4. **Complete MP4 downloads**: DASH audio and video tracks are merged locally without loss; HLS (m3u8) is downloaded segment by segment; direct links are downloaded as they are.
5. **Subtitle extraction**: uses the official bilibili subtitle API, pick a track, then copy it or download a txt file.
6. **Local editing**: trim, crop, rotate, mirror, color, speed, volume, mute, watermark, multi-segment concat, frame capture, audio extraction.
7. **Frame interpolation and upscaling**: RIFE v4.6 interpolation at any point in time + Real-ESRGAN upscaling; the models ship inside the APK and results are saved as new files.
8. **History and recent parses**: parse records can be searched, copied as links, previewed online and deleted; "Recent" on the home page jumps back to the detail page.
9. **Customizable look**: solid / gradient / custom image backgrounds, theme and accent colors, dark mode, immersive full screen, bottom navigation or a collapsible sidebar.
10. **In-app updates**: three sources (domestic mirror / GitHub direct / Aliyun OSS fallback), resumable downloads, SHA-256 verification.
11. **English / Japanese UI**: switch the interface language in Settings (follow system / 简体中文 / English / 日本語); a few developer-facing texts such as parser error details remain in Chinese.
12. **Updatable download parser kernel**: the 20 platform parsers plus the generic / WebView fallbacks form a separate kernel. Update it from Settings manually or automatically from GitHub Releases (stable / preview channels), or use "Update kernel and retry" after a parse failure. Packages are checked by SHA-256, signing certificate and API compatibility, with automatic fallback to the built-in kernel.

Editing, interpolation and upscaling always export to a new file; the original video is never modified or deleted.

## Screenshots

The 2.1.2 screenshots below were taken on an OPPO K12 (Android 16). They use the light theme with a solid background for the public docs; the user's custom background is not shown, and test history was cleared.

### 2.1.2 real-device screenshots

| Splash: wordmark rising → complete | App icon (system app info) |
| --- | --- |
| ![Splash](docs/screenshots/2.1.2/splash-strip.jpg) | ![App icon](docs/screenshots/2.1.2/icon.jpg) |
| VideoCut | FileGet |
| ![VideoCut home](docs/screenshots/2.1.2/video.jpg) | ![FileGet home](docs/screenshots/2.1.2/fileget.jpg) |
| Livehub | PicLab |
| ![Livehub](docs/screenshots/2.1.2/livehub.jpg) | ![PicLab](docs/screenshots/2.1.2/piclab.jpg) |
| In-app update (2.1.1 → 2.1.2, OSS source) | Up to date |
| ![Update dialog](docs/screenshots/2.1.2/update-dialog.jpg) | ![Up to date](docs/screenshots/2.1.2/update-checked.jpg) |

See [docs/screenshots/2.1.2/README.md](docs/screenshots/2.1.2/README.md) for the verification notes and [parse.jpg](docs/screenshots/2.1.2/parse.jpg) for a real Bilibili parse.

### Older screenshots (1.5.0, archived)

These show the older video mode and settings pages and are kept for reference only; the old branding, version numbers and some settings no longer match the current release.

| Home | Platform picker |
| --- | --- |
| ![Home](docs/screenshots/01-home-parse.jpg) | ![Platform picker](docs/screenshots/02-platform-picker.jpg) |
| Local files | History |
| ![Local files](docs/screenshots/05-files.jpg) | ![History](docs/screenshots/10-history.jpg) |
| Profile | About |
| ![Profile](docs/screenshots/11-profile.jpg) | ![About](docs/screenshots/17-about-dev-note.jpg) |
| Personalization | Personalization · Background |
| ![Personalization](docs/screenshots/12-personalize.jpg) | ![Personalization · Background](docs/screenshots/13-personalize-bg.jpg) |
| Settings | Settings · background tasks and diagnostics |
| ![Settings](docs/screenshots/18-settings.jpg) | ![Settings · background tasks and diagnostics](docs/screenshots/19-settings-tasks.jpg) |
| Custom image background · Home | Custom image background · Local files |
| ![Custom image background · Home](docs/screenshots/20-home-custom-bg.jpg) | ![Custom image background · Local files](docs/screenshots/21-files-custom-bg.jpg) |

## Supported platforms

Parsing pipeline: dedicated parser → generic web parsing (og:video / JSON-LD / direct link sniffing) → WebView sniffing (m3u8 / mp4) → a readable reason when everything fails.

| Platform | Method | Notes |
| --- | --- | --- |
| bilibili | Dedicated parser | BV id / av id / b23.tv short link / multi-part links; HD and subtitles need SESSDATA |
| Kuaishou | Dedicated parser | Cloud IPs are often blocked by risk control; home broadband is expected to work |
| Douyin | Dedicated parser | Streams taken from the share page SSR; 1080p / 720p / 540p watermark-free direct links confirmed; image posts and live replays are not supported |
| Tencent Video | Dedicated parser | Confirmed working |
| iQIYI | Dedicated parser | Confirmed working |
| Youku | Dedicated parser | Confirmed working, occasional risk control on cloud IPs |
| Mango TV | Dedicated parser | Confirmed working |
| Sohu Video | Dedicated parser | Confirmed working, including www.sohu.com article and video pages |
| Weibo | Dedicated parser | Confirmed working |
| Haokan Video | Dedicated parser | Confirmed working |
| Yangshipin (CCTV) | Dedicated parser | Confirmed working, supports the new VIDA pages and album paging |
| Pipixia | Dedicated parser | Confirmed working, the selected quality shows the real file size |
| AcFun | Dedicated parser | Confirmed working |
| Zhihu | Dedicated parser | Confirmed working |
| YouTube | Dedicated parser | **Bring your own proxy**; signatureCipher deobfuscation is implemented but only checked against offline fixtures, not on a real device; the n parameter and PO token are not implemented |
| X (Twitter) | Dedicated parser | **Bring your own proxy**; multiple videos in one post are modelled as parts and can be batch downloaded |
| TikTok | Dedicated parser | **Bring your own proxy**; written from open source implementations, not verified |
| Instagram | Dedicated parser | **Bring your own proxy**; written from open source implementations, not verified |
| Facebook | Dedicated parser | **Bring your own proxy**; written from open source implementations, not verified |
| Vimeo | Dedicated parser | **Bring your own proxy**; written from open source implementations, not verified |
| Other web pages | Generic parsing + WebView fallback | If an m3u8 / mp4 stream can be sniffed it can be downloaded; no guarantee |
| WeChat Channels / Douyin Jingxuan (Qingtao) / Fanqie Short Drama / Hongguo Short Drama | Not supported | A readable reason is shown: login state, signature or DRM encrypted stream |

Notes:

- Parsing relies on the public interfaces of each platform, so a platform redesign or a change in risk control can break it. That is an expected limitation.
- Xigua Video, Xiaohongshu, Quanmin Short Video and Miaopai have no dedicated parser; they fall back to generic parsing / WebView and the success rate is not guaranteed.

## Installation

### Option 1: download the APK

1. Open the [Releases](https://github.com/cysakiovo/saki-PocketKit/releases) page and download `saki-PocketKit-<version>-debug.apk`. Since 2.0.0 the application id is `com.saki.pocketkit`, which is not compatible with older builds: uninstall first.
2. The APK contains `arm64-v8a` only, so make sure your phone is 64-bit ARM (almost every mainstream phone from the last few years is).
3. The first install needs "install unknown apps" allowed in system settings; you can turn it off again right after installing.
4. Later upgrades can be installed over the old version; history, downloaded files, appearance settings and SESSDATA are kept.

> Since 0.0.6 the applicationId is `com.saki.videocut`; 0.0.5 and earlier used `com.meow.bilicut`, and the two do not overwrite each other. Upgrading from 0.0.5 or earlier requires uninstalling the old app first; history, downloads, appearance settings and SESSDATA are not migrated.

If the v1.0.0 asset is not on the Releases page yet, build from source as described below.

### Option 2: build from source

See [Build from source](#build-from-source); the full guide (including the NDK / CMake native layer) is in [docs/developer-guide.md](docs/developer-guide.md).

## How to use (four modes)

The full walkthrough for all four modes (what it does / how to use / current limits) is in [docs/user-guide.md](docs/user-guide.md). The shortest path for each mode:

### Video mode (VideoCut)

1. **Paste the link**: open "Home" and paste a video link into the input box (a video link, a BV id or an av id all work). bilibili additionally accepts b23.tv short links and multi-part links.
2. **Pick a platform or let it auto-detect**: the small square left of the input box is the platform selector and defaults to auto-detect; tap it to open the platform panel and force a specific parser, and tap "Auto detect" at the bottom of the panel to go back to the default.
3. **Parse**: tap "Parse". On success the video detail card appears below; on failure a readable reason is shown.
4. **Pick parts and quality**: in the detail card you can switch the current part, tick several parts and use "Download selected" for a batch; greyed-out qualities need a login state, and tapping one opens the SESSDATA guide.
5. **Preview / download**: tap "Online preview" to play right away; tap "Download MP4" for the current part or "Download selected" for a batch; "Download cover" saves the cover image.
6. **Local files**: switch to the "Local" tab and use "Import" to bring in videos / audio / images from the phone. Video entries offer "Play", "Edit", "Interpolate / upscale", "Save to gallery" and "Delete"; files that were not downloaded completely are marked red with a "file incomplete" hint.
7. **Editing**: local video → "Edit". The bottom tabs are, in order: trim (in / out points), frame (aspect crop / rotate / horizontal mirror / output resolution), color (brightness / contrast / saturation), speed and audio (playback speed / volume / mute), watermark, concat; "Export video" sits in the top right corner, and the overflow menu has "Capture current frame" and "Extract audio".
8. **Interpolation / upscaling**: local video → "Interpolate / upscale". Check the detected duration / resolution / frame rate first, then set the target frame rate (24–120, must be higher than the source) and the upscale factor (1.5x / 2.0x, can be off); run "Micro benchmark (10 frames)" or tick "First 5 seconds only" to preview before tapping "Start". The result is saved as a new file and can be saved to the gallery or sent to the editor.
9. **Subtitle extraction**: home video detail → "Extract subtitles" (bilibili only for now, and SESSDATA must be filled in under "Profile" first, otherwise the list is empty). Pick a track in the dialog, then "Copy" or "Download txt".
10. **History**: switch to the "History" tab to search by title / BV id / uploader / link, use "Copy link", "Online preview" or "Delete" on a single record, or "Clear" everything; tapping an entry in "Recent" on the home page jumps back to the detail card.
11. **Personalization**: "Profile" → "Personalization". You can set the background (solid / gradient / custom image, with blur and scrim), card and bar opacity, theme and accent colors (they can be picked automatically from the background), dark mode, immersive full screen, player detail card opacity, and the navigation style (bottom bar / collapsible sidebar).
12. **Updates**: "Profile" → "App version". Tap "Check for updates" and pick a source under "Update source": domestic mirror / GitHub direct / Aliyun OSS. When a new version exists a dialog shows the release notes and the APK size; the download is resumable and the system installer is launched after the checksum passes.

### Files mode (FileGet)

1. Switch to "FileGet" → "Extract": paste a link or a whole block of shared text, tap "Extract", confirm the detected files and add them to the download queue.
2. "Downloads": progress and speed, with pause / resume / retry / cancel; the slider on top sets concurrency (1–5, default 3).
3. "History": re-download, open, delete a single entry or clear all.

### Live mode (Livehub)

1. Switch to "Livehub" → "Discover": paste a room link (bilibili / Douyu / Huya) or a `.m3u8` / `.flv` direct link, then tap "Parse".
2. "Favorites": favorite the current room to play it with one tap next time; tap again to remove it.
3. "History": the most recently played rooms in reverse chronological order (up to 200), with replay, single delete and clear all.

### Images mode (PicLab)

1. Switch to "PicLab" → "Gallery" and pick one or more images; a single image goes straight to "Retouch".
2. In "Retouch" work through the panels: crop → transform (rotate / flip) → size → format → EXIF, with undo / redo at any time.
3. "Batch": confirm the operations and the target format, then export everything at once; file name, quality and EXIF handling can be changed before export, and the originals are never overwritten.

## Not yet tested on a device (1.8.0)

The 1.8.0 build has only been compiled and unit-tested on GitHub Actions. The following parts have **not been run on a real device**; if something misbehaves, check it against the expected behaviour first and then report it:

- **Photo mode**: the ported crop / gesture code originally ran on a higher SDK and a newer Compose version. This project is minSdk 24 with Compose 1.7.5, so crop-frame alignment, pinch zoom and rotation feel have not been compared on hardware.
- **Batch processing**: the chain that normalises EXIF orientation before placing a watermark, and duplicate-name files being suffixed with `(1)` by the gallery, are unverified.
- **Live mode**: Huya defaults to FLV (Media3 built-in FlvExtractor) and is unverified; if you get a black screen or no audio, switch to the HLS line. Douyu play URLs cannot be resolved (risk-control signature required), so only room info is shown. Bilibili live lines have not been stress-tested.
- **File mode**: resuming from a `.part` file after the process is killed, where MediaStore.Downloads actually lands on different vendor ROMs, and opening private-directory files with a file manager are all unverified.
- **Splash**: how the static splash and the short lines look on real hardware (especially 60 Hz panels and with reduce-animations on) has not been compared.
- **System integration**: the static splash first frame on Android 7 / 12 / 14, system-bar restoration after leaving the live full-screen player from landscape, the foreground-service notification for background downloads, and restoring the last mode and tab after the process is killed are all unverified on device.

## FAQ

**Q: Parsing failed, what should I do?**
A: First make sure the link opens normally in a browser, then try: switching networks (cloud IPs are more likely to be blocked by risk control), forcing the platform in the platform square on the home page, and filling in SESSDATA under "Profile" if you need bilibili HD or subtitles. Parsers depend on the public interfaces of each platform, so a platform redesign or risk control can break them — that is an expected limitation. If it still fails, join the chat group: QQ 1139161107 (the join verification must be the exact app name `saki-VideoCut`, case sensitive). **To be confirmed by the user**: the app display name is `saki-PocketKit` since 1.8.0; whether the QQ group verification name changes is up to the group owner, so this rule is left unchanged.

**Q: Why is bilibili limited to 480P?**
A: 1080P and above need a login state. Fill in the SESSDATA cookie from your browser on the "Profile" page and parse again; tap "Show" to double-check what you pasted.

**Q: Is SESSDATA uploaded anywhere?**
A: No. SESSDATA is stored only in the app data on your phone and is used only to prove the login state to the bilibili API. It is never uploaded to any server and never counted. Uninstalling the app or clearing its data in system settings removes it completely.

**Q: Overseas platforms do not parse?**
A: YouTube, X, TikTok, Instagram, Facebook and Vimeo need a proxy that you set up yourself; the app does not proxy for you. YouTube, TikTok, Instagram, Facebook and Vimeo are written from open source implementations and have not been verified on a real device network.

**Q: Interpolation is slow and the phone gets hot?**
A: Interpolation and upscaling are pure CPU inference (GPU is not enabled in the current build), so the time depends on resolution and target frame rate. Run "Micro benchmark (10 frames)" to see the per-frame cost, or tick "First 5 seconds only" to check the result; you can "Cancel" at any time while it runs. When the heat gets serious the app slows down automatically and pauses if needed.

**Q: A downloaded file says "file incomplete"?**
A: The download was interrupted, so playback will fail at the missing segment. Delete the file on the "Local" page and download it again.

**Q: Update failed / "less than 24 hours since the last OSS check"?**
A: The cooldown depends on the source — the repository route (domestic mirror / GitHub direct) has no cooldown and you can tap "Check for updates" any time; the Aliyun OSS trial has a read limit of one check per device per 24 hours (it resets automatically after you upgrade). If a download fails, switch to another source under "Update source"; a failing mirror falls back to OSS automatically. If the system does not allow "install unknown apps", the dialog will guide you to the settings page and then let you retry.

**Q: Why arm64-v8a only?**
A: The native inference layer (ncnn + RIFE / Real-ESRGAN) only ships prebuilt arm64 dependencies, and packaging other ABIs would double the size for no real benefit. 32-bit devices and x86 emulators cannot install the app.

## Privacy and statements

- **Stored on device only**: SESSDATA, parse history, appearance settings and all downloaded or exported media stay on the phone; nothing is uploaded or counted. The full text is in [PRIVACY.md](PRIVACY.md), and "Profile → About → Privacy policy" opens it inside the app.
- **Security notice**: on first launch the app shows a security notice; once you accept it, it will not ask again.
- **Vulnerability reports**: please do not post details in a public issue. Use GitHub private vulnerability reporting (<https://github.com/cysakiovo/saki-PocketKit/security/advisories/new>) or the QQ group, and never include any login credential. The full scope and response times are in [SECURITY.md](SECURITY.md).
- **Availability**: parsing depends on the public interfaces of each platform, so availability changes whenever platform policies change.
- **Nature of the project**: this is a personal project whose source is published under GPL-3.0-only — free to use, modify and redistribute, commercial use included; a modified version must be published under the same terms.
- **Platform icons**: the platform badges in the UI are the real icons of the respective apps, used only to show where a link comes from. Copyright and trademarks belong to their owners and this project claims no rights over them.

## Project structure

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/saki/videocut/` | Kotlin sources: `model` data models, `data` local storage, `bili` Bilibili specifics, `media` download/merge and editing, `enhance` frame interpolation and upscaling, `update` in-app updates, `kernelhost` download parser kernel updater and loader, `util` error classification / diagnostics export / locale, `ui` Compose screens and components |

| `app/src/main/java/com/saki/videocut/filemode/` `live/` `photo/` | Files / live / images mode UI and logic (FileModeHost / LiveModeHost / BatchScreen, etc.) |
| `app/src/main/java/com/saki/videocut/splash/` `egg/` | Splash lines (SplashGate / SplashLinePicker) and the title tap easter egg (EasterEggs / EggLines / EggScene) |
| `kernel-api/` `kernel/` `kernel-pack/` | Download parser kernel: shared API / models (kernel-api), 20 platform parsers plus generic / WebView fallbacks (kernel), standalone APK packaging (kernel-pack) |

| `app/src/main/cpp/` | Native inference layer (CMake + ncnn + RIFE / Real-ESRGAN JNI) |
| `app/src/main/res/` | Resources; strings are split per module in `values*/strings_*.xml` (Simplified Chinese / English / Japanese / Traditional Chinese) |
| `app/src/main/assets/enhance/` | Bundled models (rife-v4.6, realesr-general-x4v3) |
| `app/src/test/` | JVM unit tests and offline parser fixtures |
| `tools/` | Build, publish, binary verification and native host-test scripts |
| `docs/` | Documentation, index at [docs/README.md](docs/README.md) |
| `.github/` | CI, Dependabot, issue templates |

Per-file details live in the "目录结构" section of [docs/developer-guide.md](docs/developer-guide.md).

## Build from source

```bash
bash tools/setup_env.sh      # first time: JDK 17 + Gradle 8.9 + Android SDK 35
bash tools/build.sh          # output: dist/saki-PocketKit-<version>-debug.apk
bash tools/build.sh release  # needs signing, see the detailed guide
```

The native layer (NDK 26.1.10909125 + CMake 3.22.1), the directory layout, tests and the update channel publishing commands are documented in [docs/developer-guide.md](docs/developer-guide.md).

## Credits

The same set of sources as "Profile → About → Credits" inside the app: the in-app list merges some sources into one entry (24 entries), while this table splits by component where that is clearer and also lists reference-only sources that are not shipped, so the row count and order differ. Per-item records (commit, SPDX, copied scope) are in [docs/BORROWED.md](docs/BORROWED.md).

| Project | Author | Used for | License |
| --- | --- | --- | --- |
| bilibili-API-collect | SocialSisterYi | Reference for bilibili API docs and the wbi signature recipe (the original repo is no longer maintained) | CC-BY-NC-4.0 |
| bilibili-api-collect (fork) | afiuh | Mirror of the API docs still referenced after the original repo was removed | CC-BY-NC-4.0 |
| yt-dlp | pukkandan (author) and Grub4K, bashonly, coletdjnz (maintainers) | Reference for wbi signature checks, multi-platform parsing and subtitle extraction flow | Unlicense |
| yutto | Nyakku Shigure (yutto-dev) | Reference for wbi signature checks and the bilibili download flow | GPL-3.0 |
| bilimiao2 | 10miaomiao | Reference for playback details such as the https fix for subtitle URLs | GPL-3.0 |
| BBDown | nilaoda | Cross-check while researching the subtitle API and the download flow | MIT |
| AndroidX Media3 (ExoPlayer / Transformer) | Google AndroidX | Online preview playback, stream merging and editing transcodes | Apache-2.0 |
| OkHttp | Square | Network requests and API calls | Apache-2.0 |
| Gson | Google | Parsing JSON responses | Apache-2.0 |
| kotlinx.coroutines | JetBrains | Async tasks and background download scheduling | Apache-2.0 |
| Jetpack Compose / Material3 | Google AndroidX | UI and theming | Apache-2.0 |
| ncnn | Tencent | Inference backend for interpolation / upscaling (Vulkan and CPU) | BSD 3-Clause |
| rife-ncnn-vulkan | nihui | ncnn implementation and weights of the RIFE interpolation model | MIT |
| Practical-RIFE | hzwer | RIFE v4.6 interpolation model weights | MIT |
| Real-ESRGAN | Xintao Wang | realesr-general-x4v3 upscaling model weights | BSD 3-Clause |
| realesrgan-mobile | Ibrahim Ghadre | ncnn conversion of the upscaling weights above | MIT |
| android/snippets | Android Open Source Project | Reference for the shared-axis transition animation | Apache-2.0 |
| Coil | Coil Contributors | Reference for image-loading ideas only (in-memory LRU, request de-duplication, disk-cache eviction); no dependency added and not shipped | Apache-2.0 |
| nowinandroid | Google / AOSP | Reference for patterns only (stable list keys, immutable data annotations, deferring heavy work until after the first frame); not shipped | Apache-2.0 |
| saki-LinkDeck | cysakiovo | photoeditor module ported for image mode (15 .kt files covering crop, gestures and the editing pipeline) | GPL-3.0-or-later |
| link-downloader | MoyerZhang-Claude | Reference for cloud-drive link extraction and the download queue in file mode (no code copied) | GPL-3.0 |
| Seal | JunkFood02 | Reference for the download queue and task-status interaction (no code copied) | GPL-3.0-only |
| ImageToolbox | T8RIN | 37 crop / gesture files ported (photo/crop 34, photo/gesture 3), keeping the original Apache-2.0 headers and copyright lines | Apache-2.0 |
| AndroidX ExifInterface | Google AndroidX | Reading and stripping image EXIF data | Apache-2.0 |

The full license texts of the interpolation / upscaling components are in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

Where a third-party row says `GPL-3.0`, the upstream repository does not mark `-only` / `-or-later`, so the value is copied from its LICENSE; the project source is `GPL-3.0-only` throughout.

## Changelog summary

The full history is in [CHANGELOG.md](CHANGELOG.md); this page only keeps the recent entries.

### 1.8.0 (2026-12-09)

**New**

- Four-mode shell: switch between VideoCut (video) / FileGet (files) / Livehub (live) / PicLab (images) from the top bar, three bottom tabs per mode, no restart and no history loss when switching.
- Image mode (PicLab): crop, rotate, flip, resize, format conversion, EXIF stripping and batch processing, all on device.
- File mode (FileGet): link extraction, queued downloads with resume, download history.
- Live mode (Livehub): bilibili / Douyu / Huya rooms and generic `.m3u8` / `.flv` links, with favorites and history.
- Splash screen with a short line, plus a switch to turn it off.

**Other**

- The display name changed from saki-VideoCut to saki-PocketKit; from 2.0.0 the application id is `com.saki.pocketkit` (not compatible with older builds, reinstall required).
- The old "Tools" tab was removed together with its three sponsored link cards.
- APK and update-source asset names use the `saki-PocketKit-` prefix.
- Licensing: the project's own source is now GPL-3.0-only (commercial use allowed, modified distributions must stay under the same terms); 1.0.1 and earlier remain MIT.

### 1.7.0 (2026-12-08)

**New**

- Rebuilt editor page: the timeline is now a thumbnail filmstrip with a white playhead running through the track and pinch-to-zoom; selecting the clip shows a white frame with two edge handles, and dragging a handle trims the clip.
- Dedicated transport row (previous frame / play-pause / next frame / timecode / fullscreen) and a two-level toolbar.
- Parameter panels now use a horizontal parameter strip + a single slider + value + reset; undo / redo (20 steps) added.
- Export sheet: confirm the mode (remux without re-encoding or re-encode), range duration, concat count and output resolution before exporting; concat clips can be reordered.
- Preview gestures: two-finger pinch zoom and two-finger pan affect only the preview picture; two-finger vertical swipe adjusts volume.

**Improved**

- The editor now carries this app's own brand mark and does not reuse the name or graphics of any third-party editing app.
- More compact layout in landscape and on short screens, so the timeline is no longer covered by the toolbar; edge handles stay draggable when they sit at the screen edge.

## License

- Project source: GNU General Public License v3.0 (SPDX: GPL-3.0-only), applied since 1.8.0; full text in [LICENSE](LICENSE). Free to use, modify and redistribute, commercial use included; a modified version must be published under the same terms.
- Third-party components: each under its own license, see [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md); ported and referenced sources are recorded in [docs/BORROWED.md](docs/BORROWED.md); the same list is shown under "Profile → About → Credits".
- Older versions: 1.0.1 and earlier were released under MIT; the license change is not retroactive.
- Platform icons and trademarks belong to their owners and are outside the scope of this project's license; this project claims no rights over them.
- No extra commercial permission is needed: GPL-3.0 already allows commercial use. Please do not rename the app and resell it; sponsorships are welcome (QQ group 1139161107).

## Looking for feedback

This project is a one-person effort, and outside eyes make it much better. If you have any idea — a feature you wish existed, a rough edge that annoys you, a parser that broke, a translation that reads wrong, or just a complaint — please open an [issue](https://github.com/cysakiovo/saki-PocketKit/issues). Reviews of the code and the docs are just as welcome, and so is a pull request, however small. Every suggestion counts, even a tiny idea or a one-line rant; no contribution is too small to start with. [CONTRIBUTING.md](CONTRIBUTING.md) walks you through it step by step if you have never contributed before.

## Give it a Star

ฅ^•ﻌ•^ฅ If it helped you, a Star on the repository would be lovely — more stars, more motivation to keep updating.

Found a bug or want a feature? Open an [issue](https://github.com/cysakiovo/saki-PocketKit/issues).
