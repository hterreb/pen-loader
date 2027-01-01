# Pen Loader: roadmap

> summary: Build plan for Pen Loader (SPEC.md). It lists the tasks T0 to T17, the files each task owns,
> the dependencies, the done criteria and the current status. The Kotlin signatures in
> `app/src/main/java/io/github/hterreb/penloader/` are the contract between the tasks.

## Tasks

| Task | Content | Owned files | Needs | Status |
|---|---|---|---|---|
| T0 | Toolchain (JDK 21, Android SDK, emulator), Gradle project, manifest, icon, release signing | Gradle files, `AndroidManifest.xml`, `res/` | - | done |
| T1 | GME header parser, HTTP, verified download | `Gme.kt`, `Http.kt`, `GmeTest.kt`, `HttpTest.kt` | T0 to build | done |
| T2 | Catalog crawl, cache, search | `Catalog.kt`, `CatalogTest.kt` | T0 to build | done |
| T3 | Match and update logic | `Updates.kt`, `UpdatesTest.kt` | T0 to build | done |
| T4 | Pen access with SAF | `Pen.kt` | T0 to build | done |
| T5 | Compose UI: pen screen and search screen | `MainActivity.kt` | T0 to build | done |
| T6 | Integration and end-to-end test on emulators (API 29 and a current API) | fixes in all files | T0 to T5 | done |
| T7 | Independent review against the spec, README, signed APK | `README.md`, fixes | T6 | done |
| T8 | Test with the real pen on the S24 Ultra (Android 17) | `ROADMAP.md`, fixes | T7 | in progress |
| T9 | Remove brand names from the files and the git history | all files | - | done |
| T10 | Find public catalogs for audio pens | - | - | done: only 3 of 14 publishers have a public file list |
| T11 | Catalog by address | `Catalog.kt`, `Catalogs.kt`, `Http.kt`, their tests | T9 | done |
| T12 | Generic app: copy files from the phone, more file types, catalog screen, privacy link, app ID `page.chaser.penloader` | `MainActivity.kt`, `Pen.kt`, `Updates.kt`, `Gme.kt`, their tests, manifest, `app/build.gradle.kts` | T9 | done |
| T13 | Store material: listing text (English, German), icon, feature graphic, screenshots, privacy policy page | `store/`, `docs/`, `README.md`, `SPEC.md` | T9 | done |
| T14 | Publish on Google Play: developer account "chaser studios" (organization, D-U-N-S) | Play Console | T10 to T13, T15 | in progress |
| T15 | Find a catalog with a web search. No catalog list in the code. Read one page at a time, at most one every 5 seconds | app, docs, `store/` | T11, T12 | done: 103 tests, search and download tested on the emulator |
| T16 | Independent review before the release, and fixes | app, tests, docs, `store/` | T15 | done: 107 tests, lint passes, fixes tested on the Android 16 emulator |
| T17 | Declare the trader status in the Play Console (owner) | Play Console | - | open, deadline 2027-02-01 |

T0 to T5 run in parallel. Each task has its own git worktree and branch. The operator merges into `main`.

## Rules for all tasks

1. Edit only the files that your task owns. If a signature in the contract must change, report it. Do not change it silently.
2. Use only Compose and the Android/Java standard library. Tests can use JUnit 4 and `org.json:json`.
3. The UI text is English, as in the spec.
4. Do not use the brand name of a pen or a publisher in the code, the docs, the store listing, the app name, the icon or the User-Agent.
   The app holds no name and no address of a catalog. It loads the list from pen.chaser.page (SPEC.md, section 6a).
5. A task is done when the project compiles, its tests pass and its commit is on its branch.

## Test status (2026-12-27)

All 71 unit tests pass on the JVM.

| Check | Android 10 emulator | Android 16 emulator | Real pen |
|---|---|---|---|
| 1. Select the pen, list its files | passed (folder) | passed (folder on a FAT volume) | passed: 27 files, 2.3 GB free |
| 2. Search "weltatlas" shows "On pen" | passed | passed | passed |
| 3. Delete `Weltkarte.gme`, add it again | passed | passed | open |
| 4. Update check and update | passed | passed | passed: 26 files are up to date, `WN.gme` is not in the catalog. No update was available to install |
| 5. Unplug during a copy | not possible | passed | open |
| 6. Airplane mode | passed | passed | open |

The numbers are the manual tests in SPEC section 9. The emulators cannot show if the picker accepts the root folder of the
real pen, if the permission stays after the pen is plugged in again, and what status `WN.gme` gets.
Test these on the S24 Ultra first.

## T8: test with the real pen

Version 1.0 is installed on the S24 Ultra and it works with the pen (2026-12-28). The emulator tests did not include Android 17.

Done: the picker accepts the root folder of the pen. The pen list shows 27 files. The manual tests 1, 2 and 4 passed.
`WN.gme` gets "Not in catalog".

Open items:

1. Unplug the pen and plug it in again. The app must find the pen and not ask for the folder again.
2. Test 3: delete `Weltkarte.gme`, add it again from search, and play it with the pen.
3. Test 5: unplug the pen during a copy, then connect it again. The old files must play.
4. Test 6: airplane mode. Search must work, and a download must show an error.
5. Do the manual tests 1 and 2 on a phone with Android 10 to 13.

## T14: publish on Google Play

1. Change the developer account from personal to organization. Google has these conditions, in this order:
   1. The organization has a website, and the owner has verified it in the Google Search Console. Done: https://chaser.page.
   2. The trader status is declared (owner). Open, see T17.
   3. A payments profile for the organization exists, with the D-U-N-S number. Done on 2026-12-28. Google approved the documents on 2026-12-29. The account is an organization account now.
   4. After the change, wait 72 hours before you submit a new app. Done: this time ended on 2027-01-01 at 15:00 (CET).
   Google Play then shows the name, the address, the phone number and the e-mail address of the organization. The change cannot be undone.
2. Create the app "Pen Loader" with the ID `page.chaser.penloader`. The ID cannot change after the first upload. Done on 2027-01-01. The automatic protection of Google Play is off, because it adds code to the app that can send telemetry.
3. Fill in the store listing, the privacy policy address, the data safety form, the content rating, the target audience and the other declarations. Done on 2027-01-01. Rating: USK 0, PEGI 3, ESRB Everyone.
4. Upload the signed app bundle (AAB) to the internal test track. Done on 2027-01-01 (version 1.2). Open: install it from Google Play on the S24 Ultra and test it with the pen.
5. Send the production release to review. Sent on 2027-01-01 (version 1.2, all countries). Google says that a review usually takes up to 7 days. Managed publishing is on: after the approval of Google, the owner starts the release. Google finished the review on 2027-01-01. Open: the owner starts the release.
