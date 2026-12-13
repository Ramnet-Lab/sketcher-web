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
function fakes({ speech = true } = {}) {
  const bt = { writes: 0, requests: 0 };
  window.__bt = bt;
  const char = new EventTarget();
  char.writeValueWithoutResponse = async () => {
    bt.writes++;
    await new Promise((r) => setTimeout(r, 1));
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
async function api(page, { health = [200, { ok: true, model: "test", pinRequired: true }], replies = [[200, "DRAWING"]] } = {}) {
  const seen = [];
  const gate = { hold: false, waiting: [] };
  gate.release = () => {
    gate.hold = false;
    gate.waiting.splice(0).forEach((f) => f());
  };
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
  return { seen, gate, setHealth: (h) => (health = h) };
}

async function open(page, { pin = null, speech = true } = {}) {
  await routeStubs(page);
  await page.addInitScript(fakes, { speech });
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

test("the Make a picture tab is first and big", async ({ page }) => {
  await routeStubs(page);
  await page.addInitScript(fakes, {});
  await api(page);
  await page.goto("/index.html");
  const tabs = page.getByRole("tab");
  await expect(tabs.first()).toHaveText("✨ Make a picture");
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

test("without speech recognition the microphone button is hidden", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234", speech: false });
  await expect(page.locator("#im-make")).toBeVisible();
  await expect(page.locator("#im-mic")).toBeHidden();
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

test("unreachable API (network error) is asleep too", async ({ page }) => {
  await api(page, { health: [0] });
  await open(page);
  await expect(page.locator("#im-asleep")).toBeVisible();
});

test("a recogniser whose start() throws hides the microphone button", async ({ page }) => {
  await api(page);
  await open(page, { pin: "1234" });
  await page.evaluate(() => {
    window.SpeechRecognition.prototype.start = () => {
      throw new Error("not allowed");
    };
  });
  await page.getByRole("button", { name: "🎤 Tell me!" }).click();
  await expect(page.locator("#im-mic")).toBeHidden();
  await expect(page.getByRole("button", { name: "Make it! ✨" })).toBeVisible();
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

test("asleep screenshot", async ({ page }) => {
  test.skip(!SHOTS, "set IMAGINE_SHOTS to a folder to take screenshots");
  await page.setViewportSize({ width: 1280, height: 800 });
  await api(page, { health: [404, {}] });
  await open(page);
  await shot(page, "7-asleep");
});
