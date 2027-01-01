# Google Play Console: proposed answers

> summary: Proposed answers for each Play Console declaration of Pen Loader (page.chaser.penloader, version 1.2),
> each with a one-line reason from the code. Points where the owner must decide are marked "OWNER DECIDES".
> Sources: Google Play help pages, checked 2026-12-28. The owner must check each answer in the live form.

## Facts from the code that the answers use

- Manifest: one permission, `INTERNET`. No `MANAGE_EXTERNAL_STORAGE`, no other permission. `allowBackup="false"`.
- Folder access: Android folder picker (`ACTION_OPEN_DOCUMENT_TREE`). The app keeps the folder permission.
- Network: no request before the user taps "Find catalogs", starts a web search or chooses a catalog. (0) The user taps "Find catalogs": the app loads `https://pen.chaser.page/catalogs.txt`
  (static file of the developer at Cloudflare, no log) and each page in the list once, for its title. (a) The user taps "Search the web": a WebView loads the result page of Brave Search. The search text
  and the IP address go to Brave Search. (b) After the user chose a catalog: HTML page requests (in the background one at a time, 5 seconds apart, only while the app is open),
  file header requests and downloads, only to the servers of that catalog. Header sent: a neutral `User-Agent` (`Http.kt`).
  The app and this repository hold no catalog address. The list is a file on pen.chaser.page, not in this repository.
- On the phone: catalog cache (`filesDir/catalog.json`), temporary `.part` files in `cacheDir`, the folder permission in
  SharedPreferences. Nothing leaves the phone except the requests above.
- No SDK for ads, analytics, crash reports or login. No account.

## Forms

| # | Form | Proposed answer | Reason from the code |
|---|---|---|---|
| 1 | Privacy policy | Enter `https://hterreb.github.io/pen-loader/privacy.html` | The app uses the network and the folder permission. The page is `docs/privacy.html`. Check that the page is live before you submit. |
| 2 | App access | "All functionality is available without special access." No login details | No account and no login in the code. OWNER DECIDES: add a note for the reviewer that a USB audio pen is needed to test the copy function. |
| 3 | Ads | "No, my app does not contain ads" | No ad SDK, no ad code. |
| 4 | Content rating (IARC questionnaire) | Category: "Utility, Productivity, Communication or Other". Violence, sexual content, language, controlled substances, gambling, user-generated content, location sharing, digital purchases: all "No". Expected result: lowest rating | The app is a file copy tool. It shows only file names and sizes. OWNER DECIDES: answer the internet-access question as the live form words it. The user can choose a catalog from the list of the developer, type any catalog address or search the web, but the app only lists and downloads audio file types. The WebView shows only the result page of the search engine. A tap on a result does not open the page. |
| 5 | Target audience and content | Age group: 18 and over only. The app is not designed for children | The app is a tool for parents and adults who load audio onto a pen. Only "18 and over" avoids the Families policy. Decided by the owner on 2026-12-29. |
| 6 | News apps | "My app is not a news app" | No news content. |
| 7 | Data safety | See "Data safety form" below | |
| 8 | Government apps | "No" | The app has no link to a government body. |
| 9 | Financial features | "My app doesn't provide any financial features" | No payments, no purchases. Every app must submit this form. |
| 10 | Health | "My app does not have any health features" | No health data. Every app must submit this form. |
| 11 | Category and tags | Type: App. Category: Tools. Tags: choose from the list the tags for file management, audio and utilities | The app copies, lists and deletes files. Decided by the owner on 2026-12-29. |
| 12 | Contact details | Email: the support address (the same as in the privacy policy). Website: `https://hterreb.github.io/pen-loader/`. Phone: optional | The email is public on the listing. OWNER DECIDES: the address, and if you give a phone number. |
| 13 | Permissions declaration | Not needed | `INTERNET` is a normal permission. |
| 14 | Advertising ID | "No" | No ad SDK, no use of the advertising ID. |
| 15 | App ID | `page.chaser.penloader` | The owner decided this. It cannot change after the first upload. Check that `app/build.gradle.kts` uses the same ID. |

## Data safety form

Proposed answers:

1. Does your app collect or share any of the required user data types? **Yes.** Decided by the owner on 2026-12-29.
2. Is all of the user data encrypted in transit? **Yes.** The app uses only https.
3. Account creation: **The app does not allow account creation.**
4. Can users request that their data is deleted? **No.** The developer has no data.
5. Data type: **App activity > In-app search history.** Collected: yes. Shared: no. Processed ephemerally: no.
   Users can choose: yes, because the user can type the address of a catalog instead. Purpose: App functionality.
6. All other data types: not collected, not shared.

Reasons:

- Google defines "collect" as sending data off the device. If the user taps "Search the web", the app sends the search text to Brave Search.
- Google does not count a transfer as "shared" when the user starts it and expects it. The button and the note below it say where the text goes.
- The app does not know how long Brave Search keeps the text. So "ephemeral" cannot be claimed.
- Google says that the developer must disclose IP addresses by how the app uses them, for example for a location. Pen Loader does not use
  the IP address. Each server sees it, as for any network request, and the privacy policy says so.
- The catalog cache, the folder permission and the temporary files stay on the phone. This is not "collection".

Risk 1: Google exempts "a webview in which users are navigating the open web". With this reading, the answer to question 1 could
be "No". "Yes" is the cautious answer: a declaration that is too wide costs one line in the listing, a missing one can block the app.

OWNER DECIDES (risk 2): the form must match the privacy policy. Both say the same now. Change both together.

Risk 3: the app is generic and the user can type any address. The listing says that the app contains no audio file.
The app holds no catalog name or address. But the developer publishes the list on pen.chaser.page, and the app shows the live
title of each page in it. So a name of a pen maker can appear on the screen, and a reviewer can ask about it. Answer: the list links to
public download pages of several pen makers and publishers, and the files come from their servers. The owner chose this list on 2026-12-29.
A web search result page can show any site: the app only reads pages that the user taps, and only pen file types. This is outside the forms but can block the review.

## Sources (checked 2026-12-28)

- Data safety section (collect, share, ephemeral, IP address): https://support.google.com/googleplay/android-developer/answer/10787469
- App content page (privacy policy, ads, app access, target audience, content ratings): https://support.google.com/googleplay/android-developer/answer/9859455
- Financial features declaration (every app must complete it): https://support.google.com/googleplay/android-developer/answer/13849271
- Health apps declaration (every app must complete it): https://support.google.com/googleplay/android-developer/answer/14738291
- Government apps declaration: https://support.google.com/googleplay/android-developer/answer/9514050
- Developer Program Policy: https://support.google.com/googleplay/android-developer/answer/17517561

News self-declaration: a search result says that apps that describe themselves as news or magazine apps must complete it.
Pen Loader is not one. The help page for it was not opened.

## Submitted answers and open points

- The forms were submitted in the Play Console on 2027-01-01 with the answers above. Two answers were not in the table:
  the rating questionnaire asks if the app offers online content: "Yes" (the catalogs), with "No" for violence, sexual content, language and drugs.
  The store listing asks if images need an AI label: "Do not label" (icon and feature graphic are flat drawings, the screenshots are real).
- Google's pages do not state word for word how an IP address that a user-chosen server sees is treated. The answers in the
  data safety form are a reading of the definitions, not a quote.
