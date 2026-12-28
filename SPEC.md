# Pen Loader: Android app spec

> summary: Spec for "Pen Loader", a small personal Android app for a audiopen pen. The app searches the
> Publisher audio catalog, downloads .gme files, copies them to the pen over USB-C OTG and checks
> the files on the pen for updates. Target: Android 10+ (main device Samsung Galaxy S24 Ultra). Sideloaded, family use.
> Covers: scope, data sources (verified 2026-12-27), architecture, screens, update logic, edge cases,
> tests and open decisions.

## 1. Scope

**Goal:** Do on the phone what the audiopen Manager does on the Mac: search a book, put its audio on the pen, keep the pen up to date.

**In v1:**
- Search the catalog by title or article number.
- Download a .gme file and copy it to the pen.
- Show the .gme files on the pen. For each file, show a status (section 7).
- Update one file or all files.
- Delete a file from the pen.
- Match pen files to the catalog by file name, and by the product ID in the file header if the name does not match.

**Not in v1:** Play Store release, multiple pens, background auto-updates, catalogs in other languages, making your own books (that is the job of tttool), iOS.

**Name:** "audiopen" is a Publisher trademark. Do not use it in the app name or icon. The app is for personal use only.

## 2. Verified facts (2026-12-27)

| Topic | Fact |
|---|---|
| Catalog source | The Publisher service portal runs MindTouch and has an anonymous JSON API. Root page: id `1779` ("audiopen® Audiodateien"). |
| List pages | `GET https://service.example.org/@api/deki/pages/{id}/subpages?dream.out.format=json&limit=all`. Recurse while `@subpages == "true"`. `page.subpage` is an object when only one subpage exists, not an array. |
| Catalog size | The root page has 16 children: 12 categories with files and 4 empty link pages. 280 leaf pages, 312 unique .gme URLs. 4 pages have no .gme link. One page links the same file under two URLs. |
| Find the file link | `GET .../pages/{id}/contents?format=html&dream.out.format=json`. Unescape `\/`, then use regex `https?://[^"'\s<>]+?\.gme`. Some pages have 2 files (2 editions, for example a `_RL` suffix). Decode HTML entities in the link: 2 links contain `&szlig;`. |
| File hosts | `cdn.example.org`, `files.example.org`. One link is wrapped in an Outlook Safe Links URL: take its `url` query parameter. |
| Crawl time | About 23 s with 4 parallel requests (measured from a Mac). |
| File servers | Both hosts send `Content-Length` and `Last-Modified` on HEAD. A request with `Range: bytes=0-127` gets `206` and `Content-Range: bytes 0-127/<total size>`, so one request gives the header and the file size. |
| GME header | `0x14`: uint32 LE = product ID. `0x20`: length byte L, then an ASCII string of L bytes (`CHOMPTECH DATA FORMAT CopyRight 2009 Ver2.10.0901`, L = 49). Then 8 bytes `YYYYMMDD` = file date. A language string (for example `GERMAN`) can follow. The first 128 bytes are sufficient. |
| Header examples | `WWW Weltatlas.gme`: product ID 45, date `20191018`. `Weltkarte.gme`: product ID 57, date `20141105`. |
| Match pen file to catalog | 26 of the 27 files on the current pen match a catalog URL basename (URL-decoded, Unicode NFC, case-insensitive). Unmatched: `WN.gme`. For files like this, use the product ID (section 7). |
| Pen | USB mass storage. The .gme files are in the root folder. The root also holds system items (`system/`, `update/`, `TestFile/`, `TestTone/`, `System Volume Information/`, `.audiopen.log`, `autorun.inf`, `Prodtest.txt`, ...). The app must not change these. |

**Risk:** The portal API is not documented. Publisher can change it at any time. Section 6 makes this failure visible.

## 3. Why a native app

`~/sun-chaser-android` is a TWA, which is a wrapper around a web app. A web app cannot do this job: Chrome on Android cannot write to a USB drive. Android Chrome has no directory picker (File System Access API), and WebUSB blocks the mass-storage class. So this must be a native app.

## 4. Architecture

- **Language and UI:** Kotlin, Jetpack Compose, one Activity, no navigation library (two screens, switched with a state variable).
- **minSdk 29 (Android 10):** The app must also run on other family phones. All APIs in this spec exist in API 29.
- **Dependencies:** Compose, nothing more. The app uses `DocumentsContract` directly, so `androidx.documentfile` is not necessary. Use `HttpURLConnection` for HTTP and the built-in `org.json` for JSON. No Retrofit, no Room, no DI framework.
- **Pen access (Storage Access Framework):**
  - The first time, the app sends `ACTION_OPEN_DOCUMENT_TREE`, the user selects the USB drive, and the app calls `takePersistableUriPermission`. The app keeps the tree URI in SharedPreferences.
  - Each time the app starts, it checks that the URI exists and is writable. If it is, the pen is connected. If not, the app shows a "Select pen" button.
  - Free space comes from `Os.fstatvfs` on a file descriptor of the root document (tested on emulators with API 29 and 36). The root row (`COLUMN_AVAILABLE_BYTES`) needs `MANAGE_DOCUMENTS`, which a normal app cannot get. `StatFs` does not work with SAF.
  - From Android 11 on, the system picker blocks the root folder of an SD card, but it allows the root folder of a USB drive (AOSP `ExternalStorageProvider`). The virtual disk of the emulator counts as an SD card, so only a real pen can show this.
  - **Risk:** The persisted URI can stop working when the pen is plugged in again. If that happens often on the S24, the fallback is libaums (raw USB plus its own FAT32 code). Add libaums only when SAF fails in a real test.
- **Catalog cache:** One JSON file in `filesDir`. 312 rows do not need a database.
- **Download and copy (the pen must stay readable at all times):**
  1. Download to `cacheDir/<name>.part`.
  2. Verify: the byte count is equal to `Content-Length`, and the bytes from `0x21` start with `CHOMPTECH`. If a check fails, delete the part file, show an error and do not touch the pen.
  3. Copy to the pen as `<name>.tmp`. The pen ignores this name because it does not end in `.gme`.
  4. Delete the old `<name>`, then rename `<name>.tmp` to `<name>` (`DocumentsContract.renameDocument`).
  5. Delete the cache file.

  Before step 3, the app compares the product ID of the download with the file of the same name on the pen. If they are different, it stops.
- **Long copies:** A copy of 180 MB to the pen can take minutes. Keep the screen on while the copy runs (`FLAG_KEEP_SCREEN_ON`). v1 has no foreground service. If Android stops the app during a copy, step 3 makes sure the old file is still intact. Each time the app connects to the pen, it deletes leftover `*.gme.tmp` files. Exception: if the app was stopped between the delete and the rename in step 4, it finishes the rename, because the `.tmp` file is then the only copy.

## 5. Screens

### 5.1 Pen (home screen)
- Status bar: pen connected yes/no, free space.
- A list of the `*.gme` files in the pen root. Each row shows the title (from the catalog, else the file name), the size and a status badge.
- Buttons: "Check for updates", "Update all (n)".
- On each row: "Update" (only if an update is available) and "Delete" (asks for confirmation).
- Overflow menu: "Refresh catalog", "Select pen".

### 5.2 Search
- One text field. It searches the cached catalog for title and article number (5-digit numbers in the page title).
- The search ignores case and folds German characters: `ä`=`ae`, `ö`=`oe`, `ü`=`ue`, `ß`=`ss`. So "grosser weltatlas" finds "Mein großer Weltatlas".
- Each result row shows: the title without the "audiopen® Audiodatei " prefix, article numbers, category and a badge if the file is already on the pen.
- Each file in a row has its own "Add to pen (xx MB)" button. A page with 2 editions shows 2 buttons with their file names.

## 6. Catalog refresh

- **When:** at first start, when the cache is older than 7 days, or on "Refresh catalog".
- **How:** crawl as in section 2 with 4 parallel requests, a 30 s timeout, one retry and a neutral `User-Agent` with the app name.
- **File headers:** For each catalog file, send one `Range: bytes=0-127` request (section 2) and store the product ID, date and size. That is 312 more small requests. The extra crawl time is not measured yet.
- **Entry:** `{pageId, title, articleNumbers[], category, files: [{url, filename, productId, date, size}]}`. A file whose header cannot be read gets `productId = null`. It can still match by name.
- **Show failures:** If the crawl returns 0 entries, or fewer than 50 % of the entries in the old cache, keep the old cache and show "Catalog structure changed, refresh failed". The probable cause is a change to the portal.

## 7. Update check

**Step 1: match each pen file F to a catalog file U.**

1. Read the first 128 bytes of F (product ID, date) and its size.
2. Find U by file name (section 2).
   - If the catalog has a product ID for U and it is not the same as the ID of F, do not use this match. Show the status "Name/ID mismatch" and do not offer an update. This stops the app from replacing a book with a different book.
3. If no name match exists, find the catalog files with the same product ID as F.
   - 1 file: use it as U. Updates keep the name F has on the pen.
   - More than 1 file: if exactly one of them has a date ≥ the date of F, use it. Otherwise show "Several matches" and do not offer an update.
   - 0 files: "Not in catalog".

**Step 2: get the live state of U.** Send `GET U` with `Range: bytes=0-127`. The body gives the remote product ID and date. `Content-Range` gives the remote size. Do not use the cached catalog values here, because they can be 7 days old.

**Step 3: decide.**

| Condition | Status |
|---|---|
| Remote date > local date | Update available |
| Dates are equal or cannot be read, and the sizes are different | Update available |
| All other cases | Up to date |
| F does not match a catalog file | Not in catalog |
| Name matches, product ID is different | Name/ID mismatch |
| More than one ID match, none clearly newest | Several matches |

**Why the header date and not `Last-Modified`:** A copy on the FAT pen gets the date of the copy, not the date from the server. The header date is inside the file, so it stays the same after a copy.

**Cost:** 1 small request per file. For 27 files, that is 27 requests and a few seconds.

## 8. Edge cases

| Case | Behavior |
|---|---|
| Pen not connected or permission lost | Banner and "Select pen" button. Search still works. |
| Not enough free space | Before the download, show the size needed and the free space. Stop the operation. |
| Download fails, wrong size or wrong magic | Delete the part file and show an error. The pen does not change. |
| Pen unplugged during a copy | The old file stays. The app deletes the `.tmp` file at the next connect. |
| Item in the root that is not a `*.gme` file, or a subfolder | Do not show it. Do not change it. |
| No network | Search uses the cache. Download and update check show an error. |

## 9. Tests

**Unit tests (JVM, no device):**
- GME header parser. Fixtures: the first 128 bytes of `WWW Weltatlas.gme` (ID 45, `20191018`) and `Weltkarte.gme` (ID 57, `20141105`). Also a file that is too short or has bad magic.
- File name matching: `%20`, NFC/NFD (`ß`, `ö`), case.
- Product ID matching: 1 match, several matches with one newest, several without, 0 matches, name match with a different ID.
- The update decision table in section 7.
- Title cleanup, article number parser, Safe Links unwrap, German folding in search.

**Manual tests on the S24 Ultra (repeat 1 and 2 on one Android 10–13 phone):**
1. Select the pen. The pen list shows 27 files.
2. Search "weltatlas". The result shows "On pen".
3. Delete `Weltkarte.gme`, then add it again from search.
4. Run the update check. Expected: every file is up to date, or has a clear status. `WN.gme` gets "Not in catalog" (seen on the real pen, 2026-12-28).
5. Unplug the pen during a copy. Expected: the old file still plays on the pen, and the next connect removes the `.tmp` file.
6. Airplane mode. Expected: search works, other actions show errors.

## 10. Size and delivery

- One Gradle module with 6 Kotlin files: `MainActivity` (Compose UI), `Catalog` (crawl and cache), `Gme` (header parser), `Http` (requests and download), `Pen` (SAF operations), `Updates` (status logic) and the tests.
- About 1300 lines of code, plus tests.
- Delivery: a signed APK. Copy the file to the phone (USB, cloud or Quick Share) and tap it to install. No developer options or adb.
- Build machine: the Mac has JDK 25 but no Android SDK (checked 2026-12-27). A build needs the Android command-line tools and JDK 21.

## 11. Decisions (2026-12-27)

1. App name: **Pen Loader**.
2. Devices: **Android 10+** (minSdk 29).
3. Matching by product ID: **in v1** (section 7).
4. Catalog: **German only** (service.example.org).
5. Install: **APK file**, installed by tap (section 10).
6. Build: **v1 is built** (2026-12-27). `ROADMAP.md` shows the status. The manual tests with the real pen are open.
