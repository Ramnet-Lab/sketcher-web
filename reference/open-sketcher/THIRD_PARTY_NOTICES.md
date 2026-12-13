# Third-Party Notices & Attributions

Open Sketcher bundles and builds upon open-source projects with permissive licenses.

## 1. Pastelki Assets (`tobob/pastelki-assets`)
- **Path**: `android/app/src/main/assets/pastelki/`
- **License**: MIT License (full license preserved in `android/app/src/main/assets/pastelki/LICENSE.txt`)
- **Description**: 641 child-friendly vector SVG illustrations with semantic `pk-*` group IDs, rendered locally on-device into 4-step two-tone tracing sequences.

## 2. Community BLE Protocol Documentation
- **Reference**: [`megakode/smart-sketcher-tools`](https://github.com/megakode/smart-sketcher-tools) (MIT License)
- **Description**: Community documentation of the `smART sketcher 2.0` Bluetooth Low Energy `0xFFE0` / `0xFFE3` image transfer framing. Open Sketcher re-implements the BLE client from scratch in Kotlin (`SketcherProtocol.kt`, `BleProjectorClient.kt`) and Python (`ble_projector.py`) with big-endian RGB565 color fidelity, multi-chipset UUID discovery, partial-rectangle updates, and physical button handling.

## 3. Optional External Printable Worksheet Sources
- The in-app Worksheet Browser can politely fetch publicly accessible, free printable step-by-step worksheets (e.g., Thinkabara `/how-to-draw`) on user tap, honoring honest User-Agent headers and stopping cleanly on rate limits or access gates. No third-party printable worksheets are bundled in this repository.

## 4. Android & Python Open-Source Libraries
- **Android**: Jetpack Compose, Material 3, AndroidX Core/Lifecycle/Activity, Kotlin Coroutines (Apache 2.0), JUnit 4 (EPL 1.0).
- **Python**: `bleak` (MIT), `Pillow` (HPND), `requests` (Apache 2.0), `beautifulsoup4` (MIT), `google-genai` (Apache 2.0, optional).

## Trademark Notice
`smART sketcher` and `smART sketcher 2.0` are trademarks of Flycatcher Corp LTD. Open Sketcher is an independent, unofficial open-source project and is not affiliated with, endorsed by, or sponsored by Flycatcher Corp LTD.
