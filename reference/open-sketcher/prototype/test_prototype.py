"""Automated verification tests for BLE protocol, rendering, semantic steps, Gemini, and voice."""
from __future__ import annotations

import base64
import io
import json
import sys
import tempfile
import types as pytypes
import unittest
from pathlib import Path
from unittest import mock

from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))

import ble_projector
import generate_gemini
import render_steps
import semantic_steps
import voice_bg
import worksheet_importer


class TestBleProjector(unittest.TestCase):
    def test_refuses_sd_reset(self) -> None:
        with self.assertRaises(ValueError):
            ble_projector.build_command(0x15)

    def test_build_send_image_command(self) -> None:
        cmd = ble_projector.build_command(0x01, bytes([0x00, 0x00, 0x50, 0x00, 0x01, 0x00]))
        self.assertEqual(cmd, bytes([0x01, 0x00, 0x00, 0x00, 0x50, 0x00, 0x01, 0x00]))

    def test_physical_button_notification_decoding(self) -> None:
        self.assertEqual(ble_projector.parse_button_event("UserInterrupted_00_04"), "next")
        self.assertEqual(ble_projector.parse_button_event("UserInterrupted_00_02"), "prev")
        self.assertEqual(ble_projector.parse_button_event("UserInterrupted_00_01"), "repeat")
        self.assertEqual(ble_projector.parse_button_event("UserInterrupted_00_04", swap_next_prev=True), "prev")
        self.assertIsNone(ble_projector.parse_button_event("UserInterrupted_BR_50OK_SD_1_00_45"))

    def test_rgb565_preserves_red_green_blue_channels(self) -> None:
        img = Image.new("RGB", (160, 128), (255, 255, 255))
        px = img.load()
        px[0, 0] = (255, 0, 0)    # Pure red   -> 0xF800
        px[1, 0] = (0, 255, 0)    # Pure green -> 0x07E0
        px[2, 0] = (0, 0, 255)    # Pure blue  -> 0x001F (was broken in upstream!)
        px[3, 0] = (0, 0, 0)      # Black      -> 0x0000
        px[4, 0] = (255, 255, 255)  # White    -> 0xFFFF

        lines = ble_projector.image_to_rgb565_lines(img, byte_order="big")
        self.assertEqual(len(lines), 128)
        self.assertEqual(len(lines[0]), 320)
        self.assertEqual(lines[0][0:2], bytes([0xF8, 0x00]))
        self.assertEqual(lines[0][2:4], bytes([0x07, 0xE0]))
        self.assertEqual(lines[0][4:6], bytes([0x00, 0x1F]))
        self.assertEqual(lines[0][6:8], bytes([0x00, 0x00]))
        self.assertEqual(lines[0][8:10], bytes([0xFF, 0xFF]))


class TestRenderAndSemanticSteps(unittest.TestCase):
    def test_render_steps_highlight_and_manifest(self) -> None:
        spec = json.loads((Path(__file__).parent / "cat.json").read_text(encoding="utf-8-sig"))
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            steps = render_steps.render(spec, out, highlight_new=True)
            self.assertEqual(len(steps), 4)
            self.assertTrue((out / "manifest.json").exists())
            # Step 2 should contain both black (head from step 1) and red (ears from step 2)
            s2 = Image.open(out / "step-02.png").convert("RGB")
            colors = set(s2.get_flattened_data() if hasattr(s2, "get_flattened_data") else s2.getdata())
            has_red = any(r > 180 and g < 80 and b < 80 for r, g, b in colors)
            has_black = any(r < 40 and g < 40 and b < 40 for r, g, b in colors)
            self.assertTrue(has_red)
            self.assertTrue(has_black)

    def test_all_builtin_drawings_render_cleanly(self) -> None:
        drawings_dir = Path(__file__).parent / "drawings"
        specs = sorted(drawings_dir.glob("*.json"))
        self.assertGreaterEqual(len(specs), 9)
        with tempfile.TemporaryDirectory() as tmp:
            for spec_path in specs:
                spec = json.loads(spec_path.read_text(encoding="utf-8-sig"))
                steps = render_steps.render(spec, Path(tmp) / spec_path.stem, highlight_new=True)
                self.assertGreaterEqual(len(steps), 4)

    def test_semantic_steps_preserves_100_percent_ink_pixels(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            spec = json.loads((Path(__file__).parent / "cat.json").read_text(encoding="utf-8-sig"))
            render_steps.render(spec, tmp_dir / "ref", highlight_new=False)
            src = tmp_dir / "ref" / "step-04.png"

            manifest = semantic_steps.decompose_image(
                image_path=src,
                output_dir=tmp_dir / "decomp",
                steps=4,
                use_gemini=False,
                highlight_new=True,
                idea="котка",
            )
            self.assertEqual(manifest["grouping"], "offline-stroke-heuristic")
            self.assertGreaterEqual(manifest["stroke_primitive_count"], 8)
            self.assertEqual(sum(s["added_pixels"] for s in manifest["steps"]), manifest["total_ink_pixels"])

            # Verify final step has identical non-white pixel coordinates to normalized source
            norm = Image.open(tmp_dir / "decomp" / "normalized-160x128.png").convert("RGB")
            final = Image.open(tmp_dir / "decomp" / f"step-{len(manifest['steps']):02}.png").convert("RGB")
            norm_ink = {(x, y) for y in range(128) for x in range(160) if norm.getpixel((x, y)) != (255, 255, 255)}
            final_ink = {(x, y) for y in range(128) for x in range(160) if final.getpixel((x, y)) != (255, 255, 255)}
            self.assertEqual(norm_ink, final_ink)


class TestWorksheetImporter(unittest.TestCase):
    def test_bordered_2x2_grid_extraction_and_red_diff(self) -> None:
        # Build a clean synthetic 2x2 bordered step sheet with top-left badges
        sheet = Image.new("RGB", (600, 480), (255, 255, 255))
        draw = ImageDraw.Draw(sheet)
        # Outer & inner grid lines
        draw.rectangle([4, 4, 595, 475], outline=(0, 0, 0), width=4)
        draw.line([(300, 4), (300, 475)], fill=(0, 0, 0), width=4)
        draw.line([(4, 240), (595, 240)], fill=(0, 0, 0), width=4)

        origins = [(0, 0), (300, 0), (0, 240), (300, 240)]
        for step_idx, (ox, oy) in enumerate(origins, 1):
            # Corner badge circle inside top-left
            draw.ellipse([ox + 14, oy + 14, ox + 42, oy + 42], outline=(0, 0, 0), width=2)
            # Step 1+: head circle
            draw.ellipse([ox + 90, oy + 60, ox + 210, oy + 180], outline=(0, 0, 0), width=5)
            if step_idx >= 2:
                # Ears
                draw.line([(ox + 105, oy + 80), (ox + 100, oy + 35), (ox + 135, oy + 65)], fill=(0, 0, 0), width=5)
            if step_idx >= 3:
                # Eyes
                draw.ellipse([ox + 125, oy + 105, ox + 137, oy + 117], fill=(0, 0, 0))
                draw.ellipse([ox + 163, oy + 105, ox + 175, oy + 117], fill=(0, 0, 0))
            if step_idx >= 4:
                # Smile
                draw.arc([ox + 130, oy + 125, ox + 170, oy + 155], start=15, end=165, fill=(0, 0, 0), width=5)

        panels = worksheet_importer.extract_panels_from_sheet(sheet)
        self.assertEqual(len(panels), 4)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            manifest = worksheet_importer.align_and_render_panels(panels, out, title="Test Cat", highlight_new=True)
            self.assertEqual(len(manifest["steps"]), 4)
            s2 = Image.open(out / "step-02.png").convert("RGB")
            colors = set(s2.get_flattened_data() if hasattr(s2, "get_flattened_data") else s2.getdata())
            self.assertTrue(any(r > 180 and g < 60 and b < 60 for r, g, b in colors))
            self.assertTrue(any(r < 40 and g < 40 and b < 40 for r, g, b in colors))


class TestGeminiAndVoiceMocks(unittest.TestCase):
    def _dummy_png_bytes(self) -> bytes:
        img = Image.new("RGB", (200, 160), (255, 255, 255))
        draw = ImageDraw.Draw(img)
        draw.ellipse([40, 20, 160, 140], outline=(0, 0, 0), width=4)
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        return buf.getvalue()

    def test_generate_gemini_interactions_5_4(self) -> None:
        png_bytes = self._dummy_png_bytes()
        fake_result = pytypes.SimpleNamespace(
            output_image=pytypes.SimpleNamespace(data=base64.b64encode(png_bytes).decode("ascii")),
            status="completed",
            errors=None,
        )
        fake_client = mock.MagicMock()
        fake_client.interactions.create.return_value = fake_result

        with mock.patch("google.genai.Client", return_value=fake_client):
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp) / "out.png"
                generate_gemini.generate_line_art(
                    idea="котка с шапка",
                    output=out,
                    model="gemini-nano-banana-2.1",
                    api_key="test-key-not-real",
                )
                self.assertTrue(out.exists())
                kwargs = fake_client.interactions.create.call_args.kwargs
                self.assertEqual(kwargs["response_format"]["aspect_ratio"], "5:4")
                self.assertEqual(kwargs["response_format"]["image_size"], "1K")

    def test_generate_gemini_models_generate_content(self) -> None:
        png_bytes = self._dummy_png_bytes()
        fake_resp = pytypes.SimpleNamespace(
            candidates=[
                pytypes.SimpleNamespace(
                    content=pytypes.SimpleNamespace(
                        parts=[pytypes.SimpleNamespace(inline_data=pytypes.SimpleNamespace(data=png_bytes))]
                    )
                )
            ]
        )
        fake_client = mock.MagicMock()
        fake_client.models.generate_content.return_value = fake_resp

        with mock.patch("google.genai.Client", return_value=fake_client):
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp) / "out2.png"
                generate_gemini.generate_line_art(
                    idea="ракета",
                    output=out,
                    model="gemini-3.1-flash-lite-image",
                    api_key="test-key-not-real",
                )
                self.assertTrue(out.exists())

    def test_voice_bg_gemini_transcription_mock(self) -> None:
        fake_resp = pytypes.SimpleNamespace(
            text=json.dumps({"transcript": "Искам да нарисувам котка с шапка", "idea": "котка с шапка"})
        )
        fake_client = mock.MagicMock()
        fake_client.models.generate_content.return_value = fake_resp

        with mock.patch("google.genai.Client", return_value=fake_client):
            with tempfile.TemporaryDirectory() as tmp:
                wav = Path(tmp) / "clip.wav"
                wav.write_bytes(b"RIFF" + b"\x00" * 128)
                res = voice_bg.transcribe_with_gemini(wav, api_key="test-key-not-real")
                self.assertEqual(res["idea"], "котка с шапка")
                self.assertEqual(voice_bg._strip_bg_filler("Искам да нарисувам ракета!"), "ракета")


if __name__ == "__main__":
    unittest.main()
