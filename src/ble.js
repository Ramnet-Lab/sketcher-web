import {
  CHAR_UUID, CHAR_UUIDS, CMD, DEVICE_NAME, HEIGHT, SERVICE_UUIDS, WIDTH,
  buildCommand, parseNotification, rgbaToRgb565Lines,
} from "./protocol.js";

const CHUNK_SIZE = 80; // Must match the 0x50 (80-byte packet) value in the Send Image command.
const CREDIT_TIMEOUT_MS = 2000;
const DONE_TIMEOUT_MS = 500;

export function isSupported() {
  return typeof globalThis.navigator?.bluetooth?.requestDevice === "function";
}

async function findChannels(server) {
  let writer, notifier;
  for (const service of await server.getPrimaryServices()) {
    for (const channel of await service.getCharacteristics()) {
      if (!CHAR_UUIDS.includes(channel.uuid)) continue;
      const { write, writeWithoutResponse, notify, indicate } = channel.properties;
      if ((write || writeWithoutResponse) && (!writer || channel.uuid === CHAR_UUID)) writer = channel;
      if ((notify || indicate) && (!notifier || channel.uuid === CHAR_UUID)) notifier = channel;
    }
  }
  if (!writer || !notifier) throw new Error("Projector needs both write and notification characteristics.");
  return { writer, notifier };
}

function requireOpen(session) {
  if (session.closed) throw new Error("Projector disconnected.");
}

function write(session, bytes, command = false) {
  requireOpen(session);
  const channel = session.writer;
  const withResponse = channel.properties.write && channel.writeValueWithResponse;
  if (channel.properties.writeWithoutResponse && channel.writeValueWithoutResponse && !(command && withResponse)) {
    return channel.writeValueWithoutResponse(bytes);
  }
  if (withResponse) return channel.writeValueWithResponse(bytes);
  return channel.writeValue(bytes);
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

async function takeCredit(session) {
  const image = session.transfer;
  await waitForReply(session, () => image.credits > 0, CREDIT_TIMEOUT_MS);
  // The reference proceeds after a missing ACK, including the command ACK.
  if (image.credits > 0) image.credits--;
}

export class Sketcher extends EventTarget {
  #session = null;

  get connected() {
    return Boolean(this.#session?.writer && this.#session.device.gatt.connected);
  }

  async connect() {
    if (this.#session) return this.#session.opening;
    if (!isSupported()) throw new Error("Web Bluetooth is unavailable.");
    const session = { queue: Promise.resolve(), closed: false };
    this.#session = session;
    session.opening = this.#open(session);
    return session.opening;
  }

  async #open(session) {
    try {
      const device = await navigator.bluetooth.requestDevice({
        filters: [{ name: DEVICE_NAME }, { namePrefix: "smART_s" }],
        optionalServices: SERVICE_UUIDS,
      });
      requireOpen(session);
      session.device = device;
      session.onDisconnect = () => this.#close(session);
      device.addEventListener("gattserverdisconnected", session.onDisconnect);
      const server = await device.gatt.connect();
      // A cancelled connection attempt can still finish. Release its link
      // unless a newer session has already selected the same device.
      if (session.closed && this.#session?.device !== device) server.disconnect();
      requireOpen(session);
      const { writer, notifier } = await findChannels(server);
      requireOpen(session);
      session.notifier = notifier;
      session.onNotify = event => this.#receive(session, event.target.value);
      notifier.addEventListener("characteristicvaluechanged", session.onNotify);
      await notifier.startNotifications();
      requireOpen(session);
      session.writer = writer;
    } catch (error) {
      this.#close(session);
      throw error;
    }
  }

  disconnect() {
    if (this.#session) this.#close(this.#session);
  }

  #close(session) {
    if (session.closed) return;
    session.closed = true;
    this.#session = null;
    session.notifier?.removeEventListener("characteristicvaluechanged", session.onNotify);
    session.device?.removeEventListener("gattserverdisconnected", session.onDisconnect);
    session.wake?.();
    session.device?.gatt?.disconnect();
    if (session.writer) this.dispatchEvent(new Event("disconnect"));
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

  async sendImage(imageData, { onProgress } = {}) {
    if (imageData?.width !== WIDTH || imageData?.height !== HEIGHT) {
      throw new RangeError("Expected a 160×128 ImageData.");
    }
    const lines = rgbaToRgb565Lines(imageData.data);
    return this.#enqueue(async session => {
      const image = { credits: 0, done: false };
      session.transfer = image;
      try {
        await write(session, buildCommand(CMD.SEND_IMAGE, [0, 0, 0x50, 0, 1, 0]), true);
        await takeCredit(session);
        for (const [index, line] of lines.entries()) {
          for (let offset = 0; offset < line.length; offset += CHUNK_SIZE) {
            await write(session, line.subarray(offset, offset + CHUNK_SIZE));
          }
          await takeCredit(session);
          onProgress?.(index + 1, HEIGHT);
        }
        await waitForReply(session, () => image.done, DONE_TIMEOUT_MS);
      } catch (error) {
        // A partial frame leaves the projector expecting more pixel bytes.
        this.#close(session);
        throw error;
      } finally {
        session.transfer = null;
      }
    });
  }

  #command(id, params) {
    const bytes = buildCommand(id, params);
    return this.#enqueue(session => write(session, bytes, true));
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
