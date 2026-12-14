import assert from "node:assert/strict";
import test from "node:test";
import { setImmediate as nextTurn } from "node:timers/promises";
import { isSupported, Sketcher, TRANSFER_MODES } from "../src/ble.js";
import {
  CHAR_UUID, CMD, DEVICE_NAME, HEIGHT, SERVICE_UUIDS, WIDTH,
  buildCommand, normalizeUuid, parseNotification, rgbaToRgb565Lines,
} from "../src/protocol.js";

const encoder = new TextEncoder();
const image = () => ({ width: WIDTH, height: HEIGHT, data: new Uint8ClampedArray(WIDTH * HEIGHT * 4) });

test("commands use a little-endian ID and six zero-padded parameter bytes", () => {
  assert.deepEqual(buildCommand(CMD.NEXT_STEP), Uint8Array.of(5, 0, 0, 0, 0, 0, 0, 0));
  assert.deepEqual(buildCommand(0x1234, [0xab, 0xcd]), Uint8Array.of(0x34, 0x12, 0xab, 0xcd, 0, 0, 0, 0));
  assert.throws(() => buildCommand(1, new Uint8Array(7)), RangeError);
  assert.throws(() => buildCommand(0x15), /SD card/);
  assert.throws(() => buildCommand(0x10015), RangeError);
});

test("RGB565 preserves primary colors, row boundaries, and requested byte order", () => {
  const { data } = image();
  data.set([
    255, 0, 0, 255,   0, 255, 0, 255,   0, 0, 255, 255,
    255, 255, 255, 0,   0, 0, 0, 255,   0x12, 0x34, 0x56, 255,
  ]);
  data.set([0, 0, 255, 255], WIDTH * 4);
  data.set([255, 0, 0, 255], data.length - 4);

  const lines = rgbaToRgb565Lines(data);
  assert.equal(lines.length, 128);
  assert.ok(lines.every(line => line instanceof Uint8Array && line.length === 320));
  assert.deepEqual([...lines[0].slice(0, 12)], [0xf8, 0, 0x07, 0xe0, 0, 0x1f, 0xff, 0xff, 0, 0, 0x11, 0xaa]);
  assert.deepEqual([...lines[1].slice(0, 2)], [0, 0x1f]);
  assert.deepEqual([...lines[127].slice(-2)], [0xf8, 0]);
  const little = rgbaToRgb565Lines(data, "little");
  assert.deepEqual([...little[0].slice(0, 12)], [0, 0xf8, 0xe0, 0x07, 0x1f, 0, 0xff, 0xff, 0, 0, 0xaa, 0x11]);
  assert.throws(() => rgbaToRgb565Lines(data.subarray(4)), RangeError);
  assert.throws(() => rgbaToRgb565Lines(data, "middle"), RangeError);
});

test("notifications distinguish OKs, completion, and unsolicited button reports", () => {
  for (const [text, okCount, done, button] of [
    ["OK_01", 1, false, null],
    ["OKOKOK", 3, false, null],
    ["Done", 0, true, null],
    ["OKDONE", 1, true, null],
    ["UserInterrupted_00_04", 0, false, "next"],
    ["UserInterrupted_00_02", 0, false, "prev"],
    ["UserInterrupted_00_01", 0, false, null],
    ["UserInterrupted_BR_50OK_SD_01", 0, false, null],
  ]) {
    // Web Bluetooth supplies a DataView that can cover only part of a buffer.
    const padded = encoder.encode("OK" + text + "OK");
    assert.deepEqual(parseNotification(new DataView(padded.buffer, 2, text.length)), { text, okCount, done, button });
  }
});

class FakeCharacteristic extends EventTarget {
  constructor(uuid, properties) {
    super();
    this.uuid = uuid;
    this.properties = properties;
    this.writes = [];
    this.subscriptions = 0;
  }

  async startNotifications() {
    this.subscriptions++;
    return this;
  }

  notify(text) {
    this.value = new DataView(encoder.encode(text).buffer);
    this.dispatchEvent(new Event("characteristicvaluechanged"));
  }

  async writeValueWithResponse(bytes) {
    this.writes.push({ mode: "with", bytes: bytes.slice() });
    this.onWrite?.(bytes);
  }

  async writeValueWithoutResponse(bytes) {
    this.writes.push({ mode: "without", bytes: bytes.slice() });
    this.onWrite?.(bytes);
  }
}

function fakeProjector(t, ...services) {
  const device = new EventTarget();
  device.name = DEVICE_NAME;
  device.gatt = {
    connected: false,
    async connect() {
      this.connected = true;
      return this;
    },
    async getPrimaryServices() {
      return services.map(channels => ({ getCharacteristics: async () => channels }));
    },
    disconnect() {
      if (!this.connected) return;
      this.connected = false;
      device.dispatchEvent(new Event("gattserverdisconnected"));
    },
  };
  const requests = [];
  const bluetooth = {
    async requestDevice(options) {
      requests.push(options);
      return device;
    },
  };
  const original = Object.getOwnPropertyDescriptor(globalThis, "navigator");
  Object.defineProperty(globalThis, "navigator", { configurable: true, value: { bluetooth } });
  const sketcher = new Sketcher();
  t.after(() => {
    sketcher.disconnect();
    if (original) Object.defineProperty(globalThis, "navigator", original);
    else delete globalThis.navigator;
  });
  return { sketcher, device, requests };
}

test("two images and a step command share one queue and consume one credit per line", async t => {
  const properties = { write: true, writeWithoutResponse: true, notify: true };
  const fallback = new FakeCharacteristic(CHAR_UUID.replace("ffe3", "ffe1"), properties);
  const channel = new FakeCharacteristic(CHAR_UUID, properties);
  const { sketcher, requests } = fakeProjector(t, [fallback], [channel]);
  assert.equal(isSupported(), true);
  await Promise.all([sketcher.connect(), sketcher.connect()]);
  assert.equal(requests.length, 1);
  assert.ok(requests[0].filters.some(filter => filter.name === DEVICE_NAME));
  assert.ok(requests[0].filters.some(filter => filter.namePrefix && DEVICE_NAME.startsWith(filter.namePrefix)));
  assert.deepEqual(requests[0].optionalServices, SERVICE_UUIDS);
  assert.equal(channel.subscriptions, 1);
  assert.equal(fallback.subscriptions, 0);

  const progress = [];
  const first = image();
  first.data.set([255, 0, 0, 255]);
  const second = image();
  second.data.set([0, 0, 255, 255]);
  const sends = Promise.all([
    sketcher.sendImage(first, { mode: "80-fast", onProgress: (line, total) => progress.push([line, total]) }),
    sketcher.nextStep(),
    sketcher.sendImage(second, { mode: "80-fast" }),
  ]);
  const { writes } = channel;
  const header = Uint8Array.of(1, 0, 0, 0, 0x50, 0, 1, 0);
  const chunksPerLine = 4; // 320-byte scanline in 80-byte packets
  const frameChunks = HEIGHT * chunksPerLine;
  await nextTurn();
  assert.deepEqual(writes, [{ mode: "with", bytes: header }]);
  channel.notify("UserInterrupted_BR_50OK_SD");
  channel.notify("OK_09_02");
  await nextTurn();
  assert.equal(writes.length, 1);

  channel.notify("OK_01");
  await nextTurn();
  assert.equal(writes.length, 1 + chunksPerLine);
  assert.equal(progress.length, 0);
  channel.notify("OKOK");
  await nextTurn();
  assert.equal(writes.length, 1 + 3 * chunksPerLine);
  assert.equal(progress.length, 2);
  for (let line = 3; line < HEIGHT; line++) {
    channel.notify("OK");
    await nextTurn();
  }
  assert.equal(progress.length, HEIGHT - 1);
  assert.equal(writes.length, 1 + frameChunks);
  const isChunk = write => write.mode === "without" && write.bytes.length === 80;
  assert.ok(writes.slice(1).every(isChunk));
  assert.ok(writes.slice(1).every(write => write.bytes.length === 80), "every image data write is 80 bytes");
  assert.equal(writes.length, 1 + 128 * 4);
  assert.deepEqual([...writes[1].bytes.slice(0, 2)], [0xf8, 0]);

  channel.notify("Done");
  await nextTurn();
  assert.deepEqual(progress, Array.from({ length: HEIGHT }, (_, i) => [i + 1, HEIGHT]));
  assert.deepEqual(writes.slice(1 + frameChunks), [
    { mode: "with", bytes: buildCommand(CMD.NEXT_STEP) },
    { mode: "with", bytes: header },
  ]);

  // Some devices acknowledge the last chunk before its write promise settles.
  let chunks = 0;
  channel.onWrite = () => {
    chunks++;
    if (chunks % chunksPerLine === 0) channel.notify(chunks === frameChunks ? "DONE" : "OK");
  };
  channel.notify("OK_01");
  await sends;
  assert.equal(chunks, frameChunks);
  const secondWrites = writes.slice(3 + frameChunks);
  assert.ok(secondWrites.every(isChunk));
  assert.deepEqual([...secondWrites[0].bytes.slice(0, 2)], [0, 0x1f]);
  assert.equal(fallback.writes.length, 0);
});

test("split characteristics carry commands, raw notifications, and physical button events", async t => {
  const writer = new FakeCharacteristic(CHAR_UUID.replace("ffe3", "ffe9"), { write: true });
  const notifier = new FakeCharacteristic(CHAR_UUID.replace("ffe3", "ffe4"), { indicate: true });
  const { sketcher } = fakeProjector(t, [writer, notifier]);
  await sketcher.connect();
  assert.equal(sketcher.connected, true);
  assert.equal(notifier.subscriptions, 1);
  const buttons = [], notifications = [];
  sketcher.addEventListener("button", event => buttons.push(event.detail.action));
  sketcher.addEventListener("notify", event => notifications.push(event.detail.text));
  await Promise.all([sketcher.exercise(0x1234), sketcher.setBrightness(80), sketcher.prevStep(), sketcher.getVersion()]);
  assert.deepEqual(writer.writes.map(write => [...write.bytes]), [
    [2, 0, 0, 0, 0, 0, 0x34, 0x12],
    [0x0f, 0, 0, 0, 0, 0, 80, 0],
    [6, 0, 0, 0, 0, 0, 0, 0],
    [9, 0, 0, 0, 0, 0, 0, 0],
  ]);
  notifier.notify("UserInterrupted_00_02");
  notifier.notify("UserInterrupted_00_0");
  notifier.notify("4");
  notifier.notify("UserInterrupted_BR_50OK_SD");
  notifier.notify("OK_09_02");
  assert.deepEqual(buttons, ["prev", "next"]);
  assert.deepEqual(notifications, [
    "UserInterrupted_00_02", "UserInterrupted_00_0", "4", "UserInterrupted_BR_50OK_SD", "OK_09_02",
  ]);
});

test("missing command and line ACKs time out after two seconds each", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, notify: true });
  const { sketcher } = fakeProjector(t, [channel]);
  await sketcher.connect();
  const progress = [];
  const upload = sketcher.sendImage(image(), { mode: "80-resp", onProgress: line => progress.push(line) });
  const step = sketcher.nextStep();
  await nextTurn();

  // The first expiry permits line 1. The second permits line 2.
  for (const expectedWrites of [1, 5]) {
    t.mock.timers.tick(1999);
    await nextTurn();
    assert.equal(channel.writes.length, expectedWrites);
    t.mock.timers.tick(1);
    await nextTurn();
    assert.equal(channel.writes.length, expectedWrites + 4);
  }
  assert.deepEqual(progress, [1]);

  channel.onWrite = bytes => {
    if (bytes.length === 80 && (channel.writes.length - 1) % 4 === 0) channel.notify("OK");
  };
  channel.notify("OK");
  await nextTurn();
  assert.equal(progress.length, HEIGHT);
  const frameWrites = 1 + HEIGHT * 4;
  assert.equal(channel.writes.length, frameWrites);
  assert.ok(channel.writes.every(write => write.mode === "with"));
  t.mock.timers.tick(499);
  await nextTurn();
  assert.equal(channel.writes.length, frameWrites);
  t.mock.timers.tick(1);
  const [summary] = await Promise.all([upload, step]);
  // The command ACK timeout is not a line; line 1 is the only line without an OK.
  assert.equal(summary.mode, "80-resp");
  assert.equal(summary.lines, HEIGHT);
  assert.equal(summary.timeouts, 1);
  assert.equal(typeof summary.ms, "number");
  assert.deepEqual(channel.writes.at(-1).bytes, buildCommand(CMD.NEXT_STEP));
});

test("link loss cancels the active image and its queue, then reconnect starts cleanly", async t => {
  const channel = new FakeCharacteristic(CHAR_UUID, { writeWithoutResponse: true, notify: true });
  const { device, sketcher } = fakeProjector(t, [channel]);
  const disconnects = [];
  sketcher.addEventListener("disconnect", () => disconnects.push(sketcher.connected));
  await sketcher.connect();
  const cancelled = Promise.all([
    assert.rejects(sketcher.sendImage(image()), /disconnected/i),
    assert.rejects(sketcher.nextStep(), /disconnected/i),
  ]);
  await nextTurn();
  channel.notify("OK_01");
  await nextTurn();
  const writesAtDisconnect = channel.writes.length;
  device.gatt.disconnect();
  await sketcher.connect();
  await cancelled;
  await sketcher.prevStep();
  assert.equal(channel.writes.length, writesAtDisconnect + 1);
  assert.deepEqual(channel.writes.at(-1), { mode: "without", bytes: buildCommand(CMD.PREV_STEP) });
  assert.deepEqual(disconnects, [false]);
  sketcher.disconnect();
  sketcher.disconnect();
  assert.deepEqual(disconnects, [false, false]);
  await assert.rejects(sketcher.getVersion(), /not connected/i);
});

test("disconnect during GATT connection setup releases a late link", async t => {
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, notify: true });
  const { device, sketcher } = fakeProjector(t, [channel]);
  let finishConnection;
  device.gatt.connect = () => new Promise(resolve => {
    finishConnection = () => {
      device.gatt.connected = true;
      resolve(device.gatt);
    };
  });
  const cancelled = assert.rejects(sketcher.connect(), /disconnected/i);
  await nextTurn();
  sketcher.disconnect();
  finishConnection();
  await cancelled;
  assert.equal(device.gatt.connected, false);
  assert.equal(channel.subscriptions, 0);
});

// A projector that answers OK_01 to the command, OK after every full line,
// and Done with the last line's OK.
function autoAck(channel) {
  let bytes = 0;
  channel.onWrite = chunk => {
    if (chunk.length === 8 && chunk[0] === CMD.SEND_IMAGE) return channel.notify("OK_01");
    bytes += chunk.length;
    if (bytes % 320 === 0) channel.notify(bytes === 320 * HEIGHT ? "OKDONE" : "OK");
  };
}

test("transfer modes are ordered presets with line first", () => {
  assert.deepEqual(TRANSFER_MODES.map(m => [m.id, m.chunkSize, m.withResponse]), [
    ["line", 320, true],
    ["safe", 20, true],
    ["80-resp", 80, true],
    ["80-fast", 80, false],
    ["20-fast", 20, false],
  ]);
  assert.ok(TRANSFER_MODES.every(m => typeof m.label === "string" && m.label));
});

test("each mode writes its chunk size with its write type and returns a summary", async t => {
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, writeWithoutResponse: true, notify: true });
  const { sketcher } = fakeProjector(t, [channel]);
  await sketcher.connect();
  autoAck(channel);
  for (const mode of TRANSFER_MODES) {
    channel.writes = [];
    const summary = await sketcher.sendImage(image(), { mode: mode.id });
    assert.equal(summary.mode, mode.id);
    assert.equal(summary.lines, HEIGHT);
    assert.equal(summary.timeouts, 0);
    assert.ok(summary.ms >= 0);
    const [header, ...data] = channel.writes;
    assert.deepEqual(header, { mode: "with", bytes: Uint8Array.of(1, 0, 0, 0, 0x50, 0, 1, 0) });
    assert.equal(data.length, HEIGHT * (320 / mode.chunkSize), mode.id);
    assert.ok(data.every(w => w.bytes.length === mode.chunkSize), mode.id);
    assert.ok(data.every(w => w.mode === (mode.withResponse ? "with" : "without")), mode.id);
  }
  // No mode argument means the line mode.
  channel.writes = [];
  assert.equal((await sketcher.sendImage(image())).mode, "line");
  assert.ok(channel.writes.slice(1).every(w => w.mode === "with" && w.bytes.length === 320));
  await assert.rejects(sketcher.sendImage(image(), { mode: "warp" }), RangeError);
});

test("a missing write property falls back to the other write type and says so", async t => {
  for (const [properties, mode, expected, warning] of [
    [{ write: true, notify: true }, "80-fast", "with", /no 'writeWithoutResponse'/],
    [{ writeWithoutResponse: true, notify: true }, "line", "without", /no 'write'/],
  ]) {
    const channel = new FakeCharacteristic(CHAR_UUID, properties);
    const { sketcher } = fakeProjector(t, [channel]);
    const logs = [];
    sketcher.addEventListener("log", event => logs.push(event.detail.text));
    await sketcher.connect();
    autoAck(channel);
    await sketcher.sendImage(image(), { mode });
    assert.ok(channel.writes.slice(1).every(w => w.mode === expected), mode);
    assert.ok(logs.some(text => warning.test(text)), mode);
    sketcher.disconnect();
  }
});

test("three silent lines at the start stop the transfer but keep the link", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, writeWithoutResponse: true, notify: true });
  const { sketcher } = fakeProjector(t, [channel]);
  const logs = [], disconnects = [], progress = [];
  sketcher.addEventListener("log", event => logs.push(event.detail.text));
  sketcher.addEventListener("disconnect", () => disconnects.push(true));
  await sketcher.connect();
  assert.ok(logs.includes(`Connected to ${DEVICE_NAME}`));
  assert.ok(logs.some(text => text.includes(CHAR_UUID) && text.includes("writeWithoutResponse")));

  const upload = sketcher.sendImage(image(), { mode: "80-fast", onProgress: line => progress.push(line) });
  const rejected = assert.rejects(upload, /not acknowledging data in mode "80-fast".*Troubleshooting/);
  for (let i = 0; i < 4; i++) {
    await nextTurn();
    t.mock.timers.tick(2000);
  }
  await rejected;
  assert.deepEqual(progress, [1, 2]);
  assert.equal(channel.writes.length, 1 + 3 * 4);
  assert.equal(sketcher.connected, true);
  assert.deepEqual(disconnects, []);
  for (const line of [1, 2, 3]) assert.ok(logs.includes(`No OK after line ${line}`));
  assert.ok(logs.some(text => /^Sending picture in mode "80-fast"/.test(text)));
  assert.ok(logs.some(text => /^Transfer stopped after \d+ ms/.test(text)));

  // The queue and link still work for the next attempt.
  await sketcher.nextStep();
  assert.deepEqual(channel.writes.at(-1).bytes, buildCommand(CMD.NEXT_STEP));
  channel.notify("OK_05");
  assert.ok(logs.includes("Projector says: OK_05"));
});

test("silent lines after an acknowledged one are counted, not fatal", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, notify: true });
  const { sketcher } = fakeProjector(t, [channel]);
  await sketcher.connect();
  const logs = [];
  sketcher.addEventListener("log", event => logs.push(event.detail.text));
  // Line 1 is acknowledged, lines 2 to 5 are not, the rest are.
  let bytes = 0;
  channel.onWrite = chunk => {
    if (chunk.length === 8) return channel.notify("OK_01");
    bytes += chunk.length;
    const line = bytes / 320;
    if (Number.isInteger(line) && (line === 1 || line > 5)) channel.notify(line === HEIGHT ? "OKDONE" : "OK");
  };
  const upload = sketcher.sendImage(image(), { mode: "line" });
  for (let i = 0; i < 6; i++) {
    await nextTurn();
    t.mock.timers.tick(2000);
  }
  const summary = await upload;
  assert.equal(summary.timeouts, 4);
  assert.equal(sketcher.connected, true);
  assert.ok(logs.some(text => /^Transfer finished in mode "line" in \d+ ms, 4 line/.test(text)));
});

test("write errors are logged and close the link", async t => {
  const channel = new FakeCharacteristic(CHAR_UUID, { write: true, notify: true });
  const { sketcher } = fakeProjector(t, [channel]);
  await sketcher.connect();
  const logs = [];
  sketcher.addEventListener("log", event => logs.push(event.detail.text));
  autoAck(channel);
  channel.writeValueWithResponse = async bytes => {
    if (bytes.length === 8) return channel.notify("OK_01");
    throw new Error("GATT operation failed");
  };
  await assert.rejects(sketcher.sendImage(image()), /GATT operation failed/);
  assert.ok(logs.includes("Write failed: GATT operation failed"));
  assert.equal(sketcher.connected, false);
});

test("normalizeUuid turns every form a browser reports into the lowercase 128-bit UUID", () => {
  for (const value of [
    "0000ffe3-0000-1000-8000-00805f9b34fb",
    "0000FFE3-0000-1000-8000-00805F9B34FB",
    "FFE3", "ffe3", "0xFFE3", "0xffe3", " ffe3 ", "0000FFE3", "0x0000ffe3", 0xffe3,
  ]) {
    assert.equal(normalizeUuid(value), CHAR_UUID, String(value));
  }
  assert.equal(normalizeUuid(0x180), "00000180-0000-1000-8000-00805f9b34fb");
  assert.equal(normalizeUuid("6E400001-B5A3-F393-E0A9-E50E24DCCA9E"), "6e400001-b5a3-f393-e0a9-e50e24dcca9e");
  assert.equal(normalizeUuid(undefined), "");
});
