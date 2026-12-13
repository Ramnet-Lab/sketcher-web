"""End-to-end parent-operated workflow for smART sketcher 2.0.

Connects:
1. Input: Bulgarian voice (`--voice`), Bulgarian text (`--text`), offline drawing
   spec (`--drawing`), or local line-art image (`--image`).
2. Generation & aligned step creation:
   - `nano-banana`: Nano Banana image generation + stroke decomposition + Gemini
     Vision semantic grouping (two-tone red/black cumulative steps).
   - `vector`: Gemini structured vector drawing spec -> crisp cumulative steps.
   - `offline`: Offline drawing JSON or offline stroke-junction decomposition.
3. Live BLE projection: keeps ONE persistent BLE connection to smART sketcher 2.0
   with large clear Bulgarian navigation (`[Enter/n]` Следваща, `[p]` Предишна,
   `[r]` Повтори, `[1..N]` Стъпка, `[q]` Изход).
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
from pathlib import Path

from ble_projector import ProjectorSession
from generate_gemini import DEFAULT_MODEL as DEFAULT_IMAGE_MODEL, generate_line_art
from generate_vector_steps import generate_vector_spec
from pastelki_importer import convert_pastelki_svg
from render_steps import render as render_vector_steps
from semantic_steps import decompose_image
from voice_bg import capture_and_transcribe_bg
from worksheet_importer import import_worksheet


async def _wait_for_command_or_projector_button(
    proj: ProjectorSession,
    prompt_text: str,
    swap_buttons: bool = False,
) -> tuple[str, str]:
    """Wait concurrently for either a physical projector button press OR keyboard input."""
    loop = asyncio.get_running_loop()
    key_queue: asyncio.Queue[str] = asyncio.Queue()
    has_stdin = sys.stdin is not None and not sys.stdin.closed and sys.stdin.isatty()

    def _on_stdin_ready() -> None:
        line = sys.stdin.readline()
        if line == "":
            key_queue.put_nowait("q")
        else:
            key_queue.put_nowait(line.strip().lower())

    print(prompt_text, end="", flush=True)
    if has_stdin:
        loop.add_reader(sys.stdin.fileno(), _on_stdin_ready)

    try:
        btn_task = asyncio.create_task(proj.button_events.get())
        tasks = [btn_task]
        key_task = asyncio.create_task(key_queue.get()) if has_stdin else None
        if key_task is not None:
            tasks.append(key_task)

        done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for p in pending:
            p.cancel()
        if btn_task in done:
            action, raw = btn_task.result()
            if swap_buttons and action in ("next", "prev"):
                action = "prev" if action == "next" else "next"
            print(f"\n[Бутон на проектора: {raw} -> {action}]")
            return "button", action
        assert key_task is not None
        return "key", key_task.result()
    finally:
        if has_stdin:
            try:
                loop.remove_reader(sys.stdin.fileno())
            except Exception:
                pass


async def project_steps_session(
    steps_dir: Path,
    address: str | None = None,
    auto_play_delay: float | None = None,
    start_step: int = 1,
    swap_buttons: bool = False,
    verbose: bool = False,
) -> list[dict]:
    manifest_path = steps_dir / "manifest.json"
    if manifest_path.exists():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        step_entries = manifest.get("steps", [])
        title = manifest.get("title", steps_dir.name)
    else:
        files = sorted(steps_dir.glob("step-[0-9][0-9].png"))
        step_entries = [{"step": i, "file": f.name, "instruction": f"Стъпка {i}"} for i, f in enumerate(files, 1)]
        title = steps_dir.name

    if not step_entries:
        raise RuntimeError(f"No step PNG files found in {steps_dir}")

    print(f"\n=== Проектиране: {title} ({len(step_entries)} стъпки) ===")
    results: list[dict] = []

    async with ProjectorSession(address=address, verbose=verbose) as proj:
        print(f"Свързан с проектора: {proj.address} (max_wwr={proj.max_wwr}B)")
        print("Можеш да използваш и физическите бутони на самия проектор (→ Следваща, ← Предишна)!")
        if auto_play_delay is not None:
            for entry in step_entries[max(0, start_step - 1) :]:
                img_path = steps_dir / entry["file"]
                print(f"\n[Стъпка {entry['step']}/{len(step_entries)}] {entry['instruction']}")
                stats = await proj.send_image_file(img_path)
                results.append(stats)
                print(
                    f"  Изпратено за {stats['transfer_seconds']}s "
                    f"(done={stats['done_received']}, timeouts={stats['ok_timeouts']})"
                )
                if entry["step"] < len(step_entries) and auto_play_delay > 0:
                    await asyncio.sleep(auto_play_delay)
            return results

        # Interactive parent/child step loop (supports BOTH physical projector buttons AND keyboard!)
        idx = max(0, min(len(step_entries) - 1, start_step - 1))
        while True:
            entry = step_entries[idx]
            img_path = steps_dir / entry["file"]
            print(f"\n>>> Стъпка {entry['step']}/{len(step_entries)}: {entry['instruction']}")
            stats = await proj.send_image_file(img_path)
            results.append(stats)
            print(f"    (Готово за {stats['transfer_seconds']}s, timeouts={stats['ok_timeouts']})")
            prompt = (
                "\n[Проектор → / ←] или клавиатура: [Enter/n] Следваща | [p] Предишна | [r] Повтори | [1-"
                f"{len(step_entries)}] Стъпка | [q] Изход > "
            )
            source, cmd = await _wait_for_command_or_projector_button(proj, prompt, swap_buttons=swap_buttons)

            if source == "button":
                if cmd == "next":
                    if idx + 1 < len(step_entries):
                        idx += 1
                    else:
                        print("Последна стъпка! Натисни ← за предишна или отново → за начало.")
                        idx = 0
                elif cmd == "prev":
                    idx = max(0, idx - 1)
                elif cmd == "repeat":
                    continue
                else:
                    print(f"Непознат бутон ({cmd}) — изпращам следваща стъпка.")
                    idx = (idx + 1) % len(step_entries)
                continue

            if cmd in ("q", "quit", "exit"):
                break
            if cmd in ("", "n", "next"):
                if idx + 1 < len(step_entries):
                    idx += 1
                else:
                    print("Това беше последната стъпка! Браво!")
                    break
            elif cmd in ("p", "prev"):
                idx = max(0, idx - 1)
            elif cmd in ("r", "repeat"):
                continue
            elif cmd.isdigit():
                num = int(cmd)
                if 1 <= num <= len(step_entries):
                    idx = num - 1
    return results


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--voice", action="store_true", help="Record Bulgarian speech from mic")
    src.add_argument("--audio", type=Path, help="Transcribe Bulgarian speech from an audio file")
    src.add_argument("--text", help="Bulgarian (or English) drawing idea")
    src.add_argument("--drawing", type=Path, help="Render an offline vector JSON drawing spec")
    src.add_argument("--pastelki", type=Path, help="Convert an MIT Pastelki SVG into aligned steps")
    src.add_argument("--worksheet-url", help="Download & extract aligned steps from a supported worksheet URL")
    src.add_argument("--worksheet-file", type=Path, help="Extract aligned steps from a local worksheet PNG/JPG/PDF")
    src.add_argument("--image", type=Path, help="Decompose an existing line-art image")
    src.add_argument("--steps-dir", type=Path, help="Project an already-rendered steps folder")

    parser.add_argument(
        "--mode",
        choices=("auto", "nano-banana", "vector"),
        default="auto",
        help="AI generation mode: auto tries Nano Banana and falls back to vector if image quota is 0",
    )
    parser.add_argument("--output", type=Path, default=Path("prototype/output/current-session"))
    parser.add_argument("--steps", type=int, default=5)
    parser.add_argument("--image-model", default=DEFAULT_IMAGE_MODEL)
    parser.add_argument("--vision-model", default="gemini-2.5-flash")
    parser.add_argument("--voice-backend", choices=("auto", "gemini", "local-whisper"), default="auto")
    parser.add_argument("--voice-seconds", type=float, default=None)
    parser.add_argument("--offline", action="store_true", help="Use offline stroke heuristic instead of Gemini Vision")
    parser.add_argument("--no-highlight", dest="highlight_new", action="store_false", default=True)
    parser.add_argument("--no-project", action="store_true", help="Generate/render steps only without BLE projection")
    parser.add_argument("--address", default=None, help="Optional BLE projector address")
    parser.add_argument("--auto-play-delay", type=float, default=None, help="Non-interactive step playback delay (sec)")
    parser.add_argument("--swap-buttons", action="store_true", help="Swap physical projector Next/Prev buttons (04 <-> 02)")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    steps_dir = args.output
    if args.steps_dir is not None:
        steps_dir = args.steps_dir
    elif args.drawing is not None:
        spec = json.loads(args.drawing.read_text(encoding="utf-8-sig"))
        render_vector_steps(spec, steps_dir, highlight_new=args.highlight_new)
    elif args.pastelki is not None:
        convert_pastelki_svg(args.pastelki, steps_dir, highlight_new=args.highlight_new)
    elif args.worksheet_url is not None or args.worksheet_file is not None:
        import_worksheet(
            url=args.worksheet_url,
            file_path=args.worksheet_file,
            output_dir=steps_dir,
            highlight_new=args.highlight_new,
            use_bg_labels=(not args.offline),
        )
    elif args.image is not None:
        decompose_image(
            image_path=args.image,
            output_dir=steps_dir,
            steps=args.steps,
            use_gemini=(False if args.offline else None),
            highlight_new=args.highlight_new,
            gemini_model=args.vision_model,
        )
    else:
        if args.voice or args.audio is not None:
            tx = capture_and_transcribe_bg(
                audio_file=args.audio,
                seconds=args.voice_seconds,
                backend=args.voice_backend,
            )
            print(f"Разпознато ({tx['backend']}): {tx['transcript']!r} -> идея: {tx['idea']!r}")
            idea = tx["idea"]
        else:
            idea = args.text

        if not idea:
            raise RuntimeError("Empty drawing idea.")

        if args.mode == "vector":
            generate_vector_spec(
                idea=idea,
                output_json=steps_dir / "drawing.json",
                render_dir=steps_dir,
                model=args.vision_model,
                highlight_new=args.highlight_new,
            )
        else:
            raw_img = steps_dir / "generated-source.png"
            try:
                generate_line_art(idea=idea, output=raw_img, model=args.image_model)
                decompose_image(
                    image_path=raw_img,
                    output_dir=steps_dir,
                    steps=args.steps,
                    idea=idea,
                    use_gemini=(False if args.offline else True),
                    highlight_new=args.highlight_new,
                    gemini_model=args.vision_model,
                )
            except Exception as exc:
                if args.mode == "auto" and ("429" in str(exc) or "RESOURCE_EXHAUSTED" in str(exc)):
                    print(f"Nano Banana image quota unavailable ({str(exc).splitlines()[0][:120]}); falling back to Gemini vector steps.")
                    generate_vector_spec(
                        idea=idea,
                        output_json=steps_dir / "drawing.json",
                        render_dir=steps_dir,
                        model=args.vision_model,
                        highlight_new=args.highlight_new,
                    )
                else:
                    raise

    if not args.no_project:
        asyncio.run(
            project_steps_session(
                steps_dir=steps_dir,
                address=args.address,
                auto_play_delay=args.auto_play_delay,
                swap_buttons=args.swap_buttons,
                verbose=args.verbose,
            )
        )


if __name__ == "__main__":
    main()
