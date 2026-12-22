# Plan: live app results above "Search in" rows

Status: plan only, nothing is built. Checked against v1.3.0 and public API documentation on 2026-12-22. Nothing here was tried on the phone.

## Goal

When you type a search and the internet is working, show real results from the app directly above its "Search in ... for ..." row. Without internet, search looks exactly as it does today.

An earlier version of this plan predicted searches from your habits. That was dropped: nothing is predicted, and no search history is recorded.

**Example.** You type "lofi beats". The list is drawn with the best match at the bottom, next to the search bar:

| With internet | Without internet |
|---|---|
| Search Google for "lofi beats" | Search Google for "lofi beats" |
| Video 3 | |
| Video 2 | |
| Video 1 | |
| **Search in YouTube for "lofi beats"** | **Search in YouTube for "lofi beats"** |

Other rows, such as "Search in Amazon", keep the places they have today. Tapping a video opens it in the YouTube app.

## Which apps can show results

Android does not let one app read another app's search results, so each app needs an official API. **Only YouTube is practical now.** Every other app keeps its plain "Search in" row.

| App | Live results | Reason |
|---|---|---|
| YouTube | **Yes** | Official API: [100 searches a day free](https://developers.google.com/youtube/v3/determine_quota_cost) per key |
| YouTube Music | No | No public API of its own |
| Amazon | No | API needs an affiliate account with [10 sales in the past 30 days](https://affiliate-program.amazon.com/creatorsapi/docs/en-us/introduction) |
| Reddit | Later, maybe | The API reportedly [needs approval, and access without a login is blocked](https://www.activepieces.com/blog/reddit-api-access-in-2026-how-to-get-started) (third-party source) |
| Spotify | Later, maybe | API needs a [Premium account](https://developer.spotify.com/blog/2026-02-06-update-on-developer-access-and-platform-security), and Spotlight has no Spotify search row today |
| Apple Music | Later, maybe | Apple's search API allows [about 20 calls a minute](https://performance-partners.apple.com/search-api), but only to promote store content |
| Play Store, Flipkart, Meesho, Ajio, Nykaa, Blinkit, Zepto, JioMart, Swiggy, Tata CLiQ, LinkedIn | No | No open search API that I know of; not checked one by one |

Android's shared search is closed to normal apps: the permissions for it are [limited to system apps or special roles](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/res/AndroidManifest.xml). Reading another app's screen, or loading shop sites in a hidden browser, would be intrusive and break often.

## Does it fit?

| Rule or part | Result |
|---|---|
| Ranking and base weights | Untouched. Videos are placed next to their row after ranking, so they have no score |
| Latency | On-device results appear first, as today. Videos are added when they arrive |
| Screen code | Good fit. `SpotlightActivity.onQueryChanged` already adds slower file results in a second stage and drops replies to old queries |
| Phase 6 data | Not disturbed. A video tap opens YouTube, as the "Search in" row does |
| Privacy | **The real cost.** The app has no internet permission today, and typed text would go to Google |

## When it asks YouTube

Sending every letter would waste the 100 daily searches and send Google things you were looking for on the phone, such as a contact's name. So a request goes out only when all of these hold:

1. The internet works. Android must report the connection as validated, not just Wi-Fi connected.
2. You stopped typing for half a second, with at least 3 letters.
3. A "Search in YouTube" row is showing.
4. Either you named YouTube ("lofi on youtube", "/youtube lofi"), or nothing on the phone matched.
5. The phone is unlocked.

| You type | Sent to Google? | Why |
|---|---|---|
| "lofi beats" | Yes, once | Nothing on the phone matches |
| "lofi beats on youtube" | Yes, as "lofi beats" | YouTube is named |
| "asha", a contact | No | Found on the phone |
| "whatsapp" | No | Found on the phone |
| "asha", not a contact | Yes | Nothing on the phone matches, so a mistyped or missing name can still be sent |

**Why the pause matters:** "lofi beats" is 10 characters. Asking on every one from the third would use 8 of the 100 daily searches. Waiting for a pause normally uses 1 or 2, which allows about 50 to 100 searches a day.

Rule 4 has to wait until contacts and files have both been checked. Otherwise a slow file search would look like "nothing matched".

## How it is built

**New `search/YouTubeResults.java`**
- One request for 3 videos, titles and channel names only. No pictures at first, since they mean more downloads.
- Its own single thread. Typed search uses `SearchIndex.IO`, and a slow network must not hold it up.
- Give up after 3 seconds, with no retry.
- Keep the last 50 searches in memory, so repeating or deleting letters costs nothing. Nothing is saved to storage.
- After Google says the daily limit is reached, stop asking until the limit resets.

**Changes to existing files**

| File | Change |
|---|---|
| `AndroidManifest.xml` | Add `INTERNET` and `ACCESS_NETWORK_STATE`. Android grants both without asking |
| `SpotlightActivity` | Third stage after contacts and files; ignore the reply if the text has changed |
| `SearchRanker` | A pure method that places up to 3 videos directly above the YouTube row. It also has to work for "/youtube ..." commands, which take a separate path today |
| App info | On/off switch, API key box, and searches used today |

- Rows below the videos do not move when they arrive, and Enter still opens the best match. Rows above them shift up.
- Tapping a video teaches the same thing as tapping "Search in YouTube" does today. It is not added to recents, so it cannot appear on the lock screen.
- If anything fails (no key, no network, limit reached), the plain row stays. No spinner and no error message.

## The API key

- You create a free YouTube Data API key in Google Cloud, limit it to that API, and paste it into App info.
- It cannot be in the code. The repo and the APK are public, and [YouTube's rules](https://developers.google.com/youtube/terms/developer-policies) forbid keys in open source projects.
- It is never logged or included in the debug export.

YouTube's rules also ask for the results to be clearly marked as YouTube, and for a privacy policy that users accept. Write a short one before a public release includes this. The switch is off until a key is added, and turning it on says what is sent.

## Steps

1. **Lock-screen fix.** Empty search on the lock screen hides contacts and files, but not past "Search in YouTube for ..." rows, so an old search can be read without unlocking. Found by reading `emptySuggestions` and `emptyLayout`, not tried on the phone.
2. **YouTube results** as above.
3. **Use it for a week or two**, then decide on pictures or a second app. Add a shared structure for sources only when a second one is real.

## Tests

- Videos sit directly above the YouTube row, at most 3, and never above another app's row.
- With no videos, the list is identical to today's.
- Each example in the "Sent to Google?" table.
- A late reply for old text is dropped.
- Offline, switched off, no key, locked, or limit reached: no request.
- Reading a saved YouTube reply, including an empty one and an error. `org.json` is only a stub in `android.jar`, so this test needs the real library on its classpath.
- No past searches on the lock screen.

**Can only be checked on the phone:** typing smoothness, how fast videos arrive on mobile data, Wi-Fi without internet, how it looks with the keyboard open, and videos opening in YouTube.

## Risks

| Risk | Handling |
|---|---|
| Private text reaches Google | Sent only when YouTube is named or nothing on the phone matched; one switch turns it off |
| The 100 daily searches run out | Pause before asking, memory of recent searches, plain row afterwards |
| Rows shift while you are tapping | Videos never move the rows below them, where the best matches are |
| Google changes its limits or rules | The plain row needs no network and keeps working |
