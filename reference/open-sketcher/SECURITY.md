# Security & Privacy Policy

## Privacy Guarantees

Open Sketcher is designed for children and families:
- **Zero accounts, zero analytics, zero ad SDKs, zero cloud telemetry.**
- **Backup exclusion**: `android:allowBackup="false"` and `data_extraction_rules.xml` prevent optional local API keys and child drawings from syncing to cloud backups.
- **Bluetooth-only permissions**: `BLUETOOTH_SCAN` uses `neverForLocation` on Android 12+; location data is never collected or stored.
- **LAN Sync Server**: The embedded Wi-Fi HTTP server (`:8765`) is bound to local network use, can be toggled off in Settings, and never connects to external servers.

## Hardware Safety

- Destructive projector commands (specifically `0x15` Reset SD Card) are explicitly refused in `SketcherProtocol.kt` and `ble_projector.py`, enforced by automated unit tests.

## Reporting a Vulnerability

If you discover a security or privacy vulnerability in Open Sketcher, please **do not** open a public issue. Instead, use GitHub's **Private Vulnerability Reporting** ("Security" → "Report a vulnerability") on this repository so we can address it promptly before public disclosure.
