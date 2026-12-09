# Contributing to saki-PocketKit

Thanks for stopping by! This project is a one-person effort, and every kind of help is welcome: a bug report, a feature idea, a translation fix, a code review, or a pull request.

**Every suggestion is welcome, even a tiny idea or a one-line rant.** You do not need to know the codebase, you do not need to write perfect code, and you do not need to ask for permission before opening an issue. If something annoyed you, say so — that alone is useful.

[简体中文](README.md) | [English](README.en.md)

## Ways to help

- **Report a bug** — something broke, crashed, or behaved weirdly.
- **Suggest a feature or an improvement** — even a rough "it would be nice if...".
- **Fix a translation** — the app is Chinese first, with English and Japanese translations for some screens.
- **Review code or docs** — read a pull request or an issue and say what you think.
- **Send a pull request** — small ones are perfectly fine: a typo fix, a log message, a single parser fix.
- **Tell us what you tried** — which platform links worked, which ones failed, on which phone.

## Opening an issue

Go to the [Issues page](https://github.com/cysakiovo/saki-PocketKit/issues) and pick whatever fits best. Plain text is fine; you do not have to fill in a template perfectly.

### Bug reports

It helps a lot if you include:

1. **App version** — "Profile → App version" (for example 1.3.0).
2. **Device and Android version** — for example "Pixel 7, Android 14".
3. **What you did** — the link type or platform, and the steps you took.
4. **What happened vs. what you expected**.
5. **Diagnostics** — "Profile → Copy diagnostics" copies the device model, ABI, thread plan, model versions, the latest error and recent logcat lines. Paste that in and most bugs become easy to reproduce.

Please **never paste any login credential**: SESSDATA, cookies, tokens, account names or passwords — not in the text, not in screenshots, not in full logs. None of that is needed to find the problem, and once it is public you cannot take it back.

If you think you found a security problem, please do not open a public issue. Follow [SECURITY.md](SECURITY.md) instead — it takes two minutes and keeps everyone safe.

Note that a platform suddenly refusing to parse a link is usually not a bug: the parsers rely on public platform interfaces, and platforms change them. Those reports are still useful, they just get triaged differently.

### Feature ideas

Describe the problem you are trying to solve rather than only the solution. Screenshots, sketches or links to similar apps are welcome. If you are not sure whether something fits the app, ask anyway — the worst case is a friendly "not planned, but thanks".

### Translation fixes

If a string reads wrong or unnatural in English or Japanese, open an issue with:

- the screen or the string name (for example `filemode_extract_hint`),
- the current text,
- your suggested wording.

A pull request that edits the strings file directly is even better — see [Translations](#translations) below.

## Pull requests

First-timer? Welcome. Here is the whole flow, start to finish.

### 1. Fork and branch

Fork the repository on GitHub, clone your fork, and create a branch with a short descriptive name:

```bash
git clone https://github.com/<your-name>/saki-PocketKit.git
cd saki-PocketKit
git checkout -b fix/bilibili-subtitle-url
```

### 2. Set up the environment and build

The first time, install JDK 17, Gradle 8.9 and Android SDK 35 with the helper script, then build a debug APK:

```bash
bash tools/setup_env.sh      # first time only
bash tools/build.sh          # output: dist/saki-PocketKit-<version>-debug.apk
```

`bash tools/build.sh release` builds a signed release APK; the signing setup is described in [docs/developer-guide.md](docs/developer-guide.md). The native layer (NDK 26.1.10909125 + CMake 3.22.1) for frame interpolation and upscaling is documented in the same file.

For a quick check while you are iterating on pure logic (models, parsers, download helpers), there is a fast type check that does not touch the Gradle build directory:

```bash
bash tools/typecheck.sh
```

### 3. Run the unit tests

```bash
source tools/build_env.sh && ./gradlew --no-daemon testDebugUnitTest
```

Tests live in `app/src/test/java/com/saki/videocut` and use JUnit 4. Please make sure they pass before opening the pull request, and add a test when you change logic that can be tested without a device — parsers, duration helpers, update logic, storage mapping. If a change cannot be unit tested (most UI work), say so in the pull request and describe how you checked it by hand.

Android Lint runs in CI as well; you can run it locally with `./gradlew lintDebug`.

### 4. Code style

- Kotlin with the official style, 4-space indentation, no tabs.
- Compose for UI: small composables, state hoisted where it is easy, previews welcome.
- Keep user-facing text in string resources when the screen already uses them, and read them with `stringResource(R.string.xxx)` inside composables. Text in non-composable code (top-level constants, data class defaults) can stay as a literal — just mention it in the pull request.
- Prefer clear names and short comments that explain *why*. A comment that only repeats the code is noise.
- Do not reformat whole files in a pull request that changes one thing; it makes review painful.
- Please open an issue first if you want to add a new dependency — the project tries hard to keep the dependency list short.
- Never commit credentials, cookies, tokens, signing keys or personal links.

### 5. Commit and open the pull request

Write commit messages that say what changed and why, in the imperative mood ("Fix subtitle URL for https", not "fixed stuff"). Then push the branch and open the pull request against `main`. In the description, include:

- what the change does and why,
- how you tested it (unit tests, manual steps, device),
- screenshots for UI changes,
- anything you are unsure about.

CI runs unit tests, Android Lint and debug/release builds on every push and pull request, plus an obfuscation check for the release build. If a check fails, read the log, fix it and push again — failing CI on a first pull request is completely normal.

Draft pull requests are welcome if you want early feedback. Reviews are friendly; expect comments on the code, not on you.

## Translations

Every screen of the four modes is translated into English, Japanese and Traditional Chinese. Since 1.8.0 strings are split by module rather than living in one big file (the old `strings_tools.xml` was removed together with the Tools tab):

```
app/src/main/res/values/strings_filemode.xml           # file mode (FileGet), Chinese (default)
app/src/main/res/values-en/strings_filemode.xml        # English
app/src/main/res/values-ja/strings_filemode.xml        # Japanese
app/src/main/res/values-zh-rTW/strings_filemode.xml    # Traditional Chinese
```

How to help:

1. Copy the name of the string you want to translate from the module file under `values/` into the same module file under `values-en`, `values-ja` and `values-zh-rTW`, keeping the module prefix (`filemode_`, `live_`, `photo_`, `batch_`, and so on). The same layout exists for `strings_live.xml` (Livehub), `strings_photo.xml` (PicLab), `strings_batch.xml`, `strings_mode.xml` (mode titles), `strings_splash.xml` / `strings_splash_ui.xml` and `strings_egg.xml`.
2. Translate the value only. Keep the same set of names in all four locales — a missing name falls back to Chinese, an extra name is dead weight. Names marked translatable="false" (for example `app_name` and the four `mode_*_title`) are intentionally absent from the other locales; do not add them.
3. Avoid raw apostrophes and quotes in the text, or escape them (`\``, `&apos;`); an unescaped apostrophe breaks the build.
4. Keep placeholders and formatting exactly as they are.
5. If you add a new string, add it to all four locales in the same pull request.

Most other screens are still hardcoded Chinese. Turning them into string resources is a great, self-contained contribution: extract the text, add the entries to `values`, `values-en` and `values-ja`, and read them with `stringResource`. Open an issue first so we can agree on the file naming, then go for it.

Docs are translated too: [README.md](README.md) is Chinese, [README.en.md](README.en.md) is English. If the two drift apart, a pull request that brings them back in sync is very welcome.

## Code of conduct

Short version: be kind.

- Assume good intent. Many contributors are beginners, and everyone was one once.
- Criticise the code, never the person. "This function does X, which breaks Y" is helpful; "you clearly don't understand" is not.
- No harassment, no personal attacks, no discrimination, no sexual attention, no publishing anyone's private information.
- Disagree openly and respectfully. If a discussion gets heated, step away and come back later; a maintainer may close a thread that stops being productive.
- Maintainers may edit, label, merge or close issues and pull requests, and will try to explain why.

If someone makes you uncomfortable, contact the maintainer through the QQ group (1139161107) or a private GitHub message. Reports are handled discreetly.

## Questions

Not sure where to start, or stuck on the build? Open an issue with the "question" label, or drop by the QQ group 1139161107 (the join verification must be the exact app name `saki-VideoCut`, case sensitive). Asking is always better than giving up quietly.

Thanks again for being here. ฅ^•ﻌ•^ฅ
