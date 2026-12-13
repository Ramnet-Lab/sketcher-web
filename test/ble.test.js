import { test, beforeEach } from "node:test";
import assert from "node:assert/strict";
import { CHAR_UUID } from "../src/protocol.js";
import { Sketcher, canAutoReconnect, pickDevice } from "../src/ble.js";

// Fake Web Bluetooth. `failConnects` makes that many gatt.connect() calls
// reject; `hang` makes connect() never settle.
function fakeDevice({ id = "dev-1", name = "smART_sketcher2.0", failConnects = 0, watch = true } = {}) {
  const char = new EventTarget();
  char.uuid = CHAR_UUID;
  char.properties = { write: true, writeWithoutResponse: true, notify: true };
  char.startNotifications = async () => char;
  char.writeValueWithResponse = async () => {};
  char.writeValueWithoutResponse = async () => {};
  const service = { getCharacteristics: async () => [char] };
  const server = { getPrimaryServices: async () => [service], disconnect: () => device.gatt.disconnect() };
  const device = new EventTarget();
  Object.assign(device, { id, name, connectCalls: 0, failConnects, hang: false, watching: 0, unwatched: 0 });
  device.gatt = {
    connected: false,
    async connect() {
      device.connectCalls++;
      if (device.hang) return new Promise(() => {});
      if (device.failConnects > 0) {
        device.failConnects--;
        const e = new Error("Bluetooth Device is no longer in range.");
        e.name = "NetworkError";
        throw e;
      }
      this.connected = true;
      return server;
    },
    disconnect() {
      const was = this.connected;
      this.connected = false;
      if (was) device.dispatchEvent(new Event("gattserverdisconnected"));
    },
  };
  if (watch) {
    device.watchAdvertisements = async () => {
      device.watching++;
    };
    device.unwatchAdvertisements = () => {
      device.unwatched++;
    };
  }
  // Simulates the link dropping (projector switched off / out of range).
  device.drop = () => device.gatt.disconnect();
  device.advertise = () => {
    const e = new Event("advertisementreceived");
    e.rssi = -60;
    device.dispatchEvent(e);
  };
  return device;
}

function installBluetooth({ devices = [], getDevices = true } = {}) {
  const bt = {
    requestCalls: 0,
    async requestDevice() {
      bt.requestCalls++;
      return devices[0];
    },
  };
  if (getDevices) bt.getDevices = async () => devices;
  Object.defineProperty(globalThis.navigator, "bluetooth", { configurable: true, value: bt });
  return bt;
}

const FAST = { retryBaseMs: 10, retryMaxMs: 40, attemptTimeoutMs: 200, watchTimeoutMs: 5000 };

function record(sketcher) {
  const logs = [];
  const states = [];
  sketcher.addEventListener("log", e => logs.push(e.detail.text));
  sketcher.addEventListener("status", e => states.push(e.detail.state));
  return { logs, states };
}

const until = async (check, ms = 2000) => {
  const end = Date.now() + ms;
  while (!check()) {
    if (Date.now() > end) throw new Error("timed out waiting");
    await new Promise(r => setTimeout(r, 2));
  }
};

beforeEach(() => {
  delete globalThis.navigator.bluetooth;
});

test("pickDevice prefers the saved id, then the projector name", () => {
  const a = { id: "a", name: "smART_sketcher2.0" };
  const b = { id: "b", name: "smART_sketcher2.0" };
  const other = { id: "c", name: "Headphones" };
  const prefixed = { id: "d", name: "smART_sketcherX" };
  assert.equal(pickDevice([a, b], "b"), b);
  assert.equal(pickDevice([other, a, b], "missing"), a);
  assert.equal(pickDevice([other, prefixed]), prefixed);
  assert.equal(pickDevice([other]), null);
  assert.equal(pickDevice([]), null);
  // A remembered id wins even when the browser has no name for it.
  const unnamed = { id: "e" };
  assert.equal(pickDevice([a, unnamed], "e"), unnamed);
});

test("reconnect without getDevices reports unsupported", async () => {
  installBluetooth({ getDevices: false });
  assert.equal(canAutoReconnect(), false);
  const s = new Sketcher(FAST);
  const { logs } = record(s);
  assert.deepEqual(await s.reconnect(), { ok: false, reason: "unsupported" });
  assert.ok(logs.some(t => /getDevices/.test(t)));
  assert.equal(s.connected, false);
});

test("reconnect with nothing remembered reports no-device", async () => {
  installBluetooth({ devices: [{ id: "x", name: "Headphones" }] });
  const s = new Sketcher(FAST);
  assert.deepEqual(await s.reconnect(), { ok: false, reason: "no-device" });
});

test("reconnect picks the saved device and connects without requestDevice", async () => {
  const first = fakeDevice({ id: "one" });
  const saved = fakeDevice({ id: "two" });
  const bt = installBluetooth({ devices: [first, saved] });
  assert.equal(canAutoReconnect(), true);
  const s = new Sketcher(FAST);
  const { logs, states } = record(s);
  assert.deepEqual(await s.reconnect({ deviceId: "two" }), { ok: true, reason: "connected" });
  assert.equal(s.connected, true);
  assert.equal(s.deviceId, "two");
  assert.equal(saved.connectCalls, 1);
  assert.equal(first.connectCalls, 0);
  assert.equal(bt.requestCalls, 0);
  assert.deepEqual(states, ["connecting", "connected"]);
  assert.ok(logs.includes("Reconnected to smART_sketcher2.0"));
  s.disconnect();
});

test("out of range: waits for an advertisement, then connects", async () => {
  const device = fakeDevice({ failConnects: 1 });
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { logs, states } = record(s);
  const result = s.reconnect();
  await until(() => device.watching === 1);
  assert.equal(s.reconnecting, true);
  assert.equal(states.at(-1), "searching");
  // No advertisement yet: no new attempt.
  await new Promise(r => setTimeout(r, 30));
  assert.equal(device.connectCalls, 1);
  device.advertise();
  assert.deepEqual(await result, { ok: true, reason: "connected" });
  assert.equal(device.connectCalls, 2);
  assert.equal(device.unwatched, 1);
  assert.equal(s.connected, true);
  assert.equal(s.reconnecting, false);
  assert.ok(logs.some(t => /advertising \(RSSI -60\)/.test(t)));
  s.disconnect();
});

test("without watchAdvertisements: retries with growing backoff", async () => {
  const device = fakeDevice({ failConnects: 4, watch: false });
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { logs } = record(s);
  assert.deepEqual(await s.reconnect(), { ok: true, reason: "connected" });
  assert.equal(device.connectCalls, 5);
  const waits = logs.filter(t => t.startsWith("Retrying in"));
  // 10, 20, 40, then capped at 40 ms.
  assert.deepEqual(waits, ["Retrying in 0.01 s", "Retrying in 0.02 s", "Retrying in 0.04 s", "Retrying in 0.04 s"]);
  s.disconnect();
});

test("watchAdvertisements failing falls back to the backoff timer", async () => {
  const device = fakeDevice({ failConnects: 1 });
  device.watchAdvertisements = async () => {
    throw new Error("not allowed");
  };
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { logs } = record(s);
  assert.deepEqual(await s.reconnect(), { ok: true, reason: "connected" });
  assert.ok(logs.some(t => /Can't watch for advertisements \(not allowed\)/.test(t)));
  assert.ok(logs.includes("Retrying in 0.01 s"));
  s.disconnect();
});

test("a hung connection attempt times out and is retried", async () => {
  const device = fakeDevice({ watch: false });
  device.hang = true;
  installBluetooth({ devices: [device] });
  const s = new Sketcher({ ...FAST, attemptTimeoutMs: 20 });
  const { logs } = record(s);
  const result = s.reconnect();
  await until(() => logs.includes("Connection attempt timed out"));
  device.hang = false;
  assert.deepEqual(await result, { ok: true, reason: "connected" });
  s.disconnect();
});

test("disconnect() cancels a reconnect that is waiting", async () => {
  const device = fakeDevice({ failConnects: 100 });
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { states } = record(s);
  const result = s.reconnect();
  await until(() => device.watching === 1);
  s.disconnect();
  assert.deepEqual(await result, { ok: false, reason: "cancelled" });
  assert.equal(s.reconnecting, false);
  assert.equal(states.at(-1), "idle");
  // Nothing more happens afterwards, even if the projector shows up.
  device.advertise();
  await new Promise(r => setTimeout(r, 30));
  assert.equal(device.connectCalls, 1);
  assert.equal(s.connected, false);
});

test("disconnect() cancels a reconnect during a connection attempt and the backoff sleep", async () => {
  const device = fakeDevice({ watch: false });
  device.hang = true;
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const result = s.reconnect();
  await until(() => device.connectCalls === 1);
  s.disconnect();
  assert.deepEqual(await result, { ok: false, reason: "cancelled" });

  const slow = fakeDevice({ failConnects: 100, watch: false });
  installBluetooth({ devices: [slow] });
  const s2 = new Sketcher({ ...FAST, retryBaseMs: 10000 });
  const { logs } = record(s2);
  const result2 = s2.reconnect();
  await until(() => logs.some(t => t.startsWith("Retrying in")));
  s2.disconnect();
  assert.deepEqual(await result2, { ok: false, reason: "cancelled" });
  assert.equal(slow.connectCalls, 1);
});

test("disconnect() while listing devices stops the reconnect before it starts", async () => {
  const device = fakeDevice();
  const bt = installBluetooth({ devices: [device] });
  let release;
  bt.getDevices = () => new Promise(r => (release = () => r([device])));
  const s = new Sketcher(FAST);
  const result = s.reconnect();
  await until(() => release);
  s.disconnect();
  release();
  assert.deepEqual(await result, { ok: false, reason: "cancelled" });
  assert.equal(device.connectCalls, 0);
});

test("unexpected drop reconnects automatically", async () => {
  const device = fakeDevice();
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { logs, states } = record(s);
  let disconnects = 0;
  s.addEventListener("disconnect", () => disconnects++);
  await s.connect();
  assert.equal(s.connected, true);
  device.failConnects = 1;
  device.drop();
  assert.equal(disconnects, 1);
  assert.equal(s.reconnecting, true);
  assert.ok(logs.includes("Projector connection lost"));
  await until(() => device.watching === 1);
  device.advertise();
  await until(() => s.connected);
  assert.equal(states.at(-1), "connected");
  assert.equal(s.reconnecting, false);
  s.disconnect();
});

test("manual disconnect does not reconnect", async () => {
  const device = fakeDevice();
  installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const { states } = record(s);
  await s.connect();
  s.disconnect();
  assert.equal(s.reconnecting, false);
  assert.equal(states.at(-1), "idle");
  await new Promise(r => setTimeout(r, 30));
  assert.equal(device.connectCalls, 1);
  assert.equal(s.connected, false);
});

test("autoReconnect: false leaves a dropped link down", async () => {
  const device = fakeDevice();
  installBluetooth({ devices: [device] });
  const s = new Sketcher({ ...FAST, autoReconnect: false });
  await s.connect();
  device.drop();
  assert.equal(s.reconnecting, false);
  await new Promise(r => setTimeout(r, 30));
  assert.equal(device.connectCalls, 1);
});

test("connect() during a reconnect stops it and opens the chooser", async () => {
  const device = fakeDevice({ failConnects: 1 });
  const bt = installBluetooth({ devices: [device] });
  const s = new Sketcher(FAST);
  const result = s.reconnect();
  await until(() => device.watching === 1);
  await s.connect();
  assert.equal(bt.requestCalls, 1);
  assert.deepEqual(await result, { ok: false, reason: "cancelled" });
  assert.equal(s.connected, true);
  assert.equal(s.reconnecting, false);
  s.disconnect();
});
