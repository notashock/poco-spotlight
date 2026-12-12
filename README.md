# Poco Spotlight

Lightweight, Apple Spotlight-style on-device search & minimalist **5×1 Espresso Clock** widget for Android (built for POCO / HyperOS).

## Features
- **5×1 Minimal Espresso Clock Widget**: Bold sans-serif-black system clock, date (EEE, d MMM), and time-of-day greeting (Good Morning / Good Afternoon / Good Evening / Good Night). Tapping the widget opens Spotlight Search.
- **Spotlight Search Overlay**:
  - **Priority Hierarchy**: Apps → Contacts → Deep System Settings → Recent-folder & Storage Files → Google Web Fallback.
  - **Smart Matching**: Partial/fuzzy subsequence matching, separator-agnostic multi-word matching (e.g. "offer letter" matches hclofferletter), and number ↔ word cross-matching (1 ↔ one).
  - **Self-Learning Ranking**: Remembers frequently opened apps and query-to-item associations, plus prioritizes files from recently opened folders.
  - **Local Voice Search**: Auto-starts on-device SpeechRecognizer with live partial streaming and cancels automatically if you start typing.
  - **Enter-to-Launch**: Pressing Enter opens the top-most matched app.
  - **Storage File Search**: Direct SpotlightFileProvider (content://com.ab.pocospotlight.files) for opening PDFs, images, videos, audio, docs, and archives.
  - **Digital Assistant Support**: Supports ndroid.intent.action.ASSIST and SEARCH_LONG_PRESS so it can be mapped to Power-button hold or corner-swipe gestures.

## Build
Requires Android SDK uild-tools (apt2, d8, zipalign, pksigner), platforms/android-34/android.jar, and JDK 17+.
