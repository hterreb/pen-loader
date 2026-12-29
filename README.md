# Pen Loader

> summary: Pen Loader is an Android app (Android 10 or newer, app ID `page.chaser.penloader`) for audio pens that
> connect as a USB drive over USB OTG. It copies audio files from the phone to the pen, lists and deletes them and shows the
> free space. It can also search an online catalog that the user chooses and check if the files on the pen are up to date.
> This file tells you how to install, build and test the app. The spec is in `SPEC.md`. The build plan is in `ROADMAP.md`.
> Privacy policy: https://hterreb.github.io/pen-loader/privacy.html

## Important note

Pen Loader is an independent app. It is not made, approved or endorsed by a pen maker or a publisher.
The app contains no audio file. You choose the files and the catalog.
Use only files that you have the right to use.

## What the app does

- Copies audio files from the phone to the pen. File types: gme, kii, ouf, mp3, wav, ogg, bnl, ap4.
  If the pen has the folder `book` (kii) or `AP4` (ap4), the file goes there.
- Lists the audio files on the pen, deletes a file from the pen and shows the free space.
- Optional: you tap "Find catalogs" and choose one, type the address of a web page with audio files, or start a web search and tap a result.
  Then the app searches the catalog by title or article number, downloads a file and copies it to the pen. The app holds no catalog address:
  it loads the list from pen.chaser.page.
- Optional: checks the files on the pen against the catalog. Status: up to date, update available, not in catalog,
  not found yet (the app has not read all catalog pages), name/ID mismatch or several matches. Updates one file or all files.
- Matches a pen file to the catalog by file name. If the name does not match, it uses the product ID in the file header (gme files).

A copy never damages the old file. The app writes a `.tmp` file first, checks its size, and only then replaces the old file.
The app does not change any item on the pen that is not a file of the types above.

Privacy: no account, no ads, no analytics, no tracking, no in-app purchases. The only permission is `INTERNET`.
The app contacts no server before you tap "Find catalogs", start a web search or choose a catalog. "Find catalogs" loads the list from pen.chaser.page
and the title of each page in it. The web search starts only when you tap "Search the web". It sends the search text
and your IP address to Brave Search. After you chose a catalog, the requests go only to the servers of that catalog.
Those servers see your IP address and the User-Agent. The app is polite to the catalog server: it reads normal HTML pages only,
and while the app is open it reads the remaining pages in the background one at a time, at least 5 seconds apart. A page that you ask for with a tap
loads at once. It loads the start page of the catalog again after 7 days. The privacy policy is in `docs/privacy.html`.

## Which pens work

Pens that appear as a USB drive (mass storage) when you connect them, and that play files of the types above.
The phone needs USB OTG and a suitable cable or adapter. The app is tested with one pen only (see `ROADMAP.md`).

## Requirements

- Android 10 (API 29) or newer.
- A phone with USB OTG support, and an OTG cable or adapter for the pen.
- An internet connection, only for the catalog functions (search, downloads, update checks). Copying from the phone needs no internet.

## Install

The release path is Google Play (app ID `page.chaser.penloader`). The listing text is in `store/`. The Play release is not published yet (task T14 in `ROADMAP.md`).

For tests, you can install an APK:

1. Build the APK (see below).
2. Copy the file to the phone (USB, cloud or Quick Share).
3. Tap the file on the phone. Allow "Install unknown apps" for the app that opened the file, if Android asks.
4. Start Pen Loader. Plug in the pen. Tap "Select pen" and select the USB drive.

An unsigned release APK does not install. Sign it first (see "Release signing"). Google Play needs a signed app bundle (AAB).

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
| `Catalog.kt` | Reads the catalog page and its sub-pages, JSON cache, search, title and file name cleanup. |
| `Catalogs.kt` | The file types, the check of a typed address, the catalog list. |
| `Search.kt` | Web search address, and the rule for a tap on a search result. |
| `Gme.kt` | Parser for the first 128 bytes of a gme file (product ID, date). |
| `Http.kt` | HTTP with `HttpURLConnection`: text, range request, verified download. |
| `Pen.kt` | Access to the pen with the Storage Access Framework: list, copy, delete, clean up `.tmp` files, free space. |
| `Updates.kt` | Match logic and update status. |

Tests are in `app/src/test/java/io/github/hterreb/penloader/`.

## Known limits

- A catalog can change its pages at any time. If a refresh finds no entries, or fewer than half of the old entries, the app keeps the old catalog and shows an error.
- In the background, the app reads one catalog page at a time, 5 seconds apart. A catalog with 275 pages needs about 25 minutes of foreground time to read them all. The Search tab shows the progress. The app does not read `robots.txt`.
- Brave Search can show a bot check ("Verify"). Pass it to see the results, or type the address instead. The app does not try to get around it.
- The app supports only the catalog types that `Catalog.kt` can read. An address that it cannot read gives an error.
- One pen at a time. No background updates.
- A copy of a large file can take minutes. The app has no foreground service. Keep the app open and the screen on while it copies. If Android stops the app, the old file stays and the app removes the `.tmp` file at the next connect.
- The app needs the pen to stay readable through Android's file access. On some phones the permission can be lost when you plug the pen in again. Then select the pen again.
- Free space can be unknown on some phones. The app then does not check it before the copy.
- Not tested on all phones. See the open manual tests in `ROADMAP.md`.
