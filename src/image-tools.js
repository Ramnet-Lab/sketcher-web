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
