# Zero Browser

![Version](https://img.shields.io/badge/version-2.0.1-0B57D0?style=flat-square)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B%20(API%2026--35)-3DDC84?style=flat-square&logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin%20%2B%20C%2B%2B17%20NDK-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![UI](https://img.shields.io/badge/Material%203-Chrome--Inspired-4285F4?style=flat-square)

A fast, lightweight, minimalist Android browser built with **Kotlin**, a **Native C++17 (NDK) Ad-Blocker**, and a **Multi-Threaded Turbo Download Engine**—engineered for Chrome-grade responsiveness and clean Material 3 design.

---

## Features

### Chrome-Grade Navigation & UI
* **Material 3 Chrome-Style Interface** — Clean light/dark adaptive palette, edge-to-edge layout, Chrome-style Overflow Menu, Site Info Top Sheet, and Tab Switcher Grid with Undo support.
* **Smart Pull-to-Refresh** — Powered by `ZeroWebView` + `SmartSwipeRefreshLayout`. Works smoothly on standard pages while respecting nested scrollable panels, cross-origin `<iframe>` popups, CSS `overscroll-behavior`, JS `preventDefault()`, pinch-zoom, and horizontal swipes.
* **Zero-Flash Page Zoom (50%–300%)** — Floating Chrome-style zoom pill (`-` / slider / `+` / `Reset`) injected at document-start via `adoptedStyleSheets` so reloads and navigations never flash back to 100%.
* **Desktop Site Mode** — Full Desktop User-Agent, User-Agent Client Hints, and 980px document-start desktop viewport scaling.
* **Find in Page & Direct Share** — Live match counter and one-tap Android Share Sheet for the active page URL and title.
* **Smart Tab Hibernation** — Automatically freezes background tabs beyond the active pool to keep RAM usage minimal.

### Privacy & Security
* **Native C++17 Ad-Blocker (JNI/NDK)** — High-speed native domain/URL filtering and cosmetic ad hiding (Default OFF, toggleable per site or globally, with updatable filter lists).
* **True Chromium Incognito Isolation** — Uses AndroidX WebKit `MULTI_PROFILE` (`ProfileStore`) to isolate Incognito cookies and site storage from Normal tabs, then automatically wipes the profile when the last Incognito tab closes.
* **Incognito Screen Protection (`FLAG_SECURE`)** — Blocks screenshots and hides Recent Apps previews whenever an Incognito tab or the Incognito switcher is visible.
* **Browser-Hijack Protection** — Safely handles `intent://` links and opens native apps (YouTube, Telegram, UPI, Dialer, Mail) without hijacking sessions to third-party browsers.
* **Standard Web Dialogs & Cert Controls** — Material 3 prompts for JS Alert/Confirm/Prompt, HTTP Basic Auth (routers/local panels), SSL certificate warnings, and POST form resubmission.

### Turbo Download Manager
* **Multi-Threaded Engine** — Supports **Normal (2 threads)**, **Fast (8 threads)**, and **Max (16 threads)** modes with live speed graph and chunk progress visualization.
* **Background Foreground Service** — Keeps large downloads alive reliably with pause/resume controls and live notification progress.
* **Blob & Data URL Saving** — Chunked JS-to-Native bridge (`ZeroBlobBridge`) for saving `blob:` and `data:` downloads from web tools and AI apps.

### Media, Translation & Web Compatibility
* **On-Demand Live Page Translator** — Strictly on-demand from the 3-dot menu (`Translate…`). Translates DOM text in place without reloading, supports instant `Undo`, and remembers your chosen target language permanently (defaults to English).
* **Smart Fullscreen Video Orientation** — Detects native video aspect ratio (`videoWidth` vs `videoHeight`) so portrait videos stay upright in Portrait fullscreen and landscape videos lock steadily in Landscape without sensor wobble.
* **Auto HTTPS-to-HTTP Fallback** — Opens local/LAN hosts (`localhost`, `192.168.x.x`, `10.x.x.x`, `*.local`) directly over `http://` and falls back cleanly for bare domains without HTTPS.
* **Full Web Compatibility** — Clean Mobile User-Agent for Google Sign-In OAuth, SPA real-time URL/history tracking (`doUpdateVisitedHistory`), universal multi-MIME file upload picker, and async OAuth/payment popup support.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| **App Logic** | Kotlin, Coroutines, ViewBinding, Material Components 3 |
| **Web Engine** | Android WebView + `androidx.webkit:webkit:1.11.0` (`DOCUMENT_START_SCRIPT`, `MULTI_PROFILE`, `USER_AGENT_METADATA`) |
| **Ad-Blocker Core** | Native C++17 via Android NDK (`26.1.10909125`) & CMake (`3.22.1`) |
| **Networking & Downloads** | Custom multi-threaded `DownloadEngine`, `TurboDownloadService`, `ZeroBlobBridge` |
| **Build & CI** | Gradle 8.7 (Kotlin DSL), JDK 17, GitHub Actions automated APK workflow |

---

## Project Structure

```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt
│   └── adblock_jni.cpp                # Native C++17 ad & redirect filter engine
└── java/com/zero/browser/
    ├── ZeroBrowserApp.kt
    ├── adblock/
    │   ├── AdBlockManager.kt          # Filter list updater & cosmetic hiding
    │   └── NativeAdBlocker.kt         # JNI bridge to C++ ad-blocker
    ├── download/
    │   ├── DownloadEngine.kt          # Multi-threaded chunked download manager
    │   ├── DownloadStore.kt           # Download persistence
    │   ├── TurboDownloadService.kt    # Foreground download service
    │   └── DownloadActionReceiver.kt  # Notification pause/resume/cancel actions
    ├── model/BrowserModels.kt
    ├── prefs/BrowserPrefs.kt
    ├── translate/PageTranslator.kt    # Progressive in-place page translator
    └── ui/
        ├── MainActivity.kt            # Core browser shell, tabs, WebView engine
        ├── DownloadsActivity.kt
        ├── DownloadDetailsBottomSheet.kt
        ├── HistoryBookmarksActivity.kt
        ├── SettingsActivity.kt
        ├── EdgeToEdgeHelper.kt
        └── views/
            ├── ZeroWebView.kt
            ├── SmartSwipeRefreshLayout.kt
            ├── ChunkProgressView.kt
            ├── SpeedGraphView.kt
            └── ZoomableImageView.kt
```

---

## Building from Source

### Requirements
* **Android Studio** (JDK 17)
* **Android SDK** Platform 35 (`minSdk 26`, `targetSdk 35`)
* **Android NDK** `26.1.10909125` & **CMake** `3.22.1`

### Build via Gradle CLI
```bash
git clone [https://github.com/2XDarkNet/Zero-Browser-Browser-for-Android.git](https://github.com/2XDarkNet/Zero-Browser-Browser-for-Android.git)
cd Zero-Browser-Browser-for-Android
./gradlew assembleDebug
```

The compiled APK will be generated at:
```text
app/build/outputs/apk/debug/app-debug.apk
```

### Automated GitHub Actions Build
Every push to `main` or `master` automatically compiles the Debug APK via `.github/workflows/build-apk.yml` and uploads **`ZeroBrowser-debug-apk`** under the **Actions** tab.

---

## Developer

Built by **Subeesh** ([@subeesh.zero](https://instagram.com/subeesh.zero))
