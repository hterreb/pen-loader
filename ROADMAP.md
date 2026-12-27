# Pen Loader: roadmap

> summary: Build plan for Pen Loader (SPEC.md). It lists the tasks T0 to T7, the files each task owns,
> the dependencies, the done criteria and the current status. The Kotlin signatures in
> `app/src/main/java/io/github/hterreb/penloader/` are the contract between the tasks.

## Tasks

| Task | Content | Owned files | Needs | Status |
|---|---|---|---|---|
| T0 | Toolchain (JDK 21, Android SDK, emulator), Gradle project, manifest, icon, release signing | Gradle files, `AndroidManifest.xml`, `res/` | - | in progress |
| T1 | GME header parser, HTTP, verified download | `Gme.kt`, `Http.kt`, `GmeTest.kt`, `HttpTest.kt` | T0 to build | in progress |
| T2 | Catalog crawl, cache, search | `Catalog.kt`, `CatalogTest.kt` | T0 to build | in progress |
| T3 | Match and update logic | `Updates.kt`, `UpdatesTest.kt` | T0 to build | in progress |
| T4 | Pen access with SAF | `Pen.kt` | T0 to build | in progress |
| T5 | Compose UI: pen screen and search screen | `MainActivity.kt` | T0 to build | in progress |
| T6 | Integration and end-to-end test on emulators (API 29 and a current API) | fixes in all files | T0 to T5 | open |
| T7 | Independent review against the spec, README, signed APK | `README.md`, fixes | T6 | open |

T0 to T5 run in parallel. Each task has its own git worktree and branch. The operator merges into `main`.

## Rules for all tasks

1. Edit only the files that your task owns. If a signature in the contract must change, report it. Do not change it silently.
2. Use only Compose, `androidx.documentfile` and the Android/Java standard library. Tests can use JUnit 4 and `org.json:json`.
3. The UI text is English, as in the spec.
4. Do not use "audiopen" in the app name, the icon or the User-Agent.
5. A task is done when the project compiles, its tests pass and its commit is on its branch.

## Manual tests that need the real pen and phone

SPEC section 9, manual tests 1 to 6, on the S24 Ultra. Repeat 1 and 2 on an Android 10-13 phone. Status: open.
