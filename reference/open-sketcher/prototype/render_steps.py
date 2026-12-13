"""Render cumulative, pixel-aligned drawing steps for smART sketcher 2.0.

Supports vector primitives (ellipse, arc, line, polygon, cubic Bezier) rendered at
4x supersampling and downsampled to 160x128. Optionally highlights the newly added
step in bright red while keeping previously drawn steps black so a 5-year-old can
immediately see which new lines to trace.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from PIL import Image, ImageDraw

WIDTH, HEIGHT, SCALE = 160, 128, 4
PRIOR_COLOR = (0, 0, 0)
NEW_COLOR = (225, 20, 20)


def _sample_cubic(p0, p1, p2, p3, samples: int = 24):
    pts = []
    for i in range(samples + 1):
        t = i / samples
        u = 1.0 - t
        x = (u**3) * p0[0] + 3 * (u**2) * t * p1[0] + 3 * u * (t**2) * p2[0] + (t**3) * p3[0]
        y = (u**3) * p0[1] + 3 * (u**2) * t * p1[1] + 3 * u * (t**2) * p2[1] + (t**3) * p3[1]
        pts.append((round(x * SCALE), round(y * SCALE)))
    return pts


def _validate_point(pt) -> tuple[float, float]:
    if not isinstance(pt, (list, tuple)) or len(pt) != 2:
        raise ValueError(f"invalid point: {pt!r}")
    x, y = pt
    if not (isinstance(x, (int, float)) and isinstance(y, (int, float))):
        raise ValueError(f"non-numeric point: {pt!r}")
    if not (0 <= x <= WIDTH and 0 <= y <= HEIGHT):
        raise ValueError(f"point out of bounds: {pt!r}")
    return float(x), float(y)


def _validate_box(coords) -> tuple[int, int, int, int]:
    if not isinstance(coords, (list, tuple)) or len(coords) != 4:
        raise ValueError(f"invalid box: {coords!r}")
    if coords[0] >= coords[2] or coords[1] >= coords[3]:
        raise ValueError(f"invalid box ordering: {coords!r}")
    if any(
        not isinstance(v, (int, float)) or not 0 <= v <= limit
        for v, limit in zip(coords, (WIDTH, HEIGHT, WIDTH, HEIGHT))
    ):
        raise ValueError(f"box out of bounds: {coords!r}")
    return tuple(round(v * SCALE) for v in coords)  # type: ignore[return-value]


def _draw_shape(draw: ImageDraw.ImageDraw, shape: dict, color: tuple[int, int, int]) -> None:
    kind = shape["type"]
    width = max(1, min(5, int(shape.get("width", 2)))) * SCALE
    if kind == "ellipse":
        box = _validate_box(shape["box"])
        fill = color if shape.get("fill") else None
        draw.ellipse(box, outline=color, fill=fill, width=width)
    elif kind == "arc":
        box = _validate_box(shape["box"])
        start = float(shape["start"])
        end = float(shape["end"])
        draw.arc(box, start=start, end=end, fill=color, width=width)
    elif kind == "line":
        points = [_validate_point(p) for p in shape["points"]]
        if len(points) < 2:
            raise ValueError("line requires at least 2 points")
        scaled = [(round(x * SCALE), round(y * SCALE)) for x, y in points]
        draw.line(scaled, fill=color, width=width, joint="curve")
    elif kind == "polygon":
        points = [_validate_point(p) for p in shape["points"]]
        if len(points) < 3:
            raise ValueError("polygon requires at least 3 points")
        scaled = [(round(x * SCALE), round(y * SCALE)) for x, y in points]
        closed = scaled + [scaled[0]]
        draw.line(closed, fill=color, width=width, joint="curve")
    elif kind == "cubic":
        points = [_validate_point(p) for p in shape["points"]]
        if len(points) != 4:
            raise ValueError("cubic requires exactly 4 control points")
        sampled = _sample_cubic(*points)
        draw.line(sampled, fill=color, width=width, joint="curve")
    else:
        raise ValueError("unsupported shape: " + str(kind))


def render(spec: dict, output: Path | str, highlight_new: bool = False) -> list[dict]:
    if spec.get("canvas") != [WIDTH, HEIGHT]:
        raise ValueError("canvas must be [160, 128]")
    steps = spec.get("steps")
    if not isinstance(steps, list) or not 1 <= len(steps) <= 12:
        raise ValueError("provide 1 to 12 steps")

    output_dir = Path(output)
    output_dir.mkdir(parents=True, exist_ok=True)
    for old in output_dir.glob("step-[0-9][0-9].png"):
        old.unlink()

    manifest_steps: list[dict] = []
    for idx in range(len(steps)):
        canvas = Image.new("RGB", (WIDTH * SCALE, HEIGHT * SCALE), "white")
        draw = ImageDraw.Draw(canvas)
        for prev_i in range(idx):
            for shape in steps[prev_i]["shapes"]:
                _draw_shape(draw, shape, PRIOR_COLOR)
        active_color = NEW_COLOR if (highlight_new and idx > 0) else PRIOR_COLOR
        for shape in steps[idx]["shapes"]:
            _draw_shape(draw, shape, active_color)

        filename = f"step-{idx + 1:02}.png"
        canvas.resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS).save(output_dir / filename)
        instruction = str(steps[idx].get("instruction", f"Стъпка {idx + 1}"))
        manifest_steps.append({"step": idx + 1, "file": filename, "instruction": instruction})
        print(f"{idx + 1}. {instruction}")

    manifest = {
        "title": spec.get("title", "Рисунка"),
        "canvas": [WIDTH, HEIGHT],
        "highlight_new": highlight_new,
        "source": "vector-spec",
        "steps": manifest_steps,
    }
    (output_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest_steps


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("drawing", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument(
        "--highlight-new",
        action="store_true",
        help="Draw newly added step lines in bright red while prior lines stay black",
    )
    args = parser.parse_args()
    render(json.loads(args.drawing.read_text(encoding="utf-8-sig")), args.output, highlight_new=args.highlight_new)
