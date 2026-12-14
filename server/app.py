import asyncio
import hmac
import json
import os
import re
from collections import deque
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from ipaddress import ip_address, ip_network
from time import monotonic

import httpx
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route

import pictures
import safety
import speech

ERRORS = {
    "pin": (401, "Please ask a grown-up for the picture PIN."),
    "empty": (422, "Tell me what you'd like to draw!"),
    "unsafe": (422, "Let's draw something else! How about a friendly dragon?"),
    "busy": (429, "Let's take a little break and try again soon."),
    "error": (503, "My crayons are taking a nap. Please try again soon!"),
}


# Seconds for one whole picture, so a stuck Ollama or ComfyUI (for example
# after running out of GPU memory) ends in the friendly "error" reply.
DEADLINE = 105
# Requests a client may make per minute and per day, per endpoint.
BUDGETS = {"imagine": (10, 100), "listen": (20, 300)}
AUDIO_TYPES = {
    "audio/webm",
    "audio/mp4",
    "audio/ogg",
    "audio/wav",
    "audio/wave",
    "audio/x-wav",
}
MAX_AUDIO = 2 * 1024 * 1024
SILENT = "I didn't hear anything. Try again!"


# Per-client state is dropped after a day idle, which outlasts every window.
IDLE = 86400
MAX_CLIENTS = 10000


class Limits:
    """Five wrong PINs in 10 minutes lock a client out for 10 minutes."""

    def __init__(self):
        self.failures = deque()
        self.locked_until = 0
        self.requests = {kind: deque() for kind in BUDGETS}

    def check(
        self, supplied: bytes, pin: bytes, now: float, kind: str = "imagine"
    ) -> str | None:
        if now < self.locked_until:
            return "busy"
        if not hmac.compare_digest(supplied, pin):
            while self.failures and self.failures[0] <= now - 600:
                self.failures.popleft()
            self.failures.append(now)
            if len(self.failures) >= 5:
                self.locked_until = now + 600
                self.failures.clear()
            return "pin"
        self.failures.clear()
        requests = self.requests[kind]
        per_minute, per_day = BUDGETS[kind]
        while requests and requests[0] <= now - 86400:
            requests.popleft()
        if len(requests) >= per_day or (
            len(requests) >= per_minute and requests[-per_minute] > now - 60
        ):
            return "busy"
        requests.append(now)
        return None


class GlobalPinLimit:
    """After 30 wrong PINs in an hour from any clients, refuse every PIN for an hour."""

    def __init__(self):
        self.failures = deque()
        self.locked_until = 0

    def locked(self, now: float) -> bool:
        return now < self.locked_until

    def failed(self, now: float) -> bool:
        while self.failures and self.failures[0] <= now - 3600:
            self.failures.popleft()
        self.failures.append(now)
        if len(self.failures) < 30:
            return False
        self.locked_until = now + 3600
        self.failures.clear()
        return True


class Clients:
    """Limits per client, pruned by idle time so eviction never resets an
    active lockout or daily count."""

    def __init__(self):
        self.seen = {}  # key -> (last seen, Limits), oldest first

    def get(self, key: str, now: float) -> Limits | None:
        while self.seen:
            oldest = next(iter(self.seen))
            if self.seen[oldest][0] > now - IDLE:
                break
            del self.seen[oldest]
        _, limits = self.seen.pop(key, (now, None))
        if limits is None:
            if len(self.seen) >= MAX_CLIENTS:
                return None
            limits = Limits()
        self.seen[key] = (now, limits)
        return limits


def client_key(address: str) -> str:
    # One IPv6 subscriber usually holds a whole /64.
    try:
        ip = ip_address(address)
    except ValueError:
        return address
    if ip.version == 4:
        return str(ip)
    if ip.ipv4_mapped:
        return str(ip.ipv4_mapped)
    return str(ip_network(f"{ip}/64", strict=False))


def client_ip(request: Request) -> str:
    # The service is only reachable through nginx, which sets CF-Connecting-IP
    # for requests from the cloudflared bridge (empty otherwise) and
    # X-Forwarded-For to the connecting address, replacing client values.
    for address in (
        request.headers.get("cf-connecting-ip", ""),
        request.headers.get("x-forwarded-for", "").split(",")[0],
    ):
        try:
            return str(ip_address(address.strip()))
        except ValueError:
            continue
    return request.client.host


def write_log(address, result, reason):
    # Never log request text, transcripts or audio.
    record = {
        "time": datetime.now(UTC).isoformat(),
        "client": address,
        "result": result,
        "reason": reason,
    }
    print(json.dumps(record), flush=True)


def reply(address, reason, log=None, message=None, **data):
    ok = reason not in ERRORS
    write_log(address, "accepted" if ok else "refused", log or reason)
    if ok:
        return JSONResponse({"ok": True, **data})
    status, default = ERRORS[reason]
    message = message or default
    return JSONResponse({"ok": False, "reason": reason, "message": message}, status)


async def health(request: Request):
    return reply(client_ip(request), "health", model=pictures.MODEL, pinRequired=True)


def load_speech():
    try:
        speech.model()
    except Exception:  # noqa: BLE001
        write_log("server", "error", "listen_model_error")


def create_app():
    pin = os.environ.get("SKETCHER_PIN", "")
    if not re.fullmatch("[0-9]{4}", pin):
        raise RuntimeError("Set SKETCHER_PIN to exactly four digits")
    expected = pin.encode()
    # Run one Uvicorn worker so every client shares this gate and PIN state.
    gate = asyncio.Lock()
    global_pin_limit = GlobalPinLimit()

    clients = Clients()

    listen_gate = asyncio.Lock()

    def admit(request: Request, address: str, now: float, kind: str):
        """PIN check, lockouts and rate limits shared by every endpoint."""
        supplied = request.headers.get("x-sketcher-pin", "").encode()
        if global_pin_limit.locked(now):
            return reply(address, "busy", log="pin_global_lockout")
        limits = clients.get(client_key(address), now)
        if limits is None:
            return reply(address, "busy", log="too_many_clients")
        denied = limits.check(supplied, expected, now, kind)
        if denied == "pin" and global_pin_limit.failed(now):
            return reply(address, "pin", log="pin_global_lockout_started")
        if denied:
            return reply(address, denied)
        return None

    async def listen(request: Request):
        start = monotonic()
        address = client_ip(request)
        denied = admit(request, address, start, "listen")
        if denied:
            return denied
        kind = request.headers.get("content-type", "").split(";")[0].strip().lower()
        if kind not in AUDIO_TYPES:
            return reply(address, "empty", message=SILENT, log="audio_type")
        data = bytearray()
        async for chunk in request.stream():
            data += chunk
            if len(data) > MAX_AUDIO:
                return reply(address, "empty", message=SILENT, log="audio_size")
        if not data:
            return reply(address, "empty", message=SILENT)
        if listen_gate.locked():
            return reply(address, "busy")
        async with listen_gate:
            try:
                # The worker thread can't be cancelled, so the gate stays held
                # until it ends; a 15 s clip takes a few seconds on the CPU.
                text = await asyncio.to_thread(speech.transcribe, bytes(data))
            except speech.Unreadable:
                return reply(address, "empty", message=SILENT, log="audio_unreadable")
            except Exception:  # noqa: BLE001
                # Undecodable audio or a model failure; never log the audio.
                return reply(address, "error", log="listen_error")
        text = safety.plain(text)
        if not text:
            return reply(address, "empty", message=SILENT)
        ms = round((monotonic() - start) * 1000)
        return reply(address, "heard", text=text, ms=ms)

    async def imagine(request: Request):
        start = monotonic()
        address = client_ip(request)
        denied = admit(request, address, start, "imagine")
        if denied:
            return denied
        if (
            request.headers.get("content-type", "").split(";")[0].strip().lower()
            != "application/json"
        ):
            return reply(address, "empty")
        try:
            body = await request.json()
        except (ValueError, RecursionError):
            return reply(address, "empty")
        text = body.get("text") if isinstance(body, dict) else None
        if not isinstance(text, str):
            return reply(address, "empty")
        if len(text) > 300:
            return reply(address, "unsafe")
        text = safety.normalize(text)
        if not any(c.isalnum() for c in text):
            return reply(address, "empty")
        if len(text) > 300 or safety.blocked(text):
            return reply(address, "unsafe")
        # Check the raw text above (spelled-out "g-un"), then strip punctuation
        # and join hero names ("Spider-Man!" becomes "spiderman") for the gate.
        text = safety.plain(text)
        if not text:
            return reply(address, "empty")
        if safety.blocked(text):
            return reply(address, "unsafe")
        if gate.locked():
            return reply(address, "busy")
        async with gate:
            job = {}
            try:
                async with (
                    asyncio.timeout(DEADLINE),
                    httpx.AsyncClient(
                        timeout=httpx.Timeout(45, connect=3), trust_env=False
                    ) as client,
                ):
                    subject = await safety.subject_for(client, text)
                    if not subject:
                        # The gate is not fully deterministic; ask once more
                        # before refusing text the blocklist allowed.
                        subject = await safety.subject_for(client, text)
                    if not subject:
                        return reply(address, "unsafe")
                    image = await pictures.draw(client, subject, job)
            except Exception:  # noqa: BLE001
                # Upstream exceptions may contain prompts or request details.
                if job:  # Stop a timed-out or failed job so they don't stack.
                    await pictures.cancel(job["id"])
                return reply(address, "error")
        ms = round((monotonic() - start) * 1000)
        return reply(address, "picture", image=image, title=subject, ms=ms)

    @asynccontextmanager
    async def lifespan(app):
        # Load the speech model in the background so the first request is fast.
        warm = asyncio.create_task(asyncio.to_thread(load_speech))
        yield
        warm.cancel()

    return Starlette(
        lifespan=lifespan,
        routes=[
            Route("/api/health", health),
            Route("/api/imagine", imagine, methods=["POST"]),
            Route("/api/listen", listen, methods=["POST"]),
        ],
    )
