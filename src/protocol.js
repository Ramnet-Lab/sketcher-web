export const DEVICE_NAME = "smART_sketcher2.0";
export const WIDTH = 160;
export const HEIGHT = 128;

function uuid(short) {
  return `0000${short}-0000-1000-8000-00805f9b34fb`;
}

export const SERVICE_UUIDS = Object.freeze([uuid("ffe0"), uuid("ffe5")]);
export const CHAR_UUID = uuid("ffe3");
export const CHAR_UUIDS = Object.freeze([CHAR_UUID, ...["ffe1", "ffe2", "ffe4", "ffe9"].map(uuid)]);

/**
 * A Bluetooth UUID in the lowercase 128-bit form. Browsers built on
 * CoreBluetooth (Bluefy on iOS) can report "FFE3", "0xFFE3" or uppercase
 * full UUIDs, and some wrappers give numbers. Anything unrecognised comes
 * back lowercased as it was.
 */
export function normalizeUuid(value) {
  if (typeof value === "number" && Number.isInteger(value) && value >= 0 && value <= 0xffffffff) {
    value = value.toString(16).padStart(value > 0xffff ? 8 : 4, "0");
  }
  const text = String(value ?? "").trim().toLowerCase().replace(/^0x/, "");
  if (/^[0-9a-f]{4}$/.test(text)) return uuid(text);
  if (/^[0-9a-f]{8}$/.test(text)) return `${text}-0000-1000-8000-00805f9b34fb`;
  return text;
}

export const CMD = Object.freeze({
  SEND_IMAGE: 0x01,
  EXERCISE: 0x02,
  NEXT_STEP: 0x05,
  PREV_STEP: 0x06,
  REPLAY: 0x07,
  GET_SD_ID: 0x08,
  GET_VERSION: 0x09,
  TOGGLE_ANIM_SPEED: 0x0a,
  GET_ANIM_SPEED: 0x0b,
  WHERE_AM_I: 0x0c,
  SET_BRIGHTNESS: 0x0f,
  GET_BRIGHTNESS: 0x10,
  RESET_SD_CARD: 0x15,
  PARTIAL_IMAGE: 0x17,
  GET_LCD_VERSION: 0x20,
});

export function buildCommand(id, params = []) {
  if (!Number.isInteger(id) || id < 0 || id > 0xffff) {
    throw new RangeError("Command ID must be an unsigned 16-bit integer.");
  }
  if (id === CMD.RESET_SD_CARD) throw new Error("Refusing to reset the projector's SD card.");
  if (params.length > 6) throw new RangeError("A command takes at most six parameter bytes.");

  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setUint16(0, id, true);
  bytes.set(params, 2);
  return bytes;
}

export function rgbaToRgb565Lines(rgba, byteOrder = "big") {
  if (rgba?.length !== WIDTH * HEIGHT * 4) throw new RangeError("Expected a 160×128 RGBA image.");
  if (byteOrder !== "big" && byteOrder !== "little") throw new RangeError("Unknown RGB565 byte order.");

  const littleEndian = byteOrder === "little";
  const lines = [];
  let source = 0;
  for (let y = 0; y < HEIGHT; y++) {
    const line = new Uint8Array(WIDTH * 2);
    const pixels = new DataView(line.buffer);
    for (let x = 0; x < WIDTH; x++, source += 4) {
      const red = rgba[source], green = rgba[source + 1], blue = rgba[source + 2];
      const pixel = ((red & 0xf8) << 8) | ((green & 0xfc) << 3) | (blue >> 3);
      pixels.setUint16(x * 2, pixel, littleEndian);
    }
    lines.push(line);
  }
  return lines;
}

const decoder = new TextDecoder();

export function parseNotification(bytes) {
  if (Array.isArray(bytes)) bytes = Uint8Array.from(bytes);
  const text = typeof bytes === "string" ? bytes : decoder.decode(bytes);
  // Brightness and other button reports can carry an unrelated OK_SD status.
  const [reply, interrupt] = text.split("UserInterrupted", 2);
  let button = null;
  if (interrupt?.startsWith("_00_04")) button = "next";
  if (interrupt?.startsWith("_00_02")) button = "prev";
  return {
    text,
    okCount: (reply.match(/OK/g) || []).length,
    done: /done/i.test(reply),
    button,
  };
}
