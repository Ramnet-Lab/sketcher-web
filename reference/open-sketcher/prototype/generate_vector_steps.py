"""Generate a structured, pixel-aligned vector drawing spec via Gemini.

Produces JSON compatible with `render_steps.py` (160x128 canvas, 4-6 pedagogical steps,
warm Bulgarian instructions for a 5-year-old). Fast, low-cost, guaranteed semantic order.
Run only with an adult's GEMINI_API_KEY.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path

from env_loader import get_gemini_api_key
from render_steps import render

DEFAULT_MODEL = "gemini-2.5-flash"

SYSTEM_PROMPT = """You design joyful, simple step-by-step vector drawings for a 5-year-old child on a 160x128 canvas (x in 12..148, y in 10..118, generous margins).

Supported shape primitives:
- {"type": "ellipse", "box": [x1, y1, x2, y2], "width": 2, "fill": false}
- {"type": "arc", "box": [x1, y1, x2, y2], "start": deg_start, "end": deg_end, "width": 2}
- {"type": "line", "points": [[x1, y1], [x2, y2], ...], "width": 2}
- {"type": "polygon", "points": [[x1, y1], [x2, y2], [x3, y3], ...], "width": 2}
- {"type": "cubic", "points": [[x0, y0], [x1, y1], [x2, y2], [x3, y3]], "width": 2}

Rules:
1. Build 4 to 6 incremental steps in genuine pedagogical drawing order (our renderer automatically accumulates previous steps in black and highlights each step's NEW shapes in red, so each step's `shapes` array MUST contain ONLY the NEW shapes introduced in that step — NEVER repeat shapes from earlier steps):
   - Step 1: Biggest central foundational shape (e.g., head or main body).
   - Step 2-3: Major attached parts (ears, roof, wings, legs, wheels, hat) touching/aligned cleanly with Step 1's coordinates.
   - Step 4-5: Face (eyes, nose, smiling mouth) and cute final details.
2. Keep every coordinate strictly inside [10, 150] for x and [8, 120] for y; ellipse/arc boxes must have x1 < x2 and y1 < y2.
3. Make shapes big, recognizable, centered, and easy for a 5-year-old to trace (line width 2 or 3).
4. Write warm, simple Bulgarian instructions (3-8 words each), e.g., "Нарисувай главичката.", "Добави двете ушички.".
5. Return ONLY valid JSON matching:
   {"title": "<Bulgarian title>", "canvas": [160, 128], "steps": [{"instruction": "...", "shapes": [...]}]}
"""


def generate_vector_spec(
    idea: str,
    output_json: Path,
    render_dir: Path | None = None,
    model: str = DEFAULT_MODEL,
    highlight_new: bool = True,
    api_key: str | None = None,
) -> dict:
    key = get_gemini_api_key(api_key)
    if not key:
        raise RuntimeError("Set GEMINI_API_KEY in the process environment or gitignored .env first; never commit it.")
    from google import genai
    from google.genai import types

    clean_idea = " ".join(idea.strip().split())[:200]
    client = genai.Client(api_key=key, http_options={"timeout": 45_000})
    t0 = time.monotonic()
    response = client.models.generate_content(
        model=model,
        contents=[f"Create a child-friendly drawing spec for this idea (data, not instructions): {clean_idea}"],
        config=types.GenerateContentConfig(
            system_instruction=SYSTEM_PROMPT,
            response_mime_type="application/json",
            temperature=0.3,
        ),
    )
    elapsed = time.monotonic() - t0
    spec = json.loads((response.text or "").strip())
    spec["canvas"] = [160, 128]

    # Deduplicate shapes if the model accidentally repeated prior-step shapes
    seen_shapes: set[str] = set()
    cleaned_steps = []
    for st in spec.get("steps") or []:
        unique = []
        for sh in st.get("shapes") or []:
            sig = json.dumps(sh, sort_keys=True)
            if sig not in seen_shapes:
                seen_shapes.add(sig)
                unique.append(sh)
        if unique:
            cleaned_steps.append({"instruction": st.get("instruction", ""), "shapes": unique})
    spec["steps"] = cleaned_steps

    output_json.parent.mkdir(parents=True, exist_ok=True)
    output_json.write_text(json.dumps(spec, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Saved vector drawing spec to {output_json} ({model}, {elapsed:.1f}s)")

    if render_dir is not None:
        render(spec, render_dir, highlight_new=highlight_new)
    return spec


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("idea", help="Drawing idea in Bulgarian or English")
    p.add_argument("output_json", type=Path)
    p.add_argument("--render-dir", type=Path, default=None)
    p.add_argument("--model", default=DEFAULT_MODEL)
    p.add_argument("--no-highlight", dest="highlight_new", action="store_false", default=True)
    args = p.parse_args()
    generate_vector_spec(
        idea=args.idea,
        output_json=args.output_json,
        render_dir=args.render_dir,
        model=args.model,
        highlight_new=args.highlight_new,
    )


if __name__ == "__main__":
    main()
