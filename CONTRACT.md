# Module contract

Plain ES modules, no build step, no runtime dependencies. Browser code only uses standard APIs.

## src/protocol.js (pure, no DOM, testable in Node)
- `DEVICE_NAME = "smART_sketcher2.0"`, `CHAR_UUID = "0000ffe3-0000-1000-8000-00805f9b34fb"`, `SERVICE_UUIDS` (array, ffe0..ffe5 family used by the reference client), `WIDTH = 160`, `HEIGHT = 128`
- `CMD` object of command ids (SEND_IMAGE 0x01, EXERCISE 0x02, NEXT_STEP 0x05, PREV_STEP 0x06, REPLAY 0x07, GET_VERSION 0x09, SET_BRIGHTNESS 0x0f, GET_BRIGHTNESS 0x10, PARTIAL_IMAGE 0x17, ...)
- `buildCommand(id, params = [])` returns an 8-byte `Uint8Array`
- `rgbaToRgb565Lines(rgba, byteOrder = "big")`: `rgba` is a 160*128*4 `Uint8ClampedArray`; returns 128 `Uint8Array`s of 320 bytes
- `parseNotification(bytes)` returns `{ text, okCount, done, button }` where `button` is `"next" | "prev" | null`

## src/ble.js (Web Bluetooth)
- `isSupported()` returns boolean
- `canAutoReconnect()` returns true when `navigator.bluetooth.getDevices` exists (Chrome desktop needs chrome://flags/#enable-web-bluetooth-new-permissions-backend)
- `pickDevice(devices, preferId = null)`: the device with `preferId`, else the first named `DEVICE_NAME`, else the first whose name starts with `"smART_s"`, else null
- `TRANSFER_MODES`: ordered, frozen array of `{ id, label, chunkSize, withResponse }`, how each 320-byte scanline is written. First entry is the default.
  - `"line"`: whole 320-byte line in one `writeValueWithResponse` (long write); the default, confirmed on real hardware
  - `"safe"`: 20-byte chunks, `writeValueWithResponse` (garbled picture on the real projector)
  - `"80-resp"`: 80-byte chunks, `writeValueWithResponse`
  - `"80-fast"`: 80-byte chunks, `writeValueWithoutResponse`
  - `"20-fast"`: 20-byte chunks, `writeValueWithoutResponse`
- `class Sketcher extends EventTarget`
  - `new Sketcher({ autoReconnect = true, retryBaseMs = 2000, retryMaxMs = 15000, attemptTimeoutMs = 15000, watchTimeoutMs = 60000 } = {})`
  - `async connect()` (opens the chooser with `requestDevice`; call only from a user gesture; stops a running auto-reconnect first), `disconnect()` (also cancels a running auto-reconnect), `get connected`, `get deviceId` (id of the connected device or null; store it for `reconnect`), `get reconnecting` (true while the auto-reconnect loop runs)
  - `async reconnect({ deviceId = null } = {})`: connects without a chooser to a device the site was given before. Never calls `requestDevice`. Lists `navigator.bluetooth.getDevices()`, picks with `pickDevice(devices, deviceId)`, then loops until connected or cancelled: `device.gatt.connect()` (an attempt is abandoned after `attemptTimeoutMs`); when it fails and `device.watchAdvertisements` exists, waits for an `"advertisementreceived"` event (or `watchTimeoutMs`) and then stops watching (AbortSignal and `unwatchAdvertisements()` when present); otherwise, or when watching fails, or when an attempt right after an advertisement fails, waits 2 s, 4 s, 8 s, then 15 s between attempts. The same channel discovery and notification setup as `connect()` is used. Resolves to `{ ok, reason }` with `reason` one of `"connected"`, `"unsupported"` (no `getDevices`), `"no-device"` (no remembered projector), `"error"` (`getDevices` failed), `"cancelled"` (`disconnect()` or `connect()` was called)
  - Auto-reconnect after a drop: when `"gattserverdisconnected"` arrives on an open link and `disconnect()` was not called, `"disconnect"` is dispatched and the same loop as `reconnect` starts with that device (unless `autoReconnect: false`). A link closed by `disconnect()` or by a failed transfer is not reconnected.
  - `async sendImage(imageData, { onProgress, mode = "line" } = {})`: `imageData` is a 160x128 `ImageData`; `onProgress(linesSent, 128)`; `mode` is a `TRANSFER_MODES` id (unknown id rejects with `RangeError`). If the characteristic lacks the requested write property, the other write type is used and logged. Resolves to `{ mode, lines: 128, timeouts, ms }` where `timeouts` counts lines with no OK within 2 s. If lines 1 to 3 all time out, rejects with an Error saying the projector is not acknowledging data in this mode and to try another mode in Troubleshooting; the connection stays open. Any other failure disconnects.
  - `async setBrightness(n)`, `async nextStep()`, `async prevStep()`, `async exercise(id)`, `async getVersion()`
  - events: `"disconnect"`, `"status"` (`detail: { state, text }`: `state` is `"connecting"` ("Reconnecting…", an auto-reconnect attempt), `"searching"` ("Looking for projector…", waiting for an advertisement or the retry timer), `"connected"` (after any successful connect) or `"idle"` (link closed, or auto-reconnect cancelled)), `"button"` (`detail: { action }`), `"notify"` (`detail: { text }`), `"log"` (`detail: { text }`: device name and characteristic uuid + properties after connect, every notification, write errors, line timeouts, start and end of each transfer, each auto-reconnect step: listing devices, each attempt and its failure, watching/advertisement seen, retry delay, timeout, cancel, link lost)

## src/library.js
- `async loadManifest(base = "drawings/")` returns `[{ id, title, category, kind: "svg" | "steps", src, steps }]` (`steps` = number of steps, 1 for plain svg)
- `async renderDrawing(entry, stepIndex = null)` returns a 160x128 `ImageData`. Black lines on white. For step drawings with `stepIndex`, earlier strokes black and the new step's strokes red; `null` = whole drawing.
- `stepCount(entry)`

## src/saved-pictures.js (IndexedDB db "sketcher", store "pictures")
Every uploaded "My picture" is kept in this browser so it never has to be uploaded again.
- Record: `{ id, name, createdAt, updatedAt, blob, thumb, settings, hash, fileKey }`. `blob` is the decoded source (longest side capped at 2048) re-encoded as PNG (transparency, or longest side <= 512) or JPEG at 0.92. `thumb` is a PNG data URL of the processed 160x128 preview. `settings` is `{ style: "line" | "color" | "bw" | "outline", level: 10..245 (raw slider value), bold, fit: "fit" | "crop", invert }`. `hash` is the SHA-256 hex of the uploaded file bytes ("" without crypto.subtle); `fileKey` is name + size + lastModified.
- Pure (Node-testable): `normalizeSettings(s)`, `sameSettings(a, b)`, `fileKey(file)`, `hasTransparency(rgbaData)`, `pickFormat({ width, height, transparent })` returns `{ type, quality }`, `newestFirst(records)`, `DEFAULT_SETTINGS`, `STYLES`, `FITS`, `LEVEL_MIN`, `LEVEL_MAX`
- `async contentHash(file)` hex SHA-256 or ""
- `async listPictures()` newest first; `async getPicture(id)` record or null; `async findPicture({ hash, fileKey })` an existing copy of the same file or null
- `async savePicture({ name, blob, thumb, settings, hash, fileKey })` resolves to the id; if the same file is already saved (same hash or same fileKey) nothing is written and the existing id is returned
- `async updateSettings(id, settings, thumb)` (missing id is ignored), `async deletePicture(id)`
- Storage functions reject with an Error when IndexedDB is unavailable, blocked or full (`QuotaExceededError`); the UI shows that inline and keeps working without saving.

## UI (index.html, src/app.js, src/image-tools.js, styles.css)
Imports only the functions above. Connection: on load, if Web Bluetooth is supported and the user has not pressed Disconnect (localStorage `sketcher.noAutoConnect`), calls `reconnect({ deviceId })` with the id saved in localStorage `sketcher.deviceId` after the last successful manual connect; the header pill shows "Reconnecting…" / "Looking for projector…" and the button reads "Cancel" (same as Disconnect) until connected. Pressing Connect clears `sketcher.noAutoConnect`. Without `getDevices`, a dismissible hint (`#auto-hint`, dismissal kept in `sketcher.autoHintDismissed`) names chrome://flags/#enable-web-bluetooth-new-permissions-backend, shown after a manual connect or on load when a device id is remembered. After the first saved picture of a visit, `navigator.storage.persist()` is called once, only where `navigator.bluetooth` exists (avoids Firefox's prompt). My picture: every upload is saved automatically (an upload of an already saved file reuses that record and its settings); clicking a saved picture loads it with its settings; settings changes are written about 500 ms after the last change, with a fresh thumbnail.

## Picture maker API (`/api/*`, added 2026-12-13)

Served same-origin: nginx (the `sketcher-web` container, port 8420) proxies
`/api/` to the `sketcher-imagine` service. The browser never talks to ComfyUI.
The service finds ComfyUI at `COMFYUI_URL` from its environment.

### The whole site is behind the PIN (added 2026-12-13)
nginx asks the service (`auth_request`) before serving any path. Without a valid
session, a page load (GET or HEAD accepting `text/html`) gets `302` to `/login`, and
every other request gets `401 {"ok": false, "reason": "pin", "message": "..."}`. Only
`GET /login` and `POST /api/login` are exempt. Every response is
`Cache-Control: private, no-store`.

- `GET /login`: self-contained PIN pad page (inline CSS and script only).
- `POST /api/login`, body `{"pin": "<4 to 12 digits>"}`: `200 {"ok": true}` with a
  `sketcher_session` cookie (HttpOnly, SameSite=Strict, Path=/, 30 days; Secure when
  reached through the tunnel). Wrong PINs give `401 pin` and count toward the same
  per-client and global lockouts as the PIN header (`429 busy` while locked). A new PIN
  or server secret logs every session out.
- `POST /api/logout`: `200 {"ok": true}` and clears the cookie.

With a session the API needs no PIN header. `X-Sketcher-PIN` still works for
`POST /api/imagine` and `POST /api/listen` without a session (so the existing PIN
dialog recovers an expired session).

### `GET /api/health`
`200 {"ok": true, "model": "<checkpoint name>", "pinRequired": true, "pictures": true}`
(needs a session). When `COMFYUI_URL` is not set (added 2026-12-13) it is
`{"ok": true, "model": null, "pinRequired": true, "pictures": false}`, the Make a
picture tab says the picture maker isn't set up (`readHealth` gives `setUp: false`,
`awake: false`), and `POST /api/imagine` answers
`501 {"ok": false, "reason": "error", "message": "...isn't set up..."}` after the PIN
check (501 because nginx replaces other 5xx bodies).

### `POST /api/imagine`
Request headers: `Content-Type: application/json`, and `X-Sketcher-PIN: <pin>` unless
signed in.
Body: `{"text": "<what the child said or typed, max 300 chars>"}`.

Responses (always JSON):
- `200 {"ok": true, "image": "data:image/png;base64,...", "title": "a dinosaur", "ms": 4200}`
  The image is a 640x512 (5:4, same shape as the projector's 160x128) black-and-white
  action-comic line drawing for tracing on a white background. `title` is the subject
  that was drawn: the text without punctuation or leading "can you draw me", lowercase.
- `401 {"ok": false, "reason": "pin", "message": "..."}`: PIN missing or wrong.
- `422 {"ok": false, "reason": "unsafe", "message": "<kid-friendly redirect>"}`: only for
  nudity or sexual content (changed 2026-12-13: the parent chose to allow every other
  subject, so weapons, monsters, scary things and so on are drawn).
- `422 {"ok": false, "reason": "empty", "message": "..."}`: nothing usable in the text,
  or more than 300 characters.
- `429 {"ok": false, "reason": "busy", "message": "..."}`: another picture is being made, or rate limited.
- `5xx {"ok": false, "reason": "error", "message": "..."}`

Every `message` is short, friendly text that can be shown to a six-year-old as-is.

### `POST /api/listen` (speech to text, added 2026-12-13)
Request headers: `X-Sketcher-PIN: <pin>`, `Content-Type` = the recording's MIME type
(`audio/webm`, `audio/mp4` (iPad/Safari MediaRecorder), `audio/ogg` or `audio/wav`).
Body: the raw recording, at most 15 seconds and 2 MB.

Responses (always JSON), same PIN, lockout and rate-limit rules as `/api/imagine`:
- `200 {"ok": true, "text": "a dinosaur eating ice cream", "ms": 900}`
- `422 {"ok": false, "reason": "empty", "message": "I didn't hear anything. Try again!"}`: silence or nothing recognised.
- `401` pin, `429` busy, `5xx` error: as for `/api/imagine`.

The text is only a transcript: the UI puts it in the idea box, and it goes through the full
safety gate when the child presses Make it!. Speech never generates a picture by itself.
Transcription runs on Unraid (faster-whisper, CPU), never in the browser.
