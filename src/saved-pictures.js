// "Saved pictures": every uploaded picture is kept in this browser (IndexedDB)
// with the settings last used for it, so it never has to be uploaded again.
// The pure helpers at the top run in Node tests; the storage functions need a
// browser and reject with an Error when IndexedDB is missing or full.

const DB_NAME = "sketcher";
const DB_VERSION = 1;
const STORE = "pictures";

export const STYLES = Object.freeze(["line", "color", "bw", "outline"]);
export const FITS = Object.freeze(["fit", "crop"]);
export const LEVEL_MIN = 10;
export const LEVEL_MAX = 245;
export const DEFAULT_SETTINGS = Object.freeze({ style: "line", level: 128, bold: false, fit: "fit", invert: false });

// Pictures with a longest side up to this are stored as PNG (small and exact).
const SMALL_SIDE = 512;

/** Settings from anything (an old record, a form) to a valid { style, level, bold, fit, invert }. */
export function normalizeSettings(s) {
  const o = s && typeof s === "object" ? s : {};
  const level = Math.round(Number(o.level));
  return {
    style: STYLES.includes(o.style) ? o.style : DEFAULT_SETTINGS.style,
    level: Number.isFinite(level) ? Math.min(LEVEL_MAX, Math.max(LEVEL_MIN, level)) : DEFAULT_SETTINGS.level,
    bold: o.bold === true,
    fit: FITS.includes(o.fit) ? o.fit : DEFAULT_SETTINGS.fit,
    invert: o.invert === true,
  };
}

/** True when two settings objects mean the same thing. */
export function sameSettings(a, b) {
  const x = normalizeSettings(a);
  const y = normalizeSettings(b);
  return Object.keys(x).every((k) => x[k] === y[k]);
}

/** Identity of an uploaded file without reading it: name + size + lastModified. */
export function fileKey(file) {
  if (!file) return "";
  return `${file.name || ""}|${file.size ?? ""}|${file.lastModified ?? ""}`;
}

/** True if any pixel of RGBA data is not fully opaque. */
export function hasTransparency(data) {
  for (let i = 3; i < data.length; i += 4) if (data[i] < 255) return true;
  return false;
}

/** How to store a picture: PNG if it has transparency or is small, else JPEG at 0.92. */
export function pickFormat({ width, height, transparent }) {
  if (transparent || Math.max(width, height) <= SMALL_SIDE) return { type: "image/png", quality: undefined };
  return { type: "image/jpeg", quality: 0.92 };
}

/** Records newest first (createdAt, then id so the order is stable). */
export function newestFirst(records) {
  return [...records].sort((a, b) => (b.createdAt - a.createdAt) || String(b.id).localeCompare(String(a.id)));
}

// ---------- IndexedDB ----------

let dbPromise = null;

function reqDone(req) {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

function txDone(tx) {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error || new Error("Saving was cancelled"));
  });
}

function openDb() {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    if (typeof indexedDB === "undefined" || !indexedDB) {
      reject(new Error("This browser can't save pictures"));
      return;
    }
    let req;
    try {
      req = indexedDB.open(DB_NAME, DB_VERSION);
    } catch (err) {
      reject(err);
      return;
    }
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE)) {
        const store = db.createObjectStore(STORE, { keyPath: "id" });
        store.createIndex("hash", "hash");
        store.createIndex("fileKey", "fileKey");
      }
    };
    req.onsuccess = () => {
      const db = req.result;
      // Another tab upgrading the database: let it, and reopen next time.
      db.onversionchange = () => {
        db.close();
        dbPromise = null;
      };
      resolve(db);
    };
    req.onerror = () => reject(req.error);
    req.onblocked = () => reject(new Error("Saved pictures are busy in another tab"));
  });
  // A failed open may work later (e.g. after storage is freed).
  dbPromise.catch(() => (dbPromise = null));
  return dbPromise;
}

async function store(mode) {
  const db = await openDb();
  const tx = db.transaction(STORE, mode);
  return { tx, store: tx.objectStore(STORE) };
}

function newId() {
  const rnd = globalThis.crypto?.randomUUID?.() || Math.random().toString(36).slice(2);
  return `${Date.now().toString(36)}-${rnd}`;
}

/** SHA-256 of a file's bytes as hex, or "" where crypto.subtle is unavailable. */
export async function contentHash(file) {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle || !file) return "";
  try {
    const buf = await subtle.digest("SHA-256", await file.arrayBuffer());
    return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
  } catch {
    return "";
  }
}

/** All saved pictures, newest first. */
export async function listPictures() {
  const { store: s } = await store("readonly");
  return newestFirst(await reqDone(s.getAll()));
}

/** One saved picture, or null. */
export async function getPicture(id) {
  const { store: s } = await store("readonly");
  return (await reqDone(s.get(id))) || null;
}

/** An already saved copy of the same file (same content hash, or same name + size + date), or null. */
export async function findPicture({ hash = "", fileKey: key = "" } = {}) {
  const { store: s } = await store("readonly");
  if (hash) {
    const hit = await reqDone(s.index("hash").get(hash));
    if (hit) return hit;
  }
  if (key) {
    const hit = await reqDone(s.index("fileKey").get(key));
    if (hit) return hit;
  }
  return null;
}

/**
 * Save a picture: { name, blob, thumb, settings, hash, fileKey }. If the same
 * file is already saved, that record is kept and its id returned.
 * Resolves to the id.
 */
export async function savePicture({ name, blob, thumb, settings, hash = "", fileKey: key = "" }) {
  const existing = await findPicture({ hash, fileKey: key });
  if (existing) return existing.id;
  const now = Date.now();
  const record = {
    id: newId(),
    name: name || "My picture",
    createdAt: now,
    updatedAt: now,
    blob,
    thumb: thumb || "",
    settings: normalizeSettings(settings),
    hash,
    fileKey: key,
  };
  const { tx, store: s } = await store("readwrite");
  s.put(record);
  await txDone(tx);
  return record.id;
}

/** Remember new settings (and optionally a new thumbnail) for a saved picture. Missing ids are ignored. */
export async function updateSettings(id, settings, thumb) {
  const { tx, store: s } = await store("readwrite");
  const record = await reqDone(s.get(id));
  if (record) {
    record.settings = normalizeSettings(settings);
    if (thumb) record.thumb = thumb;
    record.updatedAt = Date.now();
    s.put(record);
  }
  await txDone(tx);
  return Boolean(record);
}

/** Forget a saved picture. */
export async function deletePicture(id) {
  const { tx, store: s } = await store("readwrite");
  s.delete(id);
  await txDone(tx);
}
