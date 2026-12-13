import assert from "node:assert/strict";
import { access, readFile } from "node:fs/promises";
import test from "node:test";
import { fitRect, loadManifest, renderDrawing, stepCount } from "../src/library.js";

const manifestUrl = new URL("../drawings/manifest.json", import.meta.url);
const manifest = JSON.parse(await readFile(manifestUrl, "utf8"));

test("manifest contains all 651 drawings with unique IDs and existing sources", async () => {
  assert.equal(manifest.length, 651);
  assert.equal(new Set(manifest.map(entry => entry.id)).size, 651);
  assert.equal(new Set(manifest.map(entry => entry.src)).size, 651);
  assert.equal(manifest.filter(entry => entry.kind === "svg").length, 641);
  assert.equal(manifest.filter(entry => entry.kind === "steps").length, 10);

  for (const entry of manifest) {
    assert.ok(entry.id && entry.title.trim() && entry.category.trim());
    const file = new URL(entry.src, manifestUrl);
    await access(file);
    if (entry.kind === "steps") {
      const drawing = JSON.parse(await readFile(file, "utf8"));
      assert.equal(entry.steps, drawing.steps.length, entry.src);
      assert.ok(entry.steps >= 1, entry.src);
      assert.equal(entry.title, drawing.title_en);
    } else {
      assert.equal(entry.steps, 1, entry.src);
    }
    assert.equal(stepCount(entry), entry.steps);
  }
  const hedgehog = manifest.find(entry => entry.id === "pk_buzki_buzka-jeza");
  assert.equal(hedgehog.title, "Hedgehog face");
  assert.equal(hedgehog.category, "Faces");
});

test("loadManifest resolves sources under the requested library directory", async t => {
  const entry = manifest[0];
  const request = t.mock.method(globalThis, "fetch", async () => Response.json([entry]));
  for (const [base, prefix] of [[undefined, "drawings/"], ["assets/art", "assets/art/"], ["/art/", "/art/"]]) {
    assert.deepEqual(await loadManifest(base), [{ ...entry, src: prefix + entry.src }]);
    assert.deepEqual(request.mock.calls.at(-1).arguments, [prefix + "manifest.json"]);
  }
});

test("a missing manifest reports the failing file and HTTP status", async t => {
  t.mock.method(globalThis, "fetch", async () => new Response(null, { status: 404 }));
  await assert.rejects(loadManifest(), /drawings\/manifest\.json.*404/);
});

test("fitRect centers square, wide and tall art without changing its proportions", () => {
  assert.deepEqual(fitRect(100, 100), { x: 16, y: 0, width: 128, height: 128 });
  assert.deepEqual(fitRect(400, 200), { x: 0, y: 24, width: 160, height: 80 });
  assert.deepEqual(fitRect(32, 64), { x: 48, y: 0, width: 64, height: 128 });
  assert.deepEqual(fitRect(160, 128), { x: 0, y: 0, width: 160, height: 128 });
  assert.throws(() => fitRect(0, 10), RangeError);
});

function replaceGlobal(t, name, value) {
  const original = Object.getOwnPropertyDescriptor(globalThis, name);
  Object.defineProperty(globalThis, name, { configurable: true, writable: true, value });
  t.after(() => {
    if (original) Object.defineProperty(globalThis, name, original);
    else delete globalThis[name];
  });
}

test("renderDrawing paints each path in order through the selected step", async t => {
  const entry = { kind: "steps", src: "steps/sample.json", steps: 3 };
  const steps = [
    { shapes: [{ type: "line", points: [[3, 1], [5, 1], [6, 8]] }] },
    { shapes: [
      { type: "ellipse", box: [10, 12, 30, 18], fill: true },
      { type: "arc", box: [10, 12, 30, 18], start: 270, end: 90 },
      { type: "cubic", points: [[2, 4], [6, 8], [10, 12], [14, 16]] },
      { type: "polygon", points: [[0, 4], [4, 0], [4, 4]], width: 1 },
    ] },
    { shapes: [{ type: "line", points: [[70, 80], [90, 80]] }] },
  ];
  t.mock.method(globalThis, "fetch", async () => Response.json({ steps }));

  let paths;
  let path;
  const context = {
    fillRect(...bounds) {
      assert.equal(this.fillStyle, "white");
      assert.deepEqual(bounds, [0, 0, 160, 128]);
      paths = [];
    },
    beginPath() { path = []; },
    fill() { paths.push({ paint: "fill", color: this.fillStyle, path }); },
    stroke() { paths.push({ paint: "stroke", color: this.strokeStyle, path, width: this.lineWidth }); },
    getImageData(...bounds) {
      assert.deepEqual(bounds, [0, 0, 160, 128]);
      return paths;
    },
  };
  for (const name of ["moveTo", "lineTo", "ellipse", "bezierCurveTo", "closePath"]) {
    context[name] = (...args) => path.push([name, ...args]);
  }
  class Canvas {
    constructor(width, height) { Object.assign(this, { width, height }); }
    getContext(kind) {
      assert.deepEqual([kind, this.width, this.height], ["2d", 160, 128]);
      return context;
    }
  }
  replaceGlobal(t, "OffscreenCanvas", Canvas);
  const black = "#000000";
  const red = "#e11414";
  const first = await renderDrawing(entry, 0);
  assert.deepEqual(first, [{
    paint: "stroke", color: red, width: 2, path: [["moveTo", 3, 1], ["lineTo", 5, 1], ["lineTo", 6, 8]],
  }]);

  const middle = await renderDrawing(entry, 1);
  assert.deepEqual(middle.map(p => p.color), [black, red, red, red, red]);
  assert.equal(middle[1].paint, "fill");
  assert.deepEqual(middle[1].path, [["ellipse", 20, 15, 10, 3, 0, 0, 2 * Math.PI]]);
  assert.deepEqual(middle[2].path, [["ellipse", 20, 15, 10, 3, 0, 1.5 * Math.PI, 2.5 * Math.PI]]);
  assert.deepEqual(middle[3].path, [["moveTo", 2, 4], ["bezierCurveTo", 6, 8, 10, 12, 14, 16]]);
  assert.deepEqual(middle[4].path, [["moveTo", 0, 4], ["lineTo", 4, 0], ["lineTo", 4, 4], ["closePath"]]);
  assert.equal(middle[4].width, 1);

  globalThis.OffscreenCanvas = undefined;
  replaceGlobal(t, "document", {
    createElement(tag) { assert.equal(tag, "canvas"); return new Canvas(); },
  });
  const complete = await renderDrawing(entry);
  assert.deepEqual(complete.map(p => p.color), Array(6).fill(black));
  assert.deepEqual(complete.at(-1).path, [["moveTo", 70, 80], ["lineTo", 90, 80]]);
  await assert.rejects(renderDrawing(entry, 3), RangeError);
});
