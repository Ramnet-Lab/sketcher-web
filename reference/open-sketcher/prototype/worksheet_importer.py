"""Parent-operated worksheet downloader, multi-panel step extractor, and 160x128 aligner.

Supports:
- Polite browsing & single-sheet downloading (honoring robots.txt, Crawl-delay,
  and HTTP 429/bot-gate stops — never bypassing CAPTCHAs or paywalls) for:
  * thinkabara.com/how-to-draw
  * superstarworksheets.com/how-to-draw/
  * howtodrawforkids.com/drawing-worksheets/
  * weareteachers.com/directed-drawing-activities/
  * verbnow.com/how-to-draw/
  * monkeypen.com/collections/how-to-draw (local --file fallback when 429 rate-limited)
- Local multi-panel PNG / JPG / WebP / PDF worksheets (`--file`).
- Automatic panel grid detection (dark-bordered boxes OR light-gray rounded cards),
  step-label stripping, exact cross-step coordinate alignment onto 160x128, and
  two-tone rendering (black prior lines + bright red newly added step lines).
"""
from __future__ import annotations

import argparse
import io
import json
import re
import sys
import time
from collections import deque
from pathlib import Path
from urllib.parse import urljoin, urlparse
from urllib.robotparser import RobotFileParser

import requests
from bs4 import BeautifulSoup
from PIL import Image, ImageOps

WIDTH, HEIGHT = 160, 128
PRIOR_COLOR = (0, 0, 0)
NEW_COLOR = (225, 20, 20)
USER_AGENT = "SmartSketcherPersonalTool/1.0 (+local-personal-use)"

SITE_CATALOGS = {
    "thinkabara": "https://thinkabara.com/how-to-draw",
    "superstar": "https://superstarworksheets.com/how-to-draw/",
    "howtodrawforkids": "https://howtodrawforkids.com/drawing-worksheets/",
    "weareteachers": "https://www.weareteachers.com/directed-drawing-activities/",
    "verbnow": "https://verbnow.com/how-to-draw/",
    "monkeypen": "https://monkeypen.com/collections/how-to-draw",
}

_ROBOTS_CACHE: dict[str, tuple[RobotFileParser, float]] = {}
_LAST_FETCH_BY_HOST: dict[str, float] = {}


def _check_robots_and_throttle(url: str) -> None:
    parsed = urlparse(url)
    host = parsed.netloc.lower()
    if host not in _ROBOTS_CACHE:
        rp = RobotFileParser()
        delay = 1.0
        try:
            r = requests.get(f"{parsed.scheme}://{host}/robots.txt", headers={"User-Agent": USER_AGENT}, timeout=8)
            if r.status_code == 200:
                lines = r.text.splitlines()
                rp.parse(lines)
                for ln in lines:
                    m = re.match(r"^\s*crawl-delay\s*:\s*(\d+(?:\.\d+)?)", ln, re.I)
                    if m:
                        delay = max(delay, min(15.0, float(m.group(1))))
            else:
                rp.parse([])
        except Exception:
            rp.parse([])
        _ROBOTS_CACHE[host] = (rp, delay)

    rp, delay = _ROBOTS_CACHE[host]
    if not rp.can_fetch(USER_AGENT, url):
        raise PermissionError(f"Blocked by {host}/robots.txt for {url}; refusing to fetch.")

    last = _LAST_FETCH_BY_HOST.get(host)
    if last is not None:
        wait = delay - (time.monotonic() - last)
        if wait > 0:
            time.sleep(wait)
    _LAST_FETCH_BY_HOST[host] = time.monotonic()


def polite_get(url: str, timeout: int = 15) -> requests.Response:
    _check_robots_and_throttle(url)
    r = requests.get(url, headers={"User-Agent": USER_AGENT}, timeout=timeout, allow_redirects=True)
    if r.status_code == 429:
        raise RuntimeError(
            f"HTTP 429 rate-limited by {urlparse(url).netloc}. Respecting rate limit; "
            f"download the free sheet manually in your browser and import it with `--file <path>`."
        )
    if r.status_code in (401, 403):
        raise RuntimeError(f"HTTP {r.status_code} access denied at {url}; refusing to bypass.")
    ct = r.headers.get("content-type", "")
    if "html" in ct.lower():
        head = r.text[:2500].lower()
        if "cf-mitigated" in r.headers or "just a moment" in head or "captcha" in head or "turnstile" in head:
            raise RuntimeError(f"Anti-bot / CAPTCHA gate detected at {url}; stopping without bypassing.")
    r.raise_for_status()
    return r


def list_site_catalog(site: str, search: str = "", limit: int = 25) -> list[dict[str, str]]:
    if site not in SITE_CATALOGS:
        raise ValueError(f"Unknown site {site!r}; choose from {', '.join(SITE_CATALOGS)}")
    base_url = SITE_CATALOGS[site]
    r = polite_get(base_url)
    soup = BeautifulSoup(r.text, "html.parser")
    items: list[dict[str, str]] = []
    seen: set[str] = set()

    for a in soup.find_all("a", href=True):
        href = urljoin(base_url, a["href"]).split("#")[0]
        if href in seen:
            continue
        title = " ".join(a.get_text(" ", strip=True).split())
        low_href = href.lower()

        if site == "thinkabara":
            if not re.search(r"thinkabara\.com/how-to-draw/[a-z0-9-]+$", low_href):
                continue
            slug = low_href.rsplit("/", 1)[-1]
            title = title or slug.replace("-", " ").title()
        elif site == "superstar":
            if "superstarworksheets.com/how-to-draw/how-to-draw-" not in low_href:
                continue
        elif site == "howtodrawforkids":
            if not (low_href.endswith(".pdf") or ("howtodrawforkids.com/how-to-draw-" in low_href)):
                continue
        elif site == "weareteachers":
            if "how-to-draw" not in low_href and "directed-drawing" not in low_href:
                continue
            if low_href.rstrip("/") == base_url.rstrip("/"):
                continue
        elif site == "verbnow":
            if not re.search(r"verbnow\.com/how-to-draw-[a-z0-9-]+/?$", low_href):
                continue
        elif site == "monkeypen":
            if "/products/" not in low_href and not low_href.endswith(".pdf"):
                continue

        if not title:
            title = urlparse(href).path.strip("/").rsplit("/", 1)[-1].replace("-", " ").title()
        if search and search.lower() not in (title.lower() + " " + low_href):
            continue
        seen.add(href)
        items.append({"title": title[:80], "url": href, "site": site})
        if len(items) >= limit:
            break
    return items


def download_worksheet_assets(url: str, download_dir: Path) -> tuple[str, list[Path]]:
    """Fetch a single worksheet URL (direct image/PDF or tutorial page) into download_dir."""
    download_dir.mkdir(parents=True, exist_ok=True)
    parsed = urlparse(url)
    host = parsed.netloc.lower()
    low_path = parsed.path.lower()

    # Direct image or PDF URL
    if low_path.endswith((".png", ".jpg", ".jpeg", ".webp", ".pdf")):
        r = polite_get(url)
        fname = Path(parsed.path).name or "worksheet.png"
        out = download_dir / fname
        out.write_bytes(r.content)
        return out.stem.replace("-", " ").replace("_", " ").title(), [out]

    r = polite_get(url)
    soup = BeautifulSoup(r.text, "html.parser")
    page_title = (soup.title.get_text(" ", strip=True) if soup.title else parsed.path.strip("/").rsplit("/", 1)[-1])[:80]

    # Site-specific asset discovery
    # 1. Thinkabara: single high-res step-by-step webp sheet (ugabuga.co.il/how-to-draw/<slug>.webp)
    if "thinkabara.com" in host:
        for img in soup.find_all("img", src=True):
            src = urljoin(url, img["src"])
            if "/how-to-draw/" in src and "-thumb" not in src and src.lower().endswith((".webp", ".png", ".jpg", ".jpeg")):
                resp = polite_get(src)
                out = download_dir / Path(urlparse(src).path).name
                out.write_bytes(resp.content)
                return page_title, [out]

    # 2. Superstar Worksheets: prefer single combined HowToDraw*.pdf (not Step1/Done/Paper)
    pdfs = []
    for a in soup.find_all("a", href=True):
        href = urljoin(url, a["href"])
        if href.lower().endswith(".pdf"):
            pdfs.append(href)
    if "superstarworksheets.com" in host and pdfs:
        combined = [
            p for p in pdfs
            if "howtodraw" in p.lower()
            and "step" not in Path(urlparse(p).path).stem.lower()
            and "done" not in Path(urlparse(p).path).stem.lower()
            and "paper" not in Path(urlparse(p).path).stem.lower()
        ]
        target_pdf = combined[0] if combined else pdfs[0]
        resp = polite_get(target_pdf)
        out = download_dir / Path(urlparse(target_pdf).path).name
        out.write_bytes(resp.content)
        return page_title, [out]

    # 3. Verbnow / HowToDrawForKids tutorial pages: ordered individual step images or PDF
    if pdfs and "howtodrawforkids.com" in host:
        resp = polite_get(pdfs[0])
        out = download_dir / Path(urlparse(pdfs[0]).path).name
        out.write_bytes(resp.content)
        return page_title, [out]

    # Generic article step images (filter out icons/thumbnails/logos)
    step_imgs: list[str] = []
    seen_stems: set[str] = set()
    for img in soup.find_all("img"):
        src = img.get("data-src") or img.get("data-lazy-src") or img.get("src") or ""
        if not src:
            continue
        full = urljoin(url, src)
        low = full.lower()
        if not any(low.split("?")[0].endswith(ext) for ext in (".png", ".jpg", ".jpeg", ".webp")):
            continue
        if any(bad in low for bad in ("logo", "icon", "avatar", "cropped-", "pinterest", "facebook", "150x150", "300x")):
            continue
        # Normalize WordPress resized suffixes to avoid downloading duplicate sizes of the same step
        stem = re.sub(r"-\d+x\d+(?=\.(?:png|jpe?g|webp))", "", low.split("?")[0])
        stem = re.sub(r"\.jpg\.webp$", ".jpg", stem)
        if stem in seen_stems:
            continue
        seen_stems.add(stem)
        step_imgs.append(full)

    if not step_imgs:
        raise RuntimeError(f"No downloadable worksheet image or PDF found on {url}.")

    # Download up to 12 candidate images (prefer ones mentioning 'step' or numbered sequences)
    numbered = [u for u in step_imgs if re.search(r"(?:step[-_ ]?\d+|[-_]\d{1,3}\.(?:jpg|png|webp))", u, re.I)]
    chosen = numbered[:10] if len(numbered) >= 3 else step_imgs[:1]
    downloaded: list[Path] = []
    for idx, img_url in enumerate(chosen, 1):
        resp = polite_get(img_url)
        ext = Path(urlparse(img_url).path).suffix or ".png"
        out = download_dir / f"asset-{idx:02}{ext}"
        out.write_bytes(resp.content)
        downloaded.append(out)
    return page_title, downloaded


def load_pages_as_images(path: Path, pdf_page: int = 0) -> list[Image.Image]:
    if path.suffix.lower() == ".pdf":
        import pypdfium2 as pdfium

        doc = pdfium.PdfDocument(str(path))
        if pdf_page >= len(doc):
            raise ValueError(f"PDF has {len(doc)} page(s); requested page index {pdf_page}")
        return [doc[pdf_page].render(scale=2.0).to_pil().convert("RGB")]
    with Image.open(path) as im:
        return [ImageOps.exif_transpose(im).convert("RGB")]


def _find_contiguous_bands(mask: list[bool], min_len: int = 1) -> list[tuple[int, int]]:
    bands: list[tuple[int, int]] = []
    start = None
    for idx, val in enumerate(mask):
        if val and start is None:
            start = idx
        elif not val and start is not None:
            if idx - start >= min_len:
                bands.append((start, idx))
            start = None
    if start is not None and len(mask) - start >= min_len:
        bands.append((start, len(mask)))
    return bands


def _detect_bordered_grid_boxes(img: Image.Image) -> list[tuple[int, int, int, int]]:
    """Detect rectangular step-panel boxes in a worksheet sheet (dark or light-gray borders).

    Returns boxes in reading order: [(x0, y0, x1, y1), ...].
    """
    w, h = img.size
    gray = img.convert("L")
    px = gray.load()

    # Try dark borders (<160) first, then light-gray rounded card borders (<238)
    for thresh, min_h_cov, min_v_cov in ((160, 0.55, 0.55), (238, 0.40, 0.30)):
        # Find strong horizontal border rows
        h_line = [
            sum(1 for x in range(w) if px[x, y] < thresh) >= w * min_h_cov
            for y in range(h)
        ]
        # Find strong vertical border columns
        v_line = [
            sum(1 for y in range(h) if px[x, y] < thresh) >= h * min_v_cov
            for x in range(w)
        ]
        h_bands = _find_contiguous_bands(h_line)
        v_bands = _find_contiguous_bands(v_line)

        # Merge bands within 6px of each other
        def merge_near(bands: list[tuple[int, int]], gap: int = 6) -> list[tuple[int, int]]:
            if not bands:
                return []
            merged = [bands[0]]
            for a, b in bands[1:]:
                pa, pb = merged[-1]
                if a - pb <= gap:
                    merged[-1] = (pa, b)
                else:
                    merged.append((a, b))
            return merged

        h_bands = merge_near(h_bands)
        v_bands = merge_near(v_bands)

        # Build candidate row intervals and col intervals between border bands
        row_spans = [
            (h_bands[i][1], h_bands[i + 1][0])
            for i in range(len(h_bands) - 1)
            if (h_bands[i + 1][0] - h_bands[i][1]) >= h * 0.16
        ]
        col_spans = [
            (v_bands[i][1], v_bands[i + 1][0])
            for i in range(len(v_bands) - 1)
            if (v_bands[i + 1][0] - v_bands[i][1]) >= w * 0.16
        ]

        # Keep only consistently sized panel rows/cols (filters out title banners and footers)
        if row_spans and col_spans:
            max_rh = max(y1 - y0 for y0, y1 in row_spans)
            max_cw = max(x1 - x0 for x0, x1 in col_spans)
            row_spans = [(y0, y1) for y0, y1 in row_spans if (y1 - y0) >= max_rh * 0.72]
            col_spans = [(x0, x1) for x0, x1 in col_spans if (x1 - x0) >= max_cw * 0.72]

            if len(row_spans) * len(col_spans) >= 4:
                boxes = []
                for y0, y1 in row_spans:
                    for x0, x1 in col_spans:
                        boxes.append((x0, y0, x1, y1))
                return boxes

    return []


def extract_panels_from_sheet(img: Image.Image, grid: tuple[int, int] | None = None) -> list[Image.Image]:
    """Extract ordered step panel crops from a multi-panel worksheet image."""
    w, h = img.size
    if grid is not None:
        rows, cols = grid
        cw, ch = w / cols, h / rows
        boxes = [
            (round(c * cw), round(r * ch), round((c + 1) * cw), round((r + 1) * ch))
            for r in range(rows)
            for c in range(cols)
        ]
    else:
        boxes = _detect_bordered_grid_boxes(img)
        if not boxes:
            # Sensible aspect-ratio fallback: landscape -> 2x3, portrait -> 3x2
            rows, cols = (2, 3) if w >= h else (3, 2)
            cw, ch = w / cols, h / rows
            boxes = [
                (round(c * cw), round(r * ch), round((c + 1) * cw), round((r + 1) * ch))
                for r in range(rows)
                for c in range(cols)
            ]

    panels: list[Image.Image] = []
    for x0, y0, x1, y1 in boxes:
        bw, bh = x1 - x0, y1 - y0
        # Trim 3% border inset so grid lines are excluded
        pad_x = max(2, int(bw * 0.03))
        pad_y = max(2, int(bh * 0.03))
        crop = img.crop((x0 + pad_x, y0 + pad_y, x1 - pad_x, y1 - pad_y))
        panels.append(crop)
    return panels


def _panel_ink_mask(panel: Image.Image, work_size: tuple[int, int] = (320, 256)) -> tuple[set[tuple[int, int]], set[tuple[int, int]]]:
    """Extract clean (all_ink, chromatic_accent_ink) pixel sets from a panel, stripping badges/headers."""
    p = panel.resize(work_size, Image.Resampling.LANCZOS).convert("RGB")
    w, h = p.size
    px = p.load()

    # Consider a pixel "ink" if noticeably darker OR strongly chromatic (e.g. Superstar orange/red/blue)
    ink: set[tuple[int, int]] = set()
    accent: set[tuple[int, int]] = set()
    for y in range(h):
        for x in range(w):
            r, g, b = px[x, y]
            lum = 0.299 * r + 0.587 * g + 0.114 * b
            sat = max(r, g, b) - min(r, g, b)
            if lum < 215 or (sat > 45 and lum < 238):
                ink.add((x, y))
                if sat > 55:
                    accent.add((x, y))

    # Find connected components to strip corner step badges (e.g. circled "1") and "STEP N" headers
    visited: set[tuple[int, int]] = set()
    cleaned: set[tuple[int, int]] = set()
    for pt in ink:
        if pt in visited:
            continue
        comp: list[tuple[int, int]] = []
        q = deque([pt])
        visited.add(pt)
        min_x = max_x = pt[0]
        min_y = max_y = pt[1]
        while q:
            cx, cy = q.popleft()
            comp.append((cx, cy))
            if cx < min_x: min_x = cx
            if cx > max_x: max_x = cx
            if cy < min_y: min_y = cy
            if cy > max_y: max_y = cy
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    nb = (cx + dx, cy + dy)
                    if nb in ink and nb not in visited:
                        visited.add(nb)
                        q.append(nb)

        if len(comp) < 4:
            continue
        # Strip top-left circled step badge (e.g. Thinkabara ①..⑥ fully inside top-left 22% x 26%)
        if max_x < w * 0.23 and max_y < h * 0.27:
            continue
        # Strip top-center "STEP 1..6" text letters (small detached components fully inside top 20%)
        if max_y < h * 0.20 and (max_x - min_x) < w * 0.25 and (max_y - min_y) < h * 0.12:
            continue
        # Strip bottom watermark/footer bars if detached inside bottom 10%
        if min_y > h * 0.90 and (max_y - min_y) < h * 0.10:
            continue
        # Strip stray panel border strips hugging extreme outer 2px edges
        if (max_x <= 2 or min_x >= w - 3 or max_y <= 2 or min_y >= h - 3) and len(comp) > 20:
            continue
        cleaned.update(comp)

    return cleaned, (accent & cleaned)


def _dilate(pts: set[tuple[int, int]], w: int, h: int, radius: int = 2) -> set[tuple[int, int]]:
    out = set(pts)
    for x, y in pts:
        for dx in range(-radius, radius + 1):
            for dy in range(-radius, radius + 1):
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h:
                    out.add((nx, ny))
    return out


def align_and_render_panels(
    panels: list[Image.Image],
    output_dir: Path,
    title: str = "Рисунка",
    highlight_new: bool = True,
    source_info: str = "worksheet",
    use_bg_labels: bool = False,
) -> dict:
    """Align extracted panels to a unified 160x128 frame and render two-tone cumulative steps."""
    if not panels:
        raise ValueError("No panels to render.")

    work_w, work_h = 320, 256
    extracted = [_panel_ink_mask(p, (work_w, work_h)) for p in panels]
    non_empty = [(i, m, acc) for i, (m, acc) in enumerate(extracted) if len(m) >= 15]
    if not non_empty:
        raise RuntimeError("No drawing ink detected inside extracted panels.")

    # Compute ONE shared bounding box across all panels (dominated by final complete drawing)
    all_pts = set().union(*(m for _, m, _ in non_empty))
    min_x = min(x for x, _ in all_pts)
    max_x = max(x for x, _ in all_pts)
    min_y = min(y for _, y in all_pts)
    max_y = max(y for _, y in all_pts)
    span_w = max(1, max_x - min_x + 1)
    span_h = max(1, max_y - min_y + 1)

    margin = 8
    scale = min((WIDTH - margin * 2) / span_w, (HEIGHT - margin * 2) / span_h)
    dst_w = span_w * scale
    dst_h = span_h * scale
    off_x = (WIDTH - dst_w) / 2.0
    off_y = (HEIGHT - dst_h) / 2.0

    # Map every panel's ink & accent masks through the EXACT same transform -> 100% locked alignment!
    aligned_masks: list[tuple[set[tuple[int, int]], set[tuple[int, int]]]] = []
    for _, m, acc in non_empty:
        mapped: set[tuple[int, int]] = set()
        mapped_acc: set[tuple[int, int]] = set()
        for x, y in m:
            tx = int(round(off_x + (x - min_x) * scale))
            ty = int(round(off_y + (y - min_y) * scale))
            if 0 <= tx < WIDTH and 0 <= ty < HEIGHT:
                mapped.add((tx, ty))
                if (x, y) in acc:
                    mapped_acc.add((tx, ty))
        aligned_masks.append((mapped, mapped_acc))

    output_dir.mkdir(parents=True, exist_ok=True)
    for old in output_dir.glob("step-[0-9][0-9].png"):
        old.unlink()

    # Optional Bulgarian instructions via Gemini 2.5 Flash
    instructions = [f"Стъпка {i} от {len(aligned_masks)}" for i in range(1, len(aligned_masks) + 1)]
    if use_bg_labels:
        try:
            instructions = _generate_bg_instructions_for_panels(panels[: len(aligned_masks)], title) or instructions
        except Exception as exc:
            print(f"Note: Bulgarian step labeling skipped ({exc}).")

    manifest_steps = []
    prior_union: set[tuple[int, int]] = set()
    for idx, (cur_mask, cur_acc) in enumerate(aligned_masks, 1):
        frame = Image.new("RGB", (WIDTH, HEIGHT), (255, 255, 255))
        fpx = frame.load()
        has_native_accent = (
            len(cur_acc) >= 12
            and len(cur_acc) < len(cur_mask) * 0.92
        )
        if idx == 1 or not highlight_new:
            for x, y in cur_mask:
                fpx[x, y] = PRIOR_COLOR
        elif has_native_accent:
            # Preserve the worksheet's own color-coded new step strokes (e.g. Superstar orange -> bright red)
            for x, y in cur_mask:
                fpx[x, y] = NEW_COLOR if (x, y) in cur_acc else PRIOR_COLOR
        else:
            prior_tol = _dilate(prior_union, WIDTH, HEIGHT, radius=2)
            for x, y in cur_mask:
                fpx[x, y] = PRIOR_COLOR if (x, y) in prior_tol else NEW_COLOR
        prior_union.update(cur_mask)

        filename = f"step-{idx:02}.png"
        frame.save(output_dir / filename)
        instr = instructions[idx - 1]
        manifest_steps.append({"step": idx, "file": filename, "instruction": instr, "ink_pixels": len(cur_mask)})
        print(f"{idx}. {instr} ({len(cur_mask)}px)")

    manifest = {
        "title": title,
        "canvas": [WIDTH, HEIGHT],
        "highlight_new": highlight_new,
        "source": source_info,
        "steps": manifest_steps,
    }
    (output_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest


def _generate_bg_instructions_for_panels(panels: list[Image.Image], title: str) -> list[str] | None:
    from env_loader import get_gemini_api_key
    from google import genai
    from google.genai import types

    key = get_gemini_api_key()
    if not key:
        return None
    # Build a small horizontal contact sheet to send in ONE cheap Flash call
    thumb_w, thumb_h = 160, 128
    strip = Image.new("RGB", (thumb_w * len(panels), thumb_h), (255, 255, 255))
    for i, p in enumerate(panels):
        t = p.copy()
        t.thumbnail((thumb_w - 4, thumb_h - 4), Image.Resampling.LANCZOS)
        strip.paste(t, (i * thumb_w + (thumb_w - t.width) // 2, (thumb_h - t.height) // 2))

    prompt = (
        f"This contact sheet shows {len(panels)} sequential drawing steps for '{title}' from left to right. "
        f"Write {len(panels)} short, warm Bulgarian instructions (3-7 words each) for a 5-year-old child, "
        f"describing what NEW shape is added in each step. "
        f'Return ONLY valid JSON: {{"instructions": ["...", "..."]}}'
    )
    client = genai.Client(api_key=key, http_options={"timeout": 30_000})
    resp = client.models.generate_content(
        model="gemini-2.5-flash",
        contents=[prompt, strip],
        config=types.GenerateContentConfig(response_mime_type="application/json", temperature=0.2),
    )
    data = json.loads((resp.text or "").strip())
    instrs = data.get("instructions")
    if isinstance(instrs, list) and len(instrs) == len(panels):
        return [str(s).strip() for s in instrs]
    return None


def import_worksheet(
    url: str | None = None,
    file_path: Path | None = None,
    output_dir: Path = Path("prototype/output/worksheet-steps"),
    grid: tuple[int, int] | None = None,
    pdf_page: int = 0,
    highlight_new: bool = True,
    use_bg_labels: bool = False,
) -> dict:
    if url:
        dl_dir = Path("prototype/generated/worksheets/downloads")
        title, assets = download_worksheet_assets(url, dl_dir)
        if len(assets) >= 3:
            # Individual step images downloaded from a multi-image tutorial (e.g. Verbnow)
            panels = [load_pages_as_images(p)[0] for p in assets]
            return align_and_render_panels(
                panels,
                output_dir=output_dir,
                title=title,
                highlight_new=highlight_new,
                source_info=url,
                use_bg_labels=use_bg_labels,
            )
        sheet_img = load_pages_as_images(assets[0], pdf_page=pdf_page)[0]
        panels = extract_panels_from_sheet(sheet_img, grid=grid)
        return align_and_render_panels(
            panels,
            output_dir=output_dir,
            title=title,
            highlight_new=highlight_new,
            source_info=url,
            use_bg_labels=use_bg_labels,
        )

    if file_path:
        sheet_img = load_pages_as_images(file_path, pdf_page=pdf_page)[0]
        panels = extract_panels_from_sheet(sheet_img, grid=grid)
        return align_and_render_panels(
            panels,
            output_dir=output_dir,
            title=file_path.stem.replace("-", " ").replace("_", " ").title(),
            highlight_new=highlight_new,
            source_info=str(file_path),
            use_bg_labels=use_bg_labels,
        )

    raise ValueError("Provide either url or file_path.")


def _parse_grid(val: str | None) -> tuple[int, int] | None:
    if not val:
        return None
    m = re.match(r"^(\d+)x(\d+)$", val.strip().lower())
    if not m:
        raise argparse.ArgumentTypeError("grid must look like 2x3 or 3x2 (rows x cols)")
    return int(m.group(1)), int(m.group(2))


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)

    p_list = sub.add_parser("catalog", help="List available drawings on a supported site")
    p_list.add_argument("site", choices=tuple(SITE_CATALOGS.keys()))
    p_list.add_argument("--search", default="")
    p_list.add_argument("--limit", type=int, default=20)

    p_imp = sub.add_parser("import", help="Download/load a worksheet and extract aligned 160x128 steps")
    src = p_imp.add_mutually_exclusive_group(required=True)
    src.add_argument("--url", help="Tutorial page, worksheet image, or PDF URL")
    src.add_argument("--file", type=Path, help="Local worksheet PNG/JPG/WebP/PDF")
    p_imp.add_argument("output", type=Path)
    p_imp.add_argument("--grid", type=_parse_grid, default=None, help="Optional manual rowsxcols override (e.g. 2x3)")
    p_imp.add_argument("--pdf-page", type=int, default=0)
    p_imp.add_argument("--no-highlight", dest="highlight_new", action="store_false", default=True)
    p_imp.add_argument("--bg-labels", action="store_true", help="Generate Bulgarian instructions using Gemini 2.5 Flash")

    args = p.parse_args()
    if args.cmd == "catalog":
        items = list_site_catalog(args.site, search=args.search, limit=args.limit)
        print(f"Found {len(items)} item(s) on {args.site}:")
        for idx, it in enumerate(items, 1):
            print(f"  {idx:2}. {it['title']} -> {it['url']}")
    elif args.cmd == "import":
        import_worksheet(
            url=args.url,
            file_path=args.file,
            output_dir=args.output,
            grid=args.grid,
            pdf_page=args.pdf_page,
            highlight_new=args.highlight_new,
            use_bg_labels=args.bg_labels,
        )


if __name__ == "__main__":
    main()
