"""BLE discovery, inspection, and image transfer for smART sketcher 2.0."""
from __future__ import annotations

import argparse
import asyncio
import time
from pathlib import Path
from typing import Iterable

from bleak import BleakClient, BleakScanner
from bleak.backends.device import BLEDevice
from bleak.backends.scanner import AdvertisementData
from PIL import Image, ImageOps

WIDTH = 160
HEIGHT = 128

# Known smART sketcher FFE-family UUIDs (corroborated by APK static analysis & community docs)
KNOWN_CHAR_UUIDS = (
    "0000ffe3-0000-1000-8000-00805f9b34fb",
    "0000ffe1-0000-1000-8000-00805f9b34fb",
    "0000ffe2-0000-1000-8000-00805f9b34fb",
    "0000ffe4-0000-1000-8000-00805f9b34fb",
    "0000ffe9-0000-1000-8000-00805f9b34fb",
)
KNOWN_SERVICE_UUIDS = (
    "0000ffe0-0000-1000-8000-00805f9b34fb",
    "0000ffe5-0000-1000-8000-00805f9b34fb",
)

# Safe read-only diagnostic commands (NEVER include 0x15 Reset SD Card)
CMD_SEND_IMAGE = 0x01
CMD_NEXT_STEP = 0x05
CMD_PREV_STEP = 0x06
CMD_GET_SD_ID = 0x08
CMD_GET_SYS_VERSION = 0x09
CMD_GET_ANIM_SPEED = 0x0B
CMD_WHERE_AM_I = 0x0C
CMD_GET_BRIGHTNESS = 0x10
CMD_GET_LCD_VERSION = 0x20

# Hardware physical-button notification mapping verified on smART sketcher 2.0
BUTTON_CODE_MAP = {
    "UserInterrupted_00_04": "next",
    "UserInterrupted_00_02": "prev",
    "UserInterrupted_00_01": "repeat",
}


def parse_button_event(text: str, swap_next_prev: bool = False) -> str | None:
    """Decode physical projector button notifications (ignoring brightness bursts)."""
    if not text or text.startswith("UserInterrupted_BR"):
        return None
    for prefix, action in BUTTON_CODE_MAP.items():
        if prefix in text:
            if swap_next_prev and action in ("next", "prev"):
                return "prev" if action == "next" else "next"
            return action
    if text.startswith("UserInterrupted_"):
        return f"unknown:{text.strip()}"
    return None


def build_command(cmd_id: int, params: bytes = b"") -> bytes:
    if cmd_id == 0x15:
        raise ValueError("Refusing to build destructive SD reset command (0x15).")
    if len(params) > 6:
        raise ValueError("Command parameters must be at most 6 bytes.")
    return cmd_id.to_bytes(2, "little") + params.ljust(6, b"\x00")


def is_projector_match(device: BLEDevice, adv: AdvertisementData) -> bool:
    name = (device.name or adv.local_name or "").lower()
    if "sketcher" in name or "smart_sketcher" in name or "smartsketcher" in name:
        return True
    adv_uuids = {u.lower() for u in (adv.service_uuids or [])}
    if any(u in adv_uuids for u in KNOWN_SERVICE_UUIDS):
        # Only match FFE0 if name is absent or looks related
        if not name or "smart" in name or "flycatcher" in name or "hm" in name:
            return True
    return False


async def scan_for_projectors(timeout: float = 10.0) -> list[tuple[BLEDevice, AdvertisementData]]:
    discovered = await BleakScanner.discover(timeout=timeout, return_adv=True)
    matches: list[tuple[BLEDevice, AdvertisementData]] = []
    other_count = 0
    for _addr, (device, adv) in discovered.items():
        if is_projector_match(device, adv):
            matches.append((device, adv))
        else:
            other_count += 1
    print(f"Scan complete ({timeout:.1f}s): {len(matches)} matching projector(s), {other_count} other BLE device(s) ignored.")
    for idx, (device, adv) in enumerate(matches, 1):
        print(
            f"  [{idx}] name={device.name!r} local_name={adv.local_name!r} "
            f"address={device.address} rssi={adv.rssi} service_uuids={adv.service_uuids}"
        )
    return matches


def pick_characteristics(client: BleakClient) -> tuple[str | None, str | None, dict[str, dict]]:
    """Inspect all GATT services/chars and pick write + notify UUIDs."""
    summary: dict[str, dict] = {}
    write_uuid: str | None = None
    notify_uuid: str | None = None

    for service in client.services:
        svc_chars = []
        for char in service.characteristics:
            props = list(char.properties)
            max_wwr = getattr(char, "max_write_without_response_size", None)
            svc_chars.append(
                {
                    "uuid": char.uuid,
                    "handle": char.handle,
                    "properties": props,
                    "max_write_without_response_size": max_wwr,
                    "descriptors": [d.uuid for d in char.descriptors],
                }
            )
            u_low = char.uuid.lower()
            if u_low == "0000ffe3-0000-1000-8000-00805f9b34fb":
                if "write" in props or "write-without-response" in props:
                    write_uuid = char.uuid
                if "notify" in props or "indicate" in props:
                    notify_uuid = char.uuid
        summary[service.uuid] = {
            "description": service.description,
            "characteristics": svc_chars,
        }

    # Fallback: check other known FFE chars if FFE3 was not found
    if not write_uuid or not notify_uuid:
        for svc_info in summary.values():
            for ch in svc_info["characteristics"]:
                u_low = ch["uuid"].lower()
                props = ch["properties"]
                if u_low in KNOWN_CHAR_UUIDS:
                    if not write_uuid and ("write" in props or "write-without-response" in props):
                        write_uuid = ch["uuid"]
                    if not notify_uuid and ("notify" in props or "indicate" in props):
                        notify_uuid = ch["uuid"]

    return write_uuid, notify_uuid, summary


async def inspect_projector(address: str | None = None, timeout: float = 10.0) -> None:
    if not address:
        matches = await scan_for_projectors(timeout=timeout)
        if not matches:
            print("No smART sketcher projector found. Ensure it is powered on, nearby, and disconnected from the vendor app.")
            return
        address = matches[0][0].address

    print(f"\nConnecting to {address}...")
    async with BleakClient(address, timeout=15.0) as client:
        print(f"Connected: {client.is_connected}")
        write_uuid, notify_uuid, summary = pick_characteristics(client)
        print("\nGATT Services & Characteristics:")
        for svc_uuid, svc_info in summary.items():
            print(f"  Service {svc_uuid} ({svc_info['description']})")
            for ch in svc_info["characteristics"]:
                print(
                    f"    Char {ch['uuid']} handle={ch['handle']} "
                    f"props={ch['properties']} max_wwr={ch['max_write_without_response_size']} "
                    f"descs={ch['descriptors']}"
                )

        print(f"\nSelected write_uuid={write_uuid}, notify_uuid={notify_uuid}")
        if not write_uuid or not notify_uuid:
            print("Could not find expected FFE write/notify characteristics.")
            return

        notifications: asyncio.Queue[bytes] = asyncio.Queue()

        def on_notify(_sender: object, data: bytearray) -> None:
            raw = bytes(data)
            try:
                text = raw.decode("ascii", errors="replace")
            except Exception:
                text = repr(raw)
            print(f"  <- NOTIFY ({len(raw)}B): text={text!r} hex={raw.hex(' ')}")
            notifications.put_nowait(raw)

        await client.start_notify(notify_uuid, on_notify)

        # Probe safe read-only info commands
        queries = [
            ("Get System Version (0x09)", CMD_GET_SYS_VERSION),
            ("Get LCD Version (0x20)", CMD_GET_LCD_VERSION),
            ("Get Where Am I (0x0C)", CMD_WHERE_AM_I),
            ("Get Brightness (0x10)", CMD_GET_BRIGHTNESS),
            ("Get SD Id (0x08)", CMD_GET_SD_ID),
            ("Get Anim Speed (0x0B)", CMD_GET_ANIM_SPEED),
        ]
        # Determine write mode
        write_char = client.services.get_characteristic(write_uuid)
        use_response = "write" in write_char.properties if write_char else True

        for label, cmd_id in queries:
            cmd = build_command(cmd_id)
            print(f"\n-> {label}: {cmd.hex(' ')} (response={use_response})")
            await client.write_gatt_char(write_uuid, cmd, response=use_response)
            try:
                await asyncio.wait_for(notifications.get(), timeout=1.5)
                # Drain any extra follow-up chunks briefly
                await asyncio.sleep(0.15)
                while not notifications.empty():
                    notifications.get_nowait()
            except asyncio.TimeoutError:
                print("  (no notification within 1.5s)")

        await client.stop_notify(notify_uuid)


async def listen_notifications(address: str | None = None, timeout: float = 10.0, duration: float = 25.0) -> list[str]:
    """Connect and log every raw BLE notification (e.g. physical projector button presses)."""
    if not address:
        matches = await scan_for_projectors(timeout=timeout)
        if not matches:
            print("No smART sketcher projector found.")
            return []
        address = matches[0][0].address

    events: list[str] = []
    t0 = time.monotonic()
    print(f"Connecting to {address} to listen for physical button notifications ({duration:.0f}s)...")
    async with BleakClient(address, timeout=15.0) as client:
        _write_uuid, notify_uuid, _summary = pick_characteristics(client)
        if not notify_uuid:
            print("No notify characteristic found.")
            return []

        def on_notify(_sender: object, data: bytearray) -> None:
            raw = bytes(data)
            text = raw.decode("ascii", errors="replace")
            dt = time.monotonic() - t0
            events.append(text)
            print(f"  [{dt:5.2f}s] <- NOTIFY ({len(raw)}B): text={text!r} hex={raw.hex(' ')}", flush=True)

        await client.start_notify(notify_uuid, on_notify)
        print("Listening! Press physical buttons on the projector (Next ->, Prev <-, Play/Step, Brightness)...")
        try:
            await asyncio.sleep(duration)
        except asyncio.CancelledError:
            pass
        await client.stop_notify(notify_uuid)
    print(f"Finished listening ({len(events)} notification(s) captured).")
    return events


def prepare_image(image_path: Path, fit_mode: str = "contain", rotate: int = 0) -> Image.Image:
    with Image.open(image_path) as img:
        img = ImageOps.exif_transpose(img).convert("RGB")
        if rotate:
            img = img.rotate(rotate, expand=True, fillcolor=(255, 255, 255))
        if img.size == (WIDTH, HEIGHT):
            return img.copy()
        if fit_mode == "stretch":
            return img.resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)
        # contain with white background
        canvas = Image.new("RGB", (WIDTH, HEIGHT), (255, 255, 255))
        img_copy = img.copy()
        img_copy.thumbnail((WIDTH, HEIGHT), Image.Resampling.LANCZOS)
        canvas.paste(img_copy, ((WIDTH - img_copy.width) // 2, (HEIGHT - img_copy.height) // 2))
        return canvas


def image_to_rgb565_lines(img: Image.Image, byte_order: str = "big") -> list[bytes]:
    """Convert 160x128 RGB PIL image to 128 lines of 320-byte RGB565."""
    if img.size != (WIDTH, HEIGHT):
        raise ValueError(f"Expected {WIDTH}x{HEIGHT}, got {img.size}")
    rgb = img.convert("RGB")
    pixels = rgb.load()
    lines: list[bytes] = []
    for y in range(HEIGHT):
        buf = bytearray(WIDTH * 2)
        idx = 0
        for x in range(WIDTH):
            r, g, b = pixels[x, y]
            val = ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)
            if byte_order == "big":
                buf[idx] = (val >> 8) & 0xFF
                buf[idx + 1] = val & 0xFF
            elif byte_order == "little":
                buf[idx] = val & 0xFF
                buf[idx + 1] = (val >> 8) & 0xFF
            else:
                raise ValueError(f"Unsupported byte_order: {byte_order}")
            idx += 2
        lines.append(bytes(buf))
    return lines


def chunk_bytes(data: bytes, chunk_size: int) -> Iterable[bytes]:
    for i in range(0, len(data), chunk_size):
        yield data[i : i + chunk_size]


class ProjectorSession:
    """Persistent BLE connection to smART sketcher 2.0 for fast multi-step projection."""

    def __init__(self, address: str | None = None, scan_timeout: float = 10.0, verbose: bool = False) -> None:
        self.address = address
        self.scan_timeout = scan_timeout
        self.verbose = verbose
        self._client: BleakClient | None = None
        self.write_uuid: str | None = None
        self.notify_uuid: str | None = None
        self.props: list[str] = []
        self.max_wwr: int = 20
        self._ok_credits = 0
        self._ok_event = asyncio.Event()
        self._done_event = asyncio.Event()
        self._notif_log: list[str] = []
        self._sending = False
        self.button_events: asyncio.Queue[tuple[str, str]] = asyncio.Queue()

    def _on_notify(self, _sender: object, data: bytearray) -> None:
        text = bytes(data).decode("ascii", errors="replace")
        self._notif_log.append(text)
        if self.verbose:
            print(f"  <- NOTIFY: {text!r}")
        if text.startswith("UserInterrupted"):
            action = parse_button_event(text)
            if action and not self._sending:
                self.button_events.put_nowait((action, text))
            return
        if "Done" in text or "DONE" in text:
            self._done_event.set()
            self._ok_credits += 1
            self._ok_event.set()
        if "OK" in text:
            self._ok_credits += text.count("OK")
            self._ok_event.set()

    def drain_button_events(self) -> None:
        while not self.button_events.empty():
            try:
                self.button_events.get_nowait()
            except asyncio.QueueEmpty:
                break

    async def __aenter__(self) -> "ProjectorSession":
        if not self.address:
            matches = await scan_for_projectors(timeout=self.scan_timeout)
            if not matches:
                raise RuntimeError("No smART sketcher projector found during BLE scan.")
            self.address = matches[0][0].address
        self._client = BleakClient(self.address, timeout=15.0)
        await self._client.__aenter__()
        self.write_uuid, self.notify_uuid, _ = pick_characteristics(self._client)
        if not self.write_uuid or not self.notify_uuid:
            raise RuntimeError(f"Missing FFE write/notify characteristics (write={self.write_uuid}, notify={self.notify_uuid})")
        write_char = self._client.services.get_characteristic(self.write_uuid)
        self.props = list(write_char.properties) if write_char else []
        self.max_wwr = getattr(write_char, "max_write_without_response_size", 20) if write_char else 20
        await self._client.start_notify(self.notify_uuid, self._on_notify)
        return self

    async def __aexit__(self, exc_type, exc, tb) -> None:
        if self._client is not None:
            try:
                if self.notify_uuid and self._client.is_connected:
                    await self._client.stop_notify(self.notify_uuid)
            finally:
                await self._client.__aexit__(exc_type, exc, tb)
                self._client = None

    async def send_image_file(
        self,
        image_path: Path,
        byte_order: str = "big",
        chunk_size: int | None = None,
        with_response: bool | None = None,
        wait_for_ok: bool = True,
        line_delay: float = 0.0,
        comp_flag: int = 1,
        param4: int = 0x50,
        rotate: int = 0,
    ) -> dict:
        if self._client is None or not self.write_uuid:
            raise RuntimeError("ProjectorSession is not connected.")
        img = prepare_image(image_path, rotate=rotate)
        lines = image_to_rgb565_lines(img, byte_order=byte_order)

        if with_response is None:
            with_response = "write-without-response" not in self.props
        if chunk_size is None:
            chunk_size = self.max_wwr if not with_response else min(max(self.max_wwr, 20), 320)

        self._ok_credits = 0
        self._ok_event.clear()
        self._done_event.clear()
        self._notif_log.clear()
        self._sending = True

        cmd = build_command(CMD_SEND_IMAGE, bytes([0x00, 0x00, param4 & 0xFF, 0x00, comp_flag & 0xFF, 0x00]))
        t_start = time.monotonic()
        try:
            await self._client.write_gatt_char(
                self.write_uuid,
                cmd,
                response=True if "write" in self.props else with_response,
            )

            if wait_for_ok:
                try:
                    await asyncio.wait_for(self._ok_event.wait(), timeout=2.0)
                    self._ok_credits = max(0, self._ok_credits - 1)
                    if self._ok_credits == 0:
                        self._ok_event.clear()
                except asyncio.TimeoutError:
                    print("Warning: no ACK for Send Image command within 2.0s; proceeding.")

            timeouts = 0
            for line_idx, line in enumerate(lines):
                for chunk in chunk_bytes(line, chunk_size):
                    await self._client.write_gatt_char(self.write_uuid, chunk, response=with_response)
                if wait_for_ok:
                    if self._ok_credits > 0:
                        self._ok_credits -= 1
                        if self._ok_credits == 0:
                            self._ok_event.clear()
                    else:
                        try:
                            await asyncio.wait_for(self._ok_event.wait(), timeout=2.0)
                            self._ok_credits = max(0, self._ok_credits - 1)
                            if self._ok_credits == 0:
                                self._ok_event.clear()
                        except asyncio.TimeoutError:
                            timeouts += 1
                            if self.verbose or timeouts <= 3:
                                print(f"Warning: line {line_idx + 1}/128 OK timeout")
                if line_delay > 0:
                    await asyncio.sleep(line_delay)

            if not self._done_event.is_set():
                try:
                    await asyncio.wait_for(self._done_event.wait(), timeout=0.5)
                except asyncio.TimeoutError:
                    pass
        finally:
            self._sending = False
            self.drain_button_events()

        elapsed = round(time.monotonic() - t_start, 2)
        return {
            "address": self.address,
            "file": image_path.name,
            "transfer_seconds": elapsed,
            "chunk_size": chunk_size,
            "with_response": with_response,
            "max_wwr": self.max_wwr,
            "notifications_received": len(self._notif_log),
            "done_received": self._done_event.is_set(),
            "ok_timeouts": timeouts,
        }


async def send_image(
    image_path: Path,
    address: str | None = None,
    timeout: float = 10.0,
    byte_order: str = "big",
    chunk_size: int | None = None,
    with_response: bool | None = None,
    wait_for_ok: bool = True,
    line_delay: float = 0.0,
    comp_flag: int = 1,
    param4: int = 0x50,
    rotate: int = 0,
    verbose: bool = False,
) -> dict:
    img = prepare_image(image_path, rotate=rotate)
    lines = image_to_rgb565_lines(img, byte_order=byte_order)

    if not address:
        matches = await scan_for_projectors(timeout=timeout)
        if not matches:
            raise RuntimeError("No smART sketcher projector found during BLE scan.")
        address = matches[0][0].address

    t0 = time.monotonic()
    async with BleakClient(address, timeout=15.0) as client:
        write_uuid, notify_uuid, _summary = pick_characteristics(client)
        if not write_uuid or not notify_uuid:
            raise RuntimeError(f"Missing FFE write/notify characteristics (write={write_uuid}, notify={notify_uuid})")

        write_char = client.services.get_characteristic(write_uuid)
        props = list(write_char.properties) if write_char else []
        max_wwr = getattr(write_char, "max_write_without_response_size", 20) if write_char else 20

        if with_response is None:
            # Prefer write-without-response if supported and fast, or write-with-response for reliability
            with_response = "write-without-response" not in props
        if chunk_size is None:
            chunk_size = max_wwr if not with_response else min(max(max_wwr, 20), 320)

        ok_credits = 0
        ok_event = asyncio.Event()
        done_event = asyncio.Event()
        notif_log: list[str] = []

        def on_notify(_sender: object, data: bytearray) -> None:
            nonlocal ok_credits
            text = bytes(data).decode("ascii", errors="replace")
            notif_log.append(text)
            if verbose:
                print(f"  <- NOTIFY: {text!r}")
            # Ignore unsolicited status bursts like UserInterrupted_BR_50OK_SD_...
            if text.startswith("UserInterrupted"):
                return
            # Final line returns "Done"; earlier lines return "OK" (possibly coalesced as "OKOK")
            if "Done" in text or "DONE" in text:
                done_event.set()
                ok_credits += 1
                ok_event.set()
            if "OK" in text:
                count = text.count("OK")
                ok_credits += count
                ok_event.set()

        await client.start_notify(notify_uuid, on_notify)

        cmd = build_command(CMD_SEND_IMAGE, bytes([0x00, 0x00, param4 & 0xFF, 0x00, comp_flag & 0xFF, 0x00]))
        print(
            f"Sending {image_path.name} -> {address} "
            f"(write={write_uuid}, response={with_response}, chunk={chunk_size}B, "
            f"max_wwr={max_wwr}B, byte_order={byte_order}, wait_ok={wait_for_ok}, cmd={cmd.hex(' ')})"
        )
        t_transfer_start = time.monotonic()

        await client.write_gatt_char(write_uuid, cmd, response=True if "write" in props else with_response)

        # Wait briefly for command ack (e.g. OK_01 or OK)
        if wait_for_ok:
            try:
                await asyncio.wait_for(ok_event.wait(), timeout=2.0)
                ok_credits = max(0, ok_credits - 1)
                if ok_credits == 0:
                    ok_event.clear()
            except asyncio.TimeoutError:
                print("Warning: no ACK notification received for Send Image command within 2.0s; proceeding.")

        timeouts = 0
        for line_idx, line in enumerate(lines):
            for chunk in chunk_bytes(line, chunk_size):
                await client.write_gatt_char(write_uuid, chunk, response=with_response)
            if wait_for_ok:
                if ok_credits > 0:
                    ok_credits -= 1
                    if ok_credits == 0:
                        ok_event.clear()
                else:
                    try:
                        await asyncio.wait_for(ok_event.wait(), timeout=2.0)
                        ok_credits = max(0, ok_credits - 1)
                        if ok_credits == 0:
                            ok_event.clear()
                    except asyncio.TimeoutError:
                        timeouts += 1
                        if verbose or timeouts <= 3:
                            print(f"Warning: line {line_idx + 1}/128 OK timeout")
            if line_delay > 0:
                await asyncio.sleep(line_delay)

        # Brief settle window if Done hasn't arrived yet
        if not done_event.is_set():
            try:
                await asyncio.wait_for(done_event.wait(), timeout=0.5)
            except asyncio.TimeoutError:
                pass
        await client.stop_notify(notify_uuid)

    t_done = time.monotonic()
    stats = {
        "address": address,
        "total_seconds": round(t_done - t0, 2),
        "transfer_seconds": round(t_done - t_transfer_start, 2),
        "chunk_size": chunk_size,
        "with_response": with_response,
        "max_wwr": max_wwr,
        "notifications_received": len(notif_log),
        "done_received": done_event.is_set(),
        "first_notifications": notif_log[:5],
        "last_notifications": notif_log[-5:],
        "ok_timeouts": timeouts,
    }
    print(
        f"Transfer complete in {stats['transfer_seconds']}s "
        f"(total {stats['total_seconds']}s, notifications={stats['notifications_received']}, "
        f"timeouts={stats['ok_timeouts']})."
    )
    print(f"  First notifications: {stats['first_notifications']}")
    print(f"  Last notifications:  {stats['last_notifications']}")
    return stats


def make_test_pattern(output: Path) -> Path:
    """Create a 160x128 high-contrast orientation & RGB color verification frame."""
    from PIL import ImageDraw

    img = Image.new("RGB", (WIDTH, HEIGHT), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    # Thick black border with corner markers so orientation is unambiguous
    draw.rectangle([2, 2, WIDTH - 3, HEIGHT - 3], outline=(0, 0, 0), width=3)
    # Top-left: RED square + 'TL'
    draw.rectangle([10, 10, 42, 42], fill=(255, 0, 0), outline=(0, 0, 0), width=2)
    # Top-right: GREEN circle
    draw.ellipse([WIDTH - 42, 10, WIDTH - 10, 42], fill=(0, 255, 0), outline=(0, 0, 0), width=2)
    # Bottom-left: BLUE triangle
    draw.polygon([(26, HEIGHT - 42), (10, HEIGHT - 10), (42, HEIGHT - 10)], fill=(0, 0, 255), outline=(0, 0, 0))
    # Bottom-right: BLACK X
    draw.line([(WIDTH - 42, HEIGHT - 42), (WIDTH - 10, HEIGHT - 10)], fill=(0, 0, 0), width=4)
    draw.line([(WIDTH - 10, HEIGHT - 42), (WIDTH - 42, HEIGHT - 10)], fill=(0, 0, 0), width=4)
    # Center: bold smiley + UP arrow
    draw.ellipse([58, 42, 102, 86], outline=(0, 0, 0), width=3)
    draw.ellipse([70, 56, 75, 61], fill=(0, 0, 0))
    draw.ellipse([85, 56, 90, 61], fill=(0, 0, 0))
    draw.arc([68, 60, 92, 78], start=15, end=165, fill=(0, 0, 0), width=3)
    # Arrow pointing UP at top center
    draw.line([(80, 34), (80, 12)], fill=(0, 0, 0), width=3)
    draw.polygon([(80, 8), (72, 20), (88, 20)], fill=(0, 0, 0))

    output.parent.mkdir(parents=True, exist_ok=True)
    img.save(output)
    return output


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p_scan = sub.add_parser("scan", help="Bounded BLE scan logging only matching projectors")
    p_scan.add_argument("--timeout", type=float, default=10.0)

    p_insp = sub.add_parser("inspect", help="Connect, enumerate GATT services, and probe safe info commands")
    p_insp.add_argument("--address", default=None)
    p_insp.add_argument("--timeout", type=float, default=10.0)

    p_listen = sub.add_parser("listen", help="Listen for live BLE notifications when pressing physical projector buttons")
    p_listen.add_argument("--address", default=None)
    p_listen.add_argument("--timeout", type=float, default=10.0)
    p_listen.add_argument("--duration", type=float, default=25.0)

    p_send = sub.add_parser("send", help="Send an image (160x128 RGB565) to the projector")
    p_send.add_argument("image", type=Path)
    p_send.add_argument("--address", default=None)
    p_send.add_argument("--timeout", type=float, default=10.0)
    p_send.add_argument("--byte-order", choices=("big", "little"), default="big")
    p_send.add_argument("--chunk-size", type=int, default=None)
    p_send.add_argument("--with-response", action="store_true", default=None)
    p_send.add_argument("--without-response", dest="with_response", action="store_false")
    p_send.add_argument("--no-wait-ok", dest="wait_for_ok", action="store_false", default=True)
    p_send.add_argument("--line-delay", type=float, default=0.0)
    p_send.add_argument("--comp-flag", type=int, default=1)
    p_send.add_argument("--param4", type=lambda s: int(s, 0), default=0x50)
    p_send.add_argument("--rotate", type=int, default=0)
    p_send.add_argument("--verbose", action="store_true")

    p_test = sub.add_parser("test-pattern", help="Generate orientation/color test pattern PNG")
    p_test.add_argument("output", type=Path)

    args = parser.parse_args()
    if args.command == "scan":
        asyncio.run(scan_for_projectors(timeout=args.timeout))
    elif args.command == "inspect":
        asyncio.run(inspect_projector(address=args.address, timeout=args.timeout))
    elif args.command == "listen":
        asyncio.run(listen_notifications(address=args.address, timeout=args.timeout, duration=args.duration))
    elif args.command == "send":
        asyncio.run(
            send_image(
                image_path=args.image,
                address=args.address,
                timeout=args.timeout,
                byte_order=args.byte_order,
                chunk_size=args.chunk_size,
                with_response=args.with_response,
                wait_for_ok=args.wait_for_ok,
                line_delay=args.line_delay,
                comp_flag=args.comp_flag,
                param4=args.param4,
                rotate=args.rotate,
                verbose=args.verbose,
            )
        )
    elif args.command == "test-pattern":
        out = make_test_pattern(args.output)
        print(f"Saved test pattern to {out}")


if __name__ == "__main__":
    main()
