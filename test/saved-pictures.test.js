import { test } from "node:test";
import assert from "node:assert/strict";
import {
  DEFAULT_SETTINGS,
  contentHash,
  fileKey,
  hasTransparency,
  newestFirst,
  normalizeSettings,
  pickFormat,
  sameSettings,
} from "../src/saved-pictures.js";

test("normalizeSettings fills defaults and rejects junk", () => {
  assert.deepEqual(normalizeSettings(undefined), DEFAULT_SETTINGS);
  assert.deepEqual(normalizeSettings("nope"), DEFAULT_SETTINGS);
  assert.deepEqual(
    normalizeSettings({ style: "sparkle", level: "abc", bold: "yes", fit: "stretch", invert: 1 }),
    DEFAULT_SETTINGS,
  );
  assert.deepEqual(normalizeSettings({ style: "outline", level: 200, bold: true, fit: "crop", invert: true }), {
    style: "outline",
    level: 200,
    bold: true,
    fit: "crop",
    invert: true,
  });
});

test("normalizeSettings clamps and rounds the level", () => {
  assert.equal(normalizeSettings({ level: 0 }).level, 10);
  assert.equal(normalizeSettings({ level: 999 }).level, 245);
  assert.equal(normalizeSettings({ level: "77.6" }).level, 78);
});

test("sameSettings compares normalised values", () => {
  assert.equal(sameSettings({}, DEFAULT_SETTINGS), true);
  assert.equal(sameSettings({ level: "128" }, { level: 128 }), true);
  assert.equal(sameSettings({ bold: true }, { bold: false }), false);
});

test("fileKey uses name, size and lastModified", () => {
  assert.equal(fileKey({ name: "a.png", size: 10, lastModified: 5 }), "a.png|10|5");
  assert.notEqual(fileKey({ name: "a.png", size: 10, lastModified: 5 }), fileKey({ name: "a.png", size: 11, lastModified: 5 }));
  assert.equal(fileKey(null), "");
});

test("hasTransparency looks at alpha only", () => {
  assert.equal(hasTransparency(new Uint8ClampedArray([0, 0, 0, 255, 9, 9, 9, 255])), false);
  assert.equal(hasTransparency(new Uint8ClampedArray([0, 0, 0, 255, 9, 9, 9, 254])), true);
});

test("pickFormat: PNG for transparent or small, JPEG 0.92 for big photos", () => {
  assert.deepEqual(pickFormat({ width: 2048, height: 1536, transparent: true }), { type: "image/png", quality: undefined });
  assert.equal(pickFormat({ width: 400, height: 200, transparent: false }).type, "image/png");
  assert.equal(pickFormat({ width: 512, height: 512, transparent: false }).type, "image/png");
  assert.deepEqual(pickFormat({ width: 513, height: 100, transparent: false }), { type: "image/jpeg", quality: 0.92 });
});

test("newestFirst sorts by createdAt descending without changing the input", () => {
  const recs = [
    { id: "a", createdAt: 1 },
    { id: "c", createdAt: 3 },
    { id: "b", createdAt: 3 },
  ];
  assert.deepEqual(newestFirst(recs).map((r) => r.id), ["c", "b", "a"]);
  assert.deepEqual(recs.map((r) => r.id), ["a", "c", "b"]);
});

test("contentHash is the SHA-256 hex of the bytes", async () => {
  const file = new Blob([new TextEncoder().encode("abc")]);
  assert.equal(await contentHash(file), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  assert.equal(await contentHash(null), "");
});
