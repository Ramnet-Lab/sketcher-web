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
from starlette.responses import HTMLResponse, JSONResponse, Response
from starlette.routing import Route

import auth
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


# Seconds for one whole picture, so a stuck ComfyUI (for example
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
TOO_LONG = "Try a shorter picture idea!"
NOT_SET_UP = "The picture maker isn't set up here yet. Ask a grown-up!"


# Per-client state is dropped after a day idle, which outlasts every window.
IDLE = 86400
MAX_CLIENTS = 10000


class Limits:
    """Five wrong PINs in 10 minutes lock a client out for 10 minutes."""

    def __init__(self):
        self.failures = deque()
        self.locked_until = 0
        self.requests = {kind: deque() for kind in BUDGETS}

    def check(self, allowed: bool, now: float, kind: str | None) -> str | None:
        """allowed: a valid session or PIN. kind None (logging in) spends no
        request budget."""
        if now < self.locked_until:
            return "busy"
        if not allowed:
            while self.failures and self.failures[0] <= now - 600:
                self.failures.popleft()
            self.failures.append(now)
            if len(self.failures) >= 5:
                self.locked_until = now + 600
                self.failures.clear()
            return "pin"
        self.failures.clear()
        if kind is None:
            return None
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


def reply(address, reason, log=None, message=None, status=None, **data):
    ok = reason not in ERRORS
    write_log(address, "accepted" if ok else "refused", log or reason)
    if ok:
        return JSONResponse({"ok": True, **data})
    code, default = ERRORS[reason]
    message = message or default
    status = status or code
    return JSONResponse({"ok": False, "reason": reason, "message": message}, status)


def load_speech():
    try:
        speech.model()
    except Exception:  # noqa: BLE001
        write_log("server", "error", "listen_model_error")


def create_app():
    pin = os.environ.get("SKETCHER_PIN", "")
    if not re.fullmatch("[0-9]{4,12}", pin):
        raise RuntimeError("Set SKETCHER_PIN to 4 to 12 digits")
    secret = os.environ.get("SKETCHER_SECRET", "")
    if len(secret) < 32:
        raise RuntimeError("Set SKETCHER_SECRET to at least 32 random characters")
    expected = pin.encode()
    session_key = auth.signing_key(secret.encode(), pin)
    # Run one Uvicorn worker so every client shares this gate and PIN state.
    gate = asyncio.Lock()
    global_pin_limit = GlobalPinLimit()

    clients = Clients()

    listen_gate = asyncio.Lock()

    def signed_in(request: Request) -> bool:
        return auth.valid(session_key, request.cookies.get(auth.COOKIE))

    def admit(request: Request, address: str, now: float, kind: str | None):
        """Session or PIN check, lockouts and rate limits shared by every
        endpoint. A valid session cookie stands in for the PIN header."""
        session = kind is not None and signed_in(request)
        # A global lockout refuses every PIN, right or wrong, but not a
        # session that was signed in before it.
        if global_pin_limit.locked(now) and not session:
            return reply(address, "busy", log="pin_global_lockout")
        if kind is None:  # Logging in: the PIN is in the body, checked there.
            allowed = None
        elif session:
            allowed = True
        else:
            supplied = request.headers.get("x-sketcher-pin", "").encode()
            allowed = hmac.compare_digest(supplied, expected)
        limits = clients.get(client_key(address), now)
        if limits is None:
            return reply(address, "busy", log="too_many_clients")
        if allowed is None:
            return limits
        denied = limits.check(allowed, now, kind)
        if denied == "pin" and global_pin_limit.failed(now):
            return reply(address, "pin", log="pin_global_lockout_started")
        if denied:
            return reply(address, denied)
        return None

    async def health(request: Request):
        address = client_ip(request)
        if not signed_in(request):
            return reply(address, "pin")
        if not pictures.configured():
            return reply(
                address, "health", model=None, pinRequired=True, pictures=False
            )
        return reply(
            address, "health", model=pictures.MODEL, pinRequired=True, pictures=True
        )

    async def auth_check(request: Request):
        """nginx asks this before serving anything: 204 lets the request
        through, 401 sends it to the login page."""
        if signed_in(request):
            return Response(status_code=204)
        # The picture and voice endpoints check a PIN header themselves,
        # with lockouts, so a request carrying one is passed on to them.
        if (
            request.headers.get("x-sketcher-pin")
            and request.headers.get("x-auth-method") == "POST"
            and request.headers.get("x-auth-path") in ("/api/imagine", "/api/listen")
        ):
            return Response(status_code=204)
        return Response(status_code=401)

    async def login_page(request: Request):
        return HTMLResponse(auth.LOGIN_PAGE, headers=auth.PAGE_HEADERS)

    async def login(request: Request):
        now = monotonic()
        address = client_ip(request)
        limits = admit(request, address, now, None)
        if isinstance(limits, Response):
            return limits
        supplied = ""
        if (
            request.headers.get("content-type", "").split(";")[0].strip().lower()
            == "application/json"
        ):
            try:
                body = await request.json()
            except (ValueError, RecursionError):
                body = None
            if isinstance(body, dict) and isinstance(body.get("pin"), str):
                supplied = body["pin"]
        allowed = hmac.compare_digest(supplied.encode(), expected)
        denied = limits.check(allowed, now, None)
        if denied == "pin" and global_pin_limit.failed(now):
            return reply(address, "pin", log="pin_global_lockout_started")
        if denied:
            return reply(address, denied, log=f"login_{denied}")
        response = reply(address, "login")
        # nginx says "0" only for plain-http requests that didn't come
        # through the Cloudflare tunnel.
        secure = request.headers.get("x-sketcher-secure") != "0"
        response.headers["set-cookie"] = auth.cookie(auth.issue(session_key), secure)
        return response

    async def logout(request: Request):
        response = reply(client_ip(request), "logout")
        response.headers["set-cookie"] = auth.cleared_cookie()
        return response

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
        if not pictures.configured():
            # 501, not 503: nginx replaces 5xx bodies except this one.
            return reply(
                address, "error", message=NOT_SET_UP, log="comfyui_not_set", status=501
            )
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
            return reply(address, "empty", message=TOO_LONG)
        text = safety.normalize(text)
        if not any(c.isalnum() for c in text):
            return reply(address, "empty")
        if len(text) > 300:
            return reply(address, "empty", message=TOO_LONG)
        # The only content refused is nudity or sexual content. Check the raw
        # text (spelled-out "n.u.d.e") and the plain text.
        if safety.blocked(text):
            return reply(address, "unsafe")
        # Strip punctuation, join hero names ("Spider-Man!" becomes
        # "spiderman") and drop "can you draw me" for the picture prompt.
        text = safety.plain(text)
        if not text:
            return reply(address, "empty")
        if safety.blocked(text):
            return reply(address, "unsafe")
        subject = safety.subject(text)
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
            Route("/login", login_page),
            Route("/api/login", login, methods=["POST"]),
            Route("/api/logout", logout, methods=["POST"]),
            Route(
                "/api/auth/check",
                auth_check,
                methods=["GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
            ),
            Route("/api/imagine", imagine, methods=["POST"]),
            Route("/api/listen", listen, methods=["POST"]),
        ],
    )
