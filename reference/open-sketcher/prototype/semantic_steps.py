"""Decompose ONE line-art image into pixel-aligned cumulative drawing steps.

Pipeline:
1. Normalize image to 160x128 binary ink mask (aspect-preserving, clean margins).
2. Zhang-Suen skeletonization + junction/corner splitting into distinct stroke
   primitives (breaks apart touching outlines like head + ears + body).
3. Multi-source BFS over the original ink mask so 100% of original dark pixels
   belong to a stroke primitive with zero coordinate shift.
4. Group stroke primitives into 4-6 pedagogical steps:
   - With Gemini Vision (`--use-gemini` / when GEMINI_API_KEY is set): renders a
     numbered color-coded stroke map and asks Gemini to group stroke IDs into
     child-friendly drawing steps with Bulgarian instructions.
   - Offline fallback (`--offline`): heuristic ordering (large foundational
     contours -> structural limbs -> interior features -> fine details).
5. Render cumulative 160x128 frames (`step-01.png .. step-NN.png`) with optional
   two-tone highlighting (previously drawn lines in black, new step in bright red).
"""
from __future__ import annotations

import argparse
import io
import json
import math
import os
import sys
from collections import Counter, deque
from dataclasses import dataclass
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, ImageOps

from env_loader import get_gemini_api_key

WIDTH, HEIGHT = 160, 128
PRIOR_COLOR = (0, 0, 0)
NEW_COLOR = (225, 20, 20)

# High-contrast palette for labeled stroke debug / VLM overlay
PALETTE = [
    (220, 38, 38),
    (37, 99, 235),
    (22, 163, 74),
    (217, 119, 6),
    (147, 51, 234),
    (8, 145, 178),
    (219, 39, 119),
    (101, 163, 13),
    (234, 88, 12),
    (79, 70, 229),
    (13, 148, 136),
    (190, 24, 93),
]


@dataclass
class StrokePrimitive:
    sid: int
    skeleton_pixels: list[tuple[int, int]]
    ink_pixels: list[tuple[int, int]]
    bbox: tuple[int, int, int, int]
    centroid: tuple[float, float]
    area_span: int


def _otsu_threshold(gray_img: Image.Image) -> int:
    hist = gray_img.histogram()
    total = sum(hist)
    if total == 0:
        return 160
    sum_total = sum(i * hist[i] for i in range(256))
    sum_b = 0.0
    w_b = 0
    best_var = -1.0
    best_t = 160
    for t in range(256):
        w_b += hist[t]
        if w_b == 0:
            continue
        w_f = total - w_b
        if w_f == 0:
            break
        sum_b += t * hist[t]
        m_b = sum_b / w_b
        m_f = (sum_total - sum_b) / w_f
        var_between = w_b * w_f * (m_b - m_f) ** 2
        if var_between > best_var:
            best_var = var_between
            best_t = t
    return max(80, min(215, best_t))


def load_binary_ink(path: Path, threshold: int | None = None, margin: int = 6) -> set[tuple[int, int]]:
    with Image.open(path) as src:
        gray = ImageOps.exif_transpose(src).convert("L")
        if gray.size != (WIDTH, HEIGHT):
            gray.thumbnail((WIDTH - margin * 2, HEIGHT - margin * 2), Image.Resampling.LANCZOS)
            canvas = Image.new("L", (WIDTH, HEIGHT), 255)
            canvas.paste(gray, ((WIDTH - gray.width) // 2, (HEIGHT - gray.height) // 2))
        else:
            canvas = gray

    t = threshold if threshold is not None else _otsu_threshold(canvas)
    px = canvas.load()
    ink = {(x, y) for y in range(HEIGHT) for x in range(WIDTH) if px[x, y] < t}
    if not ink:
        raise ValueError(f"No dark ink pixels found (threshold={t}); try adjusting --threshold.")

    # Remove isolated 1-2px noise specks
    cleaned: set[tuple[int, int]] = set()
    visited: set[tuple[int, int]] = set()
    for pt in ink:
        if pt in visited:
            continue
        comp = []
        q = deque([pt])
        visited.add(pt)
        while q:
            cx, cy = q.popleft()
            comp.append((cx, cy))
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    if dx == 0 and dy == 0:
                        continue
                    nb = (cx + dx, cy + dy)
                    if nb in ink and nb not in visited:
                        visited.add(nb)
                        q.append(nb)
        if len(comp) >= 3:
            cleaned.update(comp)
    return cleaned or ink


def zhang_suen_thin(ink: set[tuple[int, int]]) -> set[tuple[int, int]]:
    """Zhang-Suen thinning on a binary pixel set."""
    grid = [[0] * WIDTH for _ in range(HEIGHT)]
    for x, y in ink:
        grid[y][x] = 1

    active = set(ink)
    changed = True
    while changed:
        changed = False
        for step in (0, 1):
            to_remove = []
            for x, y in active:
                if x <= 0 or x >= WIDTH - 1 or y <= 0 or y >= HEIGHT - 1:
                    continue
                p2 = grid[y - 1][x]
                p3 = grid[y - 1][x + 1]
                p4 = grid[y][x + 1]
                p5 = grid[y + 1][x + 1]
                p6 = grid[y + 1][x]
                p7 = grid[y + 1][x - 1]
                p8 = grid[y][x - 1]
                p9 = grid[y - 1][x - 1]
                neighbors = p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9
                if not (2 <= neighbors <= 6):
                    continue
                seq = (p2, p3, p4, p5, p6, p7, p8, p9, p2)
                transitions = sum(1 for i in range(8) if seq[i] == 0 and seq[i + 1] == 1)
                if transitions != 1:
                    continue
                if step == 0:
                    if (p2 * p4 * p6) != 0 or (p4 * p6 * p8) != 0:
                        continue
                else:
                    if (p2 * p4 * p8) != 0 or (p2 * p6 * p8) != 0:
                        continue
                to_remove.append((x, y))
            if to_remove:
                changed = True
                for x, y in to_remove:
                    grid[y][x] = 0
                    active.remove((x, y))
    return active


def _neighbors8(pt: tuple[int, int], pts: set[tuple[int, int]]) -> list[tuple[int, int]]:
    x, y = pt
    out = []
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            if dx == 0 and dy == 0:
                continue
            nb = (x + dx, y + dy)
            if nb in pts:
                out.append(nb)
    return out


def _trace_chain(component: set[tuple[int, int]]) -> list[tuple[int, int]]:
    """Order a 1-pixel-wide skeleton component into a walkable path."""
    endpoints = [p for p in component if len(_neighbors8(p, component)) <= 1]
    start = min(endpoints) if endpoints else min(component)
    ordered = [start]
    visited = {start}
    cur = start
    while True:
        nbs = [nb for nb in _neighbors8(cur, component) if nb not in visited]
        if not nbs:
            break
        # Prefer orthogonal step over diagonal for smoother traversal
        nbs.sort(key=lambda nb: abs(nb[0] - cur[0]) + abs(nb[1] - cur[1]))
        cur = nbs[0]
        visited.add(cur)
        ordered.append(cur)
    # Include any leftover pixels in tiny loops
    if len(ordered) < len(component):
        for p in sorted(component - visited):
            ordered.append(p)
    return ordered


def _is_closed_loop(chain: list[tuple[int, int]]) -> bool:
    if len(chain) < 6:
        return False
    dx = abs(chain[0][0] - chain[-1][0])
    dy = abs(chain[0][1] - chain[-1][1])
    return dx <= 2 and dy <= 2


def _split_at_sharp_corners(chain: list[tuple[int, int]], window: int = 6, angle_deg: float = 65.0) -> list[list[tuple[int, int]]]:
    """Split a long open stroke polyline at sharp corners (e.g. merged multi-part outlines).

    Short curves and small closed loops (e.g. ears, eyes, wheels) are kept intact.
    """
    if _is_closed_loop(chain) and len(chain) < 60:
        return [chain]
    if len(chain) < 55:
        return [chain]
    cos_thresh = math.cos(math.radians(angle_deg))
    cut_indices: list[int] = []
    last_cut = -window
    for i in range(window, len(chain) - window):
        if i - last_cut < window * 2:
            continue
        ax, ay = chain[i - window]
        bx, by = chain[i]
        cx, cy = chain[i + window]
        v1x, v1y = bx - ax, by - ay
        v2x, v2y = cx - bx, cy - by
        n1 = math.hypot(v1x, v1y)
        n2 = math.hypot(v2x, v2y)
        if n1 < 3.0 or n2 < 3.0:
            continue
        dot = (v1x * v2x + v1y * v2y) / (n1 * n2)
        if dot < cos_thresh:
            cut_indices.append(i)
            last_cut = i
    if not cut_indices:
        return [chain]
    segments = []
    prev = 0
    for idx in cut_indices:
        seg = chain[prev : idx + 1]
        if len(seg) >= 3:
            segments.append(seg)
        prev = idx
    tail = chain[prev:]
    if len(tail) >= 3:
        segments.append(tail)
    return segments or [chain]


def _endpoint_tangent(chain: list[tuple[int, int]], at_start: bool, span: int = 7) -> tuple[float, float] | None:
    """Return unit vector pointing OUTWARD from the specified endpoint of a chain."""
    if len(chain) < 3:
        return None
    k = min(span, len(chain) - 1)
    if at_start:
        p_end = chain[0]
        p_in = chain[k]
    else:
        p_end = chain[-1]
        p_in = chain[-1 - k]
    vx = float(p_end[0] - p_in[0])
    vy = float(p_end[1] - p_in[1])
    norm = math.hypot(vx, vy)
    if norm < 1e-6:
        return None
    return vx / norm, vy / norm


def _stitch_smooth_junctions(
    chains: dict[int, list[tuple[int, int]]],
    max_gap: float = 5.0,
    max_angle_deg: float = 34.0,
) -> dict[int, list[tuple[int, int]]]:
    """Reconnect stroke chains that meet smoothly across a T/X junction (good continuation).

    For example, when whiskers cross a head circle, the head circle segments have
    collinear tangents across the crossing and stitch back into one continuous head,
    while each whisker stitches across into one continuous whisker.
    """
    cos_min = math.cos(math.radians(max_angle_deg))
    # Union-find over endpoints: each chain has two ends (sid, 0=start) and (sid, 1=end)
    chains = {sid: list(pts) for sid, pts in chains.items()}
    merged_any = True
    while merged_any:
        merged_any = False
        best_pair = None
        best_score = -1.0
        sids = list(chains.keys())
        for i in range(len(sids)):
            sid_a = sids[i]
            ca = chains[sid_a]
            if len(ca) < 3 or _is_closed_loop(ca):
                continue
            for j in range(i + 1, len(sids)):
                sid_b = sids[j]
                cb = chains[sid_b]
                if len(cb) < 3 or _is_closed_loop(cb):
                    continue
                for end_a in (0, 1):
                    pa = ca[0] if end_a == 0 else ca[-1]
                    ta = _endpoint_tangent(ca, at_start=(end_a == 0))
                    if ta is None:
                        continue
                    for end_b in (0, 1):
                        pb = cb[0] if end_b == 0 else cb[-1]
                        dist = math.hypot(pa[0] - pb[0], pa[1] - pb[1])
                        if dist > max_gap:
                            continue
                        tb = _endpoint_tangent(cb, at_start=(end_b == 0))
                        if tb is None:
                            continue
                        # Outward tangents of two smoothly continuing strokes point OPPOSITE each other: dot(ta, -tb) ~ 1
                        align = -(ta[0] * tb[0] + ta[1] * tb[1])
                        if align < cos_min:
                            continue
                        # Also check gap direction roughly agrees with outward tangent if gap >= 2px
                        if dist >= 2.0:
                            gx, gy = (pb[0] - pa[0]) / dist, (pb[1] - pa[1]) / dist
                            g_align_a = ta[0] * gx + ta[1] * gy
                            g_align_b = -(tb[0] * gx + tb[1] * gy)
                            if g_align_a < 0.5 or g_align_b < 0.5:
                                continue
                        score = align - 0.04 * dist
                        if score > best_score:
                            best_score = score
                            best_pair = (sid_a, end_a, sid_b, end_b)

        if best_pair is not None:
            sid_a, end_a, sid_b, end_b = best_pair
            ca = chains[sid_a]
            cb = chains[sid_b]
            # Orient so ca ends at pa and cb starts at pb
            if end_a == 0:
                ca = list(reversed(ca))
            if end_b == 1:
                cb = list(reversed(cb))
            chains[sid_a] = ca + cb
            del chains[sid_b]
            merged_any = True

    return chains


def extract_stroke_primitives(ink: set[tuple[int, int]], max_primitives: int = 36) -> list[StrokePrimitive]:
    """Break binary ink into clean, pixel-aligned stroke primitives."""
    skel = zhang_suen_thin(ink)
    if not skel:
        skel = set(ink)

    # Identify junction pixels (>=3 neighbors in skeleton)
    junctions = {p for p in skel if len(_neighbors8(p, skel)) >= 3}
    # Dilate junctions by 1px only if that pixel touches >=2 non-junction branches
    cut_pts = set(junctions)

    non_junction = skel - cut_pts
    raw_segments: list[list[tuple[int, int]]] = []
    visited: set[tuple[int, int]] = set()
    for pt in sorted(non_junction):
        if pt in visited:
            continue
        comp: set[tuple[int, int]] = set()
        q = deque([pt])
        visited.add(pt)
        while q:
            cur = q.popleft()
            comp.add(cur)
            for nb in _neighbors8(cur, non_junction):
                if nb not in visited:
                    visited.add(nb)
                    q.append(nb)
        chain = _trace_chain(comp)
        # Split long curves/polygons only at sharp corners (e.g. triangles/ears)
        for sub in _split_at_sharp_corners(chain):
            raw_segments.append(sub)

    if not raw_segments:
        raw_segments = [list(skel)]

    # Stitch segments that meet smoothly across T/X junctions (good continuation)
    stitched = _stitch_smooth_junctions({i: seg for i, seg in enumerate(raw_segments, 1)})
    raw_segments = list(stitched.values())

    # Assign each skeleton pixel to a segment id (1..N)
    skel_owner: dict[tuple[int, int], int] = {}
    for idx, seg in enumerate(raw_segments, 1):
        for p in seg:
            skel_owner[p] = idx

    # Merge tiny spur segments (< 6 skeleton pixels) into nearest neighboring segment
    seg_pixels: dict[int, list[tuple[int, int]]] = {i: list(seg) for i, seg in enumerate(raw_segments, 1)}
    for sid in list(seg_pixels.keys()):
        pts = seg_pixels.get(sid)
        if not pts or len(pts) >= 6 or len(seg_pixels) <= 4:
            continue
        # Search 2-pixel neighborhood in skeleton for an adjacent larger segment
        neighbor_votes: Counter[int] = Counter()
        for x, y in pts:
            for dx in range(-2, 3):
                for dy in range(-2, 3):
                    other = skel_owner.get((x + dx, y + dy))
                    if other and other != sid and other in seg_pixels:
                        neighbor_votes[other] += 1
        if neighbor_votes:
            target = neighbor_votes.most_common(1)[0][0]
            seg_pixels[target].extend(pts)
            for p in pts:
                skel_owner[p] = target
            del seg_pixels[sid]

    # Multi-source BFS over original ink mask to assign EVERY ink pixel to its nearest stroke primitive
    ink_owner: dict[tuple[int, int], int] = {}
    q: deque[tuple[int, int]] = deque()
    for p, sid in skel_owner.items():
        if p in ink:
            ink_owner[p] = sid
            q.append(p)
    # Also seed any unowned skeleton pixels touching ink
    while q:
        x, y = q.popleft()
        sid = ink_owner[(x, y)]
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                if dx == 0 and dy == 0:
                    continue
                nb = (x + dx, y + dy)
                if nb in ink and nb not in ink_owner:
                    ink_owner[nb] = sid
                    q.append(nb)

    # Any disconnected ink dots that vanished during thinning become their own small primitive
    next_sid = max(seg_pixels.keys(), default=0) + 1
    unassigned = ink - set(ink_owner.keys())
    while unassigned:
        seed = unassigned.pop()
        comp_pts = [seed]
        cq = deque([seed])
        while cq:
            cx, cy = cq.popleft()
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    nb = (cx + dx, cy + dy)
                    if nb in unassigned:
                        unassigned.remove(nb)
                        comp_pts.append(nb)
                        cq.append(nb)
        for p in comp_pts:
            ink_owner[p] = next_sid
        seg_pixels[next_sid] = comp_pts
        next_sid += 1

    # Group ink pixels by sid
    ink_by_sid: dict[int, list[tuple[int, int]]] = {}
    for p, sid in ink_owner.items():
        ink_by_sid.setdefault(sid, []).append(p)

    # If there are too many tiny fragments, iteratively merge smallest adjacent fragments
    while len(ink_by_sid) > max_primitives:
        smallest_sid = min(ink_by_sid, key=lambda s: len(ink_by_sid[s]))
        pts = ink_by_sid[smallest_sid]
        adj: Counter[int] = Counter()
        for x, y in pts:
            for dx in (-2, -1, 0, 1, 2):
                for dy in (-2, -1, 0, 1, 2):
                    other = ink_owner.get((x + dx, y + dy))
                    if other and other != smallest_sid and other in ink_by_sid:
                        adj[other] += 1
        if adj:
            target = adj.most_common(1)[0][0]
        else:
            # Merge with nearest centroid
            sx = sum(p[0] for p in pts) / len(pts)
            sy = sum(p[1] for p in pts) / len(pts)
            target = min(
                (s for s in ink_by_sid if s != smallest_sid),
                key=lambda s: (sum(p[0] for p in ink_by_sid[s]) / len(ink_by_sid[s]) - sx) ** 2
                + (sum(p[1] for p in ink_by_sid[s]) / len(ink_by_sid[s]) - sy) ** 2,
            )
        ink_by_sid[target].extend(pts)
        seg_pixels.setdefault(target, []).extend(seg_pixels.pop(smallest_sid, []))
        for p in pts:
            ink_owner[p] = target
        del ink_by_sid[smallest_sid]

    # Build clean 1..K StrokePrimitive list sorted largest-first
    sorted_sids = sorted(ink_by_sid.keys(), key=lambda s: -len(ink_by_sid[s]))
    primitives: list[StrokePrimitive] = []
    for new_id, old_sid in enumerate(sorted_sids, 1):
        i_pts = ink_by_sid[old_sid]
        s_pts = seg_pixels.get(old_sid, i_pts)
        xs = [p[0] for p in i_pts]
        ys = [p[1] for p in i_pts]
        bbox = (min(xs), min(ys), max(xs), max(ys))
        cx = sum(xs) / len(xs)
        cy = sum(ys) / len(ys)
        span = max(1, (bbox[2] - bbox[0] + 1) * (bbox[3] - bbox[1] + 1))
        primitives.append(
            StrokePrimitive(
                sid=new_id,
                skeleton_pixels=s_pts,
                ink_pixels=i_pts,
                bbox=bbox,
                centroid=(cx, cy),
                area_span=span,
            )
        )
    return primitives


def render_labeled_overlay(primitives: list[StrokePrimitive], scale: int = 4) -> Image.Image:
    """Render a 640x512 color-coded numbered stroke map for VLM or human inspection."""
    img = Image.new("RGB", (WIDTH * scale, HEIGHT * scale), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    for prim in primitives:
        color = PALETTE[(prim.sid - 1) % len(PALETTE)]
        for x, y in prim.ink_pixels:
            draw.rectangle(
                [x * scale, y * scale, (x + 1) * scale - 1, (y + 1) * scale - 1],
                fill=color,
            )

    try:
        font = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 14)
    except Exception:
        font = ImageFont.load_default()

    # Place a white pill badge with each stroke ID near the midpoint of its skeleton
    for prim in primitives:
        color = PALETTE[(prim.sid - 1) % len(PALETTE)]
        anchor = prim.skeleton_pixels[len(prim.skeleton_pixels) // 2]
        px = max(14, min(WIDTH * scale - 18, int(anchor[0] * scale)))
        py = max(12, min(HEIGHT * scale - 14, int(anchor[1] * scale)))
        label = str(prim.sid)
        tb = draw.textbbox((0, 0), label, font=font)
        tw, th = tb[2] - tb[0], tb[3] - tb[1]
        draw.rounded_rectangle(
            [px - tw // 2 - 4, py - th // 2 - 2, px + tw // 2 + 4, py + th // 2 + 3],
            radius=4,
            fill=(255, 255, 255),
            outline=color,
            width=2,
        )
        draw.text((px - tw // 2, py - th // 2 - 1), label, fill=(0, 0, 0), font=font)
    return img


def group_strokes_offline(primitives: list[StrokePrimitive], num_steps: int = 5) -> list[dict]:
    """Heuristic offline grouping (not AI semantic understanding).

    Orders large/central foundational strokes first, then medium structural parts,
    then interior/smaller details.
    """
    n = len(primitives)
    k = max(1, min(num_steps, n))
    if n <= 1:
        return [{"instruction": "Нарисувай цялата картинка.", "stroke_ids": [p.sid for p in primitives]}]

    cx_img, cy_img = WIDTH / 2.0, HEIGHT / 2.0

    def foundation_score(p: StrokePrimitive) -> float:
        dist = math.hypot((p.centroid[0] - cx_img) / WIDTH, (p.centroid[1] - cy_img) / HEIGHT)
        # Prefer large bounding-box span & longer ink strokes near center first
        return (len(p.ink_pixels) * 1.4 + math.sqrt(p.area_span) * 3.0) * (1.25 - 0.5 * dist)

    ordered = sorted(primitives, key=foundation_score, reverse=True)
    # Distribute by cumulative ink budget so steps feel balanced (slightly heavier step 1)
    total_ink = sum(len(p.ink_pixels) for p in ordered)
    weights = [1.35] + [1.0] * (k - 1)
    weight_sum = sum(weights)
    targets = [total_ink * (w / weight_sum) for w in weights]

    buckets: list[list[int]] = [[] for _ in range(k)]
    step_idx = 0
    acc = 0
    for i, prim in enumerate(ordered):
        remaining_prims = n - i
        remaining_steps = k - step_idx
        if step_idx < k - 1 and buckets[step_idx] and (acc >= targets[step_idx] or remaining_prims <= remaining_steps - 1):
            step_idx += 1
            acc = 0
        buckets[step_idx].append(prim.sid)
        acc += len(prim.ink_pixels)

    bg_templates = [
        "Нарисувай основната форма.",
        "Добави големите части.",
        "Добави следващите линии.",
        "Нарисувай детайлите.",
        "Добави малките щрихи.",
        "Завърши рисунката!",
    ]
    steps = []
    for idx, sids in enumerate(buckets):
        if not sids:
            continue
        label = bg_templates[min(idx, len(bg_templates) - 1)]
        if idx == len(buckets) - 1 and len(buckets) > 1:
            label = "Завърши с последните детайли!"
        steps.append({"instruction": label, "stroke_ids": sids})
    return steps


def group_strokes_with_gemini(
    primitives: list[StrokePrimitive],
    original_image: Image.Image,
    labeled_overlay: Image.Image,
    idea: str,
    num_steps: int = 5,
    model: str = "gemini-2.5-flash",
    api_key: str | None = None,
) -> list[dict]:
    """Ask Gemini Vision to group numbered strokes into pedagogical Bulgarian drawing steps."""
    key = get_gemini_api_key(api_key)
    if not key:
        raise RuntimeError("GEMINI_API_KEY is required for Gemini semantic step grouping.")
    from google import genai
    from google.genai import types

    all_ids = [p.sid for p in primitives]
    stroke_meta = [
        {
            "id": p.sid,
            "pixels": len(p.ink_pixels),
            "bbox": list(p.bbox),
            "center": [round(p.centroid[0], 1), round(p.centroid[1], 1)],
        }
        for p in primitives
    ]

    prompt = (
        f"You are an art teacher creating a step-by-step drawing lesson for a 5-year-old child.\n"
        f"Drawing subject: {idea or 'a child-friendly drawing'}.\n"
        f"Image 1 is the original line drawing. Image 2 shows the exact same drawing split into "
        f"{len(primitives)} numbered, color-coded strokes (IDs 1..{len(primitives)}).\n"
        f"Stroke coordinates (160x128 canvas): {json.dumps(stroke_meta)}\n\n"
        f"Group ALL stroke IDs {all_ids} into {num_steps} pedagogical, cumulative drawing steps:\n"
        f"- Step 1: Main foundational shape (e.g., head or body outline).\n"
        f"- Middle steps: Major attached parts in natural drawing order (e.g., ears, body, legs, wings, hat, roof).\n"
        f"- Later steps: Face (eyes, nose, mouth) and small fun details (whiskers, spots, stars).\n"
        f"- Every stroke ID from 1 to {len(primitives)} must appear ONCE and ONLY ONCE.\n"
        f"- Keep each Bulgarian instruction short (3-8 words), warm, simple, and spoken directly to a 5-year-old "
        f"(e.g., 'Нарисувай главичката.', 'Добави ушичките.', 'Нарисувай очички и усмивка.').\n\n"
        f'Return ONLY valid JSON matching: {{"title": "<short Bulgarian title>", "steps": [{{"instruction": "<Bulgarian>", "stroke_ids": [1, 2]}}]}}'
    )

    client = genai.Client(api_key=key, http_options={"timeout": 45_000})
    response = client.models.generate_content(
        model=model,
        contents=[prompt, original_image, labeled_overlay],
        config=types.GenerateContentConfig(
            response_mime_type="application/json",
            temperature=0.2,
        ),
    )
    raw_text = (response.text or "").strip()
    data = json.loads(raw_text)
    raw_steps = data.get("steps") or []
    if not isinstance(raw_steps, list) or not raw_steps:
        raise RuntimeError(f"Gemini returned invalid step grouping: {raw_text[:200]}")

    # Validate & deduplicate IDs so 100% of original strokes are covered
    valid_set = set(all_ids)
    seen: set[int] = set()
    cleaned_steps: list[dict] = []
    for st in raw_steps:
        sids = []
        for x in st.get("stroke_ids") or []:
            if isinstance(x, int) and x in valid_set and x not in seen:
                seen.add(x)
                sids.append(x)
        if sids:
            cleaned_steps.append(
                {
                    "instruction": str(st.get("instruction") or f"Стъпка {len(cleaned_steps) + 1}"),
                    "stroke_ids": sids,
                }
            )

    missing = sorted(valid_set - seen)
    if missing and cleaned_steps:
        # Attach any missed strokes to the final step so nothing disappears
        cleaned_steps[-1]["stroke_ids"].extend(missing)
    elif missing:
        cleaned_steps.append({"instruction": "Нарисувай картинката.", "stroke_ids": missing})

    return cleaned_steps


def decompose_image(
    image_path: Path,
    output_dir: Path,
    steps: int = 5,
    threshold: int | None = None,
    idea: str = "",
    use_gemini: bool | None = None,
    highlight_new: bool = True,
    gemini_model: str = "gemini-2.5-flash",
    api_key: str | None = None,
) -> dict:
    ink = load_binary_ink(image_path, threshold=threshold)
    primitives = extract_stroke_primitives(ink)
    prim_by_id = {p.sid: p for p in primitives}

    # Build clean 160x128 black-on-white reference + 640x512 labeled stroke map
    ref_img = Image.new("RGB", (WIDTH, HEIGHT), (255, 255, 255))
    ref_px = ref_img.load()
    for x, y in ink:
        ref_px[x, y] = (0, 0, 0)
    overlay = render_labeled_overlay(primitives, scale=4)

    want_gemini = use_gemini if use_gemini is not None else bool(get_gemini_api_key(api_key))
    grouping_mode = "offline-stroke-heuristic"
    if want_gemini:
        try:
            step_plan = group_strokes_with_gemini(
                primitives=primitives,
                original_image=ref_img.resize((WIDTH * 4, HEIGHT * 4), Image.Resampling.NEAREST),
                labeled_overlay=overlay,
                idea=idea,
                num_steps=steps,
                model=gemini_model,
                api_key=api_key,
            )
            grouping_mode = f"gemini-vision:{gemini_model}"
        except Exception as exc:
            print(f"Warning: Gemini Vision grouping failed ({exc}); falling back to offline stroke heuristic.")
            step_plan = group_strokes_offline(primitives, num_steps=steps)
    else:
        step_plan = group_strokes_offline(primitives, num_steps=steps)

    output_dir.mkdir(parents=True, exist_ok=True)
    for old in output_dir.glob("step-[0-9][0-9].png"):
        old.unlink()
    overlay.save(output_dir / "labeled-strokes.png")
    ref_img.save(output_dir / "normalized-160x128.png")

    cumulative_prior: set[tuple[int, int]] = set()
    manifest_steps = []
    for idx, st in enumerate(step_plan, 1):
        new_pixels: set[tuple[int, int]] = set()
        for sid in st["stroke_ids"]:
            prim = prim_by_id.get(sid)
            if prim:
                new_pixels.update(prim.ink_pixels)

        frame = Image.new("RGB", (WIDTH, HEIGHT), (255, 255, 255))
        fpx = frame.load()
        for x, y in cumulative_prior:
            fpx[x, y] = PRIOR_COLOR
        active_color = NEW_COLOR if (highlight_new and idx > 1) else PRIOR_COLOR
        for x, y in new_pixels:
            fpx[x, y] = active_color

        filename = f"step-{idx:02}.png"
        frame.save(output_dir / filename)
        cumulative_prior.update(new_pixels)
        manifest_steps.append(
            {
                "step": idx,
                "file": filename,
                "instruction": st["instruction"],
                "stroke_ids": st["stroke_ids"],
                "added_pixels": len(new_pixels),
            }
        )
        print(f"{idx}. {st['instruction']} (+{len(new_pixels)}px, strokes={st['stroke_ids']})")

    manifest = {
        "title": idea or image_path.stem,
        "canvas": [WIDTH, HEIGHT],
        "highlight_new": highlight_new,
        "grouping": grouping_mode,
        "stroke_primitive_count": len(primitives),
        "total_ink_pixels": len(ink),
        "steps": manifest_steps,
    }
    (output_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Decomposed {len(ink)} ink pixels ({len(primitives)} stroke primitives) -> {len(manifest_steps)} aligned steps ({grouping_mode}).")
    return manifest


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("image", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--steps", type=int, default=5)
    p.add_argument("--threshold", type=int, default=None, help="Manual ink threshold (1..254); defaults to Otsu")
    p.add_argument("--idea", default="", help="Drawing subject (e.g. in Bulgarian) to guide semantic grouping")
    p.add_argument("--use-gemini", dest="use_gemini", action="store_true", default=None)
    p.add_argument("--offline", dest="use_gemini", action="store_false")
    p.add_argument("--no-highlight", dest="highlight_new", action="store_false", default=True)
    p.add_argument("--gemini-model", default="gemini-2.5-flash")
    args = p.parse_args()
    decompose_image(
        image_path=args.image,
        output_dir=args.output,
        steps=args.steps,
        threshold=args.threshold,
        idea=args.idea,
        use_gemini=args.use_gemini,
        highlight_new=args.highlight_new,
        gemini_model=args.gemini_model,
    )


if __name__ == "__main__":
    main()
