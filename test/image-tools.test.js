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
  areaDownscale,
  lineArt,
  lineArtFromDark,
  lineThreshold,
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

// ---------- area downscale and line drawing ----------

const identity = (w, h, dw, dh) => ({ sx: 0, sy: 0, sw: w, sh: h, dx: 0, dy: 0, dw, dh });
const isBlack = (img, x, y) => img.data[(y * img.width + x) * 4] === 0;

test("areaDownscale averages a 2x2 checker into 50% grey", () => {
  const img = createImage(2, 2);
  setPx(img, 0, 0, [0, 0, 0, 255]);
  setPx(img, 1, 1, [0, 0, 0, 255]);
  const { image, dark } = areaDownscale(img, identity(2, 2, 1, 1), 1, 1);
  const [r, g, b, a] = px(image, 0, 0);
  for (const v of [r, g, b]) assert.ok(Math.abs(v - 127.5) <= 0.5, `got ${v}`);
  assert.equal(a, 255);
  assert.ok(Math.abs(dark[0] - 0.5) < 1e-6);
});

test("areaDownscale is exact for non-integer ratios", () => {
  // 3 source pixels (black, white, black) onto 2: each destination pixel covers 1.5 source pixels.
  const img = createImage(3, 1);
  setPx(img, 0, 0, [0, 0, 0, 255]);
  setPx(img, 2, 0, [0, 0, 0, 255]);
  const { image, dark } = areaDownscale(img, identity(3, 1, 2, 1), 2, 1);
  // Left: 1 black + 0.5 white over 1.5 -> 85.
  assert.equal(px(image, 0, 0)[0], 85);
  assert.equal(px(image, 1, 0)[0], 85);
  assert.ok(Math.abs(dark[0] - 2 / 3) < 1e-6);
});

test("areaDownscale keeps letterbox area white and treats transparency as white", () => {
  const img = createImage(320, 128, [0, 0, 0, 255]); // black, wide: letterboxed top and bottom
  setPx(img, 0, 0, [0, 0, 0, 0]);
  const { image, dark } = areaDownscale(img, placement(320, 128, "fit"));
  assert.deepEqual(px(image, 80, 0), [255, 255, 255, 255]);
  assert.deepEqual(px(image, 80, 31), [255, 255, 255, 255]);
  assert.deepEqual(px(image, 80, 64), [0, 0, 0, 255]);
  assert.deepEqual(px(image, 80, 127), [255, 255, 255, 255]);
  assert.equal(dark[0], 0);
  assert.equal(dark[64 * 160 + 80], 1);
  // The transparent corner pixel is one quarter of destination (0, 32).
  assert.equal(px(image, 0, 32)[0], 64);
  assert.ok(Math.abs(dark[32 * 160] - 0.75) < 1e-6);
});

test("areaDownscale gives a partly covered edge pixel a white share", () => {
  const img = createImage(10, 10, [0, 0, 0, 255]);
  const place = { sx: 0, sy: 0, sw: 10, sh: 10, dx: 0.5, dy: 0, dw: 2, dh: 2 };
  const { image, dark } = areaDownscale(img, place, 3, 2);
  assert.equal(px(image, 0, 0)[0], 128); // half covered by black
  assert.equal(px(image, 1, 0)[0], 0);
  assert.equal(px(image, 2, 0)[0], 128);
  assert.ok(Math.abs(dark[0] - 0.5) < 1e-6);
});

function lineSource() {
  // A coloring page sized source: white with a 1-px vertical line and a 2-px diagonal.
  const n = 1254;
  const img = createImage(n, n);
  for (let y = 100; y < 1150; y++) setPx(img, 600, y, [0, 0, 0, 255]);
  for (let y = 100; y < 1150; y++) {
    setPx(img, y - 50, y, [0, 0, 0, 255]);
    setPx(img, y - 49, y, [0, 0, 0, 255]);
  }
  return img;
}

function blackInBand(out, y, x0, x1) {
  for (let x = Math.max(0, x0); x <= Math.min(out.width - 1, x1); x++) if (isBlack(out, x, y)) return true;
  return false;
}

test("lineArt keeps 1-px and 2-px source lines continuous at 10x reduction", () => {
  const src = lineSource();
  const p = placement(src.width, src.height, "fit");
  const out = lineArt(src, p, { strength: 50 });
  const k = p.dw / p.sw;
  const y0 = Math.ceil(p.dy + 100 * k) + 1;
  const y1 = Math.floor(p.dy + 1150 * k) - 1;
  const vx = p.dx + 600.5 * k;
  for (let y = y0; y <= y1; y++) {
    assert.ok(blackInBand(out, y, Math.floor(vx) - 1, Math.floor(vx) + 1), `vertical line gap at row ${y}`);
    const sy = (y + 0.5 - p.dy) / k; // source row at this destination row
    const dx = p.dx + (sy - 49) * k;
    assert.ok(blackInBand(out, y, Math.floor(dx) - 1, Math.floor(dx) + 1), `diagonal gap at row ${y}`);
  }
  // Lines stay thin: no row of the vertical line is more than 2 pixels wide.
  const mid = Math.round((y0 + y1) / 2);
  let width = 0;
  for (let x = Math.floor(vx) - 3; x <= Math.floor(vx) + 3; x++) width += isBlack(out, x, mid) ? 1 : 0;
  assert.ok(width >= 1 && width <= 2, `width ${width}`);
  // Paper stays white.
  assert.equal(isBlack(out, 150, 10), false);
  assert.equal(isBlack(out, 20, 64), false);
});

test("lineArt output is pure black and white at projector size", () => {
  const out = lineArt(lineSource(), placement(1254, 1254, "fit"));
  assert.equal(out.width, 160);
  assert.equal(out.height, 128);
  for (let i = 0; i < out.data.length; i += 4) {
    assert.ok(out.data[i] === 0 || out.data[i] === 255);
    assert.equal(out.data[i + 3], 255);
  }
});

const countBlack = (img) => {
  let n = 0;
  for (let i = 0; i < img.data.length; i += 4) if (img.data[i] === 0) n++;
  return n;
};

test("lineArt bold thickens lines by a pixel each way", () => {
  const src = lineSource();
  const p = placement(src.width, src.height, "fit");
  const thin = lineArt(src, p, { strength: 50 });
  const bold = lineArt(src, p, { strength: 50, bold: true });
  assert.ok(countBlack(bold) > countBlack(thin) * 2);
  for (let i = 0; i < thin.data.length; i += 4) if (thin.data[i] === 0) assert.equal(bold.data[i], 0);
});

test("lineArt strength is monotonic", () => {
  // Grey ramp of dark coverage: every threshold step should only add black.
  const w = 160;
  const h = 128;
  const dark = new Float32Array(w * h);
  for (let p = 0; p < dark.length; p++) dark[p] = ((p * 7919) % 1000) / 1000;
  let prev = -1;
  let prevImg = null;
  for (let s = 0; s <= 100; s += 10) {
    const out = lineArtFromDark(dark, w, h, { strength: s });
    const n = countBlack(out);
    assert.ok(n >= prev, `strength ${s}: ${n} < ${prev}`);
    if (prevImg) for (let i = 0; i < out.data.length; i += 4) if (prevImg.data[i] === 0) assert.equal(out.data[i], 0);
    prev = n;
    prevImg = out;
  }
  assert.ok(lineThreshold(0) > lineThreshold(50) && lineThreshold(50) > lineThreshold(100));
  assert.ok(Math.abs(lineThreshold(0) - 0.35) < 1e-9 && Math.abs(lineThreshold(100) - 0.03) < 1e-9);
});

test("areaDownscale of a 2048 px picture is fast", () => {
  const img = createImage(2048, 2048);
  const t0 = performance.now();
  const { dark } = areaDownscale(img, placement(2048, 2048, "fit"));
  lineArtFromDark(dark, 160, 128);
  const ms = performance.now() - t0;
  assert.ok(ms < 400, `${ms.toFixed(0)} ms`);
});
