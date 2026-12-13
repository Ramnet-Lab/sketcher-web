# sketcher-web

Browser app that drives a Flycatcher smART Sketcher 2.0 projector over Web Bluetooth.

`reference/` holds read-only copies of the two projects this is based on:
- `reference/open-sketcher` (zhikom/open-sketcher, MIT): drawings library and the more robust BLE client (`prototype/ble_projector.py`).
- `reference/smart-sketcher-tools` (megakode/smart-sketcher-tools, no license): protocol notes in its README. Used for protocol facts only; no code copied.

Web Bluetooth works in Chrome and Edge (desktop and Android). Firefox and Safari do not support it.
Serve over http://localhost or HTTPS (Web Bluetooth needs a secure context): `npx serve .` or `python3 -m http.server`.

Tests: `node --test`
