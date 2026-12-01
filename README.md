# Velox

High-speed AMOLED pitch-black download manager and embedded web sniffer built exclusively for **Android 15+ (API 35+)** and **64-bit `arm64-v8a`**, tuned for **Samsung One UI 7** at **480 DPI**.

## Capabilities

- **Intelligent Multi-Segment Turbo Engine**: Dynamically scales up to 24 parallel HTTP/HTTPS byte-range connections, rotates multi-IP CDN edges via `FastDnsCache`, configures 512 KB TCP receive windows, performs ETA-guided slow-segment work-stealing down to 128 KB tails, and automatically recycles stalled sockets.
- **Built-in Smart Download Browser**: Captures embedded website downloads, `window.open` / `target="_blank"` pop-up downloads, countdown redirects, authenticated session cookies/referer headers, HLS (`.m3u8`) streams with AES-128 support, and JavaScript `blob:` / `data:` downloads across all file formats.
- **Pure AMOLED Dark-Only Interface**: True `#000000` canvas, Samsung One UI 7 squircle cards, bottom-reachable actions, real-time multi-segment progress visualization, and tabular throughput charts.
- **English-Only `arm64-v8a` Packaging**: Strictly English (`en`) resources and `arm64-v8a` native ABI filtering, with zero-permission `MediaStore.Downloads` export to `Downloads/Velox`.

## GitHub Actions APK Builds & Seamless In-Place Updates

Pushing to `main`/`master`, tagging `v*`, or manually running **Build Velox APK** in the **Actions** tab automatically compiles and uploads a signed `Velox-v<version>-arm64-v8a-android15.apk`.

- **No uninstall required on updates**: Every workflow run uses the exact same persistent signing keystore (`debug.keystore.base64` by default, or your optional `VELOX_KEYSTORE_BASE64` repository secret) and automatically increments `versionCode` (`100 + github.run_number`), while preserving your local Room database via non-destructive migrations.
