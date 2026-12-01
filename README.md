# Download Text

AMOLED pitch-black multi-segment download manager and text link extractor engineered exclusively for **Android 15+ (API 35+)** and **64-bit `arm64-v8a`**, tuned for **Samsung One UI 7** at **480 DPI**.

## Features

- **Text & Link Extractor**: Paste any raw text, chat message, `.txt` file, or highlight text in any app (`Download Text` action) to automatically extract and batch-queue every HTTP/HTTPS link or `[01-10]` range.
- **High-Throughput Multi-Segment Engine**: Scales up to 24 parallel byte-range connections with multi-IP CDN rotation, 512 KB TCP receive windows, ETA-guided dynamic work-stealing, automatic stall recovery, instant socket cancellation, and expired-link URL refresh without losing progress.
- **Zero-Idle Battery Efficiency**: Demand-driven telemetry loop sleeps completely when no downloads are active, live Wi-Fi-only `NetworkCallback` enforcement, low-battery auto-pause (<15%), and Android 15 `dataSync` foreground service timeout handling.
- **Built-in AMOLED Smart Browser**: Captures embedded downloads, pop-up redirects, authenticated cookies/referer headers, HLS (`.m3u8`) streams with AES-128 decryption, and `blob:`/`data:` files, complete with bookmarks and ad/tracker domain blocking.
- **Pure AMOLED Pitch-Black UI**: True `#000000` canvas, Samsung One UI 7 rounded cards, thumb-zone actions, multi-select batch controls, and zero-permission `MediaStore.Downloads` export to `Downloads/DownloadText`.

## Automatic GitHub Actions APK Builds & Seamless Updates

Every push to GitHub automatically compiles and uploads **`download-text.apk`** using Node.js 24 (`actions/checkout@v6`, `actions/setup-java@v5`, `gradle/actions/setup-gradle@v5`, `actions/upload-artifact@v6`).

- **In-place updates without uninstalling**: Builds preserve the exact same `applicationId` (`dev.velox.downloader`) and persistent signing keystore (`debug.keystore.base64` or `VELOX_KEYSTORE_BASE64` secret), while monotonically incrementing `versionCode` (`200 + github.run_number`) and keeping local database migrations intact.
