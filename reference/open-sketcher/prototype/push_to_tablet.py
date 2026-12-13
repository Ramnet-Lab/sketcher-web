"""Push drawing sets (steps folder, vector JSON, or Pastelki SVG) to the Android tablet over Wi-Fi.

Usage:
  # Push an extracted Thinkabara / Superstar Worksheets / Gemini Vision steps folder:
  .venv/bin/python prototype/push_to_tablet.py http://192.168.1.50:8765 prototype/output/ws-thinkabara-unicorn

  # Push a vector drawing JSON:
  .venv/bin/python prototype/push_to_tablet.py http://192.168.1.50:8765 prototype/drawings/unicorn.json

  # Push a Pastelki SVG:
  .venv/bin/python prototype/push_to_tablet.py http://192.168.1.50:8765 android/app/src/main/assets/pastelki/svg/zwierzeta/butterfly.svg --title "Butterfly"
"""
from __future__ import annotations

import argparse
import base64
import json
from pathlib import Path

import requests


def push_path(base_url: str, target: Path, title: str | None = None, category: str = "✨ Мои рисунки") -> dict:
    base = base_url.rstrip("/")

    if target.is_dir():
        manifest_path = target / "manifest.json"
        if manifest_path.exists():
            manifest = json.loads(manifest_path.read_text(encoding="utf-8-sig"))
            step_entries = manifest.get("steps", [])
            resolved_title = title or manifest.get("title") or target.name
        else:
            files = sorted(target.glob("step-[0-9][0-9].png"))
            step_entries = [{"step": i, "file": f.name, "instruction": f"Стъпка {i}"} for i, f in enumerate(files, 1)]
            resolved_title = title or target.name

        if not step_entries:
            raise RuntimeError(f"No step PNG files found in {target}")

        steps_payload = []
        for entry in step_entries:
            png_bytes = (target / entry["file"]).read_bytes()
            steps_payload.append(
                {
                    "instruction": entry.get("instruction", f"Стъпка {entry.get('step', len(steps_payload) + 1)}"),
                    "pngBase64": base64.b64encode(png_bytes).decode("ascii"),
                }
            )
        resp = requests.post(
            f"{base}/api/drawings/steps",
            json={"title": resolved_title, "category": category, "steps": steps_payload},
            timeout=20,
        )
        resp.raise_for_status()
        return resp.json()

    if target.suffix.lower() == ".json":
        spec = json.loads(target.read_text(encoding="utf-8-sig"))
        if title:
            spec["title"] = title
        spec["category"] = category
        resp = requests.post(f"{base}/api/drawings/vector", json=spec, timeout=20)
        resp.raise_for_status()
        return resp.json()

    if target.suffix.lower() == ".svg":
        svg_text = target.read_text(encoding="utf-8")
        resp = requests.post(
            f"{base}/api/drawings/svg",
            json={"title": title or target.stem, "category": category, "svg": svg_text},
            timeout=20,
        )
        resp.raise_for_status()
        return resp.json()

    raise ValueError(f"Unsupported input: {target} (expected steps directory, .json, or .svg)")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("endpoint", help="Tablet LAN endpoint URL, e.g. http://192.168.1.50:8765")
    p.add_argument("target", type=Path, help="Steps folder, vector .json, or Pastelki .svg")
    p.add_argument("--title", default=None)
    p.add_argument("--category", default="✨ Мои рисунки")
    args = p.parse_args()
    res = push_path(args.endpoint, args.target, title=args.title, category=args.category)
    print("Pushed to tablet:", json.dumps(res, ensure_ascii=False))


if __name__ == "__main__":
    main()
