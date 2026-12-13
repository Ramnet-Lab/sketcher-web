import { test } from "node:test";
import assert from "node:assert/strict";
import {
  createImage,
  placement,
  flattenOnWhite,
  luminance,
  threshold,
  outline,
  invert,
  processImage,
  TARGET_WIDTH,
  TARGET_HEIGHT,
} from "../src/image-tools.js";

const px = (img, x, y) => Array.from(img.data.slice((y * img.width + x) * 4, (y * img.width + x) * 4 + 4));

function setPx(img, x, y, rgba) {
  img.data.set(rgba, (y * img.width + x) * 4);
}

test("target size is the projector size", () => {
  assert.equal(TARGET_WIDTH, 160);
  assert.equal(TARGET_HEIGHT, 128);
});

test("createImage fills with white by default", () => {
  const img = createImage(3, 2);
  assert.equal(img.data.length, 3 * 2 * 4);
  assert.ok(img.data instanceof Uint8ClampedArray);
  assert.deepEqual(px(img, 2, 1), [255, 255, 255, 255]);
});

test("placement fit letterboxes a wide picture", () => {
  const p = placement(320, 128, "fit");
  assert.deepEqual([p.sx, p.sy, p.sw, p.sh], [0, 0, 320, 128]);
  assert.equal(p.dw, 160);
  assert.equal(p.dh, 64);
  assert.equal(p.dx, 0);
  assert.equal(p.dy, 32);
});

test("placement fit pillarboxes a tall picture", () => {
  const p = placement(100, 200, "fit");
  assert.equal(p.dh, 128);
  assert.equal(p.dw, 64);
  assert.equal(p.dx, 48);
  assert.equal(p.dy, 0);
});

test("placement crop fills the canvas and trims the long side", () => {
  const p = placement(320, 128, "crop");
  assert.deepEqual([p.dx, p.dy, p.dw, p.dh], [0, 0, 160, 128]);
  assert.equal(p.sh, 128);
  assert.equal(p.sw, 160);
  assert.equal(p.sx, 80);
  assert.equal(p.sy, 0);
});

test("placement of an exact-size picture is identity for both modes", () => {
  for (const how of ["fit", "crop"]) {
    const p = placement(160, 128, how);
    assert.deepEqual(p, { sx: 0, sy: 0, sw: 160, sh: 128, dx: 0, dy: 0, dw: 160, dh: 128 });
  }
});

test("placement rejects empty sources", () => {
  assert.throws(() => placement(0, 10), RangeError);
});

test("flattenOnWhite turns transparency into white and keeps opaque colour", () => {
  const img = createImage(2, 1, [0, 0, 0, 0]);
  setPx(img, 1, 0, [10, 20, 30, 255]);
  const out = flattenOnWhite(img);
  assert.deepEqual(px(out, 0, 0), [255, 255, 255, 255]);
  assert.deepEqual(px(out, 1, 0), [10, 20, 30, 255]);
  assert.deepEqual(px(img, 0, 0), [0, 0, 0, 0], "input untouched");
});

test("luminance weights green over red over blue", () => {
  const img = createImage(3, 1);
  setPx(img, 0, 0, [255, 0, 0, 255]);
  setPx(img, 1, 0, [0, 255, 0, 255]);
  setPx(img, 2, 0, [0, 0, 255, 255]);
  const l = luminance(img);
  assert.ok(l[1] > l[0] && l[0] > l[2]);
  assert.ok(Math.abs(l[1] - 149.685) < 0.01);
});

test("threshold makes pure black and white pixels", () => {
  const img = createImage(3, 1);
  setPx(img, 0, 0, [20, 20, 20, 255]);
  setPx(img, 1, 0, [200, 200, 200, 255]);
  setPx(img, 2, 0, [127, 127, 127, 255]);
  const out = threshold(img, 128);
  assert.deepEqual(px(out, 0, 0), [0, 0, 0, 255]);
  assert.deepEqual(px(out, 1, 0), [255, 255, 255, 255]);
  assert.deepEqual(px(out, 2, 0), [0, 0, 0, 255]);
  assert.deepEqual(px(threshold(img, 100), 2, 0), [255, 255, 255, 255]);
});

test("outline draws lines on edges and leaves flat areas white", () => {
  // Left half black, right half white: one vertical edge in the middle.
  const img = createImage(20, 10);
  for (let y = 0; y < 10; y++) for (let x = 0; x < 10; x++) setPx(img, x, y, [0, 0, 0, 255]);
  const out = outline(img, 128);
  assert.deepEqual(px(out, 2, 5), [255, 255, 255, 255], "flat black area is white paper");
  assert.deepEqual(px(out, 17, 5), [255, 255, 255, 255], "flat white area is white paper");
  assert.deepEqual(px(out, 9, 5), [0, 0, 0, 255], "edge is a line");
  assert.deepEqual(px(out, 10, 5), [0, 0, 0, 255], "edge is a line");
});

test("outline of a flat image is empty", () => {
  const out = outline(createImage(8, 8, [90, 120, 30, 255]), 10);
  for (let i = 0; i < out.data.length; i += 4) assert.equal(out.data[i], 255);
});

test("outline level controls sensitivity", () => {
  // Faint edge: grey 100 next to grey 140.
  const img = createImage(10, 4, [140, 140, 140, 255]);
  for (let y = 0; y < 4; y++) for (let x = 0; x < 5; x++) setPx(img, x, y, [100, 100, 100, 255]);
  assert.deepEqual(px(outline(img, 250), 4, 2), [255, 255, 255, 255], "high level ignores faint edge");
  assert.deepEqual(px(outline(img, 20), 4, 2), [0, 0, 0, 255], "low level catches faint edge");
});

test("outline finds edges between colours of similar brightness", () => {
  // Yellow next to sky blue: luminance differs by only ~15.
  const img = createImage(10, 4, [135, 206, 235, 255]);
  for (let y = 0; y < 4; y++) for (let x = 0; x < 5; x++) setPx(img, x, y, [255, 215, 0, 255]);
  assert.deepEqual(px(outline(img, 128), 4, 2), [0, 0, 0, 255]);
});

test("outline with a region ignores the letterbox border", () => {
  // Grey picture in rows 2..7 of a white 10x10 canvas, like a fitted wide photo.
  const img = createImage(10, 10);
  for (let y = 2; y < 8; y++) for (let x = 0; x < 10; x++) setPx(img, x, y, [60, 60, 60, 255]);
  assert.deepEqual(px(outline(img, 40), 5, 2), [0, 0, 0, 255], "without region the border is traced");
  const out = outline(img, 40, { x: 0, y: 2, width: 10, height: 6 });
  for (let i = 0; i < out.data.length; i += 4) assert.equal(out.data[i], 255, `pixel ${i / 4} white`);
});

test("outline region still finds edges inside the picture", () => {
  const img = createImage(10, 10);
  for (let y = 2; y < 8; y++) for (let x = 0; x < 5; x++) setPx(img, x, y, [0, 0, 0, 255]);
  const out = outline(img, 128, { x: 0, y: 2.5, width: 10, height: 5 });
  assert.deepEqual(px(out, 4, 4), [0, 0, 0, 255]);
  assert.deepEqual(px(out, 4, 1), [255, 255, 255, 255], "outside region stays paper");
  assert.deepEqual(px(out, 4, 2), [255, 255, 255, 255], "partly covered row is left out");
});

test("invert flips colours and keeps alpha", () => {
  const img = createImage(1, 1, [10, 200, 255, 77]);
  assert.deepEqual(px(invert(img), 0, 0), [245, 55, 0, 77]);
});

test("processImage colour mode only flattens", () => {
  const img = createImage(1, 1, [10, 200, 30, 255]);
  assert.deepEqual(px(processImage(img), 0, 0), [10, 200, 30, 255]);
});

test("processImage bw + invert gives white ink on black", () => {
  const img = createImage(2, 1);
  setPx(img, 0, 0, [0, 0, 0, 255]);
  const out = processImage(img, { mode: "bw", level: 128, invert: true });
  assert.deepEqual(px(out, 0, 0), [255, 255, 255, 255]);
  assert.deepEqual(px(out, 1, 0), [0, 0, 0, 255]);
});

test("processImage keeps size and returns a fresh buffer", () => {
  const img = createImage(160, 128, [50, 60, 70, 255]);
  for (const mode of ["color", "bw", "outline"]) {
    const out = processImage(img, { mode });
    assert.equal(out.width, 160);
    assert.equal(out.height, 128);
    assert.equal(out.data.length, 160 * 128 * 4);
    assert.notEqual(out.data, img.data);
  }
});
