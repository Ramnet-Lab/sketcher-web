// Pure pixel helpers for "your own picture". Everything works on plain
// { width, height, data } objects (data is a Uint8ClampedArray of RGBA), so the
// functions run the same in the browser (ImageData) and in Node tests.

export const TARGET_WIDTH = 160;
export const TARGET_HEIGHT = 128;

/** Make a blank image filled with one RGBA colour (default white). */
export function createImage(width, height, rgba = [255, 255, 255, 255]) {
  const data = new Uint8ClampedArray(width * height * 4);
  for (let i = 0; i < data.length; i += 4) {
    data[i] = rgba[0];
    data[i + 1] = rgba[1];
    data[i + 2] = rgba[2];
    data[i + 3] = rgba[3];
  }
  return { width, height, data };
}

/**
 * Where to draw a source picture of srcW x srcH on the target canvas.
 * "fit": whole picture visible, centred, empty margins (letterbox).
 * "crop": canvas filled, picture centred and trimmed on the long side.
 * Returns drawImage arguments: source rect (sx, sy, sw, sh) and destination rect (dx, dy, dw, dh).
 */
export function placement(srcW, srcH, how = "fit", dstW = TARGET_WIDTH, dstH = TARGET_HEIGHT) {
  if (!(srcW > 0 && srcH > 0)) throw new RangeError("source size must be positive");
  if (how === "crop") {
    const scale = Math.max(dstW / srcW, dstH / srcH);
    const sw = dstW / scale;
    const sh = dstH / scale;
    return { sx: (srcW - sw) / 2, sy: (srcH - sh) / 2, sw, sh, dx: 0, dy: 0, dw: dstW, dh: dstH };
  }
  const scale = Math.min(dstW / srcW, dstH / srcH);
  const dw = srcW * scale;
  const dh = srcH * scale;
  return { sx: 0, sy: 0, sw: srcW, sh: srcH, dx: (dstW - dw) / 2, dy: (dstH - dh) / 2, dw, dh };
}

/** Composite onto white so transparent areas become white paper. Returns a new image. */
export function flattenOnWhite(img) {
  const out = new Uint8ClampedArray(img.data.length);
  const d = img.data;
  for (let i = 0; i < d.length; i += 4) {
    const a = d[i + 3] / 255;
    out[i] = d[i] * a + 255 * (1 - a);
    out[i + 1] = d[i + 1] * a + 255 * (1 - a);
    out[i + 2] = d[i + 2] * a + 255 * (1 - a);
    out[i + 3] = 255;
  }
  return { width: img.width, height: img.height, data: out };
}

/** Luminance (0..255) per pixel, Rec. 601 weights. Returns a Float32Array of width*height. */
export function luminance(img) {
  const n = img.width * img.height;
  const out = new Float32Array(n);
  const d = img.data;
  for (let p = 0, i = 0; p < n; p++, i += 4) {
    out[p] = 0.299 * d[i] + 0.587 * d[i + 1] + 0.114 * d[i + 2];
  }
  return out;
}

function fromMask(width, height, isInk) {
  const data = new Uint8ClampedArray(width * height * 4);
  for (let p = 0; p < width * height; p++) {
    const v = isInk(p) ? 0 : 255;
    const i = p * 4;
    data[i] = v;
    data[i + 1] = v;
    data[i + 2] = v;
    data[i + 3] = 255;
  }
  return { width, height, data };
}

/** Black and white: pixels darker than `level` (0..255) become black, the rest white. */
export function threshold(img, level = 128) {
  const lum = luminance(img);
  return fromMask(img.width, img.height, (p) => lum[p] < level);
}

/**
 * Outline for tracing: Sobel edge strength per colour channel; edges stronger
 * than `level` become black lines on white. Lower level = more lines.
 * `region` ({ x, y, width, height }, default whole image) limits the work to
 * where the picture is, so the border of a letterboxed photo is not traced.
 */
export function outline(img, level = 128, region = null) {
  const { width: w, height: h } = img;
  const r = clampRegion(region, w, h);
  // Edge strength is the strongest of the red, green and blue edges, so
  // colours of similar brightness (yellow sun on blue sky) still get a line.
  const d = img.data;
  const strength = new Float32Array(w * h);
  for (let c = 0; c < 3; c++) {
    const at = (x, y) =>
      d[(Math.min(r.y1 - 1, Math.max(r.y0, y)) * w + Math.min(r.x1 - 1, Math.max(r.x0, x))) * 4 + c];
    for (let y = r.y0; y < r.y1; y++) {
      for (let x = r.x0; x < r.x1; x++) {
        const gx =
          -at(x - 1, y - 1) - 2 * at(x - 1, y) - at(x - 1, y + 1) +
          at(x + 1, y - 1) + 2 * at(x + 1, y) + at(x + 1, y + 1);
        const gy =
          -at(x - 1, y - 1) - 2 * at(x, y - 1) - at(x + 1, y - 1) +
          at(x - 1, y + 1) + 2 * at(x, y + 1) + at(x + 1, y + 1);
        // Max possible magnitude is about 1442; scale to 0..255.
        const m = Math.hypot(gx, gy) / 4;
        if (m > strength[y * w + x]) strength[y * w + x] = m;
      }
    }
  }
  // Map the 0..255 slider so the middle gives a sensible amount of lines:
  // level 128 -> edge strength 64.
  const cut = level / 2;
  return fromMask(w, h, (p) => {
    const x = p % w;
    const y = (p - x) / w;
    return x >= r.x0 && x < r.x1 && y >= r.y0 && y < r.y1 && strength[p] > cut;
  });
}

function clampRegion(region, w, h) {
  if (!region) return { x0: 0, y0: 0, x1: w, y1: h };
  // Round inwards so partly covered edge pixels (blended with the margin) are left out.
  const x0 = Math.max(0, Math.ceil(region.x));
  const y0 = Math.max(0, Math.ceil(region.y));
  const x1 = Math.min(w, Math.floor(region.x + region.width));
  const y1 = Math.min(h, Math.floor(region.y + region.height));
  if (x1 <= x0 || y1 <= y0) return { x0: 0, y0: 0, x1: 0, y1: 0 };
  return { x0, y0, x1, y1 };
}

/** Swap light and dark. Alpha is kept. */
export function invert(img) {
  const out = new Uint8ClampedArray(img.data.length);
  const d = img.data;
  for (let i = 0; i < d.length; i += 4) {
    out[i] = 255 - d[i];
    out[i + 1] = 255 - d[i + 1];
    out[i + 2] = 255 - d[i + 2];
    out[i + 3] = d[i + 3];
  }
  return { width: img.width, height: img.height, data: out };
}

/**
 * The full "your picture" pipeline after resizing.
 * options: { mode: "color" | "bw" | "outline", level: 0..255, invert: boolean,
 *            region: where the picture sits (see outline) }
 */
export function processImage(img, { mode = "color", level = 128, invert: inv = false, region = null } = {}) {
  let out = flattenOnWhite(img);
  if (mode === "bw") out = threshold(out, level);
  else if (mode === "outline") out = outline(out, level, region);
  if (inv) out = invert(out);
  return out;
}

/**
 * For one axis, which source cells feed which destination cells and how much.
 * Source span [s0, s0 + slen) lands on destination span [d0, d0 + dlen).
 * Returns flat arrays (src index, dst index, weight) where weight is the share
 * of one destination cell covered by that source cell, so a fully covered
 * destination cell sums to 1. Cells outside the source (0..srcN) contribute nothing.
 */
function axisWeights(s0, slen, d0, dlen, srcN, dstN) {
  const k = slen / dlen; // source cells per destination cell
  const src = [];
  const dst = [];
  const w = [];
  const x0 = Math.max(0, Math.floor(d0));
  const x1 = Math.min(dstN, Math.ceil(d0 + dlen));
  for (let x = x0; x < x1; x++) {
    const a = Math.max(0, s0 + (Math.max(x, d0) - d0) * k);
    const b = Math.min(srcN, s0 + (Math.min(x + 1, d0 + dlen) - d0) * k);
    for (let c = Math.floor(a); c < b; c++) {
      const overlap = Math.min(b, c + 1) - Math.max(a, c);
      if (overlap <= 0) continue;
      src.push(c);
      dst.push(x);
      w.push(overlap / k);
    }
  }
  return { src: Int32Array.from(src), dst: Int32Array.from(dst), w: Float64Array.from(w) };
}

/**
 * Exact area-weighted (box filter) resample of the source rectangle of
 * `place` (see placement) into its destination rectangle on a dstW x dstH
 * canvas. Transparent source pixels count as white paper, and canvas area the
 * picture does not cover is white.
 * Returns { image, dark }: image is the averaged RGBA picture; dark[i] is the
 * share (0..1) of destination pixel i covered by source pixels whose
 * luminance is below 128 (uncovered area counts as not dark).
 */
export function areaDownscale(src, place, dstW = TARGET_WIDTH, dstH = TARGET_HEIGHT) {
  const { width: sw, height: sh, data: d } = src;
  const xs = axisWeights(place.sx, place.sw, place.dx, place.dw, sw, dstW);
  const ys = axisWeights(place.sy, place.sh, place.dy, place.dh, sh, dstH);
  const n = dstW * dstH;
  // Accumulators: r, g, b, dark per destination pixel, plus covered area.
  const acc = new Float64Array(n * 4);
  const cover = new Float64Array(n);
  const row = new Float64Array(dstW * 4); // one source row, resampled across
  const rowCover = new Float64Array(dstW);
  let yi = 0;
  while (yi < ys.src.length) {
    const sy = ys.src[yi];
    row.fill(0);
    rowCover.fill(0);
    const base = sy * sw * 4;
    for (let j = 0; j < xs.src.length; j++) {
      const i = base + xs.src[j] * 4;
      const a = d[i + 3] / 255;
      const white = 255 * (1 - a);
      const r = d[i] * a + white;
      const g = d[i + 1] * a + white;
      const b = d[i + 2] * a + white;
      const wt = xs.w[j];
      const o = xs.dst[j] * 4;
      row[o] += r * wt;
      row[o + 1] += g * wt;
      row[o + 2] += b * wt;
      if (0.299 * r + 0.587 * g + 0.114 * b < 128) row[o + 3] += wt;
      rowCover[xs.dst[j]] += wt;
    }
    // Add this source row to every destination row it feeds (src is sorted).
    for (; yi < ys.src.length && ys.src[yi] === sy; yi++) {
      const wy = ys.w[yi];
      const p0 = ys.dst[yi] * dstW;
      for (let x = 0; x < dstW; x++) {
        const c = rowCover[x];
        if (c === 0) continue;
        const o = (p0 + x) * 4;
        const q = x * 4;
        acc[o] += row[q] * wy;
        acc[o + 1] += row[q + 1] * wy;
        acc[o + 2] += row[q + 2] * wy;
        acc[o + 3] += row[q + 3] * wy;
        cover[p0 + x] += c * wy;
      }
    }
  }
  const data = new Uint8ClampedArray(n * 4);
  const dark = new Float32Array(n);
  for (let p = 0; p < n; p++) {
    const white = 255 * Math.max(0, 1 - cover[p]);
    const o = p * 4;
    data[o] = acc[o] + white;
    data[o + 1] = acc[o + 1] + white;
    data[o + 2] = acc[o + 2] + white;
    data[o + 3] = 255;
    dark[p] = Math.min(1, acc[o + 3]);
  }
  return { image: { width: dstW, height: dstH, data }, dark };
}

/**
 * Dark-coverage threshold for a line strength (0..100): 0 -> 0.35 (only
 * solid ink), 50 -> 0.09, 100 -> 0.03 (faint specks too). Log-interpolated.
 */
export function lineThreshold(strength = 50) {
  const s = Math.min(100, Math.max(0, Number(strength) || 0));
  const lerp = (a, b, t) => Math.exp(Math.log(a) + (Math.log(b) - Math.log(a)) * t);
  return s <= 50 ? lerp(0.35, 0.09, s / 50) : lerp(0.09, 0.03, (s - 50) / 50);
}

/**
 * Black-and-white line drawing from a dark-coverage map (see areaDownscale).
 * A pixel is black when its dark coverage reaches the threshold. A thin line
 * that straddles two pixels is split between them, so a pixel also turns
 * black when it and a 4-neighbour together reach the threshold and it holds
 * the larger share. `bold` thickens black by one pixel (4-neighbour).
 */
export function lineArtFromDark(dark, width, height, { strength = 50, bold = false } = {}) {
  const t = lineThreshold(strength);
  const n = width * height;
  let ink = new Uint8Array(n);
  for (let p = 0; p < n; p++) {
    const v = dark[p];
    if (v <= 0) continue;
    if (v >= t) {
      ink[p] = 1;
      continue;
    }
    const x = p % width;
    const y = (p - x) / width;
    const pair = (q) => {
      const u = dark[q];
      return v + u >= t && (v > u || (v === u && q > p));
    };
    if ((x > 0 && pair(p - 1)) || (x < width - 1 && pair(p + 1)) ||
        (y > 0 && pair(p - width)) || (y < height - 1 && pair(p + width))) ink[p] = 1;
  }
  if (bold) {
    const grown = new Uint8Array(n);
    for (let p = 0; p < n; p++) {
      if (!ink[p]) continue;
      const x = p % width;
      grown[p] = 1;
      if (x > 0) grown[p - 1] = 1;
      if (x < width - 1) grown[p + 1] = 1;
      if (p >= width) grown[p - width] = 1;
      if (p + width < n) grown[p + width] = 1;
    }
    ink = grown;
  }
  return fromMask(width, height, (p) => ink[p] === 1);
}

/** Line drawing straight from a source picture: areaDownscale then lineArtFromDark. */
export function lineArt(src, place, opts = {}, dstW = TARGET_WIDTH, dstH = TARGET_HEIGHT) {
  return lineArtFromDark(areaDownscale(src, place, dstW, dstH).dark, dstW, dstH, opts);
}
