// End-to-end checks for the "Make a picture" tab. /api/* is stubbed with
// page.route, the projector by the same stubs and fake Bluetooth as app.spec.mjs.
import { test, expect } from "@playwright/test";
import { mkdirSync, readFileSync } from "node:fs";

const stub = (name) => readFileSync(new URL(`./stubs/${name}`, import.meta.url), "utf8");
const SHOTS = process.env.IMAGINE_SHOTS || "";

async function routeStubs(page) {
  for (const mod of ["ble.js", "library.js", "protocol.js"]) {
    await page.route(`**/src/${mod}`, (route) => route.fulfill({ contentType: "text/javascript", body: stub(mod) }));
  }
  await page.route("**/drawings/manifest.json", (route) =>
    route.fulfill({ contentType: "application/json", body: stub("manifest.json") }),
  );
}

// Fake projector (same shape as app.spec.mjs) and a speech synthesizer that records what is said.
function fakes({ speech = true, recorder = false, micDenied = false } = {}) {
  // Real Chromium recording with a fake microphone (see playwright.config.mjs), or none at all.
  window.__gum = 0;
  window.__streams = [];
  if (!recorder) {
    delete window.MediaRecorder;
  } else if (navigator.mediaDevices) {
    const real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = async (c) => {
      window.__gum++;
      if (micDenied) throw new DOMException("Permission denied", "NotAllowedError");
      const stream = await real(c);
      window.__streams.push(stream);
      return stream;
    };
  }
  const bt = { writes: 0, requests: 0 };
  window.__bt = bt;
  const char = new EventTarget();
  char.writeValueWithoutResponse = async () => {
    bt.writes++;
    await new Promise((r) => setTimeout(r, window.__slow ? 20 : 1));
  };
  char.startNotifications = async () => char;
  const device = new EventTarget();
  device.name = "smART_sketcher2.0";
  device.id = "dev-1";
  const server = { getPrimaryService: async () => ({ getCharacteristic: async () => char }) };
  device.gatt = {
    connected: false,
    async connect() {
      this.connected = true;
      return server;
    },
    disconnect() {
      this.connected = false;
      device.dispatchEvent(new Event("gattserverdisconnected"));
    },
  };
  Object.defineProperty(navigator, "bluetooth", {
    configurable: true,
    value: { requestDevice: async () => (bt.requests++, device), getAvailability: async () => true },
  });
  window.__spoken = [];
  Object.defineProperty(window, "speechSynthesis", {
    configurable: true,
    value: { speak: (u) => window.__spoken.push(u.text), cancel() {} },
  });
  // A fake recogniser: start() "hears" window.__heard, first as an interim result.
  if (speech) {
    window.SpeechRecognition = window.webkitSpeechRecognition = class {
      start() {
        const words = window.__heard || "a big dragon";
        const results = (text, isFinal) => {
          const r = [{ transcript: text }];
          r.isFinal = isFinal;
          return { results: [r] };
        };
        setTimeout(() => this.onresult?.(results(words.split(" ").slice(0, 2).join(" "), false)), 50);
        setTimeout(() => this.onresult?.(results(words, true)), 300);
        setTimeout(() => this.onend?.(), 350);
      }
      stop() {
        this.onend?.();
      }
      abort() {
        this.onend?.();
      }
    };
  } else {
    delete window.webkitSpeechRecognition;
    delete window.SpeechRecognition;
  }
}

/** A 640x512 black-and-white "coloring page" as a PNG data URL. */
const drawing = (page) =>
  page.evaluate(() => {
    const c = document.createElement("canvas");
    c.width = 640;
    c.height = 512;
    const ctx = c.getContext("2d");
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, 640, 512);
    ctx.strokeStyle = "#000";
    ctx.lineWidth = 10;
    ctx.beginPath();
    ctx.arc(250, 260, 150, 0, Math.PI * 2);
    ctx.moveTo(430, 120);
    ctx.lineTo(580, 400);
    ctx.lineTo(430, 400);
    ctx.closePath();
    ctx.stroke();
    return c.toDataURL("image/png");
  });

/**
 * Stub the picture maker. `replies` is a list of [status, body] used in turn
 * (the last one repeats); a body of "DRAWING" becomes a success with a drawing.
 * Returns the requests seen and a gate: while gate.hold is set, answers wait for gate.release().
 */
async function api(
  page,
  {
    health = [200, { ok: true, model: "test", pinRequired: true }],
    replies = [[200, "DRAWING"]],
    listen = [[200, { ok: true, text: "a dinosaur eating ice cream", ms: 900 }]],
  } = {},
) {
  const seen = [];
  const heard = [];
  const makeGate = () => {
    const g = { hold: false, waiting: [] };
    g.release = () => {
      g.hold = false;
      g.waiting.splice(0).forEach((f) => f());
    };
    return g;
  };
  const gate = makeGate();
  const listenGate = makeGate();
  await page.route("**/api/listen", async (route) => {
    const req = route.request();
    heard.push({ pin: req.headers()["x-sketcher-pin"] ?? null, type: req.headers()["content-type"], bytes: req.postDataBuffer()?.length || 0 });
    const [status, body] = listen[Math.min(heard.length - 1, listen.length - 1)];
    if (listenGate.hold) await new Promise((r) => listenGate.waiting.push(r));
    await route.fulfill({ status, contentType: "application/json", body: JSON.stringify(body) });
  });
  let image = null;
  await page.route("**/api/health", (route) =>
    health[0] === 0 ? route.abort() : route.fulfill({ status: health[0], contentType: "application/json", body: JSON.stringify(health[1]) }),
  );
  await page.route("**/api/imagine", async (route) => {
    const req = route.request();
    seen.push({ pin: req.headers()["x-sketcher-pin"] ?? null, body: req.postDataJSON() });
    const [status, body] = replies[Math.min(seen.length - 1, replies.length - 1)];
    if (gate.hold) await new Promise((r) => gate.waiting.push(r));
    image ??= await drawing(page);
    const out = body === "DRAWING" ? { ok: true, image, title: "a happy dinosaur", ms: 4200 } : body;
    await route.fulfill({ status, contentType: "application/json", body: JSON.stringify(out) });
  });
  return { seen, heard, gate, listenGate, setHealth: (h) => (health = h) };
}

async function open(page, { pin = null, speech = true, touch = false, recorder = false, micDenied = false } = {}) {
  await routeStubs(page);
  await page.addInitScript(fakes, { speech, recorder, micDenied });
  // A touch screen (like an iPad): an on-screen keyboard with its own dictation key.
  if (touch) await page.addInitScript(() => Object.defineProperty(Navigator.prototype, "maxTouchPoints", { get: () => 5 }));
  if (pin) await page.addInitScript((p) => localStorage.setItem("sketcher.pin", p), pin);
  await page.goto("/index.html");
  await expect(page.locator("#gallery .tile")).toHaveCount(22);
  await page.getByRole("tab", { name: /Make a picture/ }).click();
}

async function typePin(page, digits) {
  const dialog = page.locator("#pin-dialog");
  await expect(dialog).toBeVisible();
  for (const d of digits) await dialog.locator(`button[data-digit="${d}"]`).click();
  await dialog.getByRole("button", { name: "OK" }).click();
  await expect(dialog).toBeHidden();
}

const previewStats = (page) =>
  page.evaluate(() => {
    const d = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    let dark = 0, other = 0;
    for (let i = 0; i < d.length; i += 4) {
      if (d[i] === 0 && d[i + 1] === 0 && d[i + 2] === 0) dark++;
      else if (!(d[i] === 255 && d[i + 1] === 255 && d[i + 2] === 255)) other++;
    }
    return { dark, other };
  });

const previewSig = (page) =>
  page.evaluate(() => {
    const d = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    let h = 2166136261;
    for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 16777619);
    return h >>> 0;
  });

const spoken = (page) => page.evaluate(() => window.__spoken);

async function shot(page, name) {
  if (!SHOTS) return;
  mkdirSync(SHOTS, { recursive: true });
  const vp = page.viewportSize();
  await page.screenshot({ path: `${SHOTS}/${name}-${vp.width}x${vp.height}.png` });
}

test("the Make a picture tab is first, open on load and big", async ({ page }) => {
  await routeStubs(page);
  await page.addInitScript(fakes, {});
  await api(page);
  await page.goto("/index.html");
  const tabs = page.getByRole("tab");
  await expect(tabs.first()).toHaveText("✨ Make a picture");
  await expect(tabs.first()).toHaveAttribute("aria-selected", "true");
  await expect(page.locator("#im-ask")).toBeVisible();
  expect((await tabs.first().boundingBox()).height).toBeGreaterThanOrEqual(64);
});

test("first use asks for the PIN, then draws, saves, and Show it connects and sends", async ({ page }) => {
  const { seen, gate } = await api(page);
  await open(page);
  await page.locator("#im-text").fill("a happy dinosaur");
  gate.hold = true;
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await typePin(page, "1234");
  await expect(page.locator("#im-wait")).toBeVisible();
  await expect(page.locator("#im-wait")).toContainText("Drawing your picture…");
  await expect(page.locator("#im-ask")).toBeHidden();
  gate.release();

  await expect(page.locator("#im-result")).toBeVisible();
  await expect(page.locator("#im-title")).toHaveText("a happy dinosaur");
  await expect(page.locator("#im-img")).toHaveJSProperty("naturalWidth", 640);
  expect(seen).toEqual([{ pin: "1234", body: { text: "a happy dinosaur" } }]);
  expect(await page.evaluate(() => localStorage.getItem("sketcher.pin"))).toBe("1234");
  await expect.poll(() => spoken(page)).toContain("Ta-da! a happy dinosaur!");

  // The projector preview is the same line drawing conversion as My picture: pure black and white.
  await expect(page.locator("#preview-caption")).toHaveText("a happy dinosaur");
  const stats = await previewStats(page);
  expect(stats.other).toBe(0);
  expect(stats.dark).toBeGreaterThan(200);
  const sig = await previewSig(page);

  // Saved automatically, with its title.
  await page.getByRole("tab", { name: /My picture/ }).click();
  await expect(page.locator("#saved-grid .saved-tile")).toHaveCount(1);
  await expect(page.locator("#saved-grid .saved-tile")).toHaveText("a happy dinosaur");
  // Opening the saved copy gives exactly the same picture.
  await page.locator("#saved-grid .saved-tile").click();
  await expect.poll(() => previewSig(page)).toBe(sig);

  // Show it! while not connected: connects (the chooser) and sends.
  await page.getByRole("tab", { name: /Make a picture/ }).click();
  await page.getByRole("button", { name: "📽️ Show it!" }).click();
  await expect(page.locator("#im-show-status")).toHaveText("Look! It's on the projector! 🎉");
  await expect(page.locator("#conn-state")).toHaveText("Connected");
  expect(await page.evaluate(() => [window.__bt.requests, window.__bt.writes])).toEqual([1, 128]);
  const same = await page.evaluate(() => {
    const a = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    return window.__lastSentImage.data.every((v, i) => v === a[i]);
  });
  expect(same).toBe(true);

  await page.getByRole("button", { name: "🔁 Make another" }).click();
  await expect(page.locator("#im-ask")).toBeVisible();
  await expect(page.locator("#im-text")).toHaveValue("");
});

test("emoji ideas combine, and a second tap takes one away", async ({ page }) => {
  const { seen } = await api(page);
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "a rocket" }).click();
  await expect(page.locator("#im-text")).toHaveValue("a dog and a rocket");
  await expect(page.getByRole("button", { name: "a dog" })).toHaveAttribute("aria-pressed", "true");
  await page.getByRole("button", { name: "a cat" }).click();
  await page.getByRole("button", { name: "a dog" }).click();
  await expect(page.locator("#im-text")).toHaveValue("a rocket and a cat");
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen[0]).toEqual({ pin: "1234", body: { text: "a rocket and a cat" } });
  await expect(page.locator("#pin-dialog")).toBeHidden();
});

test("Tell me! fills in what was heard", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-mic")).toHaveText("👂 I'm listening…");
  await expect(page.locator("#im-text")).toHaveValue("a big dragon");
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
});

test("iPad without speech recognition: 🎤 focuses the idea box and points at the keyboard's microphone", async ({ page }) => {
  const { seen } = await api(page);
  await open(page, { pin: "1234", speech: false, touch: true });
  await expect(page.locator("#im-mic")).toBeVisible();
  await expect(page.locator("#im-text")).toHaveAttribute("enterkeyhint", "go");
  await expect(page.locator("#im-text")).toHaveAttribute("autocapitalize", "sentences");
  await expect(page.locator("#im-text")).toHaveAttribute("autocorrect", "on");
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-text")).toBeFocused();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
  await expect(page.locator("#im-dictate-hint")).toContainText("Tap the 🎤 on the keyboard and say your idea!");
  expect(await spoken(page)).toContain("Tap the microphone on the keyboard and say your idea!");

  // Keyboard dictation types into the box (input events): the emoji choice clears, Make it! is ready.
  await page.locator("#im-text").fill("A dragon eating pizza");
  await expect(page.getByRole("button", { name: "a dog" })).toHaveAttribute("aria-pressed", "false");
  await expect(page.locator("#im-dictate-hint")).toBeHidden();
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeEnabled();
  // Go / Enter on the keyboard makes it.
  await page.locator("#im-text").press("Enter");
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen[0].body).toEqual({ text: "A dragon eating pizza" });
});

// ---------- recording, sent to /api/listen ----------

const tracksEnded = (page) =>
  page.evaluate(() => window.__streams.length > 0 && window.__streams.every((s) => s.getTracks().every((t) => t.readyState === "ended")));

async function record(page, ms = 700) {
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-mic")).toHaveText("👂 I'm listening…");
  await expect(page.locator("#im-mic")).toHaveClass(/is-listening/);
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
  await page.waitForTimeout(ms);
  await page.getByRole("button", { name: "✅ Done" }).click();
}

test("Tell me! records, the server writes it down, and nothing is drawn until Make it!", async ({ page }) => {
  const { seen, heard } = await api(page);
  await open(page, { pin: "1234", recorder: true });
  await page.getByRole("button", { name: "a dog" }).click();
  await record(page);
  await expect(page.locator("#im-text")).toHaveValue("a dinosaur eating ice cream");
  expect(heard).toHaveLength(1);
  expect(heard[0].pin).toBe("1234");
  expect(heard[0].type).toBe("audio/webm");
  expect(heard[0].bytes).toBeGreaterThan(0);
  await expect(page.locator("#im-heard")).toContainText("You said: a dinosaur eating ice cream");
  await expect(page.getByRole("button", { name: "a dog" })).toHaveAttribute("aria-pressed", "false");
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeHidden();
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  expect(await spoken(page)).toContain("You said: a dinosaur eating ice cream");
  expect(await tracksEnded(page)).toBe(true);
  // Speech never makes a picture by itself.
  await page.waitForTimeout(300);
  expect(seen).toHaveLength(0);
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeEnabled();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen[0].body).toEqual({ text: "a dinosaur eating ice cream" });
});

test("Tell me! with nothing heard (422) says so", async ({ page }) => {
  await api(page, { listen: [[422, { ok: false, reason: "empty", message: "I didn't hear anything. Try again!" }]] });
  await open(page, { pin: "1234", recorder: true });
  await record(page);
  await expect(page.locator("#im-oops-text")).toHaveText("I didn't hear anything. Try again!");
  await expect(page.locator("#im-text")).toHaveValue("");
  expect(await tracksEnded(page)).toBe(true);
});

test("Tell me! when busy (429) shows the server's message", async ({ page }) => {
  await api(page, { listen: [[429, { ok: false, reason: "busy", message: "I'm busy listening! Try again in a minute." }]] });
  await open(page, { pin: "1234", recorder: true });
  await record(page);
  await expect(page.locator("#im-oops-text")).toHaveText("I'm busy listening! Try again in a minute.");
});

test("Tell me! with a wrong PIN (401) asks for it and sends the same recording again", async ({ page }) => {
  const { heard } = await api(page, {
    listen: [[401, { ok: false, reason: "pin", message: "That PIN isn't right." }], [200, { ok: true, text: "a rocket to the moon" }]],
  });
  await open(page, { pin: "1111", recorder: true });
  await record(page);
  await expect(page.locator("#pin-wrong")).toBeVisible();
  await typePin(page, "2468");
  await expect(page.locator("#im-text")).toHaveValue("a rocket to the moon");
  expect(heard.map((h) => h.pin)).toEqual(["1111", "2468"]);
  expect(heard[1].bytes).toBe(heard[0].bytes);
});

test("Tell me! on first use asks for the PIN before sending the recording", async ({ page }) => {
  const { heard } = await api(page);
  await open(page, { recorder: true });
  await record(page);
  await typePin(page, "1357");
  await expect(page.locator("#im-text")).toHaveValue("a dinosaur eating ice cream");
  expect(heard[0].pin).toBe("1357");
});

test("microphone denied: falls back to keyboard dictation and doesn't ask again this visit", async ({ page }) => {
  const { heard } = await api(page);
  await open(page, { pin: "1234", recorder: true, micDenied: true, speech: false, touch: true });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  // The refusal arrives after an await, where iOS can't open the keyboard: ask for another tap.
  await expect(page.locator("#im-oops-text")).toHaveText("Tap 🎤 again to use the keyboard!");
  await expect(page.locator("#im-dictate-hint")).toBeHidden();
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-text")).toBeFocused();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
  await expect(page.locator("#im-oops")).toBeHidden();
  await page.getByRole("button", { name: "a cat" }).click();
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
  expect(await page.evaluate(() => window.__gum)).toBe(1);
  expect(heard).toHaveLength(0);
});

test("microphone denied with browser speech recognition: uses recognition instead", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234", recorder: true, micDenied: true });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-oops-text")).toHaveText("Tap 🎤 again and tell me!");
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-text")).toHaveValue("a big dragon");
});

test("a second tap while the recording is stopping does not start another one", async ({ page }) => {
  const { heard } = await api(page);
  await open(page, { pin: "1234", recorder: true });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
  await page.waitForTimeout(500);
  // Two taps in the same instant: stop, then a tap before onstop has delivered the recording.
  await page.evaluate(() => {
    const mic = document.getElementById("im-mic");
    mic.click();
    mic.click();
  });
  await expect(page.locator("#im-text")).toHaveValue("a dinosaur eating ice cream");
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await page.waitForTimeout(300);
  expect(await page.evaluate(() => window.__gum)).toBe(1);
  expect(heard).toHaveLength(1);
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeHidden();
});

test("a recording that stops by itself (microphone taken away) is still sent, and 🎤 resets", async ({ page }) => {
  const { heard } = await api(page);
  await open(page, { pin: "1234", recorder: true });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
  await page.waitForTimeout(500);
  // Like a phone call or Siri taking the microphone: the track ends and the recorder stops.
  await page.evaluate(() => window.__streams.forEach((s) => s.getTracks().forEach((t) => t.stop())));
  await expect(page.locator("#im-text")).toHaveValue("a dinosaur eating ice cream");
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeHidden();
  expect(heard).toHaveLength(1);
  // And 🎤 works again.
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
});

for (const [what, act, expected] of [
  ["tapping an idea", (page) => page.getByRole("button", { name: "a cat" }).click(), "a cat"],
  ["typing", (page) => page.locator("#im-text").pressSequentially("a red car"), "a red car"],
]) {
  test(`${what} while the words are on their way keeps the new idea (late transcript dropped)`, async ({ page }) => {
    const { heard, listenGate: gate } = await api(page);
    await open(page, { pin: "1234", recorder: true });
    gate.hold = true;
    await record(page);
    await expect(page.locator("#im-mic")).toHaveText("🤔 Listening… thinking…");
    await expect.poll(() => heard.length).toBe(1);
    await act(page);
    await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
    gate.release();
    await page.waitForTimeout(500);
    await expect(page.locator("#im-text")).toHaveValue(expected);
    await expect(page.locator("#im-heard")).toBeHidden();
    expect(await spoken(page)).not.toContain("You said: a dinosaur eating ice cream");
  });
}

test("Make it! while the words are on their way uses what is in the box", async ({ page }) => {
  const { seen, listenGate: gate } = await api(page, { listen: [[200, { ok: true, text: "a dinosaur eating ice cream" }]] });
  await open(page, { pin: "1234", recorder: true });
  await page.getByRole("button", { name: "a rocket" }).click();
  gate.hold = true;
  await record(page);
  await expect(page.locator("#im-mic")).toHaveText("🤔 Listening… thinking…");
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  gate.release();
  expect(seen[0].body).toEqual({ text: "a rocket" });
  await page.getByRole("button", { name: "🔁 Make another" }).click();
  await page.waitForTimeout(300);
  await expect(page.locator("#im-text")).toHaveValue("");
  await expect(page.locator("#im-heard")).toBeHidden();
});

test("leaving the tab while recording cancels it and stops the microphone", async ({ page }) => {
  const { heard } = await api(page);
  await open(page, { pin: "1234", recorder: true });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
  await page.waitForTimeout(400);
  await page.getByRole("tab", { name: /Pictures/ }).click();
  await expect.poll(() => tracksEnded(page)).toBe(true);
  await page.waitForTimeout(300);
  expect(heard).toHaveLength(0);
});

test("desktop without speech recognition: 🎤 just focuses the idea box", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234", speech: false });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-text")).toBeFocused();
  await expect(page.locator("#im-dictate-hint")).toBeHidden();
});

test("a wrong PIN (401) asks again and retries with the new one", async ({ page }) => {
  const { seen } = await api(page, {
    replies: [[401, { ok: false, reason: "pin", message: "That PIN isn't right." }], [200, "DRAWING"]],
  });
  await open(page, { pin: "1111" });
  await page.getByRole("button", { name: "a cat" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#pin-wrong")).toBeVisible();
  await typePin(page, "2468");
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen.map((s) => s.pin)).toEqual(["1111", "2468"]);
  expect(await page.evaluate(() => localStorage.getItem("sketcher.pin"))).toBe("2468");
});

test("cancelling the PIN shows a friendly note and sends nothing", async ({ page }) => {
  const { seen } = await api(page);
  await open(page);
  await page.getByRole("button", { name: "a cat" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await page.locator("#pin-dialog").getByRole("button", { name: "Cancel" }).click();
  await expect(page.locator("#pin-dialog")).toBeHidden();
  await expect(page.locator("#im-ask")).toBeVisible();
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeEnabled();
  expect(seen).toHaveLength(0);
});

for (const [name, status, body] of [
  ["unsafe (422)", 422, { ok: false, reason: "unsafe", message: "Let's draw something else! How about a puppy?" }],
  ["busy (429)", 429, { ok: false, reason: "busy", message: "I'm busy drawing! Try again in a minute." }],
]) {
  test(`${name}: the server's message is shown big and read aloud`, async ({ page }) => {
    await api(page, { replies: [[status, body]] });
    await open(page, { pin: "1234" });
    await page.locator("#im-text").fill("something");
    await page.getByRole("button", { name: "Make it! ✨" }).click();
    await expect(page.locator("#im-oops")).toBeVisible();
    await expect(page.locator("#im-oops-text")).toHaveText(body.message);
    await expect(page.locator("#im-ask")).toBeVisible();
    await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeEnabled();
    expect(await spoken(page)).toContain(body.message);
    // Picking a new idea clears it.
    await page.getByRole("button", { name: "a dog" }).click();
    await expect(page.locator("#im-oops")).toBeHidden();
  });
}

test("Make it with nothing chosen asks for an idea instead of calling the server", async ({ page }) => {
  const { seen } = await api(page);
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-oops-text")).toContainText("Tell me what to draw!");
  expect(seen).toHaveLength(0);
});

test("health down: the picture maker is asleep, everything else works, Try again wakes it", async ({ page }) => {
  const stubs = await api(page, { health: [404, { error: "nope" }] });
  await open(page);
  await expect(page.locator("#im-asleep")).toBeVisible();
  await expect(page.locator("#im-asleep")).toContainText("The picture maker is asleep.");
  await expect(page.locator("#im-ask")).toBeHidden();
  await page.getByRole("tab", { name: /Pictures/ }).click();
  await page.locator('.tile[data-id="cat"]').click();
  await expect(page.locator("#preview-caption")).toHaveText("Cat");

  await page.getByRole("tab", { name: /Make a picture/ }).click();
  stubs.setHealth([200, { ok: true, pinRequired: true }]);
  await page.getByRole("button", { name: "🔄 Try again" }).click();
  await expect(page.locator("#im-ask")).toBeVisible();
  await expect(page.locator("#im-asleep")).toBeHidden();
});

test("no ComfyUI on the server: the tab says it isn't set up, with no Try again", async ({ page }) => {
  await api(page, { health: [200, { ok: true, model: null, pinRequired: true, pictures: false }] });
  await open(page);
  await expect(page.locator("#im-asleep")).toBeVisible();
  await expect(page.locator("#im-asleep")).toContainText("isn't set up here");
  await expect(page.locator("#im-asleep")).toContainText("COMFYUI_URL");
  await expect(page.locator("#im-wake")).toBeHidden();
  await expect(page.locator("#im-ask")).toBeHidden();
});

test("unreachable API (network error) is asleep too", async ({ page }) => {
  await api(page, { health: [0] });
  await open(page);
  await expect(page.locator("#im-asleep")).toBeVisible();
});

test("a recogniser whose start() throws falls back to keyboard dictation", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234", touch: true });
  await page.evaluate(() => {
    window.SpeechRecognition.prototype.start = () => {
      throw new Error("not allowed");
    };
  });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-mic")).toBeVisible();
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await expect(page.locator("#im-text")).toBeFocused();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
  // From now on 🎤 goes straight to the keyboard.
  await page.getByRole("button", { name: "a cat" }).click();
  await expect(page.locator("#im-dictate-hint")).toBeHidden();
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
});

test("a tablet browser that refuses the microphone falls back to keyboard dictation", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234", touch: true });
  await page.evaluate(() => {
    window.SpeechRecognition.prototype.start = function () {
      setTimeout(() => this.onerror?.({ error: "service-not-allowed" }), 20);
    };
  });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-oops-text")).toHaveText("Tap 🎤 again to use the keyboard!");
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-text")).toBeFocused();
  await expect(page.locator("#im-dictate-hint")).toBeVisible();
  await expect(page.locator("#im-oops")).toBeHidden();
});

test("kid controls are at least 64px tall", async ({ page }) => {
  await page.setViewportSize({ width: 1180, height: 820 });
  await api(page);
  await open(page);
  const small = await page.evaluate(() =>
    [...document.querySelectorAll("#panel-imagine button, #im-text, .tabs .tab")]
      .filter((b) => b.offsetParent && b.getBoundingClientRect().height < 64)
      .map((b) => b.id || b.textContent),
  );
  expect(small).toEqual([]);
});

test("Make it waits for the health check: no request and no PIN skip while it is slow", async ({ page }) => {
  let releaseHealth;
  const healthGate = new Promise((r) => (releaseHealth = r));
  const { seen } = await api(page);
  await page.route("**/api/health", async (route) => {
    await healthGate;
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ ok: true, pinRequired: true }) });
  });
  await open(page);
  await page.getByRole("button", { name: "a cat" }).click();
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeDisabled();
  await page.locator("#im-text").press("Enter");
  await expect(page.locator("#pin-dialog")).toBeHidden();
  expect(seen).toHaveLength(0);
  releaseHealth();
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeEnabled();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#pin-dialog")).toBeVisible();
});

test("with localStorage blocked the typed PIN is still sent", async ({ page }) => {
  const { seen } = await api(page);
  await page.addInitScript(() => {
    const deny = () => {
      throw new DOMException("blocked", "SecurityError");
    };
    Storage.prototype.setItem = deny;
  });
  await open(page);
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await typePin(page, "4321");
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen[0].pin).toBe("4321");
});

test("PIN pad: Enter after typed digits submits without adding a digit", async ({ page }) => {
  const { seen } = await api(page);
  await open(page);
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#pin-dialog")).toBeVisible();
  await page.keyboard.type("5678");
  await page.keyboard.press("Enter");
  await expect(page.locator("#im-result")).toBeVisible();
  expect(seen[0].pin).toBe("5678");
  // Clicking pad buttons, then Enter: still no extra digit.
  await page.locator("#troubleshoot summary").click();
  await page.getByRole("button", { name: /Change picture maker PIN/ }).click();
  for (const d of "24") await page.locator(`#pin-dialog button[data-digit="${d}"]`).click();
  await page.keyboard.press("Enter");
  await expect(page.locator("#pin-dialog")).toBeHidden();
  await expect.poll(() => page.evaluate(() => localStorage.getItem("sketcher.pin"))).toBe("24");
});

test("tapping an idea while listening stops the microphone and keeps the idea", async ({ page }) => {
  await api(page);
  await page.addInitScript(() => (window.__heard = "a purple elephant"));
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await page.getByRole("button", { name: "a robot" }).click();
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await page.waitForTimeout(500); // the cancelled session's late results must be ignored
  await expect(page.locator("#im-text")).toHaveValue("a robot");
});

test("leaving the tab stops the microphone", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await page.getByRole("tab", { name: /Pictures/ }).click();
  await page.getByRole("tab", { name: /Make a picture/ }).click();
  await expect(page.locator("#im-mic")).toHaveText("🎤 Tell me!");
  await page.waitForTimeout(500);
  await expect(page.locator("#im-text")).toHaveValue("");
});

test("Show it while sending: Make another is blocked, and a busy projector is not reported as success", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  // A slow projector: each line takes 20 ms.
  await page.evaluate(() => (window.__slow = true));
  await page.getByRole("button", { name: "📽️ Show it!" }).click();
  await expect(page.locator("#conn-state")).toHaveText("Connected");
  await expect(page.getByRole("button", { name: "🔁 Make another" })).toBeDisabled();
  await expect(page.locator("#im-show-status")).toHaveText("Look! It's on the projector! 🎉");
  await expect(page.getByRole("button", { name: "🔁 Make another" })).toBeEnabled();
  // The grown-up's Send button starts a transfer; Show it! meanwhile says the projector is busy.
  await page.locator("#send-btn").click();
  await expect(page.locator("#send-btn")).toHaveText("Sending…");
  await page.getByRole("button", { name: "📽️ Show it!" }).click();
  await expect(page.locator("#im-show-status")).toHaveText("The projector is busy. Try again in a moment!");
});

test("a drawing that can't be saved still shows, with a note for grown-ups", async ({ page }) => {
  await api(page);
  await page.addInitScript(() => {
    indexedDB.open = () => {
      throw new DOMException("blocked", "SecurityError");
    };
  });
  await open(page, { pin: "1234" });
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  await expect(page.locator("#im-save-note")).toBeVisible();
  await expect(page.locator("#im-save-note")).toContainText("Grown-ups");
  await expect(page.getByRole("button", { name: "📽️ Show it!" })).toBeEnabled();
});

test("no horizontal overflow in the kid tab at 375, 860, 1180 and 1280 wide", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234" });
  const overflow = () =>
    page.evaluate(() => {
      const bad = [];
      if (document.documentElement.scrollWidth > innerWidth) bad.push(`page ${document.documentElement.scrollWidth}>${innerWidth}`);
      for (const n of document.querySelectorAll("#panel-imagine *")) {
        if (!n.offsetParent) continue;
        if (n.scrollWidth > n.clientWidth + 1 && getComputedStyle(n).overflowX !== "auto") bad.push(n.id || n.className || n.tagName);
        const r = n.getBoundingClientRect();
        const p = document.getElementById("panel-imagine").getBoundingClientRect();
        if (r.right > p.right + 1 || r.left < p.left - 1) bad.push(`outside: ${n.id || n.className || n.tagName}`);
      }
      return bad;
    });
  // With the keyboard dictation hint showing (the biggest ask view).
  await page.evaluate(() => (document.getElementById("im-dictate-hint").hidden = false));
  for (const width of [375, 860, 1180, 1280]) {
    await page.setViewportSize({ width, height: 900 });
    expect(await overflow(), `ask ${width}`).toEqual([]);
  }
  await page.getByRole("button", { name: "a dog" }).click();
  await page.getByRole("button", { name: "Make it! ✨" }).click();
  await expect(page.locator("#im-result")).toBeVisible();
  for (const width of [375, 860, 1180, 1280]) {
    await page.setViewportSize({ width, height: 900 });
    expect(await overflow(), `result ${width}`).toEqual([]);
  }
});

test("Change PIN in Troubleshooting stores a new PIN", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1111" });
  await page.locator("#troubleshoot summary").click();
  await page.getByRole("button", { name: /Change picture maker PIN/ }).click();
  await expect(page.locator("#pin-note")).toContainText("new PIN");
  await typePin(page, "9876");
  await expect.poll(() => page.evaluate(() => localStorage.getItem("sketcher.pin"))).toBe("9876");
});

for (const viewport of [
  { width: 1280, height: 800 },
  { width: 820, height: 1180 },
  { width: 1180, height: 820 },
]) {
  test(`screenshots ${viewport.width}x${viewport.height}`, async ({ page }) => {
    test.skip(!SHOTS, "set IMAGINE_SHOTS to a folder to take screenshots");
    await page.setViewportSize(viewport);
    const { gate } = await api(page, {
      replies: [[422, { ok: false, reason: "unsafe", message: "Let's draw something else! How about a puppy?" }], [200, "DRAWING"]],
    });
    await open(page);
    await page.evaluate(() => scrollTo(0, 0));
    await shot(page, "1-idle");
    await page.getByRole("button", { name: "a dog" }).click();
    await page.getByRole("button", { name: "a rocket" }).click();
    await page.getByRole("button", { name: "Make it! ✨" }).click();
    await expect(page.locator("#pin-dialog")).toBeVisible();
    for (const d of "12") await page.locator(`#pin-dialog button[data-digit="${d}"]`).click();
    await shot(page, "2-pin");
    for (const d of "34") await page.locator(`#pin-dialog button[data-digit="${d}"]`).click();
    await page.locator("#pin-dialog").getByRole("button", { name: "OK" }).click();
    await expect(page.locator("#im-oops")).toBeVisible();
    await shot(page, "3-error");
    gate.hold = true;
    await page.getByRole("button", { name: "Make it! ✨" }).click();
    await expect(page.locator("#im-wait")).toBeVisible();
    await page.waitForTimeout(1200);
    await shot(page, "4-waiting");
    gate.release();
    await expect(page.locator("#im-result")).toBeVisible();
    await expect(page.locator("#im-img")).toHaveJSProperty("complete", true);
    await shot(page, "5-result");
    await page.getByRole("button", { name: "📽️ Show it!" }).click();
    await expect(page.locator("#im-show-status")).toHaveText("Look! It's on the projector! 🎉");
    await shot(page, "6-sent");
    await page.evaluate(() => scrollTo(0, 0));
  });
}

for (const viewport of [
  { width: 820, height: 1180 },
  { width: 1180, height: 820 },
]) {
  test(`keyboard dictation screenshot ${viewport.width}x${viewport.height}`, async ({ page }) => {
    test.skip(!SHOTS, "set IMAGINE_SHOTS to a folder to take screenshots");
    await page.setViewportSize(viewport);
    await api(page);
    await open(page, { pin: "1234", speech: false, touch: true });
    await page.getByRole("button", { name: "🎤 Tell me!" }).click();
    await expect(page.locator("#im-dictate-hint")).toBeVisible();
    await page.waitForTimeout(300);
    await shot(page, "8-keyboard-hint");
    await page.locator("#im-text").fill("A dragon eating pizza");
    await shot(page, "9-dictated");
  });
}

for (const viewport of [
  { width: 820, height: 1180 },
  { width: 1180, height: 820 },
]) {
  test(`recording screenshots ${viewport.width}x${viewport.height}`, async ({ page }) => {
    test.skip(!SHOTS, "set IMAGINE_SHOTS to a folder to take screenshots");
    await page.setViewportSize(viewport);
    await api(page);
    await open(page, { pin: "1234", recorder: true, touch: true });
    await page.getByRole("button", { name: "🎤 Tell me!" }).click();
    await expect(page.getByRole("button", { name: "✅ Done" })).toBeVisible();
    await page.waitForTimeout(600);
    await shot(page, "10-listening");
    await page.getByRole("button", { name: "✅ Done" }).click();
    await expect(page.locator("#im-heard")).toBeVisible();
    await shot(page, "11-you-said");
  });
}

test("asleep screenshot", async ({ page }) => {
  test.skip(!SHOTS, "set IMAGINE_SHOTS to a folder to take screenshots");
  await page.setViewportSize({ width: 1280, height: 800 });
  await api(page, { health: [404, {}] });
  await open(page);
  await shot(page, "7-asleep");
});
