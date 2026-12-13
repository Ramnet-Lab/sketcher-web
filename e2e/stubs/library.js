// Test stub for src/library.js: draws simple shapes instead of real drawings.
export async function loadManifest(base = "drawings/") {
  const res = await fetch(`${base}manifest.json`);
  if (!res.ok) throw new Error(`manifest ${res.status}`);
  return res.json();
}

export function stepCount(entry) {
  return entry.steps || 1;
}

export async function renderDrawing(entry, stepIndex = null) {
  globalThis.__renders = (globalThis.__renders || 0) + 1;
  // Tests can slow down or break rendering of the big preview.
  if (stepIndex !== null && globalThis.__renderDelay) await new Promise((r) => setTimeout(r, globalThis.__renderDelay));
  if (stepIndex !== null && globalThis.__renderFail) throw new Error("render failed");
  const c = new OffscreenCanvas(160, 128);
  const ctx = c.getContext("2d");
  ctx.fillStyle = "#fff";
  ctx.fillRect(0, 0, 160, 128);
  ctx.lineWidth = 2;
  const n = stepCount(entry);
  const last = stepIndex === null ? n - 1 : stepIndex;
  const seed = [...entry.id].reduce((a, ch) => a + ch.charCodeAt(0), 0);
  for (let i = 0; i <= last; i++) {
    ctx.strokeStyle = stepIndex !== null && i === stepIndex ? "#f00" : "#000";
    ctx.beginPath();
    const r = 12 + ((seed + i * 7) % 30);
    ctx.arc(40 + ((seed * (i + 1)) % 80), 40 + ((seed + i * 13) % 50), r, 0, Math.PI * 2);
    ctx.stroke();
  }
  return ctx.getImageData(0, 0, 160, 128);
}
