# Plan: predicted searches in other apps (pre-search)

Status: plan only, nothing is built. Checked against v1.3.0 and public API documentation on 2026-12-22. Nothing here was tried on the phone.

## Goal

If you search the same thing in an app at about the same time most days, Spotlight should have that search ready when you open it, and where possible its results too.

**Example.** You search "lofi beats" in YouTube most nights around 10 PM. At 10:05 PM you open Spotlight and, before you type, one row says **lofi beats, YouTube**. One tap opens the results in YouTube. With Phase C, the top videos are already listed under it.

"Shows the results at times" is read as: in empty search, when you open Spotlight during those times. It does not send notifications.

## Does it fit?

The idea has two halves, and they fit very differently.

| Half | Fit | Why |
|---|---|---|
| **Predict the search** and offer it in one tap | Good | Works offline for every app Spotlight can already search in, and reuses the empty-search screen |
| **Fetch the results** ahead of time | YouTube only, for now | Android does not let one app read another app's search results, so each app needs a public API |

**Recommendation:** build the prediction first, then add YouTube results only if the predictions prove right often enough.

### Against the project's rules

| Rule | Result |
|---|---|
| One shared set of base weights | Kept. A search is shown or not by a simple count (below), so it adds no weight and never touches training |
| No noticeable latency | Kept if fetching runs on its own thread and opening Spotlight only reads what is in memory |
| Replay real data before changing ranking | **Not possible yet.** Nothing records what was searched and when, so Phase A has to collect it |
| Privacy | Phases A and B stay on the phone. Phase C sends predicted searches to Google and needs your decision |

### What already exists

| Needed | Today | Gap |
|---|---|---|
| Open a search inside an app | Search links for 16 apps (`SearchIndex.buildSearchableAppsStatic`) | None |
| Know your past searches | `LearnedRanking.terms` counts single words per app | No full search text, no time |
| Know the time pattern | `TimeOfDayUsage` does this for apps | Not for searches |
| A place to show it | `SearchRanker.emptyLayout`, 6 rows | One row has to give way |
| Something that runs when you switch app | `SwitchSuggestions.onForeground` | None |
| Internet access | The app has no `INTERNET` permission and no network code | All of it (Phase C only) |

App prediction worked from the first day because Android keeps a history of app openings. It keeps no history of searches, so this feature starts from zero. It also sees only searches made **through Spotlight**. Searches typed inside YouTube itself stay invisible, and reading them through the accessibility service is ruled out as too invasive.

## Which apps can be supported

"Predict" means the one-tap row. "Results" means showing them inside Spotlight.

| App | Predict | Results | Reason |
|---|---|---|---|
| YouTube | Yes | **Yes** | Official API: [100 searches a day free](https://developers.google.com/youtube/v3/determine_quota_cost) per key |
| YouTube Music | Yes | No | No public API of its own |
| Amazon | Yes | No | API needs an affiliate account with [10 sales in the past 30 days](https://affiliate-program.amazon.com/creatorsapi/docs/en-us/introduction) |
| Reddit | Yes | Later, maybe | The API reportedly [needs approval, and access without a login is blocked](https://www.activepieces.com/blog/reddit-api-access-in-2026-how-to-get-started) (third-party source) |
| Play Store, Flipkart, Meesho, Ajio, Nykaa, Blinkit, Zepto, JioMart, Swiggy, Tata CLiQ, LinkedIn | Yes | No | No open product or search API that I know of; not checked one by one |
| Spotify | Not today: no search link in the app | Later, maybe | API needs a [Premium account](https://developer.spotify.com/blog/2026-02-06-update-on-developer-access-and-platform-security) |
| Apple Music | No: it ignores search links | Later, maybe | Apple's search API is [about 20 calls a minute](https://performance-partners.apple.com/search-api), but its terms allow only promoting store content |

**Ways around this that do not work**
- **Android's shared search (AppSearch, global search suggestions).** Reading across apps needs `READ_GLOBAL_APP_SEARCH_DATA` or, for protected providers, `GLOBAL_SEARCH`. [Android's own manifest](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/res/AndroidManifest.xml) limits both to system apps or special roles. A few apps may expose unprotected suggestions; Phase A can list them on the phone.
- **Opening the app and reading its screen through accessibility.** The app would have to come to the front, interrupting you.
- **Loading shop websites in a hidden browser.** Heavy on memory and battery, logged out, and it breaks whenever a site changes.

## How a search is predicted

Each app and search text pair is judged by itself:

`confidence = days it was searched in this time window / (days observed + 2)`

- The time window is the current hour, plus or minus one.
- Days observed is up to 14. For a weekly habit, only this weekday counts, over 4 weeks.
- The `+ 2` keeps a short history from looking certain.
- Show it at **0.5 or more** with at least **3** matching days. Show at most one: the highest, ties to the most recent.
- Hide it once you have made that search in this window today.

| Search | Matching days | Confidence | Shown? |
|---|---|---|---|
| "lofi beats", YouTube, 10 PM | 9 of 14 | 9 / 16 = 0.56 | Yes |
| "milk", Blinkit, Sunday 9 AM | 3 of 4 Sundays | 3 / 6 = 0.50 | Yes |
| "standup comedy", YouTube, 9 PM | 5 of 14 | 5 / 16 = 0.31 | No |
| "usb c cable", Amazon, 4 PM | 1 of 14 | 1 / 16 = 0.06 | No |
| "new song", YouTube, 8 PM | 2 of 2 | 2 / 4 = 0.50 | No, only 2 days |

The 0.5 and the 3 days are starting guesses, to be set from your data in Phase A. One-off searches such as "usb c cable" can never be predicted this way. The feature is only worth building if you repeat searches, and that is still unknown.

## Phase A: record and measure (no visible change)

- New `search/SearchHistory.java`, pure Java so it can be tested: the rows, the confidence rule and the clean-up.
- A row holds the time, the app's package and the search text (lower case, extra spaces removed). It keeps 28 days and at most 300 rows, in its own preferences file so that clearing it is simple.
- Also store the times empty search was opened, and which empty-search row was tapped, by position only. Without these, "how often would it have been right" cannot be calculated.
- Record in `SpotlightActivity.launchSearchItem`, only for "Search in app" rows. Contacts, files and Google searches are not recorded.
- Use `SearchItem.searchText`, not the typed text: "cats on youtube" should be saved as "cats". Rows reopened from recents do not carry their search text today, so `SearchRanker.recentItem` has to restore it.
- Clean up with the existing removals (`RemovedApps`). Add "Clear search history" to App info. The debug export shows counts only.
- **Fix found while planning:** on the lock screen, empty search hides contacts and files but not past "Search in YouTube for ..." rows, so a past search can be read without unlocking. Found by reading `emptySuggestions` and `emptyLayout`, not tried on the phone.
- Replay test, like `SwitchReplay`: walk through the log in order and predict each opening from earlier data only.

**Gate to Phase B.** After at least 14 days:

| Check | Needed |
|---|---|
| Times it would have been shown | 30 or more, otherwise keep collecting |
| Right when shown | At least 1 in 3 |
| Against the row it replaces | Tapped at least 2 points more often |

If it fails, stop here. The cost is one small file and the lock-screen fix is still useful.

## Phase B: show the predicted search

- Empty search only. Quickball and the apps widget hold apps, and giving up a slot there would lower their measured hit rates.
- It takes the **third contact/file row**. The 3 app rows, and the first contact and first file, stay.

| Row | Today | With a predicted search |
|---|---|---|
| 1 to 3 | Apps | Apps |
| 4 | Contact | Contact |
| 5 | File | File |
| 6 | Next contact or file | **lofi beats, YouTube** |

- With no confident search, which should be most of the time, the screen is exactly as today.
- The row is chosen on the existing background thread after an app switch, and refreshed when the hour changes. Opening Spotlight only reads it.
- Never shown on the lock screen. Long-press offers "Don't suggest this".
- Count shown and tapped per day, like `PredictionScore`, and show both in App info. If fewer than 1 in 5 are tapped over two weeks, raise the threshold or remove the row.

## Phase C: YouTube results ahead of time

**Needs your decision first.** Adding `INTERNET` ends the guarantee that this app cannot send anything out. Android grants it at install without asking.

| What leaves the phone | To whom | When |
|---|---|---|
| The predicted search text, your API key and IP address | Google | Once per predicted time window, even if you then do not open Spotlight |

- **Off by default**, with one switch in App info. Turning it on explains the table above. Turning it off deletes saved results.
- **API key:** you create a free key and paste it into the app. It cannot be in the code: the repo and the APK are public, and [YouTube's rules](https://developers.google.com/youtube/terms/developer-policies) forbid keys in open source projects. Never log or export it.
- **When it fetches:** the screen is on, a confident search's window has started, and there is no result from this window. At most 10 a day, against the limit of 100. No timers and no background job.
- **Own thread.** Not the `SwitchSuggestions` thread, where a slow network would hold up app predictions, and not `SearchIndex.IO`, which typed search uses. Time out after 5 seconds, with no retry until the next app switch.
- **Showing it:** up to 3 video titles with channel names under the row, marked as YouTube. A tap opens the video. Text only at first, since thumbnails mean more downloads. While the now-playing card is showing, only the single row appears.
- **If nothing arrived in time**, the plain Phase B row shows. Spotlight never waits and shows no spinner.
- **Kept for 24 hours**, then deleted. YouTube's limit is 30 days.
- YouTube's rules also require a privacy policy that users accept. That matters because the release is public, so write a short one before shipping this.

**Worked example, 10 PM**

| Time | What happens |
|---|---|
| 9:02 PM | You switch apps. "lofi beats" is confident for this window, so one request goes out |
| 9:03 PM | Three videos are saved in memory and on disk |
| 10:05 PM | You open Spotlight. The row and videos are read from memory, with no network |
| 10:06 PM | You tap a video. The row is hidden for the rest of tonight's window |

A window of plus or minus one hour is why the request can go out at 9 PM for a 10 PM habit.

**More apps later:** each new source needs a free official API, a key you own, and its own switch. Build YouTube directly and add a shared structure only when a second source is real.

## Tests

- **A:** the five confidence examples above; the window across midnight; the 28-day and 300-row limits; a removed app's rows go; "cats on youtube" saves "cats"; no past searches on the lock screen.
- **B:** at most one row and never more than 6; without a prediction the list is identical to today's; hidden after use, when locked, and after "Don't suggest this".
- **C:** reading a saved YouTube reply; quota reached, no network and bad key all give the plain row; the daily cap; switched off means no request. `org.json` is only a stub in `android.jar`, so the tests need the real library on their classpath.

**Can only be checked on the phone:** how it looks with the keyboard open, opening speed before and after, HyperOS blocking the network in the background, battery use, and opening videos in YouTube.

## Order and timing

1. **Phase A can start now.** It changes no ranking, so it does not disturb the Phase 6 data being collected.
2. **Phase 6** comes next, on its own schedule. Do not ship Phase B before that data is copied: a new shortcut to YouTube would change the app openings being measured.
3. **Phase B** once its gate passes.
4. **Phase C** after two weeks of Phase B, if predictions are being tapped and you accept the network permission.

## Risks

| Risk | Handling |
|---|---|
| You rarely repeat searches, or rarely search through Spotlight | Phase A measures it before anything visible is built |
| An embarrassing or outdated suggestion | Hidden when locked, "Don't suggest this", clear history, high threshold |
| Search history is sensitive | Stays on the phone, 28 days, never in the repo or the debug export |
| Google changes quota or rules | Falls back to the plain row, which needs no network |
