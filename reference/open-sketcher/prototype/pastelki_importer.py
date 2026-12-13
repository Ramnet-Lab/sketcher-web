"""Convert MIT-licensed Pastelki kids SVGs (tobob/pastelki-assets) into aligned step-by-step PNGs.

Reads `viewBox="0 0 100 100"` SVGs with semantic `pk-*` group IDs (`pk-head`,
`pk-arm-*`, `pk-leg-*`, `pk-tail`, `pk-eye-*`, `pk-mouth`), converts pastel fills
into crisp black-and-white tracing outlines, groups elements into semantic drawing
steps with Bulgarian instructions, and renders 160x128 two-tone cumulative PNGs
ready for smART sketcher 2.0.
"""
from __future__ import annotations

import argparse
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image, ImageDraw

WIDTH, HEIGHT, SCALE = 160, 128, 4
PRIOR_COLOR = (0, 0, 0)
NEW_COLOR = (225, 20, 20)

# Map 0..100 SVG box into centered 116x116 square on 160x128 canvas
BOX_SIZE = 116.0
OFFSET_X = (WIDTH - BOX_SIZE) / 2.0
OFFSET_Y = (HEIGHT - BOX_SIZE) / 2.0

TOKEN_RE = re.compile(r"[MmLlHhVvCcQqSsTtAaZz]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?")


def _to_px(x: float, y: float) -> tuple[int, int]:
    sx = (OFFSET_X + (x / 100.0) * BOX_SIZE) * SCALE
    sy = (OFFSET_Y + (y / 100.0) * BOX_SIZE) * SCALE
    return round(sx), round(sy)


def _sample_cubic(p0, p1, p2, p3, n: int = 20):
    pts = []
    for i in range(1, n + 1):
        t = i / n
        u = 1.0 - t
        x = (u**3) * p0[0] + 3 * (u**2) * t * p1[0] + 3 * u * (t**2) * p2[0] + (t**3) * p3[0]
        y = (u**3) * p0[1] + 3 * (u**2) * t * p1[1] + 3 * u * (t**2) * p2[1] + (t**3) * p3[1]
        pts.append((x, y))
    return pts


def _sample_quad(p0, p1, p2, n: int = 16):
    pts = []
    for i in range(1, n + 1):
        t = i / n
        u = 1.0 - t
        x = (u**2) * p0[0] + 2 * u * t * p1[0] + (t**2) * p2[0]
        y = (u**2) * p0[1] + 2 * u * t * p1[1] + (t**2) * p2[1]
        pts.append((x, y))
    return pts


def _parse_svg_path(d: str) -> list[list[tuple[float, float]]]:
    """Parse common SVG path commands (M/L/H/V/C/S/Q/T/Z) into polylines."""
    tokens = TOKEN_RE.findall(d)
    i = 0
    cmd = ""
    cx, cy = 0.0, 0.0
    sx, sy = 0.0, 0.0
    last_ctrl = None
    polylines: list[list[tuple[float, float]]] = []
    cur: list[tuple[float, float]] = []

    def is_cmd(tok: str) -> bool:
        return len(tok) == 1 and tok.isalpha()

    def read_f() -> float:
        nonlocal i
        val = float(tokens[i])
        i += 1
        return val

    while i < len(tokens):
        if is_cmd(tokens[i]):
            cmd = tokens[i]
            i += 1
        if cmd in ("M", "m"):
            if cur:
                polylines.append(cur)
            x, y = read_f(), read_f()
            if cmd == "m":
                x, y = cx + x, cy + y
            cx, cy = x, y
            sx, sy = x, y
            cur = [(cx, cy)]
            last_ctrl = None
            cmd = "L" if cmd == "M" else "l"
        elif cmd in ("L", "l"):
            x, y = read_f(), read_f()
            if cmd == "l":
                x, y = cx + x, cy + y
            cx, cy = x, y
            cur.append((cx, cy))
            last_ctrl = None
        elif cmd in ("H", "h"):
            x = read_f()
            cx = cx + x if cmd == "h" else x
            cur.append((cx, cy))
            last_ctrl = None
        elif cmd in ("V", "v"):
            y = read_f()
            cy = cy + y if cmd == "v" else y
            cur.append((cx, cy))
            last_ctrl = None
        elif cmd in ("C", "c"):
            x1, y1, x2, y2, x, y = read_f(), read_f(), read_f(), read_f(), read_f(), read_f()
            if cmd == "c":
                x1, y1 = cx + x1, cy + y1
                x2, y2 = cx + x2, cy + y2
                x, y = cx + x, cy + y
            cur.extend(_sample_cubic((cx, cy), (x1, y1), (x2, y2), (x, y)))
            last_ctrl = (x2, y2)
            cx, cy = x, y
        elif cmd in ("S", "s"):
            x2, y2, x, y = read_f(), read_f(), read_f(), read_f()
            if cmd == "s":
                x2, y2 = cx + x2, cy + y2
                x, y = cx + x, cy + y
            x1, y1 = (2 * cx - last_ctrl[0], 2 * cy - last_ctrl[1]) if last_ctrl else (cx, cy)
            cur.extend(_sample_cubic((cx, cy), (x1, y1), (x2, y2), (x, y)))
            last_ctrl = (x2, y2)
            cx, cy = x, y
        elif cmd in ("Q", "q"):
            x1, y1, x, y = read_f(), read_f(), read_f(), read_f()
            if cmd == "q":
                x1, y1 = cx + x1, cy + y1
                x, y = cx + x, cy + y
            cur.extend(_sample_quad((cx, cy), (x1, y1), (x, y)))
            last_ctrl = (x1, y1)
            cx, cy = x, y
        elif cmd in ("T", "t"):
            x, y = read_f(), read_f()
            if cmd == "t":
                x, y = cx + x, cy + y
            x1, y1 = (2 * cx - last_ctrl[0], 2 * cy - last_ctrl[1]) if last_ctrl else (cx, cy)
            cur.extend(_sample_quad((cx, cy), (x1, y1), (x, y)))
            last_ctrl = (x1, y1)
            cx, cy = x, y
        elif cmd in ("A", "a"):
            # Fallback approximation for elliptical arcs: straight segment to endpoint
            _rx, _ry, _rot, _large, _sweep, x, y = (
                read_f(), read_f(), read_f(), read_f(), read_f(), read_f(), read_f()
            )
            if cmd == "a":
                x, y = cx + x, cy + y
            cx, cy = x, y
            cur.append((cx, cy))
            last_ctrl = None
        elif cmd in ("Z", "z"):
            if cur:
                cur.append((sx, sy))
            cx, cy = sx, sy
            last_ctrl = None
        else:
            break

    if cur:
        polylines.append(cur)
    return polylines


def _semantic_bucket(ancestry_ids: list[str], tag: str, elem: ET.Element) -> str:
    joined = " ".join(ancestry_ids).lower()
    # Skip tiny white eye glints / blush cheeks with low opacity
    opacity = float(elem.attrib.get("opacity", "1") or "1")
    fill = (elem.attrib.get("fill") or "").strip().lower()
    stroke = (elem.attrib.get("stroke") or "").strip().lower()
    if opacity < 0.85 and not stroke:
        return "skip"
    if fill in ("#ffffff", "#fff", "white", "#faf7f0") and not stroke:
        if "eye" in joined:
            # Keep outer white eye circle as an outline if it's big enough, skip tiny specular highlight
            r = float(elem.attrib.get("r", "0") or "0")
            if r < 1.8:
                return "skip"
            return "face"
        return "skip"

    if any(k in joined for k in ("eye", "mouth", "nose", "cheek", "brow")):
        return "face"
    if any(k in joined for k in ("arm", "wing", "leg", "tail", "fin", "wheel", "horn")):
        return "parts"
    if any(k in joined for k in ("head", "ear", "hair", "hat", "crown")):
        return "head"
    return "base"


def _draw_svg_element(draw: ImageDraw.ImageDraw, elem: ET.Element, color: tuple[int, int, int]) -> None:
    tag = elem.tag.split("}")[-1].lower()
    fill_attr = (elem.attrib.get("fill") or "").strip().lower()
    stroke_attr = (elem.attrib.get("stroke") or "").strip().lower()
    sw_raw = float(elem.attrib.get("stroke-width", "3") or "3")
    width = max(1, min(3, round(sw_raw * 0.55))) * SCALE
    has_opaque_fill = fill_attr not in ("", "none", "transparent")
    white_fill = (255, 255, 255) if has_opaque_fill else None

    if tag == "circle":
        cx = float(elem.attrib.get("cx", "0"))
        cy = float(elem.attrib.get("cy", "0"))
        r = float(elem.attrib.get("r", "0"))
        if r <= 0:
            return
        x0, y0 = _to_px(cx - r, cy - r)
        x1, y1 = _to_px(cx + r, cy + r)
        is_pupil = r <= 3.1 and not stroke_attr and fill_attr not in ("", "none", "#ffffff", "#fff", "#faf7f0")
        if is_pupil:
            draw.ellipse([x0, y0, x1, y1], fill=color, outline=color)
        else:
            draw.ellipse([x0, y0, x1, y1], fill=white_fill, outline=color, width=width)
    elif tag == "ellipse":
        cx = float(elem.attrib.get("cx", "0"))
        cy = float(elem.attrib.get("cy", "0"))
        rx = float(elem.attrib.get("rx", "0"))
        ry = float(elem.attrib.get("ry", "0"))
        if rx <= 0 or ry <= 0:
            return
        x0, y0 = _to_px(cx - rx, cy - ry)
        x1, y1 = _to_px(cx + rx, cy + ry)
        draw.ellipse([x0, y0, x1, y1], fill=white_fill, outline=color, width=width)
    elif tag == "rect":
        x = float(elem.attrib.get("x", "0"))
        y = float(elem.attrib.get("y", "0"))
        w = float(elem.attrib.get("width", "0"))
        h = float(elem.attrib.get("height", "0"))
        rx = float(elem.attrib.get("rx", "0"))
        x0, y0 = _to_px(x, y)
        x1, y1 = _to_px(x + w, y + h)
        if rx > 0:
            r_px = round((rx / 100.0) * BOX_SIZE * SCALE)
            draw.rounded_rectangle([x0, y0, x1, y1], radius=r_px, fill=white_fill, outline=color, width=width)
        else:
            draw.rectangle([x0, y0, x1, y1], fill=white_fill, outline=color, width=width)
    elif tag == "line":
        x1 = float(elem.attrib.get("x1", "0"))
        y1 = float(elem.attrib.get("y1", "0"))
        x2 = float(elem.attrib.get("x2", "0"))
        y2 = float(elem.attrib.get("y2", "0"))
        draw.line([_to_px(x1, y1), _to_px(x2, y2)], fill=color, width=width)
    elif tag in ("polygon", "polyline"):
        nums = [float(v) for v in re.findall(r"[-+]?(?:\d*\.\d+|\d+)", elem.attrib.get("points", ""))]
        pts = [_to_px(nums[j], nums[j + 1]) for j in range(0, len(nums) - 1, 2)]
        if len(pts) >= 2:
            if tag == "polygon" and white_fill and len(pts) >= 3:
                draw.polygon(pts, fill=white_fill)
            if tag == "polygon":
                pts.append(pts[0])
            draw.line(pts, fill=color, width=width, joint="curve")
    elif tag == "path":
        d = elem.attrib.get("d", "")
        is_closed = "z" in d.lower()
        for poly in _parse_svg_path(d):
            if len(poly) >= 2:
                scaled = [_to_px(x, y) for x, y in poly]
                if is_closed and white_fill and len(scaled) >= 3:
                    draw.polygon(scaled, fill=white_fill)
                draw.line(scaled, fill=color, width=width, joint="curve")


def convert_pastelki_svg(
    svg_path: Path,
    output_dir: Path,
    title: str | None = None,
    highlight_new: bool = True,
) -> dict:
    tree = ET.parse(svg_path)
    root = tree.getroot()

    # Keep original SVG painter's order so foreground shapes cleanly occlude background lines
    ordered_items: list[tuple[str, ET.Element]] = []
    buckets: dict[str, list[ET.Element]] = {"base": [], "head": [], "parts": [], "face": []}
    primitive_tags = {"path", "circle", "ellipse", "rect", "line", "polygon", "polyline"}

    def walk(node: ET.Element, ancestry: list[str]) -> None:
        nid = node.attrib.get("id", "")
        cur_anc = ancestry + ([nid] if nid else [])
        tag = node.tag.split("}")[-1].lower()
        if tag in primitive_tags:
            b = _semantic_bucket(cur_anc, tag, node)
            if b in buckets:
                buckets[b].append(node)
                ordered_items.append((b, node))
        for child in node:
            walk(child, cur_anc)

    walk(root, [])

    bucket_instructions = [
        ("base", "Нарисувай основната форма."),
        ("head", "Добави главичката."),
        ("parts", "Добави крилцата, лапичките или частите."),
        ("face", "Нарисувай очичките, усмивката и детайлите!"),
    ]
    active_steps = [(name, instr, buckets[name]) for name, instr in bucket_instructions if buckets[name]]
    if not active_steps:
        raise RuntimeError(f"No drawable SVG primitives found in {svg_path}")

    output_dir.mkdir(parents=True, exist_ok=True)
    for old in output_dir.glob("step-[0-9][0-9].png"):
        old.unlink()

    manifest_steps = []
    for idx in range(len(active_steps)):
        included_buckets = {active_steps[k][0] for k in range(idx + 1)}
        current_bucket = active_steps[idx][0]
        canvas = Image.new("RGB", (WIDTH * SCALE, HEIGHT * SCALE), "white")
        draw = ImageDraw.Draw(canvas)
        for b, el in ordered_items:
            if b not in included_buckets:
                continue
            color = NEW_COLOR if (highlight_new and idx > 0 and b == current_bucket) else PRIOR_COLOR
            _draw_svg_element(draw, el, color)

        filename = f"step-{idx + 1:02}.png"
        canvas.resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS).save(output_dir / filename)
        instruction = active_steps[idx][1]
        manifest_steps.append(
            {
                "step": idx + 1,
                "file": filename,
                "bucket": active_steps[idx][0],
                "instruction": instruction,
            }
        )
        print(f"{idx + 1}. {instruction} ({active_steps[idx][0]}, {len(active_steps[idx][2])} shapes)")

    manifest = {
        "title": title or svg_path.stem,
        "canvas": [WIDTH, HEIGHT],
        "highlight_new": highlight_new,
        "source": f"pastelki-assets:{svg_path.name}",
        "license": "MIT (tobob/pastelki-assets)",
        "steps": manifest_steps,
    }
    (output_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("svg", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--title", default=None)
    p.add_argument("--no-highlight", dest="highlight_new", action="store_false", default=True)
    args = p.parse_args()
    convert_pastelki_svg(args.svg, args.output, title=args.title, highlight_new=args.highlight_new)


if __name__ == "__main__":
    main()
