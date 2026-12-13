import asyncio
import hmac
import json
import os
import re
from collections import deque
from datetime import UTC, datetime
from functools import lru_cache
from ipaddress import ip_address
from time import monotonic

import httpx
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route

import pictures
import safety

ERRORS = {
    "pin": (401, "Please ask a grown-up for the picture PIN."),
    "pin_global_lockout": (
        429,
        "Please wait a little before trying the picture PIN again.",
    ),
    "empty": (422, "Tell me what you'd like to draw!"),
    "unsafe": (422, "Let's draw something else! How about a friendly dragon?"),
    "busy": (429, "Let's take a little break and try again soon."),
    "error": (503, "My crayons are taking a nap. Please try again soon!"),
}


class Limits:
    def __init__(self):
        self.failures = 0
        self.locked_until = 0
        self.requests = deque()

    def check(self, supplied: bytes, pin: bytes, now: float) -> str | None:
        if now < self.locked_until:
            return "busy"
        if not hmac.compare_digest(supplied, pin):
            self.failures += 1
            if self.failures >= 5:
                self.locked_until = now + 600
                self.failures = 0
            return "pin"
        self.failures = 0
        while self.requests and self.requests[0] <= now - 86400:
            self.requests.popleft()
        if len(self.requests) >= 100 or (
            len(self.requests) >= 10 and self.requests[-10] > now - 60
        ):
            return "busy"
        self.requests.append(now)
        return None


class GlobalPinLimit:
    def __init__(self):
        self.failures = deque()
        self.locked_until = 0

    def check(self, now: float, valid: bool) -> str | None:
        if now < self.locked_until:
            return "pin_global_lockout"
        while self.failures and self.failures[0] <= now - 3600:
            self.failures.popleft()
        if valid:
            self.failures.clear()
            return None
        self.failures.append(now)
        if len(self.failures) >= 30:
            self.locked_until = now + 3600
            self.failures.clear()
        return None


def client_ip(request: Request) -> str:
    # nginx only forwards client headers from the tunnel.
    for address in (
        request.headers.get("cf-connecting-ip", ""),
        request.headers.get("x-forwarded-for", "").split(",")[0],
    ):
        try:
            return str(ip_address(address.strip()))
        except ValueError:
            continue
    return request.client.host


def reply(address, reason, **data):
    ok = reason not in ERRORS
    print(
        json.dumps(
            {
                "time": datetime.now(UTC).isoformat(),
                "client": address,
                "result": "accepted" if ok else "refused",
                "reason": reason,
            }
        ),
        flush=True,
    )
    if ok:
        return JSONResponse({"ok": True, **data})
    status, message = ERRORS[reason]
    return JSONResponse({"ok": False, "reason": reason, "message": message}, status)


async def health(request: Request):
    return reply(client_ip(request), "health", model=pictures.MODEL, pinRequired=True)


def create_app():
    pin = os.environ.get("SKETCHER_PIN", "")
    if not re.fullmatch("[0-9]{4}", pin):
        raise RuntimeError("Set SKETCHER_PIN to exactly four digits")
    expected = pin.encode()
    # Run one Uvicorn worker so every client shares this gate and PIN state.
    gate = asyncio.Lock()
    global_pin_limit = GlobalPinLimit()

    @lru_cache(maxsize=4096)
    def limits(address):
        return Limits()

    async def imagine(request: Request):
        start = monotonic()
        address = client_ip(request)
        supplied = request.headers.get("x-sketcher-pin", "").encode()
        global_result = global_pin_limit.check(
            start, hmac.compare_digest(supplied, expected)
        )
        if global_result:
            if global_result == "pin_global_lockout":
                return reply(address, global_result)
        if global_result == "pin_global_lockout":
            return reply(address, "pin_global_lockout")
        denied = limits(address).check(supplied, expected, start)
        if denied:
            return reply(address, denied)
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
        if gate.locked():
            return reply(address, "busy")
        async with gate:
            try:
                async with (
                    asyncio.timeout(105),
                    httpx.AsyncClient(
                        timeout=httpx.Timeout(45, connect=3), trust_env=False
                    ) as client,
                ):
                    subject = await safety.subject_for(client, text)
                    if not subject:
                        return reply(address, "unsafe")
                    image = await pictures.draw(client, subject)
            except Exception:  # noqa: BLE001
                # Upstream exceptions may contain prompts or request details.
                return reply(address, "error")
        ms = round((monotonic() - start) * 1000)
        return reply(address, "picture", image=image, title=subject, ms=ms)

    return Starlette(
        routes=[
            Route("/api/health", health),
            Route("/api/imagine", imagine, methods=["POST"]),
        ]
    )
