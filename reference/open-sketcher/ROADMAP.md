# Open Sketcher — Production Transformation Roadmap

This document outlines the multi-phase engineering plan to evolve **Open Sketcher** from a working personal companion (`v0.3.0`) into a rock-solid, community-maintained, production-grade open-source alternative to the official smART sketcher® 2.0 companion app.

---

## Guiding Principles

1. **Zero Accounts, Zero Telemetry, Zero Subscriptions** — Everything works offline out of the box; optional network features (worksheets, BYO AI key, LAN sync) are strictly opt-in.
2. **Clean-Room Interoperability** — No vendor assets, no binary patching, no destructive commands (`0x15` remains permanently blocked).
3. **Kid-First Design (Ages 4–9)** — Giant touch targets, forgiving navigation, two-tone red/black step guidance, audio encouragement, and zero distracting ads or paywalls.
4. **Open Content Ecosystem** — Open JSON vector format + MIT SVG libraries + community `.sketchpack` bundles.

---

## Phase 1 — Core Stability & Hardware Parity (`v0.4.0`)

**Goal:** Bulletproof Bluetooth reliability across Android 8–15 devices and all four smART sketcher 2.0 BLE chipsets.

- [ ] **Foreground BLE Connection Service (`BleProjectorService`)**
  - Move `BleProjectorClient` ownership out of `MainActivity` into a bound foreground `Service` (`connectedDevice` foreground service type on Android 14+) so screen rotation, brief screen-off, or app switching never drops the projector connection.
- [ ] **Multi-Chipset Hardware Verification Matrix**
  - Collect community test logs for Cypress (`FFE2`), HM-17 (`FFE1`), and RF-Star (`FFE4`/`FFE9`) revisions; add automatic chipset-specific pacing & MTU fallback profiles.
- [ ] **Transfer Queue & Latest-Wins Cancellation**
  - If a child rapidly taps Next/Prev 3 times (on tablet or on the projector's physical buttons), cancel the in-flight frame cleanly and project only the latest requested step instead of queuing stale frames.
- [ ] **Orientation & Tablet Landscape Layout**
  - Remove portrait lock (`android:screenOrientation="portrait"`) and provide a dedicated **landscape split-screen Player** for kids' tablets (preview on left, giant step controls + instructions on right).
- [ ] **BLE Diagnostics Sheet**
  - Add an expandable hardware diagnostics view in Settings (chipset, negotiated MTU, last transfer time in ms, partial-diff savings %, raw button notification log, "Test Pattern 160×128" button).

---

## Phase 2 — Kid-First UX & Content Ecosystem (`v0.5.0`)

**Goal:** Surpass the official app's drawing library, discoverability, and tracing ergonomics.

- [ ] **Open `.sketchpack` Zip Format & Importer**
  - Standardize a portable `.sketchpack` archive (`manifest.json` + vector JSONs / SVGs / aligned PNGs + multilingual titles) importable via Android file picker, Share intent, URL, or LAN Wi-Fi sync.
- [ ] **Interactive Photo-to-Sketch Controls**
  - Add live threshold/contrast slider, crop/rotate tool, and automatic multi-step edge decomposition (coarse outer silhouette → inner details) for gallery and camera photos — 100% offline on-device.
- [ ] **In-App Step Drawing Studio (Parent / Older Kid Mode)**
  - Simple finger/stylus canvas where parents or older siblings can draw custom 3–6 step templates right on the tablet and immediately project them.
- [ ] **Kid-Safe Parent Gate & Profiles**
  - Optional gentle math/hold-for-3s parent gate protecting Settings, Delete, and API key fields so a 4-year-old cannot accidentally delete drawings or change BLE toggles.
- [ ] **Progress Stickers & Coloring Gallery**
  - Track completed drawings locally (star stickers on completed cards) and let kids snap a photo of their finished paper drawing to save in an offline "My Art Wall" album.
- [ ] **Expanded Worksheet Extractor**
  - Add on-device PDF rendering (`android.graphics.pdf.PdfRenderer` — built into Android API 21+, zero extra dependencies!) so parents can import local or downloaded multi-page PDF drawing worksheets directly on Android.

---

## Phase 3 — On-Device Intelligence & Global Localization (`v0.6.0`)

**Goal:** Eliminate cloud friction even for custom creative prompts and welcome families worldwide.

- [ ] **Multi-Provider Optional AI Backend**
  - Support OpenAI-compatible local endpoints (Ollama / LM Studio on home LAN) in addition to Gemini 2.5 Flash so families can generate unlimited custom step-by-step drawings completely inside their home network.
- [ ] **On-Device Semantic Stroke Grouping**
  - Port `prototype/semantic_steps.py`'s Zhang-Suen skeletonization + junction splitting + tangent-angle stroke stitching to Kotlin so any arbitrary line-art image or coloring page splits cleanly into 4–6 progressive steps offline.
- [ ] **Community Localization Expansion**
  - Extract all UI strings cleanly and add community translations (German, Spanish, French, Polish, Ukrainian, Romanian, Greek) with automatic per-language TTS + speech recognition matching.
- [ ] **Accessibility & Contrast Modes**
  - High-contrast tracing palettes (black+red, black+blue, colorblind-safe black+magenta/orange) and adjustable stroke thickness (`1x` / `1.5x` / `2x`) for kids with different lighting or visual needs.

---

## Phase 4 — Production Distribution & Community Governance (`v1.0.0`)

**Goal:** Easy one-tap installation for non-technical parents, reproducible builds, and long-term sustainability.

- [ ] **Reproducible Signed Releases & F-Droid Submission**
  - Add Gradle release signing workflow (GitHub Releases APK + SHA-256 checksums) and submit metadata to **F-Droid** (100% FOSS build flavor with zero proprietary Google Play Services dependencies).
- [ ] **Google Play Store (Optional Companion Listing)**
  - Complete Google Play Families Policy compliance review (zero ads, zero analytics SDKs, zero PII collection, clear privacy policy, parent gate).
- [ ] **Automated Verification Suite**
  - Expand JVM unit tests + Compose UI tests (`createComposeRule`) + mock BLE GATT peripheral harness in CI so every PR is verified end-to-end before merge.
- [ ] **Curated Community Pack Registry**
  - Static JSON index hosted on GitHub Pages listing vetted CC0 / MIT community drawing packs (alphabets, numbers, cursive practice, animals, holidays) browsable directly inside the app.

---

## How to Help

Pick any unchecked item above, open an issue to coordinate, or submit a PR! Even a 2-minute test report on a different Android phone/tablet or non-ESP32 smART sketcher 2.0 chipset helps the whole community.
