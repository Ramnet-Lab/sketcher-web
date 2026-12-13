const WIDTH = 160;
const HEIGHT = 128;
const RADIANS = Math.PI / 180;

async function fetchAsset(url) {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`Could not load ${url} (HTTP ${response.status})`);
  return response;
}

export async function loadManifest(base = "drawings/") {
  const path = String(base);
  const directory = path && !path.endsWith("/") ? path + "/" : path;
  const response = await fetchAsset(directory + "manifest.json");
  const entries = await response.json();
  return entries.map(entry => ({ ...entry, src: directory + entry.src }));
}

export function stepCount(entry) {
  return entry.kind === "svg" ? 1 : entry.steps;
}

export function fitRect(width, height) {
  if (!(width > 0 && height > 0)) throw new RangeError("Drawing dimensions must be positive");
  const scale = Math.min(WIDTH / width, HEIGHT / height);
  const w = width * scale;
  const h = height * scale;
  return { x: (WIDTH - w) / 2, y: (HEIGHT - h) / 2, width: w, height: h };
}

const inkFills = new Set(["black", "#000", "#000000", "#4b4453", "#3a3a44"]);
const paperColors = new Set(["white", "#fff", "#ffffff", "#faf7f0"]);

function tracingSvg(text) {
  const svg = new DOMParser().parseFromString(text, "image/svg+xml").documentElement;
  if (svg.localName !== "svg") throw new Error("Invalid SVG drawing");

  // Pastelki uses inherited group paint, overlapping fills and clip paths.
  // Preserve the geometry and painter's order so hidden lines stay hidden.
  for (const shape of svg.querySelectorAll("path, circle, ellipse, rect, polygon, polyline, line")) {
    if (shape.closest("defs, clipPath")) continue;
    const fill = shape.closest("[fill]")?.getAttribute("fill").toLowerCase() ?? "black";
    const stroke = shape.closest("[stroke]")?.getAttribute("stroke").toLowerCase() ?? "none";
    const solidDetail = stroke === "none" && inkFills.has(fill);
    if (fill !== "none") shape.setAttribute("fill", solidDetail ? "black" : "white");
    if (stroke !== "none") {
      shape.setAttribute("stroke", paperColors.has(stroke) ? "white" : "black");
    } else if (fill !== "none" && !solidDetail && !paperColors.has(fill)) {
      // Filled patches without a border would disappear on white paper.
      shape.setAttribute("stroke", "black");
      shape.setAttribute("stroke-width", "1");
    }
  }

  // The bundled SVGs specify only a viewBox. Give the Image a concrete viewport.
  const box = svg.viewBox.baseVal;
  if (!svg.hasAttribute("width") && !svg.hasAttribute("height") && box.width && box.height) {
    const { width, height } = fitRect(box.width, box.height);
    svg.setAttribute("width", width);
    svg.setAttribute("height", height);
  }
  return new XMLSerializer().serializeToString(svg);
}

async function drawSvg(context, text) {
  const blob = new Blob([tracingSvg(text)], { type: "image/svg+xml" });
  const url = URL.createObjectURL(blob);
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    const { x, y, width, height } = fitRect(image.naturalWidth, image.naturalHeight);
    context.drawImage(image, x, y, width, height);
  } finally {
    URL.revokeObjectURL(url);
  }
}

function drawShape(context, shape) {
  context.lineWidth = Math.min(5, Math.max(1, shape.width ?? 2));
  context.beginPath();
  switch (shape.type) {
    case "ellipse":
    case "arc": {
      const [left, top, right, bottom] = shape.box;
      const rx = (right - left) / 2;
      const ry = (bottom - top) / 2;
      const start = shape.start ?? 0;
      let end = shape.end ?? 360;
      if (end <= start) end += 360;
      context.ellipse(left + rx, top + ry, rx, ry, 0, start * RADIANS, end * RADIANS);
      break;
    }
    case "line":
    case "polygon":
      context.moveTo(...shape.points[0]);
      for (const point of shape.points.slice(1)) context.lineTo(...point);
      if (shape.type === "polygon") context.closePath();
      break;
    case "cubic": {
      const [start, firstControl, secondControl, end] = shape.points;
      context.moveTo(...start);
      context.bezierCurveTo(...firstControl, ...secondControl, ...end);
      break;
    }
    default:
      throw new Error(`Unknown drawing shape: ${shape.type}`);
  }
  if (shape.fill) context.fill();
  else context.stroke();
}

function drawSteps(context, steps, stepIndex) {
  const last = stepIndex ?? steps.length - 1;
  if (!Number.isInteger(last) || last < 0 || last >= steps.length) {
    throw new RangeError(`Drawing step index out of range: ${last}`);
  }
  context.lineJoin = "round";
  context.lineCap = "round";
  for (let index = 0; index <= last; index++) {
    const color = index === stepIndex ? "#e11414" : "#000000";
    context.fillStyle = color;
    context.strokeStyle = color;
    for (const shape of steps[index].shapes) drawShape(context, shape);
  }
}

export async function renderDrawing(entry, stepIndex = null) {
  const response = await fetchAsset(entry.src);
  let canvas;
  if (typeof OffscreenCanvas === "function") {
    canvas = new OffscreenCanvas(WIDTH, HEIGHT);
  } else {
    canvas = document.createElement("canvas");
    canvas.width = WIDTH;
    canvas.height = HEIGHT;
  }
  const context = canvas.getContext("2d");
  context.fillStyle = "white";
  context.fillRect(0, 0, WIDTH, HEIGHT);

  if (entry.kind === "svg") {
    await drawSvg(context, await response.text());
  } else if (entry.kind === "steps") {
    drawSteps(context, (await response.json()).steps, stepIndex);
  } else {
    throw new Error(`Unknown drawing kind: ${entry.kind}`);
  }
  return context.getImageData(0, 0, WIDTH, HEIGHT);
}
