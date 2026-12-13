# Changelog

All notable changes to **Open Sketcher** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.5.1] - 2026-12-07

### Fixed
- **Android 13+ BLE Projector Connection & GATT Handshake (`BleProjectorClient`)**:
  - Switched to a **two-stage BLE scan**: Stage 1 filters on `0xFFE0` / `0xFFF0` (Android 13 `neverForLocation` friendly), Stage 2 falls back to an unfiltered low-latency scan + raw AD 16-bit service UUID inspection.
  - Matched hardware-verified GATT handshake timings (`CONNECTION_PRIORITY_HIGH` → 1000 ms settle → `discoverServices` with retry → `MTU 256` → 300 ms settle → `setCharacteristicNotification` → 250 ms settle → CCCD write → 800 ms settle).
  - Added automatic retry for transient Android **GATT status 133** connection errors and Android 13 **`ERROR_GATT_WRITE_REQUEST_BUSY` (`201`)** on both CCCD writes and packet transfers.
  - Detects when Android Location services are turned off during a 0-device scan and shows an actionable hint.

### Added
- **In-App BLE Diagnostics & Manual Device Picker (`🔍`)**: Tap the search icon in the projector status bar to inspect the live step-by-step BLE handshake log, copy it to clipboard, scan nearby BLE devices, or manually tap any device to connect directly.

## [0.5.0] - 2026-12-06

### Added
- **🎨 Full-Color "Magic Coloring Guide" on the Projector (`ColorGuideEngine`)**:
  - Projects authentic full-color RGB565 coloring guides directly onto paper for all **641 Pastelki SVGs**, all **10 hand-crafted drawings**, AI vector drawings, and traced names — complete with one-tap access from the final-step celebration banner and the Step Player toolbar.
  - Includes **6 live color-theme swatches** (`🎨 Original`, `🌈 Rainbow`, `🩷 Magic Pink`, `💙 Ocean`, `💛 Sunny`, `💚 Forest`) using HSV palette remapping that keeps dark outlines (`#4B4453`) and white highlights crisp while changing colors live on paper!
- **🔤 "Write My Name" & `А Б В` / `A B C` / `1 2 3` Tracing Studio (`LetterTracingGenerator`)**:
  - Type any name or word (up to 10 Bulgarian Cyrillic or English letters/digits) to generate progressive one-letter-per-step tracing sheets with ruled preschool guide lines, red starting dots, Dotted/Outline trace styles, and 4 decorative frame borders (`👑 Crown`, `⭐ Stars`, `💖 Hearts`, `🌸 Flowers`) plus a rainbow coloring guide!
  - Includes an instant quick-tap grid for the full **30-letter Bulgarian Cyrillic alphabet (`А–Я`)**, **26-letter English alphabet (`A–Z`)**, and **numbers (`1–0`)**.
- **🎲 "Surprise Me!" Magic Spin Wheel (`SurpriseWheelDialog`)**:
  - Playful animated 8-slice rainbow spin wheel on the Home screen with tick chimes and celebration fanfare that picks a non-repeating surprise drawing from the active category (or full 651+ catalog).

### Improved
- **Android 13+ Release APK Compatibility**:
  - Enabled **APK Signature Schemes v1 + v2 + v3** on signed releases and added automated `apksigner verify --verbose` checks to `.github/workflows/release.yml`.
  - Marked hardware `<uses-feature>` declarations (`bluetooth_le`, `bluetooth`, `microphone`, `location`) as optional (`android:required="false"`) so no Android 13 tablet or profile blocks installation.
  - Skipped non-rendered SVG `<defs>` / `<clipPath>` elements in `PastelkiSvgRenderer` for even cleaner line art and color guides.

## [0.4.0] - 2026-12-06

### Added
- **In-App Auto-Updater via GitHub Releases (`GitHubAppUpdater`)**:
  - Silently checks `/repos/zhikom/open-sketcher/releases/latest` at most once every 6 hours and shows a non-intrusive, dismissible update banner on Home (plus a manual **Check for updates** card in Settings with live download progress).
  - Enforces HTTPS-only downloads from allowlisted GitHub hosts (validating every redirect hop) and verifies the downloaded APK's **SHA-256** digest against the matching `.apk.sha256` release asset before installing.
  - Uses scoped cache storage (`cache/updates/`) and `FileProvider` (`${applicationId}.fileprovider`) with Android 8+ unknown-sources permission handling.
- **Automated Signed Release APK Workflow (`.github/workflows/release.yml`)**:
  - Pushing any `v*` tag runs all Android JVM unit tests, builds a permanently signed `open-sketcher-vX.Y.Z.apk`, generates `open-sketcher-vX.Y.Z.apk.sha256`, and publishes both to GitHub Releases for seamless in-place upgrades.

## [0.3.1] - 2026-12-06

### Added
- **Predictive Back Gestures & Navigation Back Stack**: Enabled `android:enableOnBackInvokedCallback="true"` and Compose `PredictiveBackHandler` with live edge-swipe scale/slide animation so swiping back from the Step Player, Worksheets, or Settings smoothly returns to the previous screen instead of exiting the app.

### Fixed
- **BLE Projector Discovery on Android (`smART sketcher 2.0 not found`)**: Switched from restrictive hardware `ScanFilter` (which dropped ESP32 advertisements omitting 128-bit service UUIDs in ADV packets on Android) to unfiltered low-latency scanning with software name + UUID matching, plus automatic lookup of already-connected GATT devices and bonded devices.

## [0.3.0] - 2026-12-06

### Added
- **Full English & Bulgarian Localization (`EN` / `BG`)**: Instant top-bar & Settings language switcher, system-locale default, bilingual titles & step instructions for all 651+ built-in drawings, and matching Text-to-Speech, SpeechRecognizer, and optional Gemini prompts.
- **Custom Adaptive App Icon**: Vector adaptive launcher icon (`ic_launcher` & `ic_launcher_round`) with projector beam, two-tone drawing card, and fallback mipmap PNGs (`hdpi` through `xxxhdpi`).
- **In-App Worksheet Browser & Multi-Panel Extractor**: Browse free step-by-step printable worksheets (e.g., Thinkabara) or paste any worksheet image/page URL to auto-split bordered grids, strip step-number badges, align to `160×128`, highlight new strokes in red, and save locally.
- **Favorites (`⭐`), Kid-Friendly Sound Effects & Celebration**: Persistent star toggle on every drawing card, gentle chime on step advance, and final-step celebration banner + fanfare (toggleable in Settings).
- **BLE Auto-Reconnect & Keep-Alive**: Remembers the last connected projector MAC address for fast reconnect and automatically recovers from brief disconnects without leaving the Step Player.
- **Trace-Assist Zoom (`60%–150%`) & 90° Rotate**: Adjust scale and orientation right on the Step Player and project the transformed frame directly to paper.
- **Live Trace Pulse (`✨`) & Quick Final Preview (`👁`)**: Subtle animated border highlight for active tracing steps plus a one-tap toggle to peek at the finished illustration without losing your current step.
- **GitHub Actions CI**: Automated Gradle JVM unit tests + debug APK build and Python test suite on every push and PR.

### Fixed
- **Gemini 2.5 Flash Vector Parsing (`Index 2 out of range [0..2)`)**: Added `VectorShapeParser` to defensively normalize nested 2-point boxes (`[[x1,y1],[x2,y2]]`), flat point arrays, `circle`/`rect` aliases, `cx/cy/r` properties, inverted coordinates, markdown code fences, and multi-part/thought responses without crashing.
- **Physical Projector Buttons (`←` / `→` / Repeat)**: Fixed 20-byte BLE split-packet reassembly for `UserInterrupted_00_XX` notifications, added full button code coverage (`01/02/04/08/10/20`), and ensured step projection reliably re-triggers on every press.

## [0.2.0] - 2026-12-05

### Added
- Bundled all **641 MIT-licensed Pastelki SVGs** rendered on-device into 4-step two-tone tracing sequences with 18 searchable categories.
- Persistent `CustomDrawingStore` and embedded **LAN Wi-Fi Sync Server (`:8765`)** with browser uploader and REST endpoints.
- Unlocked Home screen voice drawing button and optional Gemini 2.5 Flash vector-step generation.
- ESP32 fast 2-scanline mode and `0x17` partial-rectangle differential BLE updates.

## [0.1.0] - 2026-12-04

### Added
- Initial standalone Android (Jetpack Compose) and Python BLE companion for `smART sketcher 2.0`.
- 10 hand-crafted offline vector step drawings, offline Sobel photo-to-sketch converter, and hardware-verified `0x01` RGB565 BLE projection with safety guardrails blocking `0x15`.
