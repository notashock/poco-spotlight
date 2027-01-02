# Poco Spotlight

Lightweight, Apple Spotlight-style on-device search & minimalist **5×1 Espresso Clock** widget for Android (built for POCO / HyperOS).

## Features
- **Espresso Clock Widget**: Resizes from 2×1 to 5×2, with a layout for each size: time and date in a small row, the original pill in a wide row, and a dial from two rows up (with bold digits beside it when wide). Tap the dial to change its shape: circle, squircle or flower. While music plays it shows the track and its controls. When the water reminder is on, it also shows the time of the next one, except in the smallest size and next to a track in one row or 2×2. Tapping anywhere else opens Spotlight Search.
- **Away Time Widget**: How long you have been away from the phone today while awake, after the Nothing OS 5 widget. The bar is the whole day, midnight to midnight: it fills with time away and then, paler, with your estimated sleep; the needle is the time now. Resizes from 4×2 down to 2×2; tapping it shows the week. Needs Usage access.
- **My Day Widget**: Water, time away and screen time in one card, above a strip of the whole day: strong is away, pale is asleep, the gaps before the needle are time on the phone, and the faint end is your usual bedtime. Tap a figure to open its page. Laid out for 5×2, and resizes down to 2×1. Away and screen time need Usage access.
- **Recorded Sleep**: On Android 14 and later, sleep can come from your health app or band instead of an estimate. Turn on sleep sharing with Health Connect in the health app, then tap the line at the bottom of the weekly away card and allow sleep access. A recorded night of three hours or more replaces the estimate, recorded naps count as sleep, and time recorded as awake counts as away. If the phone was in use, that counts as use. Nights nobody recorded are still estimated. Only sleep times are read, and they stay on the phone. Allow background access too, or the widgets only pick up new nights when you open the card.
- **Estimated Sleep**: Without a recording, Android only knows when the phone was put down and picked up, so sleep is an estimate. Your usual bedtime and wake-up are the middle values of the last ten or so nights (11 PM to 7 AM until three are known). A break that covers at least an hour of those hours counts as sleep. If the phone was put down more than two hours before your usual bedtime, sleep starts at the usual time instead, and a very late pick-up is treated the same way. Daytime naps count as time away unless a health app recorded them.
- **Away vs Usual Widget**: Today's away time against your average by the same time of day, learned from up to the last four weeks (kept only on the phone). The ring is the whole day, filled by time away while awake, and the mark on it is your usual. Tap the ring to swap the difference for the total, or a day bar to see that day. Resizes from 4×2 down to 2×1. Needs Usage access. The same comparison, with the last seven days, is in Digital Wellbeing.
- **System Colours**: On Android 12 and later, search, Digital Wellbeing, App info, the water screens, the weekly away card and the Quickball use the same device palette as the widgets, in light and dark mode. Red for delete and uninstall, red for PDF files and green for calls stay fixed, because they carry a meaning; the app icon and the Log Water shortcut icon are fixed too. Older versions keep the espresso colours, and so does the standalone Water Reminder.
- **Widget Look**: Every widget takes its colours from the device palette (the wallpaper colours of Android 12 and later) and follows light and dark mode. The card is solid by default, so widgets stay readable on any wallpaper; choose Solid or See-through for all of them in App info → Widgets. The recommended apps widget is the exception: only its icons, with no card, border or colour. All are laid out for 5×2 first and can be made smaller. At that size the search widget adds shortcuts to voice search, Digital Wellbeing and away time.
- **Strict Water Reminder**: Off until you turn it on in Digital Wellbeing → Water. When a drink is due, the screen turns on, even if the phone is locked, and a full-screen block stays until you tap "I drank", "I refilled it and drank" or "I'm not near it". A refill there also counts one drink from the full bottle; a refill you log in the app does not. It learns from those answers, and from the drinks and refills you log yourself, at which hours of each weekday you are near your bottle, and mostly asks then, a bit early if you are usually away in the next hour. You enter the size of your bottle; the amount per drink is worked out from how many drinks empty it (1 L in 5 drinks = 200 ml each). With a second bottle, such as one at the office and one at home, each keeps its own level, and the times at which you refill them teach it which one you are using. The block has a switch that shows which one it means and changes it. **Log Water** in search, or a long press on the app icon, logs a drink in one tap. Nothing is logged from a bottle that should be empty, unless you say that it was not. A second log within a minute is taken as a repeated tap and not counted, and the Water screen can undo the latest log. Calls, ringing alarms and the emergency dialer still work. It can also ring and vibrate, both off by default. If you are using the phone when a drink is due, the block covers the app you are in, and ignores taps for its first second so that one meant for that app isn't taken as an answer. A sleeping phone is woken once per reminder, by a single alarm for the next one, and never before your first unlock after 7 AM. Everything stays on the phone. Android always leaves ways around it: force stop, uninstall, turning off accessibility, or safe mode.
- **Automatic Updates**: Once a day, while the phone is idle, Spotlight looks for a newer GitHub release and installs it. Allow it once in App info → Updates, where you can also check by hand or turn it off. This is the only thing Spotlight uses the internet for, and it sends no personal data.
- **Spotlight Search Overlay**:
  - **Priority Hierarchy**: Apps → Contacts → Deep System Settings → Recent-folder & Storage Files → Google Web Fallback.
  - **Smart Matching**: Partial/fuzzy subsequence matching, separator-agnostic multi-word matching (e.g. "offer letter" matches hclofferletter), and number ↔ word cross-matching (1 ↔ one).
  - **Self-Learning Ranking**: Remembers frequently opened apps and query-to-item associations, plus prioritizes files from recently opened folders.
  - **Now-Playing Card**: Appears on the empty search screen only while music plays. If you pause it there it stays until search closes, so you can resume.
  - **Local Voice Search**: Auto-starts on-device SpeechRecognizer with live partial streaming and cancels automatically if you start typing.
  - **Enter-to-Launch**: Pressing Enter opens the top-most matched app.
  - **Storage File Search**: Direct SpotlightFileProvider (content://com.ab.pocospotlight.files) for opening PDFs, images, videos, audio, docs, and archives.
  - **Digital Assistant Support**: Supports `android.intent.action.ASSIST` and `SEARCH_LONG_PRESS` so it can be mapped to Power-button hold or corner-swipe gestures.

## Project structure
Plain Java, no Gradle. Code lives under `src/com/ab/pocospotlight/`; tests mirror it under `test/com/ab/pocospotlight/`.

```
AndroidManifest.xml
res/                    layouts, drawables, colors (values / values-night before Android 12, the -v31 folders after), widget and accessibility XML
src/com/ab/pocospotlight/
├── SpotlightActivity, WellbeingActivity       the search screen and the Digital Wellbeing / App info dashboard
├── SpotlightAccessibilityService               app-switch tracking, keyboard restore, phone restart via the power menu
├── QuickballService                            floating ball with the swipe-to-switch app arc
├── MediaListenerService                        now-playing state for the search screen and clock widget
├── IdleIndexOptimizerService                   idle-time index upkeep and the automatic restart check
├── WidgetTimer                                 half-hourly widget refresh that never wakes the phone
├── UpdateService, UpdateReceiver              daily update job and the installer's answer
├── ClockWidgetProvider, SpotlightWidgetProvider, TimeAppsWidgetProvider, AwayTimeWidgetProvider, AwayCompareWidgetProvider, DayWidgetProvider   home-screen widgets
├── WidgetSize                                 which layout fits a resized widget
├── WidgetBackground                           solid or see-through widget cards
├── AwayTimeActivity                           a week of time away from the phone, opened from its widget
├── SpotlightApp, SpotlightFileProvider         app startup, file sharing for search results
├── search/    ranking, matching, learned picks, recents; result rows (AppEntry, ActionEntry, SettingEntry, SearchItem)
├── index/     the search index and its SQLite database, sync, files, contacts
├── usage/     time-of-day apps, usage history, Wellbeing stats, app install/remove history, foreground-app tracking
├── health/    restart decision (RestartPolicy), restart watchdog (AppHealth), debug log
├── update/    in-app updates: rules (UpdatePolicy), download and install (AppUpdater)
├── water/     water reminder: what is due and learned (WaterLog), the full-screen block (WaterGate, BlockRules), ring and vibration (WaterSound), the alarm for a locked phone (WaterAlarm)
└── ui/        now-playing card and the rule for when it shows, app icon cache, dashboard look and charts
water-app/              the water reminder as an app of its own (see below)
```

The top-level classes are the Android components named in the manifest. They stay in `com.ab.pocospotlight` on purpose: the phone stores their class names for widgets, accessibility and notification access, so moving them would switch those off after an update.

## Water Reminder, the standalone app
`water-app/` is the water reminder on its own, for people who don't use Spotlight: package `com.ab.waterreminder`, Android 8 or newer. It has only its manifest, icon, icon shortcut, accessibility service and start screen; the reminder itself is the same code Spotlight uses (`water/`, `ui/Look`, `ui/RingView`, `ui/BarsView`, `ui/LineBar`). It has no internet permission, so it can't update itself either.

```
ANDROID_JAR=<sdk>/platforms/android-34/android.jar BUILD_TOOLS=<sdk>/build-tools/34.0.0 water-app/build.sh
```

This leaves `build/water/WaterReminder-unsigned.apk` for `apksigner`. The signed app is attached to the Spotlight release as `WaterReminder.apk`; its own version is in `water-app/AndroidManifest.xml`. Always sign it with the same key, or an update won't install over the old version. With both apps on one phone, turn the reminder on in only one of them: they keep separate logs and would both block.

## Versions
`versionName` in `AndroidManifest.xml` is the release number: 1.10.1 is released as tag `v1.10.1`. Raise it for each release. `versionCode` is only a counter and must go up by at least 1 each time, or Android refuses to install the update over the old app.

Installed copies update themselves from the latest GitHub release, so each release must have:

| Part | Rule | If it is wrong |
|---|---|---|
| Tag | `v` + `versionName`, higher than the last one | phones see no update |
| APK file name | `SpotlightSearch.apk` | the check reports an error |
| `versionCode` | higher than the last one | phones refuse the file |
| Signing key | the same key as before | Android refuses the file |

Drafts and pre-releases are ignored.

## Build
Requires Android SDK `build-tools` (`aapt2`, `d8`, `zipalign`, `apksigner`), `platforms/android-34/android.jar`, and JDK 17+.

Tests are plain `main()` programs. Compile them against `android.jar`, the sources and the generated `R.java`, then run each suite:

```
javac -cp android.jar -sourcepath src -d out $(find test -name '*.java') <build>/gen/com/ab/pocospotlight/R.java
java -cp "out;android.jar" com.ab.pocospotlight.search.SearchRankerTest
```
