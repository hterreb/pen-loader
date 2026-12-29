# Pen Loader: Android app spec

> summary: Spec for "Pen Loader" (app ID `page.chaser.penloader`, version 1.2), a generic Android app (Android 10+) for audio
> pens that connect as a USB drive over USB OTG. The app copies audio files from the phone to the pen, lists and deletes them
> and shows the free space. Optional: it searches an online catalog that the user chooses, downloads files to the pen and checks
> if the files on the pen are up to date. Released on Google Play. Covers: scope, measured facts, architecture, screens,
> update logic, edge cases, privacy, tests and decisions.

## 1. Scope

**Goal:** Put audio files on an audio pen from the phone, and keep the pen up to date. No computer is necessary.

**In scope:**
- Copy audio files from the phone to the pen. File types: gme, kii, ouf, mp3, wav, ogg, bnl, ap4.
- Folders: some pens read a file type only from its own folder. The app uses `book` for kii and `AP4` for ap4 when this folder is on the pen. All other files, and all files on a pen without this folder, go to the root folder. The app does not create folders.
- Show the files of these types on the pen, with size. Delete a file from the pen. Show the free space.
- Optional catalog: the user chooses one from the catalog list (section 6a), types the address of a web page with audio files, or starts a web search and taps a result.
  The app then searches the catalog by title or article number, downloads a file and copies it to the pen.
  The app holds no name and no address of a catalog.
- Optional update check: for each pen file, show a status (section 7). Update one file or all files.
- Match pen files to the catalog by file name, and by the product ID in the file header (gme files) if the name does not match.

**Out of scope:** multiple pens, background auto-updates, making your own books (the job of other tools), iOS,
pens that do not appear as a USB drive.

**Which pens work:** Pens that appear as a USB drive (mass storage) and play files of the types above. The phone needs USB OTG.
The app is tested with one pen. The app does not name pen makers or publishers, in the app name, the icon, the User-Agent or the store text.
The app and the repository hold no name and no address of a catalog. The catalog list is a file on pen.chaser.page.

**Privacy rules (hard requirements):**
- No account, no ads, no analytics, no tracking, no in-app purchases, no third-party SDK.
- The only permission is `INTERNET`. Folder access goes through the Android folder picker.
- The app makes network requests only after the user acted. Three kinds exist:
  - The catalog list loads only when the user taps "Find catalogs". The server of the developer and the servers of the listed pages see the IP address and the User-Agent.
  - The web search starts only when the user taps "Search the web". It sends the search text and the IP address to Brave Search.
  - After the user chose a catalog, the requests go only to the servers of that catalog. Those servers see the IP address and the User-Agent.
- Stored on the phone: the catalog cache, the folder permission, temporary files. Uninstall removes them.
- The privacy policy is at https://hterreb.github.io/pen-loader/privacy.html (source: `docs/privacy.html`).

**Distribution:** Google Play (task T14). The store material is in `store/`. An APK is for tests only.

## 2. Verified facts (2026-12-28)

These facts are measured on one reference catalog and one pen. The catalog is a MindTouch service portal.
The catalog operator does not allow the JSON API (`Disallow: /@*` in `robots.txt`) and asks for `Crawl-delay: 5`. The normal HTML pages are allowed. The app uses only HTML pages.

| Topic | Fact |
|---|---|
| Catalog page | One HTML page of about 220 KB. It has about 290 links to sub-pages, most of them twice (once with an empty text). The link text has entities such as `&nbsp;`, `&szlig;`, `&reg;`. |
| Sub-pages | A link on the same host with a path below the path of the catalog address. Only leaves count. The parent link gives the category. 275 sub-pages. |
| File links | A sub-page links 1 or 2 files with `<a href="...gme">` (2 editions, for example a `_RL` suffix). Decode entities in the link. One link can be wrapped in an Outlook Safe Links URL: take its `url` query parameter. |
| File hosts | One or two hosts of the catalog operator. |
| File servers | A request with `Range: bytes=0-127` gets `206` and `Content-Range: bytes 0-127/<total size>`, so one request gives the header and the file size. |
| GME header (gme files) | `0x14`: uint32 LE = product ID. `0x20`: length byte L, then an ASCII string of L bytes (a fixed signature text of a chip vendor, with a copyright year and a version, L = 49; the exact text is in `Gme.kt`). Then 8 bytes `YYYYMMDD` = file date. A language string (for example `GERMAN`) can follow. The first 128 bytes are sufficient. |
| Header examples | `WWW Weltatlas.gme`: product ID 45, date `20191018`. `Weltkarte.gme`: product ID 57, date `20141105`. |
| Match pen file to catalog | 26 of the 27 files on the current pen match a catalog URL basename (URL-decoded, Unicode NFC, case-insensitive). Unmatched: `WN.gme`. For files like this, use the product ID (section 7). |
| Pen | USB mass storage. The audio files are in the root folder. The root also holds system items (`system/`, `update/`, `TestFile/`, `TestTone/`, `System Volume Information/`, a hidden log file, `autorun.inf`, `Prodtest.txt`, ...). The app must not change these. |
| Emulator test | The refresh finds 275 sub-pages with one request. The background fill reads about 12 pages in a minute. |

**Risk:** A catalog page is not an API. The operator can change it at any time. Section 6 makes this failure visible.

## 3. Why a native app

A web app (or a wrapper around a web app) cannot do this job: Chrome on Android cannot write to a USB drive. Android Chrome has no directory picker (File System Access API), and WebUSB blocks the mass-storage class. So this must be a native app.

## 4. Architecture

- **Language and UI:** Kotlin, Jetpack Compose, one Activity, no navigation library (screens switched with a state variable).
- **minSdk 29 (Android 10):** The app must run on older phones too. All APIs in this spec exist in API 29.
- **Dependencies:** Compose, nothing more. The app uses `DocumentsContract` directly, so `androidx.documentfile` is not necessary. Use `HttpURLConnection` for HTTP and the built-in `org.json` for JSON. No Retrofit, no Room, no DI framework.
- **Pen access (Storage Access Framework):**
  - The first time, the app sends `ACTION_OPEN_DOCUMENT_TREE`, the user selects the USB drive, and the app calls `takePersistableUriPermission`. The app keeps the tree URI in SharedPreferences.
  - Each time the app starts, it checks that the URI exists and is writable. If it is, the pen is connected. If not, the app shows a "Select pen" button.
  - Free space comes from `Os.fstatvfs` on a file descriptor of the root document (tested on emulators with API 29 and 36). The root row (`COLUMN_AVAILABLE_BYTES`) needs `MANAGE_DOCUMENTS`, which a normal app cannot get. `StatFs` does not work with SAF.
  - From Android 11 on, the system picker blocks the root folder of an SD card, but it allows the root folder of a USB drive (AOSP `ExternalStorageProvider`). The virtual disk of the emulator counts as an SD card, so only a real pen can show this.
  - **Risk:** The persisted URI can stop working when the pen is plugged in again. If that happens often on a real phone, the fallback is libaums (raw USB plus its own FAT32 code). Add libaums only when SAF fails in a real test.
- **Catalog cache:** One JSON file in `filesDir` (about 90 KB for the reference catalog). That does not need a database. The file is written atomically (temp file, then rename).
- **Download and copy (the pen must stay readable at all times):**
  1. Download to `cacheDir/<name>.part`.
  2. Verify: the byte count is equal to `Content-Length`. For gme files, the bytes from `0x21` start with the signature text. If a check fails, delete the part file, show an error and do not touch the pen.
  3. Copy to the pen as `<name>.tmp`. The pen ignores this name because it does not end in a file type.
  4. Delete the old `<name>`, then rename `<name>.tmp` to `<name>` (`DocumentsContract.renameDocument`).
  5. Delete the cache file.

  Before step 3, the app compares the product ID of the download with the file of the same name on the pen. If they are different, it stops.
- **Long copies:** A copy of 180 MB to the pen can take minutes. Keep the screen on while the copy runs (`FLAG_KEEP_SCREEN_ON`). v1 has no foreground service. If Android stops the app during a copy, step 3 makes sure the old file is still intact. Each time the app connects to the pen, it deletes leftover `.tmp` files of the app. Exception: if the app was stopped between the delete and the rename in step 4, it finishes the rename, because the `.tmp` file is then the only copy.

## 5. Screens

### 5.1 Pen (home screen)
- Status bar: pen connected yes/no, free space.
- A list of the audio files (the file types in section 1) in the pen root and in the folders of section 1. Each row shows the title (from the catalog, else the file name), the size and a status badge.
- Buttons: "Check for updates", "Update all (n)".
- On each row: "Update" (only if an update is available) and "Delete" (asks for confirmation).
- Overflow menu: "Refresh catalog", "Select pen".

### 5.2 Search
- One text field. It searches the cached catalog for title and article number (5-digit numbers in the page title).
- The search ignores case and folds German characters: `ä`=`ae`, `ö`=`oe`, `ü`=`ue`, `ß`=`ss`. So "grosser weltatlas" finds "Mein großer Weltatlas".
- Each result row shows: the title without the fixed prefix of the catalog, article numbers, category and a badge if the file is already on the pen.
- Each file in a row has its own "Add to pen (xx MB)" button. A page with 2 editions shows 2 buttons with their file names.

## 6. Catalog refresh

The app is polite to the catalog server: normal HTML pages only, one request at a time, a pause between page requests.

- **When:** at first start, when the cache is older than 7 days, or on "Refresh catalog".
- **Refresh:** the HTML page at the catalog address. If the page links to other pages of the same list (same path, `page=<number>` in the query), the app reads all of them, one per second, at most 50. From them the app collects links to pen files (direct entries) and sub-pages (entries without files yet). The app keeps the known files of entries that are still on the page. A neutral `User-Agent` with the app name, a 30 s timeout and one retry.
- **Resolve:** read the sub-page of one entry (one request), find its file links, and send one `Range: bytes=0-127` request per file (section 2). Store product ID, date and size. An entry without a file is stored as empty and is not shown. A tap on an entry in the search list resolves it at once.
- **ZIP archives:** a link to a `.zip` file is an entry too. To resolve it, the app reads only the file list at the end of the archive (two `Range` requests, at most 64 KB). Each audio file in the archive becomes a file of the entry, with the address `<archive>#<path in the archive>`. An archive without audio files is not shown. To add a file, the app downloads the archive to the phone, unpacks this one file, checks its size, deletes the archive and copies the file to the pen.
- **Background fill:** while the app is in the foreground and entries are unresolved, the app resolves one entry at a time, with at least 5 seconds between two page requests (`PAGE_GAP_MS`). It never runs together with a user action. It stops when the app leaves the foreground and goes on at the next start. A failed page is skipped and comes again in the next round, 60 seconds later. The Search tab shows "Reading catalog pages: 40 of 276". The cache file is written after every 10 pages and when the fill stops.
- **Entry:** `{pageId, title, articleNumbers[], category, resolved, files: [{url, filename, productId, date, size}]}`. `pageId` is the address of the sub-page. A file whose header cannot be read gets `productId = null`. It can still match by name.
- **No files:** If the page has neither pen file links nor sub-pages, the refresh shows "No audio files found at this address".
- **Show failures:** If the new page has fewer than 50 % of the entries in the old cache, keep the old cache and show "Catalog structure changed, refresh failed".
- **Moved file:** If a file address answers 404 during a check or a transfer, the app resolves its entry again once and tries again.

## 6a. Catalog list and web search

- Goal: two taps from the start of the app to a catalog. Tap 1: the button "Find catalogs". Tap 2: a catalog.
- The button is on the Pen tab while no catalog is chosen, and at the top of the catalog choice (Search tab).
- **Catalog list:** `https://pen.chaser.page/catalogs.txt`, plain text, one catalog per line, in the order of the app: the address, then the word `unsupported` when the app cannot read this catalog yet. The app shows such a catalog with "Not supported yet", without a tap action. Blank lines and lines that start with `#` are ignored. The file is not in this repository.
- **Label:** the app loads each page of the list once and shows its live title. If the page does not load, the label is the host name. The file and the app hold no names.
- Reason: a search engine is not reliable enough as the first way. On 2026-12-29, each tested engine changed the order, showed a bot check or never showed results.
- **Web search:** the second way, for other catalogs. The button "Search the web" opens the result page of Brave Search (`https://search.brave.com/search?q=<text>`) in a WebView in the app. The app sends the search text and the IP address to Brave Search. The app shows this next to the button.
- The catalog choice also has one text field "Web address, or a search text". If the text is a usable address, the row "Use <address>" starts the refresh. Other text is the search text.
- Reason for Brave Search (measured on 2026-12-29): the reference catalog was first in all 10 searches that showed results, with DuckDuckGo in 4 of 8. Startpage never showed results after a fresh install: its check did not end.
- A result link goes to `search.brave.com/go/...`, which redirects to the page. The app takes the target of the redirect.
- An empty field gives the query "Hörstift Serviceportal Audiodateien Download gme" for every phone language. Measured on 2026-12-29: the first result is the reference catalog. An English query found only sound effects of ballpoint pens.
- A tap on a result does not open the page. `shouldOverrideUrlLoading` takes each main-frame address outside the search engine and loads this address as the catalog. The result page closes when the catalog is loaded. If the page has no audio files, the result page stays open and the app shows "No audio files found at this address. Tap another result."
- WebView settings: JavaScript is on (the check of the search engine needs it), no file or content access, no JavaScript interface, no location, no third-party cookies. Cookies, cache and web storage are cleared when the WebView closes.
- Close or Back returns to the choice. An error page shows a short text.
- The app does not try to get around a bot check of the search engine. If the check appears, the user passes it in the WebView (a tap on "Verify") and then sees the results. Seen on 2026-12-29 after many test searches from one connection.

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
| `.gme`: dates are equal or cannot be read, and the sizes are different | Update available |
| Other file type: the sizes are different | Same name, other size. No update is offered: without a product ID, the file on the pen can be a different recording of the user |
| All other cases | Up to date |
| F does not match a catalog file, and all entries are resolved | Not in catalog |
| F does not match, and entries are not resolved yet | Probe (below). Then Found, or "Not found yet" |
| Name matches, product ID is different | Name/ID mismatch |
| More than one ID match, none clearly newest | Several matches |

**Why the header date and not `Last-Modified`:** A copy on the FAT pen gets the date of the copy, not the date from the server. The header date is inside the file, so it stays the same after a copy.

**Probe:** If F has no match while entries are unresolved, the app asks the folders of the known file addresses (distinct, at most 5) for the file name (percent-encoded), with one Range request each. A hit has the same product ID (gme) or the same name (other types). It counts as a match. No hit gives "Not found yet".

**Cost:** 1 small request per file (up to 5 more for a file without match while entries are unresolved). For 27 files, that is 27 requests and a few seconds.

## 8. Edge cases

| Case | Behavior |
|---|---|
| Pen not connected or permission lost | Banner and "Select pen" button. Search still works. |
| Not enough free space | Before the download, show the size needed and the free space. Stop the operation. |
| Download fails, wrong size or wrong magic | Delete the part file and show an error. The pen does not change. |
| Pen unplugged during a copy | The old file stays. The app deletes the `.tmp` file at the next connect. |
| Item that is not a file of the listed types, or another subfolder | Do not show it. Do not change it. |
| No network | Search uses the cache. Download and update check show an error. The background fill waits and tries again. |

## 9. Tests

**Unit tests (JVM, no device):**
- GME header parser. Fixtures: the first 128 bytes of `WWW Weltatlas.gme` (ID 45, `20191018`) and `Weltkarte.gme` (ID 57, `20141105`). Also a file that is too short or has bad magic.
- File name matching: `%20`, NFC/NFD (`ß`, `ö`), case.
- Product ID matching: 1 match, several matches with one newest, several without, 0 matches, name match with a different ID.
- The update decision table in section 7.
- Title cleanup, article number parser, Safe Links unwrap, German folding in search.
- Sub-page extraction (nested paths, duplicates, entities), one request per refresh, resolve, kept files, cache write rule, probe, 404 retry, redirect link of the search engine.

**Manual tests on a real phone with a real pen (repeat 1 and 2 on one Android 10–13 phone):**
1. Select the pen. The pen list shows 27 files.
2. Search "weltatlas". The result shows "On pen".
3. Delete `Weltkarte.gme`, then add it again from search.
4. Run the update check. Expected: every file is up to date, or has a clear status. `WN.gme` gets "Not in catalog" (seen on the real pen, 2026-12-28).
5. Unplug the pen during a copy. Expected: the old file still plays on the pen, and the next connect removes the `.tmp` file.
6. Airplane mode. Expected: search works, other actions show errors, the background fill waits.

## 10. Size and delivery

- One Gradle module with 7 Kotlin files: `MainActivity` (Compose UI), `Catalog` (page reader and cache), `Catalogs` (file types, address check), `Search` (web search links), `Gme` (header parser), `Http` (requests and download), `Pen` (SAF operations), `Updates` (status logic) and the tests.
- About 1900 lines of code, plus tests.
- Delivery: a signed app bundle (AAB) on Google Play. For tests, a signed APK that you copy to the phone and tap to install.
- A build needs the Android command-line tools and JDK 21.

## 11. Decisions

1. App name: **Pen Loader**.
2. Devices: **Android 10+** (minSdk 29).
3. Matching by product ID: **in scope** (section 7).
4. Catalog: **chosen by the user** by address or by a web search that the user starts. No list of catalogs in the app. No catalog is required.
5. File types: gme, kii, ouf, mp3, wav, ogg, bnl, ap4.
6. App ID: **`page.chaser.penloader`** (owner decision, 2026-12-28). It cannot change after the first Play upload.
7. Distribution: **Google Play**, developer "chaser studios". Privacy page on GitHub Pages (`docs/`).
8. Build: v1 is built (2026-12-27). `ROADMAP.md` shows the status. The manual tests with the real pen are open.
