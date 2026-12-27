# Pen Loader

> summary: Pen Loader is a private Android app. It searches the German audio catalog of the pen publisher,
> downloads the audio files (.gme) and copies them to the pen over USB-C OTG. It also checks
> if the files on the pen are up to date. This file tells you how to install, build and test the app.
> The spec is in `SPEC.md`. The build plan is in `ROADMAP.md`.

## Important note

This is a private project. It is not affiliated with Publisher. Publisher does not endorse it.
The app downloads files from the servers of the publisher. The app does not store or host any
audio file in this repository. Use it for personal use only.

## What the app does

- Searches the catalog by title or article number.
- Downloads a .gme file and copies it to the pen.
- Shows the .gme files on the pen with a status: up to date, update available, not in catalog,
  name/ID mismatch or several matches.
- Updates one file or all files. Deletes a file from the pen.
- Matches a pen file to the catalog by file name. If the name does not match, it uses the product ID in the file header.

A copy never damages the old file. The app writes a `.tmp` file first, checks its size, and only then replaces the old file.
The app does not change any item on the pen that is not a `*.gme` file.

## Requirements

- Android 10 (API 29) or newer.
- A phone with USB-C and OTG support, and a USB-C OTG cable or adapter for the pen.
- An internet connection for the catalog, downloads and update checks.

## Install the APK

1. Build the APK (see below) or get a signed APK from the author.
2. Copy the file to the phone (USB, cloud or Quick Share).
3. Tap the file on the phone. Allow "Install unknown apps" for the app that opened the file, if Android asks.
4. Start Pen Loader. Plug in the pen. Tap "Select pen" and select the USB drive.

An unsigned release APK does not install. Sign it first (see "Release signing").

## Build

You need:

- JDK 21
- Android SDK with platform 37 and build tools. Set `sdk.dir` in `local.properties`, or set `ANDROID_HOME`.

Commands, run in the repo root:

```
./gradlew assembleDebug
./gradlew assembleRelease
```

Output:

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/`

The Gradle wrapper downloads Gradle itself. Versions are in `build.gradle.kts`, `settings.gradle.kts` and `app/build.gradle.kts`.

### Release signing

The build reads `~/.pen-loader/signing.properties`. The file is outside the repo. Never commit it.
It must contain these four keys:

- `storeFile`
- `storePassword`
- `keyAlias`
- `keyPassword`

If the file does not exist, the release build is unsigned. Debug builds and tests do not need the file.

## Run the tests

```
./gradlew testDebugUnitTest
```

The tests are JVM unit tests. They need no device and no network.
The manual tests that need a real pen are in `SPEC.md`, section 9.

## Source files

All code is in `app/src/main/java/io/github/hterreb/penloader/`.

| File | Content |
|---|---|
| `MainActivity.kt` | Compose UI (pen screen, search screen) and the view model. It runs one operation at a time. |
| `Catalog.kt` | Catalog crawl, JSON cache, search, title and file name cleanup. |
| `Gme.kt` | Parser for the first 128 bytes of a .gme file (product ID, date). |
| `Http.kt` | HTTP with `HttpURLConnection`: text, range request, verified download. |
| `Pen.kt` | Access to the pen with the Storage Access Framework: list, copy, delete, clean up `.tmp` files. |
| `Updates.kt` | Match logic and update status. |

Tests are in `app/src/test/java/io/github/hterreb/penloader/`.

## Known limits

- The catalog comes from an undocumented portal API. The publisher can change it at any time. If a refresh finds no entries, or fewer than half of the old entries, the app keeps the old catalog and shows an error.
- Only the German catalog is supported.
- One pen at a time. No background updates.
- A copy of a large file can take minutes. The app has no foreground service. Keep the app open and the screen on while it copies. If Android stops the app, the old file stays and the app removes the `.tmp` file at the next connect.
- The app needs the pen to stay readable through Android's file access. On some phones the permission can be lost when you plug the pen in again. Then select the pen again.
- Free space can be unknown on some phones. The app then does not check it before the copy.
- Not tested on all phones. See the open manual tests in `ROADMAP.md`.
