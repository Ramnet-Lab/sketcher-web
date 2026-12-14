import {
  CHAR_UUID, CHAR_UUIDS, CMD, DEVICE_NAME, HEIGHT, SERVICE_UUIDS, WIDTH,
  buildCommand, normalizeUuid, parseNotification, rgbaToRgb565Lines,
} from "./protocol.js";

const CREDIT_TIMEOUT_MS = 2000;
const DONE_TIMEOUT_MS = 500;
// Give up when this many lines in a row at the start of a transfer get no OK.
const STALL_LINES = 3;

// Ways to push each 320-byte scanline over the link. Which one a given
// projector and browser accept is found by trying. "line" is the default: it
// was confirmed on real hardware (2026-12-13, Chrome on macOS); 20-byte
// packets come out garbled.
export const TRANSFER_MODES = Object.freeze([
  { id: "line", label: "Whole line, confirmed (recommended)", chunkSize: 320, withResponse: true },
  { id: "safe", label: "20-byte packets, confirmed", chunkSize: 20, withResponse: true },
  { id: "80-resp", label: "80-byte packets, confirmed", chunkSize: 80, withResponse: true },
  { id: "80-fast", label: "80-byte packets, fast", chunkSize: 80, withResponse: false },
  { id: "20-fast", label: "20-byte packets, fast", chunkSize: 20, withResponse: false },
].map(Object.freeze));

export function isSupported() {
  return typeof globalThis.navigator?.bluetooth?.requestDevice === "function";
}

const PROPERTY_NAMES = [
  "broadcast", "read", "writeWithoutResponse", "write", "notify", "indicate",
  "authenticatedSignedWrites", "reliableWrite", "writableAuxiliaries",
];

// The write and notify flags of a characteristic. Some WebKit wrappers
// (Bluefy on iOS) report none of them: the projector's main characteristic
// (ffe3) is then assumed to do everything.
function flags(channel) {
  const props = channel.properties || {};
  const names = ["write", "writeWithoutResponse", "notify", "indicate"];
  const unknown = names.every(name => props[name] === undefined);
  const assume = unknown && normalizeUuid(channel.uuid) === CHAR_UUID;
  return Object.fromEntries(names.map(name => [name, assume || Boolean(props[name])]));
}

// The properties exactly as the browser reports them, for the log.
function rawProperties(channel) {
  const props = channel.properties;
  if (!props) return "properties missing";
  const set = PROPERTY_NAMES.filter(name => props[name]);
  if (set.length) return set.join(", ");
  return PROPERTY_NAMES.some(name => props[name] === false) ? "none" : "no property flags";
}

async function attempt(log, what, work) {
  try {
    return await work();
  } catch (error) {
    log(`${what} failed: ${error?.message || error}`);
    return null;
  }
}

// Lists the characteristics of one service, logging what the browser reports.
async function readService(service, log, found) {
  const entry = { uuid: service.uuid, channels: [] };
  found.push(entry);
  log(`Service ${service.uuid ?? "(no uuid)"}`);
  let channels = await attempt(log, `Listing characteristics of ${service.uuid}`, () => service.getCharacteristics());
  channels = [...(channels || [])];
  if (!channels.some(channel => normalizeUuid(channel.uuid) === CHAR_UUID) && service.getCharacteristic) {
    const main = await attempt(log, `Getting characteristic ffe3 of ${service.uuid}`, () => service.getCharacteristic(CHAR_UUID));
    if (main) channels.push(main);
  }
  for (const channel of channels) {
    log(`  Characteristic ${channel.uuid ?? "(no uuid)"} (${rawProperties(channel)})`);
    entry.channels.push(channel);
  }
}

function summary(found) {
  if (!found.length) return "no services";
  return found
    .map(({ uuid, channels }) => {
      const list = channels.map(channel => `${channel.uuid} (${rawProperties(channel)})`).join(", ");
      return `service ${uuid}: ${list || "no characteristics"}`;
    })
    .join("; ");
}

function pickChannels(found) {
  let writer, notifier;
  for (const { channels } of found) {
    for (const channel of channels) {
      const id = normalizeUuid(channel.uuid);
      if (!CHAR_UUIDS.includes(id)) continue;
      const { write, writeWithoutResponse, notify, indicate } = flags(channel);
      const main = id === CHAR_UUID;
      if ((write || writeWithoutResponse) && (!writer || main)) writer = channel;
      if ((notify || indicate) && (!notifier || main)) notifier = channel;
    }
  }
  return { writer, notifier };
}

// Ask for the projector's known services first: on iOS getPrimaryServices()
// with no argument can come back incomplete. Fall back to it only when the
// known services do not give both channels.
async function findChannels(server, log = () => {}) {
  const found = [];
  for (const id of SERVICE_UUIDS) {
    if (!server.getPrimaryService) break;
    const service = await attempt(log, `Getting service ${id}`, () => server.getPrimaryService(id));
    if (service) await readService(service, log, found);
  }
  let { writer, notifier } = pickChannels(found);
  if (!writer || !notifier) {
    const services = await attempt(log, "Listing all services", () => server.getPrimaryServices());
    const known = new Set(found.map(entry => normalizeUuid(entry.uuid)));
    for (const service of services || []) {
      if (!known.has(normalizeUuid(service.uuid)) || service.uuid === undefined) await readService(service, log, found);
    }
    ({ writer, notifier } = pickChannels(found));
  }
  if (!writer || !notifier) {
    throw new Error(`Projector needs both write and notification characteristics. Found: ${summary(found)}.`);
  }
  return { writer, notifier };
}

function requireOpen(session) {
  if (session.closed) throw new Error("Projector disconnected.");
}

function write(session, bytes, command = false) {
  requireOpen(session);
  const channel = session.writer;
  const props = flags(channel);
  const withResponse = props.write && channel.writeValueWithResponse;
  if (props.writeWithoutResponse && channel.writeValueWithoutResponse && !(command && withResponse)) {
    return channel.writeValueWithoutResponse(bytes);
  }
  if (withResponse) return channel.writeValueWithResponse(bytes);
  return channel.writeValue(bytes);
}

function describeProperties(channel) {
  const props = flags(channel);
  return Object.keys(props).filter(name => props[name]).join(", ") || "none";
}

// Image data writes use the write type the transfer mode asks for, falling
// back to the other one only when the characteristic does not offer it.
function dataWriter(session, mode) {
  const channel = session.writer;
  const { write: canWith, writeWithoutResponse: canWithout } = flags(channel);
  let withResponse = mode.withResponse;
  if (withResponse && !canWith && canWithout) {
    withResponse = false;
    session.log("Characteristic has no 'write' property: using write without response instead.");
  } else if (!withResponse && !canWithout && canWith) {
    withResponse = true;
    session.log("Characteristic has no 'writeWithoutResponse' property: using write with response instead.");
  }
  return bytes => {
    requireOpen(session);
    if (withResponse) {
      return channel.writeValueWithResponse ? channel.writeValueWithResponse(bytes) : channel.writeValue(bytes);
    }
    return channel.writeValueWithoutResponse ? channel.writeValueWithoutResponse(bytes) : channel.writeValue(bytes);
  };
}

async function logged(session, promise) {
  try {
    return await promise;
  } catch (error) {
    if (!session.closed) session.log(`Write failed: ${error?.message || error}`);
    throw error;
  }
}

function shortParams(value) {
  if (!Number.isInteger(value) || value < 0 || value > 0xffff) {
    throw new RangeError("Expected an unsigned 16-bit command parameter.");
  }
  return [0, 0, 0, 0, value & 0xff, value >> 8];
}

// Only the queued image owns a waiter. Check buffered replies first because a
// notification can arrive before its GATT write promise resolves.
async function waitForReply(session, ready, timeout) {
  requireOpen(session);
  if (ready()) return;
  await new Promise(resolve => {
    function finish() {
      clearTimeout(timer);
      session.wake = null;
      resolve();
    }
    const timer = setTimeout(finish, timeout);
    session.wake = () => {
      if (session.closed || ready()) finish();
    };
  });
  requireOpen(session);
}

// Returns false when no OK arrived in time.
async function takeCredit(session) {
  const image = session.transfer;
  await waitForReply(session, () => image.credits > 0, CREDIT_TIMEOUT_MS);
  // The reference proceeds after a missing ACK, including the command ACK.
  if (image.credits === 0) return false;
  image.credits--;
  return true;
}

// Auto-reconnect timing. Waits between connection attempts double from
// RETRY_BASE_MS up to RETRY_MAX_MS. One attempt is given up after
// ATTEMPT_TIMEOUT_MS. While watching for advertisements, a plain retry still
// happens every WATCH_TIMEOUT_MS in case the browser never reports one.
const RETRY_BASE_MS = 2000;
const RETRY_MAX_MS = 15000;
const ATTEMPT_TIMEOUT_MS = 15000;
const WATCH_TIMEOUT_MS = 60000;

const NAME_PREFIX = "smART_s";

/** True when this browser can list devices the site was given before (navigator.bluetooth.getDevices). */
export function canAutoReconnect() {
  return typeof globalThis.navigator?.bluetooth?.getDevices === "function";
}

/** The remembered device to reconnect to: the one with `preferId`, else the first projector by name. */
export function pickDevice(devices, preferId = null) {
  const list = [...(devices || [])];
  if (preferId) {
    const exact = list.find(d => d.id === preferId);
    if (exact) return exact;
  }
  return list.find(d => d.name === DEVICE_NAME) || list.find(d => d.name?.startsWith(NAME_PREFIX)) || null;
}

function errorText(error) {
  return error?.message || String(error);
}

export class Sketcher extends EventTarget {
  #session = null;
  // The running auto-reconnect loop, or null.
  #auto = null;
  // Bumped by connect() and disconnect() so a reconnect() that is still
  // listing devices knows it was overtaken.
  #generation = 0;
  #options;

  constructor({
    autoReconnect = true,
    retryBaseMs = RETRY_BASE_MS,
    retryMaxMs = RETRY_MAX_MS,
    attemptTimeoutMs = ATTEMPT_TIMEOUT_MS,
    watchTimeoutMs = WATCH_TIMEOUT_MS,
  } = {}) {
    super();
    this.#options = { autoReconnect, retryBaseMs, retryMaxMs, attemptTimeoutMs, watchTimeoutMs };
  }

  get connected() {
    return Boolean(this.#session?.writer && this.#session.device.gatt.connected);
  }

  /** Id of the connected device (to remember for `reconnect`), or null. */
  get deviceId() {
    return this.connected ? this.#session.device.id ?? null : null;
  }

  /** True while an auto-reconnect is looking for the projector. */
  get reconnecting() {
    return Boolean(this.#auto);
  }

  async connect() {
    // A click wins over a running auto-reconnect.
    this.#stopAuto();
    if (this.#session) return this.#session.opening;
    if (!isSupported()) throw new Error("Web Bluetooth is unavailable.");
    this.#generation++;
    const session = this.#newSession();
    // requestDevice runs synchronously in this call, inside the user gesture.
    const chosen = navigator.bluetooth.requestDevice({
      filters: [{ name: DEVICE_NAME }, { namePrefix: NAME_PREFIX }],
      optionalServices: SERVICE_UUIDS,
    });
    session.opening = chosen.then(
      device => {
        requireOpen(session);
        return this.#open(session, device);
      },
      error => {
        this.#close(session);
        throw error;
      },
    );
    return session.opening;
  }

  /**
   * Connect to a projector the user picked before, without a chooser. Uses
   * navigator.bluetooth.getDevices() and never calls requestDevice. Keeps
   * trying (watching for advertisements, or retrying with backoff) until it
   * connects or disconnect() cancels it.
   * Resolves to { ok, reason }: reason is "connected", "unsupported" (no
   * getDevices), "no-device" (nothing remembered), "error" (getDevices failed)
   * or "cancelled".
   */
  async reconnect({ deviceId = null } = {}) {
    if (this.connected) return { ok: true, reason: "connected" };
    if (this.#auto) return this.#auto.done;
    if (this.#session) {
      // A manual connect is already under way.
      try {
        await this.#session.opening;
        return { ok: true, reason: "connected" };
      } catch {
        return { ok: false, reason: "cancelled" };
      }
    }
    if (!canAutoReconnect()) {
      this.#log("Auto-reconnect unavailable: this browser has no navigator.bluetooth.getDevices()");
      return { ok: false, reason: "unsupported" };
    }
    this.#log("Looking for a remembered projector");
    const generation = this.#generation;
    let devices;
    try {
      devices = await navigator.bluetooth.getDevices();
    } catch (error) {
      this.#log(`Couldn't list remembered devices: ${errorText(error)}`);
      return { ok: false, reason: "error" };
    }
    // Connect or disconnect may have been called while listing.
    if (generation !== this.#generation || this.#session || this.#auto) {
      return this.connected ? { ok: true, reason: "connected" } : { ok: false, reason: "cancelled" };
    }
    const device = pickDevice(devices, deviceId);
    if (!device) {
      this.#log(`No remembered projector (${devices.length} remembered device(s))`);
      return { ok: false, reason: "no-device" };
    }
    return this.#startAuto(device);
  }

  disconnect() {
    this.#generation++;
    this.#stopAuto();
    if (this.#session) this.#close(this.#session);
  }

  #newSession() {
    const session = { queue: Promise.resolve(), closed: false, log: text => this.#log(text) };
    this.#session = session;
    return session;
  }

  // Shared by connect() and reconnect(): GATT connect, find the channels,
  // start notifications.
  async #open(session, device) {
    try {
      session.device = device;
      session.onDisconnect = () => this.#dropped(session);
      device.addEventListener("gattserverdisconnected", session.onDisconnect);
      const server = await device.gatt.connect();
      // A cancelled connection attempt can still finish. Release its link
      // unless a newer session has already selected the same device.
      if (session.closed && this.#session?.device !== device) server.disconnect();
      requireOpen(session);
      const { writer, notifier } = await findChannels(server, text => this.#log(text));
      requireOpen(session);
      session.notifier = notifier;
      session.onNotify = event => this.#receive(session, event.target.value);
      notifier.addEventListener("characteristicvaluechanged", session.onNotify);
      try {
        await notifier.startNotifications();
      } catch (error) {
        this.#log(`Starting notifications on ${notifier.uuid} failed: ${errorText(error)}`);
        throw error;
      }
      requireOpen(session);
      session.writer = writer;
      this.#log(`Connected to ${device.name || "unnamed device"}`);
      this.#log(`Writing to ${writer.uuid} (${describeProperties(writer)})`);
      if (notifier !== writer) this.#log(`Listening on ${notifier.uuid} (${describeProperties(notifier)})`);
      this.#status("connected");
    } catch (error) {
      this.#close(session);
      throw error;
    }
  }

  // The link went down without disconnect() being called.
  #dropped(session) {
    const wasOpen = Boolean(session.writer) && !session.closed;
    this.#close(session);
    if (!wasOpen) return;
    this.#log("Projector connection lost");
    if (this.#options.autoReconnect && !this.#auto && !this.#session) this.#startAuto(session.device);
  }

  #status(state) {
    const text = { connecting: "Reconnecting…", searching: "Looking for projector…", connected: "Connected", idle: "Not connected" }[state];
    this.dispatchEvent(new CustomEvent("status", { detail: { state, text } }));
  }

  #startAuto(device) {
    let cancel;
    const auto = { device, cancelled: false, session: null, stopWait: null };
    auto.cancelledPromise = new Promise(resolve => (cancel = resolve));
    auto.cancel = cancel;
    this.#auto = auto;
    auto.done = this.#runAuto(auto).finally(() => {
      if (this.#auto === auto) this.#auto = null;
    });
    return auto.done;
  }

  #stopAuto() {
    const auto = this.#auto;
    if (!auto) return;
    this.#auto = null;
    auto.cancelled = true;
    auto.stopWait?.();
    auto.cancel();
    if (auto.session && this.#session === auto.session) this.#close(auto.session);
    this.#log("Auto-reconnect stopped");
  }

  async #runAuto(auto) {
    const { device } = auto;
    const name = device.name || "projector";
    const options = this.#options;
    let delay = options.retryBaseMs;
    let watch = typeof device.watchAdvertisements === "function";
    // After an attempt that followed an advertisement (or a watch timeout)
    // fails, wait on the backoff timer before watching again, so a projector
    // that advertises but refuses connections is not hammered.
    let seen = false;
    for (let attempt = 1; !auto.cancelled; attempt++) {
      this.#status("connecting");
      this.#log(`Reconnecting to ${name} (attempt ${attempt})`);
      if (await this.#attempt(auto)) {
        if (this.#auto === auto) this.#auto = null;
        this.#log(`Reconnected to ${name}`);
        return { ok: true, reason: "connected" };
      }
      if (auto.cancelled) break;
      this.#status("searching");
      if (watch && !seen) {
        try {
          await this.#waitForAdvertisement(auto);
          seen = true;
          continue;
        } catch (error) {
          watch = false;
          this.#log(`Can't watch for advertisements (${errorText(error)}): retrying on a timer instead`);
        }
      }
      if (auto.cancelled) break;
      seen = false;
      this.#log(`Retrying in ${delay / 1000} s`);
      await this.#sleep(auto, delay);
      delay = Math.min(delay * 2, options.retryMaxMs);
    }
    this.#status("idle");
    return { ok: false, reason: "cancelled" };
  }

  // One GATT connect. True when connected.
  async #attempt(auto) {
    const session = this.#newSession();
    auto.session = session;
    session.opening = this.#open(session, auto.device);
    session.opening.catch(() => {});
    let timer;
    const timeout = new Promise(resolve => {
      timer = setTimeout(() => resolve("timeout"), this.#options.attemptTimeoutMs);
    });
    try {
      const outcome = await Promise.race([session.opening.then(() => "open"), timeout, auto.cancelledPromise.then(() => "cancelled")]);
      if (outcome === "open" && !auto.cancelled) return true;
      if (outcome === "timeout") {
        this.#log("Connection attempt timed out");
        this.#close(session);
      }
      return false;
    } catch (error) {
      if (!auto.cancelled) this.#log(`Connection attempt failed: ${errorText(error)}`);
      return false;
    } finally {
      clearTimeout(timer);
      auto.session = null;
    }
  }

  // Resolves when the projector advertises, when the watch times out, or on
  // cancel. Rejects when watching is not possible.
  #waitForAdvertisement(auto) {
    const { device } = auto;
    return new Promise((resolve, reject) => {
      const abort = typeof AbortController === "function" ? new AbortController() : null;
      let timer;
      const finish = () => {
        clearTimeout(timer);
        device.removeEventListener("advertisementreceived", onAdvert);
        auto.stopWait = null;
        abort?.abort();
        try {
          device.unwatchAdvertisements?.();
        } catch {
          // Already stopped.
        }
      };
      const onAdvert = event => {
        finish();
        this.#log(`Projector is advertising${event?.rssi != null ? ` (RSSI ${event.rssi})` : ""}`);
        resolve();
      };
      auto.stopWait = () => {
        finish();
        resolve();
      };
      timer = setTimeout(() => {
        finish();
        this.#log("No advertisement seen yet: trying to connect anyway");
        resolve();
      }, this.#options.watchTimeoutMs);
      device.addEventListener("advertisementreceived", onAdvert);
      let watching;
      try {
        watching = Promise.resolve(device.watchAdvertisements(abort ? { signal: abort.signal } : undefined));
      } catch (error) {
        watching = Promise.reject(error);
      }
      watching.then(
        () => {
          if (auto.stopWait) this.#log("Projector not in range: watching for its advertisements");
        },
        error => {
          if (!auto.stopWait) return;
          finish();
          reject(error);
        },
      );
    });
  }

  #sleep(auto, ms) {
    return new Promise(resolve => {
      const timer = setTimeout(() => {
        auto.stopWait = null;
        resolve();
      }, ms);
      auto.stopWait = () => {
        clearTimeout(timer);
        auto.stopWait = null;
        resolve();
      };
    });
  }

  #log(text) {
    this.dispatchEvent(new CustomEvent("log", { detail: { text } }));
  }

  #close(session) {
    if (session.closed) return;
    session.closed = true;
    if (this.#session === session) this.#session = null;
    session.notifier?.removeEventListener("characteristicvaluechanged", session.onNotify);
    session.device?.removeEventListener("gattserverdisconnected", session.onDisconnect);
    session.wake?.();
    session.device?.gatt?.disconnect();
    if (session.writer) {
      this.dispatchEvent(new Event("disconnect"));
      this.#status("idle");
    }
  }

  #receive(session, value) {
    const packet = parseNotification(value);
    let reply = packet;
    // A 21-byte button report can arrive as a 20-byte prefix and one digit.
    if (session.buttonPrefix && /^\d/.test(reply.text)) {
      reply = parseNotification(session.buttonPrefix + reply.text);
    }
    session.buttonPrefix = /^UserInterrupted_(?:00|BR)_\d?$/.test(reply.text) ? reply.text : "";

    const { text, okCount, done, button } = reply;
    const image = session.transfer;
    // Only OK_01 belongs to Send Image. Other command replies may arrive late.
    if (image && (!text.startsWith("OK_") || text.startsWith("OK_01"))) {
      image.credits += okCount + Number(done);
      image.done ||= done;
      session.wake?.();
    }
    this.#log(`Projector says: ${packet.text}`);
    this.dispatchEvent(new CustomEvent("notify", { detail: { text: packet.text } }));
    if (button) this.dispatchEvent(new CustomEvent("button", { detail: { action: button } }));
  }

  #enqueue(work) {
    if (!this.connected) return Promise.reject(new Error("Projector is not connected."));
    const session = this.#session;
    const result = session.queue.then(() => {
      requireOpen(session);
      return work(session);
    });
    // Keep the queue usable after an error. The caller still receives it.
    session.queue = result.catch(() => {});
    return result;
  }

  async sendImage(imageData, { onProgress, mode: modeId = "line" } = {}) {
    if (imageData?.width !== WIDTH || imageData?.height !== HEIGHT) {
      throw new RangeError("Expected a 160×128 ImageData.");
    }
    const mode = TRANSFER_MODES.find(m => m.id === modeId);
    if (!mode) throw new RangeError(`Unknown transfer mode "${modeId}".`);
    const lines = rgbaToRgb565Lines(imageData.data);
    return this.#enqueue(async session => {
      const image = { credits: 0, done: false };
      const started = Date.now();
      let timeouts = 0;
      let stalled = false;
      session.transfer = image;
      session.log(`Sending picture in mode "${mode.id}" (${mode.chunkSize}-byte packets, ${mode.withResponse ? "with" : "without"} response)`);
      try {
        const send = dataWriter(session, mode);
        await logged(session, write(session, buildCommand(CMD.SEND_IMAGE, [0, 0, 0x50, 0, 1, 0]), true));
        if (!(await takeCredit(session))) session.log("No OK after the Send Image command");
        for (const [index, line] of lines.entries()) {
          for (let offset = 0; offset < line.length; offset += mode.chunkSize) {
            await logged(session, send(line.subarray(offset, offset + mode.chunkSize)));
          }
          if (!(await takeCredit(session))) {
            timeouts++;
            session.log(`No OK after line ${index + 1}`);
            if (timeouts === STALL_LINES && index + 1 === STALL_LINES) {
              stalled = true;
              break;
            }
          }
          onProgress?.(index + 1, HEIGHT);
        }
        if (!stalled) await waitForReply(session, () => image.done, DONE_TIMEOUT_MS);
      } catch (error) {
        // A partial frame leaves the projector expecting more pixel bytes.
        session.log(`Transfer failed after ${Date.now() - started} ms: ${error?.message || error}`);
        this.#close(session);
        throw error;
      } finally {
        session.transfer = null;
      }
      const ms = Date.now() - started;
      if (stalled) {
        session.log(`Transfer stopped after ${ms} ms: no OK for the first ${STALL_LINES} lines`);
        // Leave the link up so another mode can be tried straight away.
        throw new Error(
          `The projector is not acknowledging data in mode "${mode.id}". Try another mode in Troubleshooting.`,
        );
      }
      session.log(`Transfer finished in mode "${mode.id}" in ${ms} ms, ${timeouts} line(s) without OK`);
      return { mode: mode.id, lines: HEIGHT, timeouts, ms };
    });
  }

  #command(id, params) {
    const bytes = buildCommand(id, params);
    return this.#enqueue(session => logged(session, write(session, bytes, true)));
  }

  async setBrightness(n) {
    return this.#command(CMD.SET_BRIGHTNESS, shortParams(n));
  }

  async nextStep() {
    return this.#command(CMD.NEXT_STEP);
  }

  async prevStep() {
    return this.#command(CMD.PREV_STEP);
  }

  async exercise(id) {
    return this.#command(CMD.EXERCISE, shortParams(id));
  }

  async getVersion() {
    // The projector returns its version in a notify event.
    return this.#command(CMD.GET_VERSION);
  }
}
