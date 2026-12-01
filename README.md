# DownloaderX

An AMOLED pitch-black (`#000000`) multi-TCP download manager and smart capture browser built exclusively for **Android 15+ (`minSdk = 35`)** and **64-bit `arm64-v8a`**, optimized for Samsung One UI 7, 480 DPI displays, and full portrait/landscape auto-rotation.

## Key Capabilities

- **Sustained Peak-Speed Multi-TCP Engine**: Dedicated HTTP/1.1 parallel TCP sockets (up to 32 threads), 2 MB socket receive buffers, coalesced disk writes, CDN edge IP rotation, straggler socket replacement, and continuous tail work-stealing down to 64 KB.
- **Universal Non-Direct & Pop-up Download Capture**: Interactive in-app pop-up window resolver for countdowns, multi-hop redirects, file hosts, HLS (`.m3u8`) streams, `blob:`/`data:` URLs, and DOM media scanning—with a safe tracker shield that never breaks download redirects.
- **Text & Batch Queue Tools**: Paste raw text containing URLs, highlight text in any app (`ACTION_PROCESS_TEXT`), import/export `.txt` link lists, expand `[01-05]` ranges, refresh expired links, rename files, verify SHA-256 checksums, and manage batches with long-press selection.
- **Adaptive AMOLED One UI 7 Interface**: Pure `#000000` background with automatic portrait bottom navigation and landscape navigation rail + multi-column grids.
- **Battery-Safe & Android 15 Compliant**: Demand-driven telemetry (zero idle CPU wakeups), `onTimeout()` foreground service handling, Wi-Fi-only auto-pause/resume, and low-battery protection.

## Automated CI/CD (Node.js 24 & `setup-java@v5`)

Every push triggers `.github/workflows/build-apk.yml` using Node.js 24 (`FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: true`) and `actions/setup-java@v5`, producing a signed `DownloaderX.apk` with a consistent keystore and monotonically increasing `versionCode` so updates install in-place without uninstalling.
