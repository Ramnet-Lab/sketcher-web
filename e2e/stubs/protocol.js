// Test stub for src/protocol.js (the UI does not import it directly).
export const DEVICE_NAME = "smART_sketcher2.0";
export const CHAR_UUID = "0000ffe3-0000-1000-8000-00805f9b34fb";
export const SERVICE_UUIDS = [0xffe0];
export const WIDTH = 160;
export const HEIGHT = 128;
export const CMD = { SEND_IMAGE: 0x01, NEXT_STEP: 0x05, PREV_STEP: 0x06, SET_BRIGHTNESS: 0x0f };
export function buildCommand(id, params = []) {
  const b = new Uint8Array(8);
  b[0] = id;
  b.set(params.slice(0, 7), 1);
  return b;
}
export function rgbaToRgb565Lines() { return []; }
export function parseNotification() { return { text: "", okCount: 0, done: false, button: null }; }
