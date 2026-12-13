// Test stub for src/ble.js (served by Playwright route interception).
// Talks to navigator.bluetooth so the e2e mock decides what "hardware" does.
export const TRANSFER_MODES = [
  { id: "line", label: "Whole line, confirmed (recommended)", chunkSize: 320, withResponse: true },
  { id: "safe", label: "20-byte packets, confirmed", chunkSize: 20, withResponse: true },
  { id: "80-resp", label: "80-byte packets, confirmed", chunkSize: 80, withResponse: true },
  { id: "80-fast", label: "80-byte packets, fast", chunkSize: 80, withResponse: false },
  { id: "20-fast", label: "20-byte packets, fast", chunkSize: 20, withResponse: false },
];

export function isSupported() {
  return Boolean(navigator.bluetooth);
}

export class Sketcher extends EventTarget {
  #device = null;
  #char = null;

  get connected() {
    return Boolean(this.#device && this.#device.gatt.connected);
  }

  async connect() {
    this.#device = await navigator.bluetooth.requestDevice({ filters: [{ name: "smART_sketcher2.0" }] });
    this.#device.addEventListener("gattserverdisconnected", () => this.dispatchEvent(new Event("disconnect")));
    const server = await this.#device.gatt.connect();
    const service = await server.getPrimaryService(0xffe0);
    this.#char = await service.getCharacteristic("0000ffe3-0000-1000-8000-00805f9b34fb");
    this.#char.addEventListener("characteristicvaluechanged", (e) => {
      const text = new TextDecoder().decode(e.target.value);
      this.dispatchEvent(new CustomEvent("notify", { detail: { text } }));
      if (text === "next" || text === "prev") this.dispatchEvent(new CustomEvent("button", { detail: { action: text } }));
    });
    await this.#char.startNotifications();
    this.#log(`Connected to ${this.#device.name}`);
  }

  #log(text) {
    this.dispatchEvent(new CustomEvent("log", { detail: { text } }));
  }

  disconnect() {
    // Like the real module: closing rejects an image that is being sent.
    this.#device?.gatt.disconnect();
  }

  async sendImage(imageData, { onProgress, mode = "line" } = {}) {
    if (!(imageData instanceof ImageData)) throw new Error("not ImageData");
    if (imageData.width !== 160 || imageData.height !== 128) throw new Error("bad size");
    if (!TRANSFER_MODES.some((m) => m.id === mode)) throw new RangeError(`Unknown transfer mode "${mode}".`);
    globalThis.__lastSentImage = new ImageData(new Uint8ClampedArray(imageData.data), 160, 128);
    globalThis.__lastSendMode = mode;
    const started = Date.now();
    // Tests can make the fake projector skip the OK for some lines.
    const silent = globalThis.__silentLines || [];
    this.#log(`Sending picture in mode "${mode}"`);
    let timeouts = 0;
    for (let line = 0; line < 128; line++) {
      if (!this.connected) throw new Error("Projector disconnected.");
      try {
        await this.#char.writeValueWithoutResponse(new Uint8Array(320));
      } catch (error) {
        this.#log(`Write failed: ${error.message}`);
        throw error;
      }
      if (silent.includes(line + 1)) {
        timeouts++;
        this.#log(`No OK after line ${line + 1}`);
      }
      onProgress?.(line + 1, 128);
    }
    const ms = Date.now() - started;
    this.#log(`Transfer finished in mode "${mode}" in ${ms} ms`);
    return { mode, lines: 128, timeouts, ms };
  }

  async setBrightness(n) {
    await this.#char.writeValueWithoutResponse(new Uint8Array([0x0f, n]));
  }
  async nextStep() {}
  async prevStep() {}
  async exercise() {}
  async getVersion() { return "stub"; }
}
