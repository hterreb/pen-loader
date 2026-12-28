# Pen Loader: roadmap

> summary: Build plan for Pen Loader (SPEC.md). It lists the tasks T0 to T8, the files each task owns,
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

T0 to T5 run in parallel. Each task has its own git worktree and branch. The operator merges into `main`.

## Rules for all tasks

1. Edit only the files that your task owns. If a signature in the contract must change, report it. Do not change it silently.
2. Use only Compose, `androidx.documentfile` and the Android/Java standard library. Tests can use JUnit 4 and `org.json:json`.
3. The UI text is English, as in the spec.
4. Do not use "audiopen" in the app name, the icon or the User-Agent.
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

Version 1.0 is installed on the S24 Ultra and it works with the pen (2026-12-28). Version 1.1 shows "Not in catalog" in grey, not in red. The emulator tests did not include Android 17.

1. Select the root folder of the pen. Done: the picker accepts it.
2. Count the files in the pen list. Done: 27 files. SPEC section 9 is corrected.
3. Unplug the pen and plug it in again. The app must find the pen and not ask for the folder again.
4. Do the manual tests 2 to 6 in SPEC section 9. Tests 2 and 4 are done, 3, 5 and 6 are open. `WN.gme` gets "Not in catalog".
5. Repeat the manual tests 1 and 2 on a phone with Android 10 to 13.
6. Write the results in the "Real pen" column above.
