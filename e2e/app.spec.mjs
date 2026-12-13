// End-to-end checks for the UI. The three modules other workers own are
// replaced by the stubs in ./stubs, and navigator.bluetooth by an in-page mock.
import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";

const stub = (name) => readFileSync(new URL(`./stubs/${name}`, import.meta.url), "utf8");

async function routeStubs(page, manifest = stub("manifest.json")) {
  for (const mod of ["ble.js", "library.js", "protocol.js"]) {
    await page.route(`**/src/${mod}`, (route) =>
      route.fulfill({ contentType: "text/javascript", body: stub(mod) }),
    );
  }
  await page.route("**/drawings/manifest.json", (route) =>
    route.fulfill({ contentType: "application/json", body: manifest }),
  );
}

// Fake Web Bluetooth: a device with one characteristic that counts writes and
// can push notifications (used for the projector's arrow buttons).
function mockBluetooth({ getDevices = false } = {}) {
  const bt = { writes: 0, requests: 0 };
  window.__bt = bt;
  const char = new EventTarget();
  char.value = null;
  char.writeValueWithoutResponse = async () => {
    if (bt.failAt != null && bt.writes >= bt.failAt) throw new Error("GATT operation failed");
    bt.writes++;
    await new Promise((r) => setTimeout(r, 2));
  };
  char.startNotifications = async () => char;
  const service = { getCharacteristic: async () => char };
  const device = new EventTarget();
  device.name = "smART_sketcher2.0";
  device.id = "dev-1";
  const server = { getPrimaryService: async () => service };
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
    value: {
      // Like Chrome: only devices picked in the chooser before are returned.
      ...(getDevices ? { getDevices: async () => (localStorage.getItem("__granted") ? [device] : []) } : {}),
      requestDevice: async () => {
        bt.requests++;
        localStorage.setItem("__granted", "1");
        if (bt.requestError) {
          const e = new Error(bt.requestError.message);
          e.name = bt.requestError.name;
          throw e;
        }
        return device;
      },
      getAvailability: async () => true,
    },
  });
  window.__pressProjectorButton = (action) => {
    char.value = new DataView(new TextEncoder().encode(action).buffer);
    char.dispatchEvent(new Event("characteristicvaluechanged"));
  };
}

async function open(page, { bluetooth = true, count = 22, manifest, getDevices = false } = {}) {
  await routeStubs(page, manifest);
  if (bluetooth) await page.addInitScript(mockBluetooth, { getDevices });
  else await page.addInitScript(() => Object.defineProperty(navigator, "bluetooth", { configurable: true, value: undefined }));
  await page.goto("/index.html");
  await expect(page.locator("#gallery .tile")).toHaveCount(count);
  // ✨ Make a picture opens first; these specs start on the gallery.
  await expect(page.getByRole("tab", { name: /Make a picture/ })).toHaveAttribute("aria-selected", "true");
  await page.getByRole("tab", { name: /Pictures/ }).click();
}

async function connect(page) {
  await page.getByRole("button", { name: "Connect" }).click();
  await expect(page.locator("#conn-state")).toHaveText("Connected");
  await expect(page.getByRole("button", { name: "Disconnect" })).toBeVisible();
}

const SENT = /^Sent 128\/128 in \d+\.\d s$/;

const writes = (page) => page.evaluate(() => window.__bt.writes);

/** Pixel stats of the projection preview canvas. */
const previewStats = (page) =>
  page.evaluate(() => {
    const d = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    let dark = 0, red = 0, other = 0;
    for (let i = 0; i < d.length; i += 4) {
      const [r, g, b] = [d[i], d[i + 1], d[i + 2]];
      if (r > 200 && g < 60 && b < 60) red++;
      else if (r < 60 && g < 60 && b < 60) dark++;
      if (!((r === 0 && g === 0 && b === 0) || (r === 255 && g === 255 && b === 255))) other++;
    }
    return { dark, red, other };
  });

test("unsupported browser gets a clear message", async ({ page }) => {
  await open(page, { bluetooth: false });
  await expect(page.locator("#support-banner")).toBeVisible();
  await expect(page.locator("#support-banner")).toContainText("Chrome or Edge");
  await expect(page.getByRole("button", { name: "Connect" })).toBeDisabled();
  // The gallery still works for looking at pictures.
  await page.locator('.tile[data-id="cat"]').click();
  await expect(page.locator("#preview-caption")).toHaveText("Cat");
  await expect(page.locator("#send-btn")).toBeDisabled();
});

test("connect and disconnect", async ({ page }) => {
  await open(page);
  await expect(page.locator("#support-banner")).toBeHidden();
  await expect(page.locator("#brightness")).toBeDisabled();
  await connect(page);
  await expect(page.locator("#brightness")).toBeEnabled();
  await page.locator("#brightness").fill("50");
  await expect.poll(() => writes(page)).toBe(1);
  await page.getByRole("button", { name: "Disconnect" }).click();
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  await expect(page.locator("#conn-error")).toBeHidden();
});

test("reload with a remembered projector connects without a click", async ({ page }) => {
  await open(page, { getDevices: true });
  // First visit: nothing remembered yet, so the chooser is needed once.
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  await connect(page);
  expect(await page.evaluate(() => localStorage.getItem("sketcher.deviceId"))).toBe("dev-1");
  await page.reload();
  await expect(page.locator("#conn-state")).toHaveText("Connected");
  await expect(page.getByRole("button", { name: "Disconnect" })).toBeVisible();
  expect(await page.evaluate(() => [window.__bt.requests, window.__reconnectCalls])).toEqual([0, 1]);
  await expect(page.locator("#auto-hint")).toBeHidden();
  await expect(page.locator("#log-box")).toContainText("Connected to smART_sketcher2.0");
});

test("after Disconnect a reload stays disconnected until Connect is pressed", async ({ page }) => {
  await open(page, { getDevices: true });
  await connect(page);
  await page.getByRole("button", { name: "Disconnect" }).click();
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  await page.reload();
  await expect(page.locator("#gallery .tile")).toHaveCount(22);
  await page.waitForTimeout(200);
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  expect(await page.evaluate(() => window.__reconnectCalls || 0)).toBe(0);
  // Connecting by hand turns auto-connect back on.
  await connect(page);
  await page.reload();
  await expect(page.locator("#conn-state")).toHaveText("Connected");
});

test("without getDevices a dismissible hint names the Chrome flag", async ({ page }) => {
  await open(page);
  await expect(page.locator("#auto-hint")).toBeHidden();
  await connect(page);
  await expect(page.locator("#auto-hint")).toBeVisible();
  await expect(page.locator("#auto-hint")).toContainText("chrome://flags/#enable-web-bluetooth-new-permissions-backend");
  // Reload: still remembered, cannot auto-connect, hint shows again; manual Connect works.
  await page.reload();
  await expect(page.locator("#auto-hint")).toBeVisible();
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  await page.getByRole("button", { name: "Dismiss" }).click();
  await expect(page.locator("#auto-hint")).toBeHidden();
  await connect(page);
  await page.reload();
  await expect(page.locator("#gallery .tile")).toHaveCount(22);
  await page.waitForTimeout(200);
  await expect(page.locator("#auto-hint")).toBeHidden();
});

test("gallery filter, search and pick", async ({ page }) => {
  await open(page);
  await expect(page.locator("#gallery-status")).toHaveText("22 pictures");
  await page.locator(".chip", { hasText: "vehicles" }).click();
  await expect(page.locator("#gallery li:not([hidden])")).toHaveCount(6);
  await page.locator(".chip", { hasText: "All" }).click();
  await page.locator("#search").fill("rainb");
  await expect(page.locator("#gallery li:not([hidden])")).toHaveCount(1);
  await page.locator("#search").fill("zzz");
  await expect(page.locator("#gallery-status")).toContainText("No pictures match");
  await page.locator("#search").fill("");

  await page.locator('.tile[data-id="cat"]').click();
  await expect(page.locator('.tile[data-id="cat"]')).toHaveAttribute("aria-pressed", "true");
  await expect(page.locator("#preview-caption")).toHaveText("Cat");
  await expect(page.locator("#preview-empty")).toBeHidden();
  await expect(page.locator("#step-player")).toBeHidden();
  expect((await previewStats(page)).dark).toBeGreaterThan(20);
  await expect(page.locator(".tile.is-ready").first()).toBeVisible();
});

test("651 pictures: thumbnails render lazily while scrolling", async ({ page }) => {
  const big = Array.from({ length: 651 }, (_, i) => ({
    id: `d${i}`, title: `Drawing ${i}`, category: ["animals", "food", "space"][i % 3], kind: "svg", src: `d${i}.svg`, steps: 1,
  }));
  await open(page, { count: 651, manifest: JSON.stringify(big) });
  await expect(page.locator("#gallery-status")).toHaveText("651 pictures");
  await expect.poll(() => page.evaluate(() => globalThis.__renders || 0)).toBeGreaterThan(0);
  await page.waitForTimeout(300);
  const first = await page.evaluate(() => globalThis.__renders);
  expect(first).toBeLessThan(100);
  await page.locator('.tile[data-id="d600"]').scrollIntoViewIfNeeded();
  await expect(page.locator('.tile[data-id="d600"]')).toHaveClass(/is-ready/);
  expect(await page.evaluate(() => globalThis.__renders)).toBeLessThan(651);
});

test("step player: prev/next, auto-send, projector buttons", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.locator('.tile[data-id="unicorn"]').click();
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");
  await expect(page.locator("#step-prev")).toBeDisabled();
  expect((await previewStats(page)).red).toBeGreaterThan(10);

  await page.locator("#step-next").click();
  await expect(page.locator("#step-label")).toHaveText("Step 2 of 5");
  await expect(page.locator("#progress-text")).toHaveText(SENT);
  expect(await writes(page)).toBe(128);

  await page.locator("#step-prev").click();
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");
  await expect.poll(() => writes(page)).toBe(256);

  // The projector's own arrow button advances and sends.
  await page.evaluate(() => window.__pressProjectorButton("next"));
  await expect(page.locator("#step-label")).toHaveText("Step 2 of 5");
  await expect.poll(() => writes(page)).toBe(384);
  await page.evaluate(() => window.__pressProjectorButton("prev"));
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");

  await page.locator("#step-whole").click();
  await expect(page.locator("#step-label")).toHaveText("Whole picture");
  await expect.poll(async () => (await previewStats(page)).red).toBe(0);
});

async function makePng(page) {
  const dataUrl = await page.evaluate(() => {
    const c = document.createElement("canvas");
    c.width = 400;
    c.height = 200;
    const ctx = c.getContext("2d");
    ctx.fillStyle = "#87ceeb";
    ctx.fillRect(0, 0, 400, 200);
    ctx.fillStyle = "#ffd700";
    ctx.beginPath();
    ctx.arc(120, 100, 60, 0, Math.PI * 2);
    ctx.fill();
    ctx.fillStyle = "#2e8b57";
    ctx.fillRect(220, 60, 120, 120);
    return c.toDataURL("image/png");
  });
  return Buffer.from(dataUrl.split(",")[1], "base64");
}

test("upload a picture, change style, send with progress", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: await makePng(page) });
  await expect(page.locator("#preview-caption")).toHaveText("sunny.png");
  // Line drawing is the default style: pure black and white.
  await expect(page.locator('input[name="mode"][value="line"]')).toBeChecked();
  await expect(page.locator("#level-label")).toHaveText("Line strength");
  await expect(page.locator("#bold-row")).toBeVisible();
  await expect.poll(async () => (await previewStats(page)).other).toBe(0);
  expect((await previewStats(page)).dark).toBeGreaterThan(1000); // the dark green square

  await page.locator("label", { hasText: "Color" }).click();
  await expect(page.locator("#level-row")).toBeHidden();
  await expect(page.locator("#bold-row")).toBeHidden();
  await expect.poll(async () => (await previewStats(page)).other).toBeGreaterThan(1000); // colour photo

  await page.locator("label", { hasText: "Outline" }).click();
  await expect(page.locator("#level-row")).toBeVisible();
  await expect(page.locator("#level-label")).toHaveText("Detail");
  await expect.poll(async () => (await previewStats(page)).other).toBe(0);
  expect((await previewStats(page)).dark).toBeGreaterThan(50);

  await page.locator("label", { hasText: "Fill and crop" }).click();
  await page.locator("label", { hasText: "Black & white" }).click();
  await expect(page.locator("#level-label")).toHaveText("Darkness");

  await page.locator("#send-btn").click();
  await expect(page.locator("#send-btn")).toBeDisabled();
  await expect(page.locator("#file-input")).toBeDisabled();
  await expect(page.locator("#progress-text")).toHaveText(SENT);
  await expect(page.locator("#send-btn")).toBeEnabled();
  expect(await page.locator("#progress-bar").evaluate((e) => e.style.width)).toBe("100%");
  expect(await writes(page)).toBe(128);

  // What was sent is exactly what the preview shows.
  const same = await page.evaluate(() => {
    const a = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    const b = window.__lastSentImage.data;
    return a.length === b.length && a.every((v, i) => v === b[i]);
  });
  expect(same).toBe(true);
});

test("troubleshooting: mode choice is saved, passed to sendImage, and the log fills", async ({ page }) => {
  await open(page);
  const box = page.locator("#troubleshoot");
  await expect(page.locator("#transfer-mode")).toBeHidden();
  await box.locator("summary").click();
  const select = page.locator("#transfer-mode");
  await expect(select).toBeVisible();
  await expect(select).toHaveValue("line");
  await expect(select.locator("option")).toHaveText([
    "Whole line, confirmed (recommended)",
    "20-byte packets, confirmed",
    "80-byte packets, confirmed",
    "80-byte packets, fast",
    "20-byte packets, fast",
  ]);

  await connect(page);
  await expect(page.locator("#log-box")).toContainText("Connected to smART_sketcher2.0");
  await select.selectOption("line");
  await page.locator('.tile[data-id="cat"]').click();
  await page.evaluate(() => (globalThis.__silentLines = [7, 9]));
  await page.locator("#send-btn").click();
  await expect(page.locator("#progress-text")).toHaveText(/^Sent 128\/128 in \d+\.\d s · projector didn't confirm 2 lines$/);
  expect(await page.evaluate(() => globalThis.__lastSendMode)).toBe("line");
  const log = page.locator("#log-box");
  await expect(log).toContainText('Sending picture in mode "line"');
  await expect(log).toContainText("No OK after line 9");
  await expect(log).toContainText('Transfer finished in mode "line"');
  // Newest line at the bottom, scrolled into view.
  expect(await log.evaluate((e) => e.textContent.trim().split("\n").at(-1))).toContain("Transfer finished");
  expect(await log.evaluate((e) => Math.abs(e.scrollHeight - e.clientHeight - e.scrollTop) <= 1)).toBe(true);

  // The choice survives a reload.
  await page.reload();
  await expect(page.locator("#gallery .tile")).toHaveCount(22);
  await expect(page.locator("#transfer-mode")).toHaveValue("line");

  await page.locator("#troubleshoot summary").click();
  await page.locator("#log-clear").click();
  await expect(page.locator("#log-box")).toHaveText("");
});

test("saved safe mode migrates to line", async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem("sketcher.transferMode", "safe"));
  await open(page);
  await expect(page.locator("#transfer-mode")).toHaveValue("line");
  expect(await page.evaluate(() => localStorage.getItem("sketcher.transferMode"))).toBe("line");
});

test("send error is shown inline", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.locator('.tile[data-id="cat"]').click();
  // Make the fake projector fail part-way through the picture.
  await page.evaluate(() => (window.__bt.failAt = 40));
  await page.locator("#send-btn").click();
  await expect(page.locator("#send-error")).toContainText("GATT operation failed");
  await expect(page.locator("#progress-text")).toHaveText("Stopped at 40/128");
  await expect(page.locator("#send-btn")).toBeEnabled();
});

test("chooser cancel is quiet, other connect errors are shown", async ({ page }) => {
  await open(page);
  await page.evaluate(() => (window.__bt.requestError = { name: "NotFoundError", message: "User cancelled the requestDevice() chooser." }));
  await page.getByRole("button", { name: "Connect" }).click();
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
  await expect(page.locator("#conn-error")).toBeHidden();
  await page.evaluate(() => (window.__bt.requestError = { name: "NotFoundError", message: "No Services matching UUID found in Device." }));
  await page.getByRole("button", { name: "Connect" }).click();
  await expect(page.locator("#conn-error")).toContainText("No Services matching UUID");
});

test("disconnect during a send cancels it without an error", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.locator('.tile[data-id="cat"]').click();
  await page.locator("#send-btn").click();
  await expect(page.locator("#send-btn")).toBeDisabled();
  await expect(page.getByRole("button", { name: "Disconnect" })).toBeEnabled();
  await page.getByRole("button", { name: "Disconnect" }).click();
  await expect(page.locator("#progress-text")).toContainText("Sending cancelled at");
  await expect(page.locator("#send-error")).toBeHidden();
  await expect(page.locator("#conn-state")).toHaveText("Not connected");
});

test("step change in flight: Send waits, label and pixels change together", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.locator('.tile[data-id="unicorn"]').click();
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");
  await expect(page.locator("#send-btn")).toBeEnabled();
  await page.evaluate(() => (globalThis.__renderDelay = 400));
  await page.locator("#step-next").click();
  await expect(page.locator("#send-btn")).toBeDisabled();
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");
  await expect(page.locator("#step-label")).toHaveText("Step 2 of 5");
  await expect(page.locator("#progress-text")).toHaveText(SENT);

  // A failed render leaves the previous step in place.
  await page.evaluate(() => {
    globalThis.__renderDelay = 0;
    globalThis.__renderFail = true;
  });
  await page.locator("#step-next").click();
  await expect(page.locator("#send-error")).toContainText("render failed");
  await expect(page.locator("#step-label")).toHaveText("Step 2 of 5");
  await expect(page.locator("#send-btn")).toBeEnabled();
});

async function makeLinePng(page) {
  // A big coloring-page style picture: thin black lines on white.
  const dataUrl = await page.evaluate(() => {
    const c = document.createElement("canvas");
    c.width = 1254;
    c.height = 1254;
    const ctx = c.getContext("2d");
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, 1254, 1254);
    ctx.fillStyle = "#000";
    ctx.fillRect(600, 100, 1, 1050); // 1-px vertical line
    for (let y = 100; y < 1150; y++) ctx.fillRect(y - 50, y, 2, 1); // 2-px diagonal
    return c.toDataURL("image/png");
  });
  return Buffer.from(dataUrl.split(",")[1], "base64");
}

test("line drawing keeps thin lines of a big picture; strength and bold change it", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await page.locator("#file-input").setInputFiles({ name: "lines.png", mimeType: "image/png", buffer: await makeLinePng(page) });
  await expect(page.locator("#preview-caption")).toHaveText("lines.png");
  await expect.poll(async () => (await previewStats(page)).dark).toBeGreaterThan(0);
  // Every row the lines cross has two black runs (vertical line + diagonal), apart from where they meet.
  const rows = await page.evaluate(() => {
    const d = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    let withTwo = 0;
    for (let y = 22; y <= 106; y++) {
      let runs = 0;
      let inRun = false;
      for (let x = 0; x < 160; x++) {
        const black = d[(y * 160 + x) * 4] === 0;
        if (black && !inRun) runs++;
        inRun = black;
      }
      if (runs >= 2) withTwo++;
    }
    return withTwo;
  });
  expect(rows).toBeGreaterThan(75);
  expect((await previewStats(page)).other).toBe(0);

  const thin = (await previewStats(page)).dark;
  await page.locator("label", { hasText: "Bold lines" }).click();
  await expect.poll(async () => (await previewStats(page)).dark).toBeGreaterThan(thin * 2);
  await page.locator("label", { hasText: "Bold lines" }).click();
  await expect.poll(async () => (await previewStats(page)).dark).toBe(thin);

  await page.locator("#level").fill("10");
  await expect.poll(async () => (await previewStats(page)).dark).toBeLessThan(thin);

  await page.locator("label", { hasText: "Swap light and dark" }).click();
  await expect.poll(async () => (await previewStats(page)).dark).toBeGreaterThan(160 * 128 - thin);

  await page.locator("#send-btn").click();
  await expect(page.locator("#progress-text")).toHaveText(SENT);
  const same = await page.evaluate(() => {
    const a = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    const b = window.__lastSentImage.data;
    return a.length === b.length && a.every((v, i) => v === b[i]);
  });
  expect(same).toBe(true);
});

test("switching to My picture during a step render does not send the photo", async ({ page }) => {
  await open(page);
  await connect(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: await makePng(page) });
  await page.getByRole("tab", { name: /Pictures/ }).click();
  await page.locator('.tile[data-id="unicorn"]').click();
  await expect(page.locator("#step-label")).toHaveText("Step 1 of 5");
  await page.evaluate(() => (globalThis.__renderDelay = 300));
  await page.locator("#step-next").click();
  await page.getByRole("tab", { name: /My picture/ }).click();
  await page.waitForTimeout(600);
  expect(await writes(page)).toBe(0);
  await page.getByRole("tab", { name: /Pictures/ }).click();
  await expect(page.locator("#step-label")).toHaveText("Step 2 of 5");
});

test("picking an already drawn whole picture does not render it again", async ({ page }) => {
  await open(page);
  await expect(page.locator('.tile[data-id="cat"]')).toHaveClass(/is-ready/);
  const before = await page.evaluate(() => globalThis.__renders);
  await page.locator('.tile[data-id="cat"]').click();
  await expect(page.locator("#preview-caption")).toHaveText("Cat");
  expect((await previewStats(page)).dark).toBeGreaterThan(20);
  expect(await page.evaluate(() => globalThis.__renders)).toBe(before);
});

test("landscape phone: projector card is not sticky, Send reachable", async ({ page }) => {
  await page.setViewportSize({ width: 915, height: 412 });
  await open(page);
  expect(await page.locator(".projector").evaluate((e) => getComputedStyle(e).position)).toBe("static");
  await page.locator("#brightness").scrollIntoViewIfNeeded();
  await expect(page.locator("#brightness")).toBeInViewport();
});

for (const [name, viewport] of [
  ["desktop", { width: 1280, height: 860 }],
  ["phone", { width: 393, height: 851 }],
]) {
  test(`screenshot ${name}`, async ({ page }, testInfo) => {
    await page.setViewportSize(viewport);
    await open(page);
    await connect(page);
    await page.locator('.tile[data-id="unicorn"]').click();
    await page.locator("#step-next").click();
    await expect(page.locator("#progress-text")).toHaveText(SENT);
    await page.waitForTimeout(300);
    await page.screenshot({ path: testInfo.outputPath(`${name}.png`), fullPage: false });
    await page.screenshot({ path: testInfo.outputPath(`${name}-full.png`), fullPage: true });

    await page.getByRole("tab", { name: /My picture/ }).click();
    await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: await makePng(page) });
    await page.locator("label", { hasText: "Outline" }).click();
    await page.screenshot({ path: testInfo.outputPath(`${name}-mine.png`), fullPage: true });
  });
}

// ---------- saved pictures ----------

/** What IndexedDB holds (call only once the app has saved something). */
const savedRecords = (page) =>
  page.evaluate(
    () =>
      new Promise((resolve, reject) => {
        const req = indexedDB.open("sketcher");
        req.onerror = () => reject(req.error);
        req.onsuccess = () => {
          const db = req.result;
          const q = db.transaction("pictures").objectStore("pictures").getAll();
          q.onerror = () => reject(q.error);
          q.onsuccess = () => {
            db.close();
            resolve(q.result.map((r) => ({ name: r.name, settings: r.settings, type: r.blob.type, thumb: r.thumb.slice(0, 22) })));
          };
        };
      }),
  );

/** FNV-1a of the preview pixels, to compare two previews. */
const previewSig = (page) =>
  page.evaluate(() => {
    const d = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    let h = 2166136261;
    for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 16777619);
    return h >>> 0;
  });

const savedTiles = (page) => page.locator("#saved-grid .saved-tile");

async function reopenMine(page) {
  await page.reload();
  await expect(page.locator("#gallery .tile")).toHaveCount(22);
  await page.getByRole("tab", { name: /My picture/ }).click();
}

test("saved pictures: upload is saved, survives a reload, and restores its settings", async ({ page }) => {
  await open(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await expect(page.locator("#saved-empty")).toBeVisible();
  await expect(page.locator(".saved")).toContainText("Saved in this browser");
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: await makePng(page) });
  await expect(savedTiles(page)).toHaveCount(1);
  await expect(savedTiles(page).first()).toHaveText("sunny.png");
  await expect(savedTiles(page).first()).toHaveAttribute("aria-pressed", "true");
  await expect(page.locator("#saved-empty")).toBeHidden();
  let [rec] = await savedRecords(page);
  expect(rec.type).toBe("image/png"); // small picture: stored losslessly
  expect(rec.thumb).toBe("data:image/png;base64,");
  expect(rec.settings).toEqual({ style: "line", level: 128, bold: false, fit: "fit", invert: false });

  await page.locator("label", { hasText: "Fill and crop" }).click();
  await page.locator("label", { hasText: "Black & white" }).click();
  await page.locator("#level").fill("60");
  await expect
    .poll(async () => (await savedRecords(page))[0].settings)
    .toEqual({ style: "bw", level: 60, bold: false, fit: "crop", invert: false });
  const bwSig = await previewSig(page);
  const thumbSrc = await savedTiles(page).locator("img").getAttribute("src");

  await reopenMine(page);
  await expect(savedTiles(page)).toHaveCount(1);
  expect(await savedTiles(page).locator("img").getAttribute("src")).toBe(thumbSrc);
  await expect(page.locator("#preview-empty")).toBeVisible();
  await savedTiles(page).first().click();
  await expect(page.locator("#preview-caption")).toHaveText("sunny.png");
  await expect(page.locator('input[name="mode"][value="bw"]')).toBeChecked();
  await expect(page.locator('input[name="placement"][value="crop"]')).toBeChecked();
  await expect(page.locator("#level")).toHaveValue("60");
  await expect(page.locator("#level-label")).toHaveText("Darkness");
  await expect.poll(() => previewSig(page)).toBe(bwSig);

  // Line strength change is remembered too.
  await page.locator("label", { hasText: "Line drawing" }).click();
  await page.locator("#level").fill("200");
  await page.locator("label", { hasText: "Bold lines" }).click();
  await expect
    .poll(async () => (await savedRecords(page))[0].settings)
    .toEqual({ style: "line", level: 200, bold: true, fit: "crop", invert: false });
  const lineSig = await previewSig(page);

  await reopenMine(page);
  await connect(page);
  await savedTiles(page).first().click();
  await expect(page.locator('input[name="mode"][value="line"]')).toBeChecked();
  await expect(page.locator("#level")).toHaveValue("200");
  await expect(page.locator("#bold")).toBeChecked();
  await expect(page.locator("#level-label")).toHaveText("Line strength");
  await expect.poll(() => previewSig(page)).toBe(lineSig);
  [rec] = await savedRecords(page);
  expect(rec.settings.level).toBe(200);

  // What is sent is still exactly the preview.
  await page.locator("#send-btn").click();
  await expect(page.locator("#progress-text")).toHaveText(SENT);
  const same = await page.evaluate(() => {
    const a = document.getElementById("preview").getContext("2d").getImageData(0, 0, 160, 128).data;
    const b = window.__lastSentImage.data;
    return a.length === b.length && a.every((v, i) => v === b[i]);
  });
  expect(same).toBe(true);
});

test("saved pictures: same file again is not duplicated; delete asks and removes", async ({ page }) => {
  await open(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  const sunny = await makePng(page);
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: sunny });
  await expect(savedTiles(page)).toHaveCount(1);
  await page.locator("label", { hasText: "Outline" }).click();
  await expect.poll(async () => (await savedRecords(page))[0].settings.style).toBe("outline");

  // A second, big picture is stored as JPEG, newest first.
  await page.locator("#file-input").setInputFiles({ name: "lines.png", mimeType: "image/png", buffer: await makeLinePng(page) });
  await expect(savedTiles(page)).toHaveCount(2);
  await expect(savedTiles(page)).toHaveText(["lines.png", "sunny.png"]);
  await page.locator("label", { hasText: "Color" }).click();
  await expect
    .poll(async () => (await savedRecords(page)).find((r) => r.name === "lines.png").settings.style)
    .toBe("color");
  expect((await savedRecords(page)).find((r) => r.name === "lines.png").type).toBe("image/jpeg");

  // Same file again: reuses the saved one and its settings.
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: sunny });
  await expect(page.locator("#preview-caption")).toHaveText("sunny.png");
  await expect(page.locator('input[name="mode"][value="outline"]')).toBeChecked();
  await expect(page.locator('#saved-grid .saved-tile[aria-pressed="true"]')).toHaveText("sunny.png");
  await page.waitForTimeout(300);
  await expect(savedTiles(page)).toHaveCount(2);
  expect(await savedRecords(page)).toHaveLength(2);

  // Delete asks first; saying no keeps it.
  page.once("dialog", (d) => d.dismiss());
  await page.getByRole("button", { name: "Delete sunny.png" }).click();
  await expect(savedTiles(page)).toHaveCount(2);
  page.once("dialog", (d) => d.accept());
  await page.getByRole("button", { name: "Delete sunny.png" }).click();
  await expect(savedTiles(page)).toHaveText(["lines.png"]);

  await reopenMine(page);
  await expect(savedTiles(page)).toHaveText(["lines.png"]);
  expect((await savedRecords(page)).map((r) => r.name)).toEqual(["lines.png"]);
});

test("saved pictures: phone width shows the grid without overflow", async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 760 });
  await open(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await page.locator("#file-input").setInputFiles({ name: "a-very-long-picture-name-from-a-phone-camera.png", mimeType: "image/png", buffer: await makePng(page) });
  await expect(savedTiles(page)).toHaveCount(1);
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(0);
  await expect(page.getByRole("button", { name: /^Delete / })).toBeVisible();
});

test("saved pictures: without IndexedDB the picture still works and a note says why", async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(window, "indexedDB", { configurable: true, value: undefined }));
  await open(page);
  await page.getByRole("tab", { name: /My picture/ }).click();
  await expect(page.locator("#saved-error")).toContainText("Saved pictures don't work in this browser");
  await page.locator("#file-input").setInputFiles({ name: "sunny.png", mimeType: "image/png", buffer: await makePng(page) });
  await expect(page.locator("#preview-caption")).toHaveText("sunny.png");
  await expect(page.locator("#saved-error")).toContainText("Couldn't save this picture");
  await expect(page.locator("#upload-error")).toBeHidden();
  await expect(savedTiles(page)).toHaveCount(0);
});
