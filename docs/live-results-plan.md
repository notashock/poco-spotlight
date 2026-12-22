# Plan: live results above the search rows

Status: the Google panel and the lock-screen fix are built and unit tested, but **not yet tried on the phone**. YouTube is not started. Sources were checked against public API documentation on 2026-12-22.

## Goal

When you type a search and the internet is working, show real results directly above the row that searches there. **Google comes first** (above "Search Google for ..."), then YouTube (above "Search in YouTube for ..."). Without internet, search looks exactly as it does today.

An earlier version of this plan predicted searches from your habits. That was dropped: nothing is predicted, and no search history is recorded.

**YouTube example.** You type "lofi beats". The list is drawn with the best match at the bottom, next to the search bar:

| With internet | Without internet |
|---|---|
| Search Google for "lofi beats" | Search Google for "lofi beats" |
| Video 3 | |
| Video 2 | |
| Video 1 | |
| **Search in YouTube for "lofi beats"** | **Search in YouTube for "lofi beats"** |

Other rows, such as "Search in Amazon", keep the places they have today. Tapping a video opens it in the YouTube app.

## Google results (first)

**Google has no search API you can sign up for now.** Its Custom Search JSON API is [closed to new customers and ends on January 1, 2027](https://developers.google.com/custom-search/v1/overview). The Google app does not hand its results to other apps either. These are the ways left:

| Way | Real Google results? | Cost | Catch |
|---|---|---|---|
| **A. Google's own page in a panel** inside Spotlight | Yes | Free, no key | A small web page, not Spotlight-style rows; not signed in |
| B. Rows from a service that copies Google, such as SerpApi | Yes, second-hand | [250 searches a month free](https://www.octoparse.com/blog/free-serp-api) | Your searches go to another company. Google [sued SerpApi, then dropped the case](https://seroundtable.com/google-drops-lawsuit-against-serpapi-42792.html) |
| C. Rows from Brave Search | No, Brave's results | [$5 of free credit a month](https://api-dashboard.search.brave.com/documentation/pricing), about 1,000 searches | Not Google |
| D. Gemini answers based on Google Search | An answer with links, not the results list | [Paid tier only](https://ai.google.dev/gemini-api/docs/pricing), 5,000 searches a month included | Billing must be on, and it has to write an answer first |
| E. Search suggestions | No, only ways to finish your query | Free | Unofficial, and not results |

**Chosen: A.** It is the only one that is really Google, free and needs no key.

**How the panel works (built)**
- It sits above the result rows, scrolls by itself and takes 45% of the space above the search bar. For longer searches, "Search in ..." rows can sit between the panel and "Search Google for ...". The rows keep today's order, so Enter still opens the same thing.
- It uses Android's built-in web view and shows Google's page as Google made it. Spotlight does not read or copy it.
- It asks half a second after your last key, once apps, contacts and files have all been checked. The table below shows what is sent.
- Tapping a result opens it in your browser or the matching app. Tapping the panel's title opens the search in the Google app. A page can never open another app without a tap.
- While you keep typing, the last page stays, with its own search in the title, until the next one is ready.
- If the page is not ready within 5 seconds, or the internet is not working, there is no panel.
- **On by default.** Search for "Live Google Results" in Spotlight and tap it to switch it off or on.

| You type | Sent to Google? | Why |
|---|---|---|
| "lofi beats" | Yes | Nothing on the phone matches |
| "whatsapp", or a contact's name | No | Found on the phone |
| "asha on google" | Yes, as "asha" | Google is named |
| "asha on wh" | No | Another app is being named |
| "482913" or a phone number | No | Mostly digits: a code or a number |
| A name that is not in your contacts | Yes | Nothing on the phone matches |

Contacts can only be checked if Spotlight has the contacts permission. Scattered letters do not count as a match ("lofi" in "**Lo**cal **F**ile **I**nfo"), except for contacts, so a mistyped name stays on the phone.

Google sees the search text, your IP address and its own cookies, which are kept inside the app. You are not signed in there. Searches are never written to Spotlight's log.

**Code:** `search/LiveSearch.java` holds the rules above and is unit tested. `ui/LiveGooglePanel.java` is the panel. `SpotlightActivity.allResultsIn` connects them.

**To measure on the phone before keeping it.** The debug export has two timings, "web view made in" and "Google page ready in".

| Concern | Handling |
|---|---|
| The first web view in a session can stall the screen | Created only after the normal results are drawn, and timed. Drop the panel if typing stutters |
| Memory | Freed when Spotlight has been closed for a minute or Android asks for memory |
| Scrolling clashes with "swipe down to close" | A drag that starts on the panel belongs to the panel |
| Google may show a consent page or a robot check | It appears in the panel like any page. If it happens often, choose B or C instead |

The rest of this document covers YouTube, which comes second and is not built. It shares the internet permission, the pause and the privacy rule.

## Which apps can show results

Android does not let one app read another app's search results, so each app needs an official API. **Among the apps with a "Search in" row, only YouTube is practical now.** Every other app keeps its plain "Search in" row.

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
| Privacy | **The real cost**, for both Google and YouTube. The app had no internet permission before the Google panel. Some typed text now goes to Google |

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

1. **Lock-screen fix (built).** Empty search on the lock screen hid contacts and files, but not past "Search in YouTube for ..." rows, so an old search could be read without unlocking. Found by reading `emptySuggestions` and `emptyLayout`, not tried on the phone.
2. **Google panel (built).** Try it on the phone and measure it before going on.
3. **YouTube results.**
4. **Use it for a week or two**, then decide on pictures or a second app. Add a shared structure for sources only when a second one is real.

## Tests for YouTube

- Videos sit directly above the YouTube row, at most 3, and never above another app's row.
- With no videos, the list is identical to today's.
- Each example in the "Sent to Google?" table.
- A late reply for old text is dropped.
- Offline, switched off, no key, locked, or limit reached: no request.
- Reading a saved YouTube reply, including an empty one and an error. `org.json` is only a stub in `android.jar`, so this test needs the real library on its classpath.

**Can only be checked on the phone:** the whole Google panel, typing smoothness, how fast videos arrive on mobile data, Wi-Fi without internet, how it looks with the keyboard open, and videos opening in YouTube.

## Risks

| Risk | Handling |
|---|---|
| Private text reaches Google | Sent only when YouTube is named or nothing on the phone matched; one switch turns it off |
| The 100 daily searches run out | Pause before asking, memory of recent searches, plain row afterwards |
| Rows shift while you are tapping | Videos never move the rows below them, where the best matches are |
| Google changes its limits or rules | The plain row needs no network and keeps working |
