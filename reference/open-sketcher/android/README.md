# Рисувай с мен — Standalone Android App (`bg.smartsketcher.kids`)

Account-free, Bulgarian-first Android app for the **smART sketcher 2.0** projector (Kotlin + Jetpack Compose, Min SDK 26 / Android 8.0, Target SDK 35).

## Features Included

- **10 bundled offline Bulgarian drawings** (`app/src/main/assets/drawings/`): Unicorn, Butterfly, Princess, Bunny, Flower, Birthday Cake, Rainbow, Cat, House, Rocket — rendered with black prior lines + bright red newly added step lines.
- **Hardware-verified BLE engine** (`ble/SketcherProtocol.kt` & `ble/BleProjectorClient.kt`):
  - Supports ESP32 (`0xFFE3`, smART sketcher 2.0), Cypress (`0xFFE2`), HM-17 (`0xFFE1`), and RF-Star (`0xFFE4`/`0xFFE9`).
  - Fast ESP32 mode (`0x01` `b[4]=0xA0`, `b[6]=0x02` — 2 scanlines per `OK`) + automatic **`0x17` partial-rectangle diff updates** between consecutive steps.
  - Physical projector button support (`UserInterrupted_00_04` = Next, `UserInterrupted_00_02` = Prev, `UserInterrupted_00_01` = Repeat) + verified brightness slider (`34..99`).
  - Refuses destructive `0x15` SD card reset.
- **Offline Gallery Photo Tracing** (`drawing/PhotoToSketchProcessor.kt`): pick any photo from the phone gallery and project a 160 × 128 high-contrast tracing sketch without internet.
- **Bulgarian Voice Readout (TTS)**: speaks each step instruction aloud in Bulgarian (`bg-BG`).
- **Parent-Gated AI Studio** (`ai/ParentAiService.kt`): math gate, private local Gemini API key (`android:allowBackup="false"`), Bulgarian push-to-talk speech recognition (`bg-BG`), Gemini 2.5 Flash step generation, and mandatory parent review before handing the drawing to the child.

## Building & Installing on an Android Phone

1. Open `./android` in **Android Studio** (or install JDK 17+ and Android SDK Platform 35 via `sdkmanager`).
2. Run unit tests:
   ```bash
   ./gradlew testDebugUnitTest
   ```
3. Build & install on a USB-connected phone (with USB Debugging enabled):
   ```bash
   ./gradlew installDebug
   ```
4. Ensure the smART sketcher 2.0 is powered on and disconnected from the official vendor app, then tap **Свържи** in the app.
