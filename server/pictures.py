import asyncio
import base64
import copy
import io
import json
import os
import secrets
from pathlib import Path

import httpx
from PIL import Image, ImageChops, ImageFilter

# Where ComfyUI listens, e.g. http://comfyui:8188. Empty turns the picture
# maker off: /api/health says so and /api/imagine answers "error".
COMFY = os.environ.get("COMFYUI_URL", "").strip().rstrip("/")
WORKFLOW = json.loads(Path(__file__).with_name("workflow.json").read_text())
MODEL = WORKFLOW["1"]["inputs"]["ckpt_name"]


def configured() -> bool:
    return COMFY.startswith(("http://", "https://"))


def hollow(lines: Image.Image, thick: int = 7, edge: int = 5) -> Image.Image:
    """Turn black areas wider than `thick` pixels into outlines about two
    pixels wide, so shading the model adds can still be traced. Thinner
    lines are kept as they are. `lines` is black (0) on white (255), mode L."""
    # An opening of the black areas keeps only those `thick` pixels across.
    solid = lines.filter(ImageFilter.MaxFilter(thick)).filter(
        ImageFilter.MinFilter(thick)
    )
    inside = solid.filter(ImageFilter.MaxFilter(edge))  # Shrink them by 2 px.
    return ImageChops.lighter(lines, ImageChops.invert(inside))


def line_drawing(data: bytes) -> str:
    with Image.open(io.BytesIO(data), formats=["PNG"]) as image:
        if image.size != (640, 512):
            raise ValueError("Unexpected image dimensions")
        gray = image.convert("L").filter(ImageFilter.MedianFilter(3))
    lines = hollow(gray.point(lambda value: 255 if value >= 170 else 0)).convert("1")
    lines.info.clear()  # Drop embedded ComfyUI graph and other PNG metadata.
    output = io.BytesIO()
    lines.save(output, format="PNG")
    return "data:image/png;base64," + base64.b64encode(output.getvalue()).decode(
        "ascii"
    )


async def cancel(job: str) -> None:
    """Drop a queued job and interrupt it if it is running. Best effort."""
    try:
        async with httpx.AsyncClient(timeout=5, trust_env=False) as client:
            await client.post(f"{COMFY}/queue", json={"delete": [job]})
            await client.post(f"{COMFY}/interrupt", json={"prompt_id": job})
    except httpx.HTTPError:
        pass


async def draw(client: httpx.AsyncClient, subject: str, job_info: dict) -> str:
    graph = copy.deepcopy(WORKFLOW)
    positive = graph["2"]["inputs"]
    positive["text"] = positive["text"].format(subject=subject)
    graph["5"]["inputs"]["seed"] = secrets.randbits(53)
    queued = await client.post(f"{COMFY}/prompt", json={"prompt": graph})
    job = queued.raise_for_status().json()["prompt_id"]
    job_info["id"] = job
    while True:
        await asyncio.sleep(0.25)
        response = await client.get(f"{COMFY}/history/{job}")
        history = response.raise_for_status().json()
        if job in history:
            break
    result = history[job]
    if result["status"]["status_str"] != "success":
        raise ValueError("Image generation failed")
    preview = result["outputs"]["7"]["images"][0]
    if preview["type"] != "temp":
        raise ValueError("Expected a temporary preview")
    image = await client.get(f"{COMFY}/view", params=preview)
    return line_drawing(image.raise_for_status().content)
