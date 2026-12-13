// Sketcher Studio: the page that ties the gallery, "my picture" and the projector together.
import { canAutoReconnect, isSupported, Sketcher, TRANSFER_MODES } from "./ble.js";
import { loadManifest, renderDrawing, stepCount } from "./library.js";
import {
  areaDownscale,
  invert,
  lineArtFromDark,
  placement,
  processImage,
  TARGET_WIDTH as W,
  TARGET_HEIGHT as H,
} from "./image-tools.js";
import { initImagine } from "./imagine.js";
import {
  DEFAULT_SETTINGS,
  LEVEL_MAX,
  LEVEL_MIN,
  contentHash,
  deletePicture,
  fileKey,
  findPicture,
  getPicture,
  hasTransparency,
  listPictures,
  normalizeSettings,
  pickFormat,
  sameSettings,
  savePicture,
  updateSettings,
} from "./saved-pictures.js";

const $ = (id) => document.getElementById(id);

const el = {
  connState: $("conn-state"),
  connectBtn: $("connect-btn"),
  supportBanner: $("support-banner"),
  autoHint: $("auto-hint"),
  autoHintClose: $("auto-hint-close"),
  connError: $("conn-error"),
  preview: $("preview"),
  previewEmpty: $("preview-empty"),
  caption: $("preview-caption"),
  stepPlayer: $("step-player"),
  stepPrev: $("step-prev"),
  stepNext: $("step-next"),
  stepLabel: $("step-label"),
  stepWhole: $("step-whole"),
  sendBtn: $("send-btn"),
  progressBar: $("progress-bar"),
  progressText: $("progress-text"),
  sendError: $("send-error"),
  brightness: $("brightness"),
  tabGallery: $("tab-gallery"),
  tabMine: $("tab-mine"),
  tabImagine: $("tab-imagine"),
  panelGallery: $("panel-gallery"),
  panelImagine: $("panel-imagine"),
  panelMine: $("panel-mine"),
  search: $("search"),
  categories: $("categories"),
  galleryStatus: $("gallery-status"),
  gallery: $("gallery"),
  dropzone: $("dropzone"),
  fileInput: $("file-input"),
  levelRow: $("level-row"),
  levelLabel: $("level-label"),
  level: $("level"),
  invert: $("invert"),
  boldRow: $("bold-row"),
  bold: $("bold"),
  uploadError: $("upload-error"),
  savedGrid: $("saved-grid"),
  savedEmpty: $("saved-empty"),
  savedError: $("saved-error"),
  transferMode: $("transfer-mode"),
  logBox: $("log-box"),
  logCopy: $("log-copy"),
  logClear: $("log-clear"),
};

const MODE_KEY = "sketcher.transferMode";
// Id of the projector last connected with the chooser, for auto-reconnect.
const DEVICE_KEY = "sketcher.deviceId";
// Set when the user pressed Disconnect: no auto-connect on load until Connect.
const NO_AUTO_KEY = "sketcher.noAutoConnect";
const HINT_KEY = "sketcher.autoHintDismissed";
const LOG_LIMIT = 300;

const state = {
  sketcher: null,
  connected: false,
  connecting: false,
  // Auto-reconnect progress from the projector module: "connecting" | "searching" | null.
  auto: null,
  // navigator.storage.persist() is asked once, after the first saved picture.
  persistAsked: false,
  sending: false,
  // A step image that changed while another image was being sent; sent next.
  resendImage: null,
  // True between pressing Disconnect and the cancelled send finishing.
  userDisconnected: false,
  tab: "imagine",
  // Gallery selection: entry, step (null = whole picture) and its rendered image.
  sel: { entry: null, step: null, image: null },
  // A gallery render in flight: { entry, step }. Send waits for it.
  pending: null,
  // "My picture": decoded source pixels, the resampled picture for the current
  // placement (kept so slider moves only re-threshold), and the processed 160x128 image.
  // savedId: the "Saved pictures" record this picture belongs to (null while not saved).
  mine: { source: null, name: "", image: null, down: null, downHow: null, savedId: null },
  // "Make a picture": the latest drawing from the picture maker as a 160x128 line drawing.
  imagine: { image: null, title: "" },
  uploadToken: 0,
  entries: [],
  entryById: new Map(),
  category: "All",
  renderToken: 0,
  logLines: [],
};

const previewCtx = el.preview.getContext("2d");

// ---------- helpers ----------

function show(node, yes) {
  node.hidden = !yes;
}

function setError(node, message) {
  node.textContent = message || "";
  show(node, Boolean(message));
}

function friendlyError(err) {
  const msg = (err && (err.message || String(err))) || "Something went wrong";
  return msg.replace(/^Error:\s*/, "");
}

function readStore(key) {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStore(key, value) {
  try {
    if (value === null) localStorage.removeItem(key);
    else localStorage.setItem(key, value);
  } catch {
    // Storage can be blocked; this visit still works.
  }
}

function toImageData(img) {
  return img instanceof ImageData ? img : new ImageData(new Uint8ClampedArray(img.data), img.width, img.height);
}

function isSteps(entry) {
  return Boolean(entry) && entry.kind === "steps" && stepCount(entry) > 1;
}

/** The image the projector would get right now (exactly what the preview shows). */
function currentImage() {
  if (state.tab === "imagine") return state.imagine.image;
  return state.tab === "gallery" ? state.sel.image : state.mine.image;
}

// ---------- troubleshooting ----------

function savedMode() {
  let id = null;
  try {
    id = localStorage.getItem(MODE_KEY);
    // One-time migration: "safe" used to be the default and shows garbled pictures.
    if (id === "safe") {
      id = "line";
      localStorage.setItem(MODE_KEY, id);
    }
  } catch {
    // Storage can be blocked; the default mode is fine then.
  }
  return TRANSFER_MODES.some((m) => m.id === id) ? id : TRANSFER_MODES[0].id;
}

function initTroubleshooting() {
  el.transferMode.replaceChildren(
    ...TRANSFER_MODES.map((m) => {
      const o = document.createElement("option");
      o.value = m.id;
      o.textContent = m.label;
      return o;
    }),
  );
  el.transferMode.value = savedMode();
  el.transferMode.addEventListener("change", () => {
    try {
      localStorage.setItem(MODE_KEY, el.transferMode.value);
    } catch {
      // Not saved, but still used for this visit.
    }
    addLog(`Sending mode set to "${el.transferMode.value}"`);
  });
  el.logCopy.addEventListener("click", copyLog);
  el.logClear.addEventListener("click", () => {
    state.logLines = [];
    el.logBox.textContent = "";
  });
}

function addLog(text) {
  const t = new Date();
  const pad = (n, w = 2) => String(n).padStart(w, "0");
  const stamp = `${pad(t.getHours())}:${pad(t.getMinutes())}:${pad(t.getSeconds())}.${pad(t.getMilliseconds(), 3)}`;
  state.logLines.push(`${stamp} ${text}`);
  if (state.logLines.length > LOG_LIMIT) state.logLines.splice(0, state.logLines.length - LOG_LIMIT);
  el.logBox.textContent = state.logLines.join("\n");
  el.logBox.scrollTop = el.logBox.scrollHeight;
}

async function copyLog() {
  const text = state.logLines.join("\n");
  let copied = false;
  try {
    await navigator.clipboard.writeText(text);
    copied = true;
  } catch {
    // Fall back to selecting the text so it can be copied by hand.
    getSelection().selectAllChildren(el.logBox);
  }
  el.logCopy.textContent = copied ? "Copied!" : "Press Ctrl+C";
  setTimeout(() => (el.logCopy.textContent = "Copy log"), 1500);
}

// ---------- support / connection ----------

function supportProblem() {
  if (!window.isSecureContext) {
    return "This page needs a secure connection to talk to the projector. Open it over https:// or from http://localhost.";
  }
  if (!isSupported()) {
    const ua = navigator.userAgent;
    const ios = /iPhone|iPad|iPod/.test(ua) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
    if (ios) {
      return "iPhone and iPad can't talk to the projector (no Web Bluetooth). Use Chrome or Edge on an Android phone or a computer.";
    }
    return "This browser can't talk to the projector (no Web Bluetooth). Please open this page in Chrome or Edge.";
  }
  return null;
}

function renderConnection() {
  const s = el.connState;
  s.classList.remove("pill-off", "pill-on", "pill-busy");
  if (state.connecting) {
    s.textContent = "Connecting…";
    s.classList.add("pill-busy");
  } else if (state.connected) {
    s.textContent = "Connected";
    s.classList.add("pill-on");
  } else if (state.auto) {
    s.textContent = state.auto === "searching" ? "Looking for projector…" : "Reconnecting…";
    s.classList.add("pill-busy");
  } else {
    s.textContent = "Not connected";
    s.classList.add("pill-off");
  }
  // While auto-reconnecting the button stops it (same as Disconnect).
  el.connectBtn.textContent = state.connected ? "Disconnect" : state.auto ? "Cancel" : "Connect";
  el.connectBtn.classList.toggle("btn-primary", !state.connected);
  el.connectBtn.classList.toggle("btn-quiet", state.connected);
  renderControls();
}

const DROPPED_TEXT = "The projector disconnected. Press Connect to try again.";
const RECONNECT_TEXT = "The projector disconnected. Trying to reconnect…";

function ensureSketcher() {
  if (state.sketcher) return state.sketcher;
  state.sketcher = new Sketcher();
  state.sketcher.addEventListener("disconnect", () => {
    const was = state.connected;
    state.connected = false;
    renderConnection();
    if (was) setError(el.connError, DROPPED_TEXT);
  });
  state.sketcher.addEventListener("status", (e) => {
    const s = e.detail && e.detail.state;
    state.auto = s === "connecting" || s === "searching" ? s : null;
    // After a dropped link the module reconnects by itself.
    if (state.auto && el.connError.textContent === DROPPED_TEXT) setError(el.connError, RECONNECT_TEXT);
    if (s === "connected" && !state.connecting) {
      // Connected by auto-reconnect.
      state.connected = state.sketcher.connected !== false;
      setError(el.connError, "");
    }
    renderConnection();
  });
  state.sketcher.addEventListener("button", (e) => onProjectorButton(e.detail && e.detail.action));
  state.sketcher.addEventListener("log", (e) => addLog(e.detail.text));
  return state.sketcher;
}

function showAutoHint() {
  if (readStore(HINT_KEY)) return;
  show(el.autoHint, true);
}

/** Connect without a click to the projector picked before, unless the user pressed Disconnect. */
async function autoConnect() {
  if (supportProblem() || readStore(NO_AUTO_KEY)) return;
  const sketcher = ensureSketcher();
  const result = await sketcher.reconnect({ deviceId: readStore(DEVICE_KEY) });
  if (result && result.reason === "unsupported" && readStore(DEVICE_KEY)) showAutoHint();
  if (result && result.ok) {
    state.connected = sketcher.connected !== false;
    renderConnection();
  }
}

async function onConnectClick() {
  setError(el.connError, "");
  if (state.connected || state.auto) {
    state.connected = false;
    state.auto = null;
    state.userDisconnected = state.sending;
    writeStore(NO_AUTO_KEY, "1");
    state.sketcher.disconnect();
    renderConnection();
    return;
  }
  await connectProjector();
}

/** Open the chooser and connect (call from a user gesture). Resolves to true when connected. */
async function connectProjector() {
  setError(el.connError, "");
  ensureSketcher();
  state.connecting = true;
  renderConnection();
  try {
    await state.sketcher.connect();
    state.connected = state.sketcher.connected !== false;
    writeStore(NO_AUTO_KEY, null);
    if (state.sketcher.deviceId) writeStore(DEVICE_KEY, state.sketcher.deviceId);
    if (!canAutoReconnect()) showAutoHint();
  } catch (err) {
    state.connected = false;
    // Closing the device chooser is not an error worth showing. Other
    // NotFoundErrors (e.g. a missing GATT service) are real problems.
    const cancelled = err && err.name === "NotFoundError" && /cancel/i.test(err.message || "");
    if (!cancelled) {
      setError(el.connError, `Couldn't connect: ${friendlyError(err)}. Is the projector switched on and nearby?`);
    }
  } finally {
    state.connecting = false;
    renderConnection();
  }
  return state.connected;
}

async function onBrightness() {
  if (!state.connected) return;
  try {
    await state.sketcher.setBrightness(Number(el.brightness.value));
  } catch (err) {
    setError(el.sendError, `Couldn't change brightness: ${friendlyError(err)}`);
  }
}

// ---------- preview and controls ----------

function renderPreview() {
  const img = currentImage();
  if (img) {
    previewCtx.putImageData(toImageData(img), 0, 0);
  } else {
    previewCtx.fillStyle = "#fff";
    previewCtx.fillRect(0, 0, W, H);
  }
  show(el.previewEmpty, !img);
  el.preview.classList.toggle("is-empty", !img);

  let caption = "";
  if (state.tab === "gallery" && state.sel.entry) caption = state.sel.entry.title;
  else if (state.tab === "mine" && state.mine.image) caption = state.mine.name || "My picture";
  else if (state.tab === "imagine" && state.imagine.image) caption = state.imagine.title;
  el.caption.textContent = caption;

  const steps = state.tab === "gallery" && isSteps(state.sel.entry);
  show(el.stepPlayer, steps);
  if (steps) {
    const n = stepCount(state.sel.entry);
    el.stepLabel.textContent = state.sel.step === null ? "Whole picture" : `Step ${state.sel.step + 1} of ${n}`;
    el.stepWhole.textContent = state.sel.step === null ? "Back to step 1" : "Show whole picture";
  }
  renderControls();
}

function renderControls() {
  const busy = state.sending;
  const img = currentImage();
  const pending = state.tab === "gallery" && Boolean(state.pending);
  el.sendBtn.disabled = busy || pending || !state.connected || !img;
  el.sendBtn.textContent = busy ? "Sending…" : "Send to projector";
  // Disconnect stays available while sending, so a stalled projector can be cancelled.
  el.connectBtn.disabled = state.connecting || Boolean(supportProblem());
  el.brightness.disabled = busy || !state.connected;
  el.transferMode.disabled = busy;

  const entry = state.sel.entry;
  const n = isSteps(entry) ? stepCount(entry) : 1;
  const step = state.sel.step;
  el.stepPrev.disabled = busy || step === 0;
  el.stepNext.disabled = busy || (step !== null && step >= n - 1);
  el.stepWhole.disabled = busy;

  for (const input of el.panelMine.querySelectorAll("input")) input.disabled = busy;
  for (const b of el.savedGrid.querySelectorAll("button")) b.disabled = busy;
  el.dropzone.classList.toggle("is-disabled", busy);
  el.gallery.classList.toggle("is-disabled", busy);
  el.search.disabled = busy;
  for (const b of el.categories.querySelectorAll("button")) b.disabled = busy;
  for (const b of el.gallery.querySelectorAll("button")) b.disabled = busy;
  el.tabGallery.disabled = busy;
  el.tabMine.disabled = busy;
  el.tabImagine.disabled = busy;

  if (!busy && !el.progressText.dataset.keep) {
    el.progressText.textContent = !img
      ? ""
      : state.connected
        ? "Ready to send"
        : "Connect the projector to send";
  }
}

function setProgress(done, total) {
  el.progressBar.style.width = `${total ? (100 * done) / total : 0}%`;
  el.progressText.textContent = `Sending… ${done}/${total}`;
}

/** Send a picture. Resolves to true when it was sent (or queued behind the current send). */
async function send(img = currentImage()) {
  if (!state.connected || !img) return false;
  if (state.sending) {
    state.resendImage = img;
    return true;
  }
  state.sending = true;
  state.resendImage = null;
  state.userDisconnected = false;
  setError(el.sendError, "");
  el.progressText.dataset.keep = "1";
  setProgress(0, H);
  el.progressBar.classList.add("is-live");
  renderControls();
  let ok = false;
  let lastDone = 0;
  let lastTotal = H;
  let summary = null;
  const started = performance.now();
  try {
    summary = await state.sketcher.sendImage(toImageData(img), {
      mode: el.transferMode.value,
      onProgress: (done, total) => {
        lastDone = done;
        lastTotal = total;
        setProgress(done, total);
      },
    });
    ok = true;
  } catch (err) {
    if (!state.userDisconnected) setError(el.sendError, `Sending stopped: ${friendlyError(err)}`);
  } finally {
    state.sending = false;
    el.progressBar.classList.remove("is-live");
    el.progressText.textContent = ok
      ? sentText(lastDone, lastTotal, summary, performance.now() - started)
      : state.userDisconnected
        ? `Sending cancelled at ${lastDone}/${lastTotal}`
        : `Stopped at ${lastDone}/${lastTotal}`;
    state.userDisconnected = false;
    renderControls();
  }
  const next = state.resendImage;
  state.resendImage = null;
  if (ok && next && state.connected) await send(next);
  return ok;
}

function sentText(done, total, summary, elapsed) {
  const seconds = ((summary?.ms ?? elapsed) / 1000).toFixed(1);
  const missed = summary?.timeouts || 0;
  const lines = missed === 1 ? "line" : "lines";
  return `Sent ${done}/${total} in ${seconds} s` + (missed ? ` · projector didn't confirm ${missed} ${lines}` : "");
}

/** Something new is in the preview: clear the "sent" text so it doesn't lie. */
function previewChanged() {
  delete el.progressText.dataset.keep;
  el.progressBar.style.width = "0%";
  renderPreview();
}

// ---------- gallery ----------

const thumbQueue = [];
let thumbsActive = 0;
const THUMB_CONCURRENCY = 3;

function pumpThumbs() {
  while (thumbsActive < THUMB_CONCURRENCY && thumbQueue.length) {
    const { entry, canvas } = thumbQueue.shift();
    thumbsActive++;
    renderDrawing(entry)
      .then((img) => {
        canvas.getContext("2d").putImageData(toImageData(img), 0, 0);
        canvas.closest(".tile")?.classList.add("is-ready");
      })
      .catch(() => canvas.closest(".tile")?.classList.add("is-broken"))
      .finally(() => {
        thumbsActive--;
        pumpThumbs();
      });
  }
}

const thumbObserver = new IntersectionObserver(
  (items) => {
    for (const item of items) {
      if (!item.isIntersecting) continue;
      thumbObserver.unobserve(item.target);
      const entry = state.entryById.get(item.target.dataset.id);
      if (entry) thumbQueue.push({ entry, canvas: item.target.querySelector("canvas") });
    }
    pumpThumbs();
  },
  { rootMargin: "300px 0px" },
);

function buildGallery() {
  state.entryById = new Map(state.entries.map((e) => [e.id, e]));
  const frag = document.createDocumentFragment();
  for (const entry of state.entries) {
    const li = document.createElement("li");
    li.dataset.id = entry.id;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "tile";
    btn.dataset.id = entry.id;
    btn.setAttribute("aria-pressed", "false");
    const canvas = document.createElement("canvas");
    canvas.width = W;
    canvas.height = H;
    canvas.setAttribute("aria-hidden", "true");
    const title = document.createElement("span");
    title.className = "tile-title";
    title.textContent = entry.title;
    btn.append(canvas, title);
    const n = stepCount(entry);
    if (entry.kind === "steps" && n > 1) {
      const badge = document.createElement("span");
      badge.className = "tile-badge";
      badge.textContent = `${n} steps`;
      btn.append(badge);
    }
    li.append(btn);
    frag.append(li);
    thumbObserver.observe(btn);
  }
  el.gallery.replaceChildren(frag);

  const cats = ["All", ...new Set(state.entries.map((e) => e.category).filter(Boolean))];
  el.categories.replaceChildren(
    ...cats.map((c) => {
      const b = document.createElement("button");
      b.type = "button";
      b.className = "chip";
      b.textContent = c;
      b.dataset.category = c;
      b.setAttribute("aria-pressed", String(c === state.category));
      return b;
    }),
  );
  filterGallery();
}

function filterGallery() {
  const q = el.search.value.trim().toLowerCase();
  let shown = 0;
  for (const li of el.gallery.children) {
    const entry = state.entryById.get(li.dataset.id);
    const inCat = state.category === "All" || entry.category === state.category;
    const hay = `${entry.title} ${entry.category} ${entry.id}`.toLowerCase();
    const match = inCat && (!q || hay.includes(q));
    li.hidden = !match;
    if (match) shown++;
  }
  for (const b of el.categories.children) b.setAttribute("aria-pressed", String(b.dataset.category === state.category));
  el.galleryStatus.textContent =
    shown === state.entries.length
      ? `${shown} pictures`
      : shown
        ? `${shown} of ${state.entries.length} pictures`
        : "No pictures match. Try another word!";
}

/** Pixels of a tile's finished thumbnail (the whole picture), or null. */
function tilePixels(id) {
  const tile = el.gallery.querySelector(`.tile.is-ready[data-id="${CSS.escape(id)}"]`);
  return tile ? tile.querySelector("canvas").getContext("2d").getImageData(0, 0, W, H) : null;
}

async function selectEntry(entry) {
  for (const b of el.gallery.querySelectorAll(".tile")) b.setAttribute("aria-pressed", String(b.dataset.id === entry.id));
  const step = isSteps(entry) ? 0 : null;
  // A whole picture whose thumbnail is already drawn needs no second render.
  const ready = step === null ? tilePixels(entry.id) : null;
  if (ready) {
    state.renderToken++;
    state.pending = null;
    state.sel = { entry, step, image: ready };
    setError(el.sendError, "");
    previewChanged();
    return;
  }
  state.sel = { entry, step, image: null };
  previewChanged();
  await showDrawing(entry, step, { autoSend: false });
}

/**
 * Render a gallery drawing and only then make it current: the step label,
 * the preview and what Send sends always change together. If the person
 * moved on (another picture, step or tab) the result is dropped.
 */
async function showDrawing(entry, step, { autoSend }) {
  const token = ++state.renderToken;
  state.pending = { entry, step };
  renderControls();
  let img;
  try {
    img = await renderDrawing(entry, step);
  } catch (err) {
    if (token === state.renderToken) {
      state.pending = null;
      setError(el.sendError, `Couldn't draw that picture: ${friendlyError(err)}`);
      renderPreview();
    }
    return;
  }
  if (token !== state.renderToken) return;
  state.pending = null;
  state.sel = { entry, step, image: img };
  setError(el.sendError, "");
  previewChanged();
  if (autoSend && state.connected && state.tab === "gallery") await send(img);
}

function goToStep(step) {
  const entry = state.sel.entry;
  if (!isSteps(entry)) return;
  const n = stepCount(entry);
  if (step !== null) step = Math.max(0, Math.min(n - 1, step));
  const shown = state.pending ? state.pending.step : state.sel.step;
  if (step === shown) return;
  return showDrawing(entry, step, { autoSend: true });
}

function stepBy(delta) {
  const n = stepCount(state.sel.entry);
  // Count from the step on its way, so quick double presses move two steps.
  const cur = state.pending ? state.pending.step : state.sel.step;
  const next = cur === null ? (delta > 0 ? 0 : n - 1) : cur + delta;
  return goToStep(next);
}

function onProjectorButton(action) {
  // The projector's own arrows move through the steps of the drawing on screen.
  if (state.tab !== "gallery" || !isSteps(state.sel.entry)) return;
  if (action === "next") stepBy(1);
  else if (action === "prev") stepBy(-1);
}

async function initGallery() {
  try {
    state.entries = await loadManifest();
    buildGallery();
  } catch (err) {
    el.galleryStatus.textContent = `Couldn't load the pictures: ${friendlyError(err)}`;
  }
}

// ---------- my picture ----------

async function decodeImage(file) {
  if (!file || !file.type.startsWith("image/")) throw new Error("That file isn't a picture");
  if ("createImageBitmap" in window) {
    try {
      return await createImageBitmap(file);
    } catch {
      // Fall back to an <img> below (some formats, e.g. SVG, need it).
    }
  }
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.src = url;
    await img.decode();
    return img;
  } finally {
    URL.revokeObjectURL(url);
  }
}

// Longest side kept from an uploaded picture; bounds memory and resample time.
const MAX_SOURCE = 2048;

/** Decoded picture to plain RGBA pixels at full resolution (longest side capped). */
function toPixels(bitmap) {
  const w0 = bitmap.naturalWidth || bitmap.width;
  const h0 = bitmap.naturalHeight || bitmap.height;
  if (!(w0 > 0 && h0 > 0)) throw new Error("That picture has no size");
  const scale = Math.min(1, MAX_SOURCE / Math.max(w0, h0));
  const w = Math.max(1, Math.round(w0 * scale));
  const h = Math.max(1, Math.round(h0 * scale));
  const canvas = document.createElement("canvas");
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext("2d", { willReadFrequently: true });
  ctx.imageSmoothingQuality = "high";
  ctx.drawImage(bitmap, 0, 0, w, h);
  const { data } = ctx.getImageData(0, 0, w, h);
  if (typeof bitmap.close === "function") bitmap.close();
  return { width: w, height: h, data };
}

const LEVEL_LABELS = { line: "Line strength", bw: "Darkness", outline: "Detail" };

function readOptions() {
  const how = el.panelMine.querySelector('input[name="placement"]:checked').value;
  const mode = el.panelMine.querySelector('input[name="mode"]:checked').value;
  const raw = Number(el.level.value);
  const min = Number(el.level.min);
  const max = Number(el.level.max);
  // Outline slider reads as "more detail" to the right, so flip it.
  const level = mode === "outline" ? 255 - raw : raw;
  // Line strength 0..100 from the same slider (middle = 50).
  const strength = ((raw - min) / (max - min)) * 100;
  return { how, mode, level, strength, bold: el.bold.checked, invert: el.invert.checked };
}

function rebuildMine() {
  const opts = readOptions();
  show(el.levelRow, opts.mode !== "color");
  show(el.boldRow, opts.mode === "line");
  el.levelLabel.textContent = LEVEL_LABELS[opts.mode] || "";
  const src = state.mine.source;
  if (!src) return;
  const p = placement(src.width, src.height, opts.how);
  // The resample is the slow part; redo it only for a new picture or placement.
  if (!state.mine.down || state.mine.downHow !== opts.how) {
    state.mine.down = areaDownscale(src, p, W, H);
    state.mine.downHow = opts.how;
  }
  const { image, dark } = state.mine.down;
  let out;
  if (opts.mode === "line") {
    out = lineArtFromDark(dark, W, H, opts);
    if (opts.invert) out = invert(out);
  } else {
    const region = { x: p.dx, y: p.dy, width: p.dw, height: p.dh };
    out = processImage(image, { ...opts, region });
  }
  state.mine.image = new ImageData(new Uint8ClampedArray(out.data), W, H);
  previewChanged();
}

/** The My picture controls as saved-picture settings. */
function readSettings() {
  const o = readOptions();
  return normalizeSettings({ style: o.mode, level: Number(el.level.value), bold: o.bold, fit: o.how, invert: o.invert });
}

/** Put saved settings back into the My picture controls. */
function applySettings(settings) {
  const s = normalizeSettings(settings);
  el.panelMine.querySelector(`input[name="placement"][value="${s.fit}"]`).checked = true;
  el.panelMine.querySelector(`input[name="mode"][value="${s.style}"]`).checked = true;
  el.level.value = String(s.level);
  el.bold.checked = s.bold;
  el.invert.checked = s.invert;
}

/** Make a decoded picture the current one and draw it. */
function showMine(source, name, savedId, settings) {
  state.mine.source = source;
  state.mine.down = null;
  state.mine.name = name;
  state.mine.savedId = savedId;
  if (settings) applySettings(settings);
  setTab("mine");
  rebuildMine();
  markSaved();
}

async function useFile(file) {
  // Only the newest picture counts: a slow decode of an earlier, bigger
  // photo must not replace it or switch tabs afterwards.
  const token = ++state.uploadToken;
  setError(el.uploadError, "");
  flushPersist();
  try {
    const [bitmap, hash] = await Promise.all([decodeImage(file), contentHash(file)]);
    const source = toPixels(bitmap);
    if (token !== state.uploadToken) return;
    const key = fileKey(file);
    // The same file again: reuse its saved copy and settings instead of a duplicate.
    const existing = await findPicture({ hash, fileKey: key }).catch(() => null);
    if (token !== state.uploadToken) return;
    if (existing) {
      showMine(source, existing.name, existing.id, existing.settings);
      return;
    }
    showMine(source, file.name || "Pasted picture", null, null);
    saveCurrent(token, { hash, fileKey: key });
  } catch (err) {
    if (token !== state.uploadToken) return;
    setError(el.uploadError, `Couldn't open that picture: ${friendlyError(err)}`);
  }
}

// ---------- saved pictures ----------

const PERSIST_DELAY = 500;
// Settings change waiting to be written: { id, image, settings, timer }.
let persist = null;

function storageMessage(err, what = "save this picture") {
  const full = err && err.name === "QuotaExceededError";
  return full
    ? `Couldn't ${what}: this browser's storage is full. Delete some saved pictures to make room. The picture still works for now.`
    : `Couldn't ${what} in this browser (${friendlyError(err)}). The picture still works for now.`;
}

/** A small PNG data URL of a 160x128 picture, for the saved grid. */
function thumbOf(image) {
  const c = document.createElement("canvas");
  c.width = W;
  c.height = H;
  c.getContext("2d").putImageData(toImageData(image), 0, 0);
  return c.toDataURL("image/png");
}

/** The decoded (size-capped) source pixels as a PNG or JPEG blob. */
function encodeSource(source) {
  const { type, quality } = pickFormat({
    width: source.width,
    height: source.height,
    transparent: hasTransparency(source.data),
  });
  const c = document.createElement("canvas");
  c.width = source.width;
  c.height = source.height;
  c.getContext("2d").putImageData(new ImageData(new Uint8ClampedArray(source.data), source.width, source.height), 0, 0);
  return new Promise((resolve, reject) => {
    c.toBlob((blob) => (blob ? resolve(blob) : reject(new Error("the picture couldn't be packed"))), type, quality);
  });
}

/** Save the picture that was just uploaded. Settings changed meanwhile are written afterwards. */
async function saveCurrent(token, ids) {
  const settings = readSettings();
  const thumb = thumbOf(state.mine.image);
  const name = state.mine.name;
  try {
    const blob = await encodeSource(state.mine.source);
    const id = await savePicture({ name, blob, thumb, settings, ...ids });
    setError(el.savedError, "");
    askPersistentStorage();
    if (token === state.uploadToken) {
      state.mine.savedId = id;
      if (!sameSettings(settings, readSettings())) schedulePersist();
    }
    await refreshSaved();
  } catch (err) {
    setError(el.savedError, storageMessage(err));
  }
}

// Ask once that saved pictures are not evicted. Chromium grants or declines
// silently; other browsers (Firefox) may prompt, so only ask where Web
// Bluetooth exists.
function askPersistentStorage() {
  if (state.persistAsked || !navigator.bluetooth || !navigator.storage?.persist) return;
  state.persistAsked = true;
  navigator.storage.persist().then(
    (granted) => addLog(granted ? "Saved pictures are kept (persistent storage granted)" : "Persistent storage not granted"),
    () => {},
  );
}

function schedulePersist() {
  const id = state.mine.savedId;
  if (!id || !state.mine.image) return;
  if (persist) clearTimeout(persist.timer);
  persist = { id, image: state.mine.image, settings: readSettings() };
  persist.timer = setTimeout(flushPersist, PERSIST_DELAY);
}

/** Write a waiting settings change now (before another picture takes over). */
function flushPersist() {
  if (!persist) return;
  const { id, image, settings, timer } = persist;
  persist = null;
  clearTimeout(timer);
  const thumb = thumbOf(image);
  updateSettings(id, settings, thumb)
    .then(() => {
      const img = el.savedGrid.querySelector(`.saved-tile[data-id="${CSS.escape(id)}"] img`);
      if (img) img.src = thumb;
    })
    .catch((err) => setError(el.savedError, storageMessage(err, "remember these settings")));
}

function onMineSettingsChanged() {
  rebuildMine();
  schedulePersist();
}

function markSaved() {
  for (const b of el.savedGrid.querySelectorAll(".saved-tile")) {
    b.setAttribute("aria-pressed", String(b.dataset.id === state.mine.savedId));
  }
}

function renderSaved(records) {
  const frag = document.createDocumentFragment();
  for (const rec of records) {
    const li = document.createElement("li");
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "tile saved-tile";
    btn.dataset.id = rec.id;
    btn.disabled = state.sending;
    const img = document.createElement("img");
    img.alt = "";
    img.width = W;
    img.height = H;
    if (rec.thumb) img.src = rec.thumb;
    const title = document.createElement("span");
    title.className = "tile-title";
    title.textContent = rec.name;
    btn.append(img, title);
    const del = document.createElement("button");
    del.type = "button";
    del.className = "saved-delete";
    del.dataset.deleteId = rec.id;
    del.dataset.name = rec.name;
    del.setAttribute("aria-label", `Delete ${rec.name}`);
    del.title = "Delete";
    del.textContent = "✕";
    del.disabled = state.sending;
    li.append(btn, del);
    frag.append(li);
  }
  el.savedGrid.replaceChildren(frag);
  show(el.savedEmpty, records.length === 0);
  markSaved();
}

async function refreshSaved() {
  try {
    renderSaved(await listPictures());
  } catch (err) {
    show(el.savedEmpty, false);
    setError(el.savedError, `Saved pictures don't work in this browser (${friendlyError(err)}). You can still use pictures, they just won't be kept.`);
  }
}

async function loadSaved(id) {
  const token = ++state.uploadToken;
  setError(el.uploadError, "");
  flushPersist();
  try {
    const rec = await getPicture(id);
    if (token !== state.uploadToken) return;
    if (!rec) {
      await refreshSaved();
      return;
    }
    const source = toPixels(await decodeImage(rec.blob));
    if (token !== state.uploadToken) return;
    showMine(source, rec.name, rec.id, rec.settings);
  } catch (err) {
    if (token !== state.uploadToken) return;
    setError(el.uploadError, `Couldn't open that saved picture: ${friendlyError(err)}`);
  }
}

async function removeSaved(id, name) {
  if (!confirm(`Delete "${name}" from your saved pictures?`)) return;
  if (persist && persist.id === id) {
    clearTimeout(persist.timer);
    persist = null;
  }
  try {
    await deletePicture(id);
    if (state.mine.savedId === id) state.mine.savedId = null;
    setError(el.savedError, "");
  } catch (err) {
    setError(el.savedError, `Couldn't delete that picture: ${friendlyError(err)}`);
  }
  await refreshSaved();
}

// ---------- make a picture ----------

/**
 * A drawing from the picture maker: the same line drawing conversion as a
 * My picture upload with default settings, so opening the saved copy later
 * gives exactly this picture. Saved automatically.
 */
async function onImaginePicture({ blob, title }) {
  const source = toPixels(await decodeImage(blob));
  const s = DEFAULT_SETTINGS;
  const { dark } = areaDownscale(source, placement(source.width, source.height, s.fit), W, H);
  const strength = ((s.level - LEVEL_MIN) / (LEVEL_MAX - LEVEL_MIN)) * 100;
  const out = lineArtFromDark(dark, W, H, { strength, bold: s.bold });
  state.imagine = { image: new ImageData(new Uint8ClampedArray(out.data), W, H), title };
  if (state.tab === "imagine") previewChanged();
  return { saveProblem: await saveImagined(blob, title, state.imagine.image) };
}

/** Save a drawing; resolves to null, or a short note for the result panel when it couldn't be kept. */
async function saveImagined(blob, name, image) {
  try {
    const hash = await contentHash(blob);
    await savePicture({ name, blob, thumb: thumbOf(image), settings: DEFAULT_SETTINGS, hash });
    setError(el.savedError, "");
    askPersistentStorage();
    await refreshSaved();
    return null;
  } catch (err) {
    setError(el.savedError, storageMessage(err));
    addLog(`Couldn't save "${name}": ${friendlyError(err)}`);
    return `Grown-ups: ${storageMessage(err, "keep this drawing")}`;
  }
}

/** "Show it!": connect first if needed (this runs inside the tap), then send. */
async function showImagined() {
  const img = state.imagine.image;
  if (!img) return { ok: false };
  // send() only queues behind a transfer that is running; say so instead of claiming success.
  if (state.sending) return { ok: false, message: "The projector is busy. Try again in a moment!" };
  if (!state.connected) {
    const problem = supportProblem();
    if (problem) return { ok: false, message: problem };
    if (!(await connectProjector())) return { ok: false };
  }
  return { ok: await send(img) };
}

// ---------- tabs ----------

let imagine = null;

function setTab(tab) {
  state.tab = tab;
  el.tabGallery.setAttribute("aria-selected", String(tab === "gallery"));
  el.tabMine.setAttribute("aria-selected", String(tab === "mine"));
  el.tabImagine.setAttribute("aria-selected", String(tab === "imagine"));
  show(el.panelGallery, tab === "gallery");
  show(el.panelMine, tab === "mine");
  show(el.panelImagine, tab === "imagine");
  if (tab !== "imagine") imagine?.leave();
  previewChanged();
}

// ---------- wiring ----------

function wire() {
  el.connectBtn.addEventListener("click", onConnectClick);
  el.autoHintClose.addEventListener("click", () => {
    show(el.autoHint, false);
    writeStore(HINT_KEY, "1");
  });
  el.sendBtn.addEventListener("click", () => send());
  el.brightness.addEventListener("change", onBrightness);
  el.stepPrev.addEventListener("click", () => stepBy(-1));
  el.stepNext.addEventListener("click", () => stepBy(1));
  el.stepWhole.addEventListener("click", () => {
    const cur = state.pending ? state.pending.step : state.sel.step;
    goToStep(cur === null ? 0 : null);
  });

  el.tabGallery.addEventListener("click", () => setTab("gallery"));
  el.tabMine.addEventListener("click", () => setTab("mine"));
  el.tabImagine.addEventListener("click", () => setTab("imagine"));

  el.search.addEventListener("input", filterGallery);
  el.categories.addEventListener("click", (e) => {
    const b = e.target.closest("button[data-category]");
    if (!b) return;
    state.category = b.dataset.category;
    filterGallery();
  });
  el.gallery.addEventListener("click", (e) => {
    const b = e.target.closest(".tile");
    if (!b || state.sending) return;
    const entry = state.entryById.get(b.dataset.id);
    if (entry) selectEntry(entry);
  });

  el.fileInput.addEventListener("change", () => {
    const f = el.fileInput.files && el.fileInput.files[0];
    if (f) useFile(f);
    el.fileInput.value = "";
  });
  for (const type of ["dragenter", "dragover"]) {
    el.dropzone.addEventListener(type, (e) => {
      e.preventDefault();
      el.dropzone.classList.add("is-over");
    });
  }
  el.dropzone.addEventListener("dragleave", () => el.dropzone.classList.remove("is-over"));
  el.dropzone.addEventListener("drop", (e) => {
    e.preventDefault();
    el.dropzone.classList.remove("is-over");
    const f = [...(e.dataTransfer?.files || [])].find((x) => x.type.startsWith("image/"));
    if (f) useFile(f);
    else setError(el.uploadError, "Drop a picture file (JPG, PNG, …)");
  });
  // Dropping anywhere else shouldn't navigate away from the app.
  window.addEventListener("dragover", (e) => e.preventDefault());
  window.addEventListener("drop", (e) => e.preventDefault());
  document.addEventListener("paste", (e) => {
    if (state.sending) return;
    const item = [...(e.clipboardData?.items || [])].find((i) => i.type.startsWith("image/"));
    if (!item) return;
    e.preventDefault();
    useFile(item.getAsFile());
  });
  el.panelMine.addEventListener("change", (e) => {
    if (e.target.matches('input[name="placement"], input[name="mode"], #invert, #bold, #level')) onMineSettingsChanged();
  });
  el.level.addEventListener("input", onMineSettingsChanged);
  el.savedGrid.addEventListener("click", (e) => {
    if (state.sending) return;
    const del = e.target.closest("button[data-delete-id]");
    if (del) {
      removeSaved(del.dataset.deleteId, del.dataset.name);
      return;
    }
    const tile = e.target.closest(".saved-tile");
    if (tile) loadSaved(tile.dataset.id);
  });
  // Leaving the page: write a settings change that is still waiting.
  window.addEventListener("pagehide", flushPersist);
}

function init() {
  const problem = supportProblem();
  setError(el.supportBanner, problem);
  wire();
  initTroubleshooting();
  renderConnection();
  renderPreview();
  rebuildMine();
  initGallery();
  refreshSaved();
  imagine = initImagine({ onPicture: onImaginePicture, onShow: showImagined });
  autoConnect();
}

init();
