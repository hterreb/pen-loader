# Google Play Console: proposed answers

> summary: Proposed answers for each Play Console declaration of Pen Loader (page.chaser.penloader, version 1.2),
> each with a one-line reason from the code. Points where the owner must decide are marked "OWNER DECIDES".
> Sources: Google Play help pages, checked 2026-12-28. The owner must check each answer in the live form.

## Facts from the code that the answers use

- Manifest: one permission, `INTERNET`. No `MANAGE_EXTERNAL_STORAGE`, no other permission. `allowBackup="false"`.
- Folder access: Android folder picker (`ACTION_OPEN_DOCUMENT_TREE`). The app keeps the folder permission.
- Network: requests only after the user acted. (a) The user taps "Search the web": a WebView loads the result page of DuckDuckGo. The search text
  and the IP address go to DuckDuckGo. (b) After the user chose a catalog: HTML page requests (one at a time, 5 seconds apart),
  file header requests and downloads, only to the servers of that catalog. Header sent: a neutral `User-Agent` (`Http.kt`).
  The app has no list of catalogs and no catalog address.
- On the phone: catalog cache (`filesDir/catalog.json`), temporary `.part` files in `cacheDir`, the folder permission in
  SharedPreferences. Nothing leaves the phone except the requests above.
- No SDK for ads, analytics, crash reports or login. No account.

## Forms

| # | Form | Proposed answer | Reason from the code |
|---|---|---|---|
| 1 | Privacy policy | Enter `https://hterreb.github.io/pen-loader/privacy.html` | The app uses the network and the folder permission. The page is `docs/privacy.html`. Check that the page is live before you submit. |
| 2 | App access | "All functionality is available without special access." No login details | No account and no login in the code. OWNER DECIDES: add a note for the reviewer that a USB audio pen is needed to test the copy function. |
| 3 | Ads | "No, my app does not contain ads" | No ad SDK, no ad code. |
| 4 | Content rating (IARC questionnaire) | Category: "Utility, Productivity, Communication or Other". Violence, sexual content, language, controlled substances, gambling, user-generated content, location sharing, digital purchases: all "No". Expected result: lowest rating | The app is a file copy tool. It shows only file names and sizes. OWNER DECIDES: answer the internet-access question as the live form words it. The user can type any catalog address or search the web, but the app only lists and downloads audio file types. The WebView shows only the result page of the search engine. A tap on a result does not open the page. |
| 5 | Target audience and content | Age group: 18 and over only. The app is not designed for children | The app is a tool for parents and adults who load audio onto a pen. Only "18 and over" avoids the Families policy. OWNER DECIDES: if you add younger groups, the Families policy applies and the form asks more questions. |
| 6 | News apps | "My app is not a news app" | No news content. |
| 7 | Data safety | See "Data safety form" below | |
| 8 | Government apps | "No" | The app has no link to a government body. |
| 9 | Financial features | "My app doesn't provide any financial features" | No payments, no purchases. Every app must submit this form. |
| 10 | Health | "My app does not have any health features" | No health data. Every app must submit this form. |
| 11 | Category and tags | Type: App. Category: Tools. Tags: choose from the list the tags for file management, audio and utilities | The app copies, lists and deletes files. OWNER DECIDES: "Music & Audio" is also possible, but Google may then expect a player. The app does not play audio. |
| 12 | Contact details | Email: the support address (the same as `CONTACT_EMAIL` in the privacy policy). Website: `https://hterreb.github.io/pen-loader/`. Phone: optional | The email is public on the listing. OWNER DECIDES: the address, and if you give a phone number. |
| 13 | Permissions declaration | Not needed | `INTERNET` is a normal permission. |
| 14 | Advertising ID | "No" | No ad SDK, no use of the advertising ID. |
| 15 | App ID | `page.chaser.penloader` | The owner decided this. It cannot change after the first upload. Check that `app/build.gradle.kts` uses the same ID. |

## Data safety form

Proposed answers:

1. Does your app collect or share any of the required user data types? **Proposal: No.**
2. Account creation: **The app does not allow account creation.**
3. Data deletion and encryption questions: not asked when you answer "No" to question 1.

Reasons:

- Google defines "collect" as sending data off the device. The app sends off the device only (a) the search text and the IP address
  to DuckDuckGo, when the user taps "Search the web", and (b) the HTTP requests to the catalog server that the user chose. These carry the IP address
  (unavoidable for any network request) and the `User-Agent`. The app has no server of its own. The developer receives nothing.
- Google says that the developer must disclose IP addresses by how the app uses them. It names IP-based location as a case
  to declare. Pen Loader does not use the IP address for location or for any other purpose.
- Google exempts transfers that a user starts and expects. A web search, a catalog page load or a download that the user starts is such a transfer.
- Data held only in memory, no longer than the request needs, can count as ephemeral. The app does not log requests.
- The catalog cache, the folder permission and the temporary files stay on the phone. This is not "collection".

OWNER DECIDES (risk 1): the answer "No data collected or shared" relies on the reading that the request to a server that the
user chose, and the search text that the user types and sends to a search engine, are not collection by the developer.
The search text is new in this version: check it with extra care. Google's pages do not state this case word for word. A cautious owner can
instead declare nothing but explain it in the privacy policy (done in `docs/privacy.html`). Do not declare data types that
the app does not send.

OWNER DECIDES (risk 2): the form must match the privacy policy. Both say the same now. Change both together.

OWNER DECIDES (risk 3): the app is generic and the user can type any address. The listing says that the app contains no
audio file and has no list of catalogs. The app has no catalog name or address, so the review has nothing to check against intellectual property claims. A web search result page can show any site: the app only reads
pages that the user taps, and only pen file types. This is outside the forms but can block the review.

## Sources (checked 2026-12-28)

- Data safety section (collect, share, ephemeral, IP address): https://support.google.com/googleplay/android-developer/answer/10787469
- App content page (privacy policy, ads, app access, target audience, content ratings): https://support.google.com/googleplay/android-developer/answer/9859455
- Financial features declaration (every app must complete it): https://support.google.com/googleplay/android-developer/answer/13849271
- Health apps declaration (every app must complete it): https://support.google.com/googleplay/android-developer/answer/14738291
- Government apps declaration: https://support.google.com/googleplay/android-developer/answer/9514050
- Developer Program Policy: https://support.google.com/googleplay/android-developer/answer/17517561

News self-declaration: a search result says that apps that describe themselves as news or magazine apps must complete it.
Pen Loader is not one. The help page for it was not opened.

## Not verified

- The live Play Console forms were not opened. Form wording and the options of the IARC questionnaire can differ.
- Google's pages do not state word for word how an IP address that a user-chosen server sees is treated. Answer 1 of the
  data safety form is a reading of the definitions, not a quote.
