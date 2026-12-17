# Changelog

## 0.1.1 — updates and diagnostics

- Automatic update checks on launch; Nightly/Stable channel selection and Android package installer.
- ABI-specific APKs, verified persistent signing, certificate pinning, release manifests with SHA-256 and size verification.
- CI-configured Telegram API credentials take precedence over manually saved defaults; manual fallback for builds without credentials.
- Opt-in live DBG panel, bounded events and latency percentiles, copy/share diagnostics; no changes to buffering or prefetch policy.

## 0.1.0 — initial development snapshot

- Standalone Android app and independent TDLib session.
- Selected-source persistent music index and incremental checkpoints.
- Topic playlists, search, sorting and music queue.
- Media3 media library session; progressive or complete-file playback, full-file prefetch, audio cache policy.
- Basic embedded metadata and cover thumbnail extraction.
- Experimental Android Auto browsing and standard media controls for Wear OS/Bluetooth.
- GitHub Actions debug APK build; optional persistent signing.

Initial build subsequently tested by the project owner on Android and Wear OS.
