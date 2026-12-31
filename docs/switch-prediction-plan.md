# Upgrade plan: learned app prediction for Quickball, search and the widget

Status: Phase 1 is done and validated on real phone data. Phase 2 is built and installed; layout, opening a contact and the lock screen were checked on the phone. Call and WhatsApp buttons, opening a file, and locking with search open are still to be checked. Phase 3 is built and installed: first training read 4,590 app openings (690 pairs) in under half a second, later updates take 6 to 8 ms in the background, and Quickball shows five predicted bubbles. Phases 4 and 5 are built and installed. Phase 6 is not started; it needs new data.

## Goal

1. Quickball's bubbles, the empty-search apps and the apps widget contain the app you want more often.
2. Empty search also shows contacts and files.
3. Typed search gets a small nudge, without breaking its ordering rules.
4. No ranking work happens during a swipe.
5. It works well from the first day, trained on the usage history already on the phone.

## How it works

Each candidate app gets four features from 0 to 1. Its score is their weighted sum.

| Feature | Formula |
|---|---|
| Recency | `1 / (1 + position in recent apps)`, 0 if absent |
| Transition | `count(from => app) / (total(from) + 5)` |
| Time of day | `TimeOfDayUsage.scored` value / highest candidate value |
| Frequency | `log1p(all-day use) / log1p(highest all-day use)` |

**One set of base weights, with relative priorities per place:** `weight used = base weight x priority`

| | Recency | Transition | Time | Frequency |
|---|---|---|---|---|
| **Base weights** (trained, shared) | 2.0 | 3.0 | 0.35 | 0.4 |
| Quickball priority | x1 | x1 | x0 | x0 |
| Empty search priority | x1.25 | x1.2 | x1.5 | x1.5 |
| Widget priority | x1.25 | x1 | x6 | x1 |

- Training or updating changes only the base weights. Every place picks up the change, scaled by its own priorities.
- Priorities are your choice and training never changes them. The learner scores with the base weights alone, so priorities cannot leak into what it learns.

- Candidates: up to 15 recent apps, the top 20 apps for this hour, and the top 5 apps that usually follow the current one.
- The base weights change only when retrained (Phase 6). What keeps learning is the data behind the features: transition counts, time-of-day use and recent apps change with every app switch.
- When one app's outgoing transitions pass 60, they are halved so old habits fade.

## Phase 1: validation (done)

**Data:** Android's own usage events, the same source the app's Digital Wellbeing screen reads, copied from the phone over USB. It covers 9.6 days and 4,582 app openings. It was read only and stays on the PC.

**Method:** replay the openings in order, predicting each one from earlier data only. Weights were tuned on the first 70%; every number below comes from the last 30%.

**How often the opened app was among those shown**

| Place | Today | Recent apps only | Shared trained weights | Change from today |
|---|---|---|---|---|
| Quickball, 5 bubbles | 57.1% | 57.1% | **62.8%** | +5.7 points |
| Empty search, 3 apps | 28.2% | 47.8% | **53.0%** | +24.8 |
| Empty search, 6 apps | 44.8% | 60.4% | **67.3%** | +22.5 |
| Widget, first 5 | 39.8% | 50.5% | **54.1%** | +14.3 |
| Widget, all 10 | 61.2% | 64.0% | **69.8%** | +8.6 |

**Decisions**
- **Fixed trained weights: yes.** They passed the 5-point condition everywhere. Separately tuned weights also beat today's rule in each of four time windows.
- **Recency in the widget: keep it.** Without recency the first five drop to 41.5%.
- **Relative priorities per place: yes, by preference.** They cost almost nothing. On the same last 30%, measured with search time at x1:

| Place | Base weights only | With priorities | With priorities and pairwise learning |
|---|---|---|---|
| Quickball, 5 bubbles | 62.8% | 62.7% | 62.8% |
| Empty search, 3 apps | 53.0% | 53.1% | 54.3% |
| Empty search, 6 apps | 67.3% | 66.7% | 65.8% |
| Widget, first 5 | 54.1% | 55.2% | 54.6% |
| Widget, all 10 | 69.8% | 70.5% | 70.3% |

  Raising search time to x1.5 then gave 52.5% for 3 apps and 67.2% for 6.

- **Pairwise learning in the app: no.** With priorities it lands between 0.9 points worse and 1.2 points better than fixed weights, short of the 2 points required. It stays in the test folder, to be tried again when there is more data.

**Limits of this result**
- It is one person and under 10 days, so weekly habits are barely covered.
- It counts all app openings, not only those made from Quickball, search or the widget. Some are not choices, such as a link opening the browser.
- Quickball's gain is smaller when switching directly from one app to another: 76.3% to 79.0%, measured with the untrained starting weights. The rest comes from openings that passed through the launcher, which may include the system's recent-apps screen.
- Much of the search and widget gain comes from adding recency alone.

**Built**
- `usage/SwitchPredictor.java`: features, scoring, bubble order, transition counts. Nothing in the app calls it yet.
- `test/.../usage/SwitchReplay.java`: the replay. Its header explains how to run it on new phone data.
- `test/.../usage/PairwiseRanker.java`: the learner, used by the replay only.
- `TimeOfDayUsage`: the weekly-app check no longer rescans all data for each app. Results are identical.
- Search now counts which row you pick, and the debug export shows the counts.

## Phase 2: contacts and files in empty search (built)

**Before:** the empty list had 6 rows: suggested apps plus up to 3 recents. Contacts and files can appear only as recents. They rarely last there, because all recents share one 15-row list and every app switch adds to it while Quickball is on.

**New layout, still 6 rows**
- 3 suggested apps, closest to the search bar as now.
- 3 rows for contacts and files: at least one of each when available, with the third going to the next most recently opened one.
- If there are not enough contacts and files, other recents and then apps fill the gaps.

**Where the rows come from**
1. Contacts, files and folders opened from Spotlight before, most recent first. These already have a working intent saved.
2. If there are none: the person called most recently, and the newest non-folder file in the index. Both use data the app already loads (`ContactDirectory` reads outgoing calls; `FileIndex` has a newest-first order). With no permission or no index, skip this step; never start a storage scan for it.

**Changes**
- `search/RecentItems.java`: `push` keeps 15 app rows and 15 other rows separately, so app switches cannot push out contacts and files. The saved format does not change.
- `search/SearchRanker.java`: `onDevice` adds 5 points per recents position, so count positions among non-app rows. Otherwise the longer list would weaken older files in typed search. `emptySuggestions` gets the new layout; put the row selection in a pure method so it can be tested.
- `index/ContactBook.java`, `index/ContactDirectory.java`: expose the last call time on an entry if it is not already kept.
- `search/DeviceSearch.java`: reuse the existing contact and file row building for the fallback rows.
- A file row is dropped if its file is gone. This is one quick lookup per saved file when the list is built, not a scan. Links without a path cannot be checked.
- Contact and file rows are hidden while the phone is locked, since search can be opened there. The list is also redrawn if the phone was locked with search open.
- Calling or messaging someone from search now saves them to recents. Before, only opening the contact did.
- Contact rows here have the same call and WhatsApp buttons as search results.

**Tests**
- 20 app switches do not remove a saved contact or file.
- A contact and a file both appear when both exist; only contacts gives up to 3 contacts; neither gives apps.
- No app appears twice, there are never more than 6 rows, and none are contacts or files when locked.
- The row limits apply to apps and other rows separately, and a file outlives 30 app switches.

**Check on the phone**
- Open a contact and a file from search, use several apps, then open empty search: both are there and open correctly.
- Call and WhatsApp buttons work from these rows.
- Lock the phone and open search: no contacts or files.
- Empty search opens as fast as before.

## Phase 3: Quickball with first training from history (built)

**First training, on the phone**
- On first run, read all usage events Android still has (about 10 days on this phone) and fill the transition counts from them. The app does this itself, so no usage data is packed into the APK.
- Move the event-to-switch code from `SwitchReplay` into `SwitchPredictor`, so training and validation use the same rules.
- Time-of-day data already comes from the same history. The base weights and priorities above are built in.
- Do it once, off the main thread. After that only live switches are counted, so nothing is counted twice.
- Without Usage access, start empty and learn from live switches.

**`usage/ForegroundTracker.java`**
- Add `switchedFrom` to `Result`, backed by its own `lastAppPkg`. Home and Spotlight do not reset it.
- Set it whether or not Quickball is on, for launchable apps only.
- Also count the `FrameLayout` path, because returning to an open app is often reported that way.

**New `usage/SwitchSuggestions.java`** (Android side)
- Owns the `app_transitions` pref, the first training, and one background thread.
- Publishes an unchanging snapshot: which app it was computed for, and the candidates ranked for each place with `weightsFor(base, priorities)`, with title, package and launch URI.

**`SpotlightAccessibilityService.java`**
- On a foreground change, including to home, record the switch and rebuild the snapshot. This is the only place live transitions are recorded.

**`QuickballService.java`**
- `loadTop5Recents()` uses the snapshot if it matches the app on screen; otherwise it runs today's code.
- Slot 0 is always the most recent app. The predictor picks the other four, shown in recency order, so the arc looks as it does today when prediction and recency agree.
- The built-in Security app (`com.miui.securitycenter`) is never a bubble. If it was the most recent app, slot 0 goes to the one before it.

**`IdleIndexOptimizerService.java`**
- Drop transitions for uninstalled apps, through `SwitchSuggestions` on its own thread.

**Tests**
- A, home, B gives A => B; A, Spotlight, B gives A => B; A, A gives nothing; dialogs and keyboards give nothing.
- Training twice gives the same counts as training once.

**Check on the phone**
- Swipe from an app, from home, twice quickly, on the lock screen, and with accessibility off.
- After installing, the bubbles use the trained history straight away.
- Fixed: returning to an already open app now updates the recents list. The old code skipped it, which could put the wrong app in slot 0.
- Log the snapshot build time, and confirm the swipe only reads it.

## Phase 3b: added, removed, updated and renamed items (built)

The base weights and priorities never change here; only learned counts do.

| | Added | Removed | Updated or renamed |
|---|---|---|---|
| **App** | Starts at 0; suggested after it is first opened | Switches, time, frequency, search picks and recents are forgotten at once, and Quickball's bubbles are rebuilt. A reinstall starts fresh | Everything is kept, including search picks if the name changes |
| **Contact** | No boost until picked | Leaves recents. Its counts belong to its ID, so a new contact with that name does not inherit them | Learned by ID, so a rename keeps the learning; recents show the new name |
| **File, folder** | No boost until picked | Leaves recents in empty and typed search | Edits keep the learning; a rename starts again |

- `usage/RemovedApps.java` does the forgetting. It runs when the installed apps change, when the app starts, and in the idle job.
- An app counts as removed only when Android says it is not installed. Updates, disabled apps and failed lookups never erase anything.
- Contact picks stored by name before this change still count, and move to the ID on the next pick.
- Contact changes are followed as soon as the contacts permission is given.
- Limit: if Android gives a contact a new ID (possible after account sync), its learning restarts.

**Still to check on the phone:** remove, reinstall and update an app; rename and delete a contact; a new file showing up in empty search.

## Phase 4: search (built, on-screen check pending)

**Empty search:** the 3 app rows come from the snapshot when it matches; otherwise from the time-of-day list. A snapshot from an earlier hour is still used once, and refreshed in the background.

**Typed search** (`SearchRanker.apps`)
- Add a `Map<String, Integer>` of package to bonus (0 to 40) into the existing boost, which stays capped at 490.
- 40 is below the 50-point gap between apps and actions, and below one past pick (up to 78), so your own choices still win.
- Update the callers: `SearchRanker.onDevice`, `SpotlightActivity.onQueryChanged` and `SearchRankerTest`.
- The pick counts from Phase 1 only started on 2026-12-22, so they were too few to use before building this. Check them after about a week (debug export, "Search pick positions"): if more than about 15% of typed picks are not the top result, typed search deserves its own design.

**Tests**
- An exact name still wins with the full bonus on another app; a weaker match never passes a stronger tier; an empty map gives today's order.

## Phase 5: apps widget (built)

**`TimeAppsWidgetProvider.java`**
- `rankedForNow` uses the snapshot built when the home screen appears; otherwise today's list. Empty slots are filled from today's list.
- The best 5 apps fill the first row and the next 5 the second.
- An app that stays in its row keeps its slot; only replaced apps change.
- The phone's built-in Security app (`com.miui.securitycenter`) is never shown; the next best app takes its slot. It is removed after scoring, so training and search are unaffected.
- When Quickball is off, app switches are not added to recents, so the prediction uses only the last app instead of an old list.
- Refresh when a new home-screen snapshot is ready, instead of on every app opened. Keep the refreshes for the 30-minute timer, resizing and usage-access changes.
- Make `refresh` synchronized, because it would also run on the background thread.

**Tests** (slot rule in a pure method)
- An app that stays keeps its slot; the first row always holds the best five; with no snapshot the list is today's.

**Check on the phone:** icons are current when home appears, do not flicker, and open the right app.

## Phase 6: check again with new data

After about two weeks of use, copy the usage events again and rerun `SwitchReplay`.
- If retuned base weights beat the current ones by 2 points or more on average, update the base weights. Leave the priorities alone.
- If pairwise learning beats fixed weights by 2 points or more, add it, saving only the base weights in a versioned pref that falls back to the defaults if damaged.

## Widget hour priority: x2 to x6

The widget changed little with the time of day, so its hour priority went from x2 to x6. This is a preference: it changes only the widget's multiplier, not the base weights.

**Data:** 1,559 openings from the home screen, 22 to 31 Dec 2026, each predicted from earlier data only. "Replaced by the clock" is how many apps change on average when only the hour is moved by 3 or more.

| Hour priority | Hit rate, first 5 | Hit rate, all 10 | First 5 replaced by the clock | All 10 replaced by the clock |
|---|---|---|---|---|
| x0 | 58.4% | 74.8% | 0 | 0 |
| x2 (before) | 60.7% | 76.1% | 0.6 | 1.0 |
| **x6 (now)** | **61.0%** | **76.4%** | **1.0** | **1.9** |
| x12 | 60.4% | 75.9% | 1.3 | 2.5 |

- The hit rates of x2, x6 and x12 are within noise of each other (x6 against x2, first 5: 95% range -0.6 to +0.9).
- **Worked example:** the hour's top app now gets up to 0.35 x 6 = 2.1 points. The last app used gets 2.5 and the one before it 1.25, so an app you always open at 8 AM can reach the first or second place at 8 AM, once its overall use is added. Before, it got at most 0.7.
- The hour is now read in local time everywhere. The check for "a new hour has started" used UTC hours, which in India change at half past, so a widget left on the home screen could follow the old hour for 30 minutes.
- Limit: the x6 row was picked and measured on the same 10 days.

## Live metrics (App info)

At each app opening, the prediction made just before is compared with the app that was opened. App info shows the share that was predicted, next to the replay results above.

- `usage/PredictionScore.java` counts openings and hits per day for each place and keeps 14 days, without app names. It uses the replay's rules: the widget is judged only from the home screen, the others only when a different app is opened.
- It only measures. Predictions, base weights and priorities never read it.
- It runs on the background thread, after the new prediction is ready.
- **Worked example:** Quickball's five were A, B, C, D, E and you open D: 1 hit of 1. Then you open Z: 1 hit of 2, so 50%.
- Difference from the replay: these are your openings since the update, however the app was opened, so a few days are needed before the numbers settle. They do not replace the Phase 6 replay.

**Day by day:** the same counts as one bar per day, averaged over the four places. A day is left out until every place has been measured.

## Learning curve (App info)

The base weights are fixed, so the curve shows what really learns: the counts behind the signals (which app follows which, and when apps are used).

- `usage/LearningCurve.java` takes the app openings Android still remembers (about 10 days) and replays them through a copy of the model that starts from zero. Each opening is predicted before it is learned from.
- The openings are split into 10 equal parts, and each part is one point: the hit rate averaged over the four places, counted by the same rules as the live numbers.
- The dashed line is the same openings predicted by the most recent apps alone. The gap between the lines is what learning adds.
- **Worked example:** with 1,000 openings, point 1 covers openings 1 to 100 and point 10 covers 901 to 1,000. In made-up data, point 1 at 38% and the later half at 59%, with recent apps alone at 49%, means learning adds 10 points.
- A curve that goes flat means more history no longer helps. Single points move by a few points through luck, so compare the halves, not neighbours.
- `SwitchReplay` uses the same replay loop, so the app and the development tool cannot drift apart.
- It is measured only when App info is opened and the saved curve is over a day old, on its own low-priority thread. Predictions never wait for it or read it, and nothing runs in the background otherwise.
- It needs Usage access and more than 300 openings.

## Storage and rollback

- New prefs in `spotlight_prefs`: `search_pick_positions` (Phase 1), `app_transitions` (Phase 3), `prediction_scores` (live metrics) and `learning_curve` (percentages only). Existing keys keep their format.
- An older APK ignores the new keys. It would trim the longer recents list from Phase 2 back to 15 rows.
- Usage data never leaves the phone, apart from the copy made over USB for the replay. The debug export adds only the search pick counts, the live metrics and the learning curve, all without app names.

## Risks

| Risk | Handling |
|---|---|
| Bubbles feel less predictable | Slot 0 fixed, the rest in recency order |
| Weights fit this week's habits too closely | Tested on later data than they were tuned on; checked again in Phase 6 |
| Widget icons move around | Apps that stay in a row keep their slot; updates mainly on reaching home |
| Extra work on every app switch | One background thread, build time logged in Phase 3 |
| Usage access or accessibility turned off | Falls back to today's behaviour |

Separate from this upgrade: `LearnedRanking.boost` uses the first matching learned prefix it finds, not the strongest one. That deserves its own small fix.
