<p align="center">
  <img src="docs/images/app-icon.png" alt="Open Sketcher Icon" width="120" />
</p>

<h1 align="center">Open Sketcher</h1>

<p align="center">
  <strong>An independent, account-free, privacy-first open-source Android &amp; desktop companion for the smART sketcher® 2.0 projector.</strong>
</p>

<p align="center">
  <a href="https://github.com/zhikom/open-sketcher/actions/workflows/ci.yml">
    <img src="https://github.com/zhikom/open-sketcher/actions/workflows/ci.yml/badge.svg" alt="CI Status" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-purple.svg" alt="License: MIT" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-green.svg" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Languages-English%20%7C%20%D0%91%D1%8A%D0%BB%D0%B3%D0%B0%D1%80%D1%81%D0%BA%D0%B8-blue.svg" alt="EN | BG" />
  <img src="https://img.shields.io/badge/Offline%20Drawings-651%2B-orange.svg" alt="651+ Offline Drawings" />
</p>

---

> **Disclaimer:** Open Sketcher is an independent, unofficial open-source project built for interoperability with user-owned smART sketcher® 2.0 hardware. It is **not** affiliated with, endorsed by, or sponsored by Flycatcher Corp LTD. It contains zero proprietary assets or vendor binaries.

## Why Open Sketcher?

Many parents buy a smART sketcher 2.0 projector for their kids only to hit account sign-up walls, cloud-only photo processing, subscriptions, or limited language support. **Open Sketcher** replaces the entire drawing workflow with a fast, joyful, **100% account-free** companion built for young kids (age 4+):

| Feature | Open Sketcher | Typical Vendor App |
|---|---|---|
| **Account / Sign-in required** | Never (zero accounts, zero telemetry) | Required |
| **Offline built-in drawings** | **651+ step-by-step drawings** (10 hand-crafted + 641 MIT Pastelki SVGs) | Limited free pack + paid cartridges |
| **Two-tone step highlighting** | Black prior strokes + **bright red** newly added strokes | Standard |
| **Physical projector `←` / `→` buttons** | Drives custom steps live while connected over BLE | SD card activities |
| **Fast differential BLE updates** | ESP32 2-scanline mode + `0x17` partial-rectangle diff updates | Standard full-frame |
| **On-device photo → tracing sketch** | 100% offline pure-Kotlin Sobel edge filter (no cloud upload) | Cloud-assisted |
| **In-app Worksheet Extractor** | Auto-splits multi-panel printable worksheets into aligned 160×128 steps | Not available |
| **Voice / AI custom drawing** | Optional BYO Gemini API key (works on Gemini Free Tier, ~2s) | Paid subscription |
| **Local Wi-Fi Sync Server** | Built-in LAN HTTP endpoint (`:8765`) + web uploader | Not available |
| **Languages** | **English & Bulgarian (`EN` / `BG`)** with matching TTS & voice input | English-focused |

---

## Step-by-Step Two-Tone Previews

Every step keeps previously traced lines **black** and highlights only the new strokes in **bright red**, rendered at 4× supersampling and aligned pixel-for-pixel at the projector's native `160×128` RGB565 resolution:

<p align="center">
  <img src="docs/images/unicorn-steps.png" alt="Magic Unicorn 5-Step Two-Tone Tracing" width="760" />
</p>

<p align="center">
  <img src="docs/images/butterfly-steps.png" alt="Pretty Butterfly 5-Step Two-Tone Tracing" width="760" />
</p>

---

## Highlights (v0.5.0)

- **🎨 Full-Color "Magic Coloring Guide" + Live Swatches**:
  - After tracing outlines, tap **🎨 Magic Color Guide** to shine the full-color RGB565 illustration onto paper — works across all **641 Pastelki SVGs**, hand-crafted drawings, AI drawings, and traced names, with **6 live color themes** (`Original`, `Rainbow`, `Magic Pink`, `Ocean`, `Sunny`, `Forest`).
- **🔤 "Write My Name" & `А Б В` / `A B C` / `1 2 3` Tracing Studio**:
  - Project any name or word one letter per step with preschool guidelines, dotted/outline styles, and cute borders (`👑 Crown`, `⭐ Stars`, `💖 Hearts`, `🌸 Flowers`), or tap any Bulgarian Cyrillic (`А–Я`), English (`A–Z`), or digit (`1–0`) tile.
- **🎲 "Surprise Me!" Magic Spin Wheel**:
  - Can't decide among 651+ drawings? Spin the animated rainbow wheel with chimes for a surprise drawing!
- **🔄 In-App GitHub Releases Auto-Updater**:
  - Checks for new releases automatically (HTTPS allowlist + SHA-256 verified) and upgrades seamlessly in place.
- **651+ Offline Drawings Ready Out of the Box**:
  - 10 hand-crafted bilingual vector drawings (Unicorn, Butterfly, Princess, Bunny, Flower, Birthday Cake, Rainbow, Kitty, Sunny House, Space Rocket).
  - 641 MIT-licensed **Pastelki** vector illustrations automatically decomposed on-device into 4 progressive tracing steps (base → head → limbs/wings → face/details) across 18 categories.
- **Kid-First Player & Trace-Assist Tools**:
  - **Zoom (`60%–150%`) & 90° Rotate** right on the Step Player — projects the transformed frame directly to the paper.
  - **Final Preview (`👁`)** peek button so kids can check what the finished drawing looks like without losing their step.
  - **Trace Pulse (`✨`)** border cue, **persistent Favorites (`⭐`)**, gentle step chimes, and a **final-step celebration banner & fanfare**.
  - **Physical Projector Button Control**: Pressing the hardware `←` / `→` / Repeat arrows on the projector advances or repeats custom steps live (with 20-byte BLE split-packet reassembly and optional button-swap toggle).
  - **BLE Auto-Reconnect**: Remembers the last projector MAC address for instant reconnect and automatically recovers from brief disconnects without leaving the Player screen.
- **In-App Worksheet Browser & Multi-Panel Extractor**:
  - Browse free step-by-step printable worksheets or paste any worksheet image URL — Open Sketcher detects bordered panels, strips step-number badges, aligns every step to `160×128`, highlights new strokes in red, and saves them locally.
- **Local Wi-Fi Sync Server (`:8765`)**:
  - Built-in LAN web UI and JSON/SVG/PNG REST API (`POST /api/drawings/vector`, `/api/drawings/svg`, `/api/drawings/steps`) so parents can push new packs from any laptop or phone on the same Wi-Fi.
- **Optional Voice & Text AI Drawing (BYO Key)**:
  - Works on **Gemini Free Tier** (`gemini-2.5-flash` JSON vector steps, ~2s latency) with defensive shape parsing and automatic shape deduplication. Completely optional — the app works 100% offline without any API key.
- **Privacy & Hardware Safety by Design**:
  - `android:allowBackup="false"` — API keys and kids' drawings never leave the device.
  - Strictly read-safe BLE protocol: destructive SD-card reset (`0x15`) is rejected at the protocol layer and verified by unit tests.

---

## Architecture

```mermaid
flowchart LR
    subgraph Sources["Drawing Sources (100% Local + Optional)"]
        V["10 Bundled Vector JSONs"]
        P["641 MIT Pastelki SVGs"]
        PH["Offline Photo-to-Sketch"]
        WS["Worksheet Grid Extractor"]
        LAN["LAN Wi-Fi Sync (:8765)"]
        AI["Optional Gemini 2.5 Flash"]
    end

    subgraph Engine["On-Device 160×128 Rendering Pipeline"]
        R["4× Supersampled Renderer\n(Black Prior + Red New Step)"]
        T["Trace-Assist Transform\n(Zoom 0.6x–1.5x + 90° Rotate)"]
        S["CustomDrawingStore\n(Private Local Storage)"]
    end

    subgraph BLE["Serialized BLE Transport"]
        DIFF["Diff Engine\n(0x01 Full / 0x17 Partial Rect)"]
        GATT["BleProjectorClient\n(ESP32 / Cypress / HM-17 / RF-Star)"]
        BTN["Physical Button Reassembler\n(← / → / Repeat / Brightness)"]
    end

    HW["smART sketcher 2.0\nProjector Hardware"]

    Sources --> R --> T --> DIFF --> GATT <--> HW
    Sources --> S --> R
    HW -. "BLE Notify" .-> BTN -. "Step Control" .-> R
```

---

## Hardware Compatibility

| Hardware / Chipset | BLE Service / Char | Status |
|---|---|---|
| **smART sketcher 2.0 (ESP32)** | `0xFFE0` / `0xFFE3` | **Hardware-verified** (fast 2-scanline mode + `0x17` partial diff + physical buttons + brightness `34–99`) |
| **smART sketcher 2.0 (Cypress)** | `0xFFE0` / `0xFFE2` | Supported via protocol abstraction (community testing welcome!) |
| **smART sketcher 2.0 (HM-17)** | `0xFFE0` / `0xFFE1` | Supported via protocol abstraction (community testing welcome!) |
| **smART sketcher 2.0 (RF-Star)** | `0xFFF0` / `0xFFE4` + `0xFFE9` | Supported via protocol abstraction (community testing welcome!) |
| **smART sketcher AI** | Excluded by device filter | Not supported yet |

---

## Quick Start

### 1. Android App (Recommended)

**Easiest install (no build tools needed):**
1. Download the signed **`open-sketcher-vX.Y.Z.apk`** directly from [**GitHub Releases → Latest**](https://github.com/zhikom/open-sketcher/releases/latest) onto your Android 8.0+ phone or tablet and tap to install.
2. Future updates arrive automatically inside the app (**Settings → App Updates → Check for updates**), with HTTPS host allowlisting, **SHA-256 checksum verification**, and seamless in-place upgrades that keep all your saved drawings and settings.

**Build from source** (requires JDK 17+ and Android SDK Platform 35):

```bash
git clone https://github.com/zhikom/open-sketcher.git
cd open-sketcher/android

# Run all JVM unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Install via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

#### Optional: Bundling a Private Local Gemini Key at Build Time
Open Sketcher works completely offline without an API key. If you want voice/text AI drawing preconfigured on your own build, add to gitignored `android/local.properties` (never committed):

```properties
sdk.dir=/path/to/Android/sdk
gemini.api.key=YOUR_GEMINI_API_KEY
```

You can also enter or update the key anytime inside the app's **Settings** screen.

### 2. Python Desktop Companion & CLI Tools

Great for testing BLE directly from macOS/Linux/Windows, batch-importing worksheets, or pushing drawing packs over Wi-Fi to your Android tablet:

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# Run unit tests
python -m unittest prototype/test_prototype.py

# Scan and project a bundled drawing directly from your laptop
python prototype/ble_projector.py scan
python prototype/sketch_flow.py --drawing prototype/drawings/unicorn.json --highlight-new --send

# Push a drawing pack over Wi-Fi to the Android app
python prototype/push_to_tablet.py http://<tablet-ip>:8765 prototype/drawings/unicorn.json
```

### 3. Local Wi-Fi Sync API

When the Android app is open, its embedded LAN server listens on port `8765` (toggleable in **Settings**):

- `GET /` — Browser-based drag-and-drop uploader
- `GET /api/health` — Server status & stored drawing count
- `GET /api/drawings` — List stored custom drawings
- `POST /api/drawings/vector` — Upload a vector step JSON spec
- `POST /api/drawings/svg` — Upload a raw SVG with `?title=...`
- `POST /api/drawings/steps` — Upload pre-rendered base64 step PNGs
- `DELETE /api/drawings/{id}` — Remove a custom drawing

---

## Roadmap

We are actively evolving Open Sketcher into a full production-grade, community-maintained open-source alternative to the vendor app. Read the complete 4-phase engineering plan in [**ROADMAP.md**](ROADMAP.md) covering:

1. **Phase 1 — Core Stability & Multi-Chipset Hardware Parity** (Cypress/HM-17/RF-Star verification, foreground BLE service, SD-card mode coexistence)
2. **Phase 2 — Kid-First UX & Community Pack Ecosystem** (`.sketchpack` zip packs, parent PIN gate, drawing history & sticker rewards, offline coloring gallery)
3. **Phase 3 — Privacy-First On-Device AI & Multilingual Expansion** (offline speech/sketch decomposition, additional languages DE/ES/FR/PL/UK)
4. **Phase 4 — Signed Releases, F-Droid & Play Store Distribution** (reproducible builds, automated UI tests, community pack registry)

---

## Contributing & Community

Contributions of code, translations, hardware chipset tests, and open-licensed kids' drawing packs are warmly welcome!

- Read [CONTRIBUTING.md](CONTRIBUTING.md) and [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).
- Report security or privacy concerns via [SECURITY.md](SECURITY.md).
- Review third-party open-source attributions in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

Licensed under the [MIT License](LICENSE).
