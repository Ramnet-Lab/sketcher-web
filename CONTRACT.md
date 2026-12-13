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
- `class Sketcher extends EventTarget`
  - `async connect()`, `disconnect()`, `get connected`
  - `async sendImage(imageData, { onProgress } = {})`: `imageData` is a 160x128 `ImageData`; `onProgress(linesSent, 128)`
  - `async setBrightness(n)`, `async nextStep()`, `async prevStep()`, `async exercise(id)`, `async getVersion()`
  - events: `"disconnect"`, `"button"` (`detail: { action }`), `"notify"` (`detail: { text }`)

## src/library.js
- `async loadManifest(base = "drawings/")` returns `[{ id, title, category, kind: "svg" | "steps", src, steps }]` (`steps` = number of steps, 1 for plain svg)
- `async renderDrawing(entry, stepIndex = null)` returns a 160x128 `ImageData`. Black lines on white. For step drawings with `stepIndex`, earlier strokes black and the new step's strokes red; `null` = whole drawing.
- `stepCount(entry)`

## UI (index.html, src/app.js, src/image-tools.js, styles.css)
Imports only the functions above.
