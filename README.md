# Zero Browser v2.0

Fast, minimalist Android Material 3 browser built with **Kotlin + Native C++ (NDK) Ad-Blocker + Zero-Copy Multi-Threaded Downloader**.

## What's New in v2.0
- **Fixed Pull-to-Refresh Deadlock (`ZeroWebView` + `SmartSwipeRefreshLayout`)**:
  - Removed the `ACTION_DOWN` overscroll deadlock so normal websites pull-to-refresh smoothly on the first pull.
  - Added instant page-level CSS `overscroll-behavior` / fixed app-shell detection (`onPageOverscrollPolicy`) plus per-touch nested scroller, cross-origin `<iframe>` (Google Account popup), JS `preventDefault()`, pinch-zoom, and horizontal swipe guards.
- **5 Core Browser Bug Fixes**:
  1. **Google Sign-In 403 Fix**: Strips `; wv` and `Version/X.Y` from Mobile User-Agent so `"Sign in with Google"` works on third-party websites without `403 disallowed_useragent`.
  2. **External App Links Fix (`tel:`, `mailto:`, `sms:`, `upi:`)**: Uses proper Android Intent actions (`ACTION_DIAL`, `ACTION_SENDTO`, `ACTION_VIEW`) without forcing `CATEGORY_BROWSABLE`.
  3. **Universal File Upload Picker Fix**: Properly resolves multi-format & extension-based `accept` filters (`.pdf`, `.mp3`, `audio/*`, `video/*`, etc.) into valid `EXTRA_MIME_TYPES`.
  4. **Incognito `FLAG_SECURE` Privacy Guard**: Automatically blocks screenshots and hides Recent Apps previews while viewing Incognito tabs or the Incognito tab switcher.
  5. **Async OAuth & Payment Popup Support**: Enables `javaScriptCanOpenWindowsAutomatically` while keeping AdBlocker background popup protection active on untrusted hosts.
- **Auto HTTPS-to-HTTP Fallback**:
  - Local addresses (`localhost`, `192.168.x.x`, `10.x.x.x`, `127.x.x.x`, `*.local`) open directly over `http://`.
  - Bare domains auto-upgraded to `https://` seamlessly fall back to `http://` once if the server does not support HTTPS.
