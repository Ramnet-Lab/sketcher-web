"""Signed session cookies for the PIN-protected app.

A token is "<random>.<expiry>.<signature>". The signature is an HMAC over the
random part and the expiry, keyed by the server secret and a hash of the PIN,
so a new PIN (or a new secret) logs everyone out.
"""

import hashlib
import hmac
import re
import secrets
import time

COOKIE = "sketcher_session"
LIFETIME = 30 * 86400
MAX_TOKEN = 200  # A real token is about 70 characters.
TOKEN = re.compile(r"([A-Za-z0-9_-]{32,64})\.([0-9]{1,12})\.([0-9a-f]{64})")


def signing_key(secret: bytes, pin: str) -> bytes:
    pin_hash = hashlib.sha256(b"sketcher-pin:" + pin.encode()).digest()
    return hmac.new(secret, b"sketcher-session-v1:" + pin_hash, hashlib.sha256).digest()


def _signature(key: bytes, nonce: str, expires: int) -> str:
    return hmac.new(key, f"{nonce}.{expires}".encode(), hashlib.sha256).hexdigest()


def issue(key: bytes, now: float | None = None) -> str:
    expires = int((time.time() if now is None else now) + LIFETIME)
    nonce = secrets.token_urlsafe(32)
    return f"{nonce}.{expires}.{_signature(key, nonce, expires)}"


def valid(key: bytes, token: str | None, now: float | None = None) -> bool:
    if not token or len(token) > MAX_TOKEN:
        return False
    match = TOKEN.fullmatch(token)
    if not match:
        return False
    nonce, expires, signature = match[1], int(match[2]), match[3]
    if not hmac.compare_digest(signature, _signature(key, nonce, expires)):
        return False
    return (time.time() if now is None else now) < expires


def cookie(token: str, secure: bool = True) -> str:
    # Browsers drop Secure cookies sent over plain http (LAN access by IP).
    flags = "; Secure" if secure else ""
    return (
        f"{COOKIE}={token}; Max-Age={LIFETIME}; Path=/; HttpOnly{flags}; "
        "SameSite=Strict"
    )


def cleared_cookie() -> str:
    return f"{COOKIE}=; Max-Age=0; Path=/; HttpOnly; Secure; SameSite=Strict"


LOGIN_PAGE = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>Sketcher PIN</title>
<style>
* { box-sizing: border-box; }
body { margin: 0; min-height: 100vh; display: flex; align-items: center;
  justify-content: center; font-family: system-ui, sans-serif;
  background: #f4f1ea; color: #222; }
main { width: min(92vw, 380px); text-align: center; }
h1 { font-size: 1.6rem; margin: 0 0 .5rem; }
#dots { font-size: 2.4rem; letter-spacing: .3em; min-height: 3.2rem; }
#note { min-height: 1.5rem; color: #b00020; font-weight: 600; }
#pad { display: grid; grid-template-columns: repeat(3, 1fr); gap: .8rem;
  margin-top: 1rem; }
button { font: inherit; font-size: 2rem; padding: 1.1rem 0; border: 0;
  border-radius: 1rem; background: #fff; box-shadow: 0 2px 6px #0002;
  touch-action: manipulation; }
button:active { background: #e6e1d6; }
button:disabled { opacity: .4; }
#go { background: #2e7d32; color: #fff; }
</style>
</head>
<body>
<main>
<h1>Type the PIN</h1>
<div id="dots" aria-live="polite"></div>
<div id="note" role="alert"></div>
<div id="pad">
<button>1</button><button>2</button><button>3</button>
<button>4</button><button>5</button><button>6</button>
<button>7</button><button>8</button><button>9</button>
<button id="back" aria-label="Delete">&#9003;</button><button>0</button>
<button id="go" aria-label="Enter">&#10003;</button>
</div>
</main>
<script>
let pin = "";
const dots = document.getElementById("dots");
const note = document.getElementById("note");
const buttons = document.querySelectorAll("button");
const show = () => { dots.textContent = "\\u25CF".repeat(pin.length); };
async function send() {
  if (pin.length < 4) { note.textContent = "The PIN has at least 4 digits."; return; }
  buttons.forEach((b) => { b.disabled = true; });
  let message = "Something went wrong. Try again.";
  try {
    const res = await fetch("/api/login", { method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pin }) });
    if (res.ok) { location.replace("/"); return; }
    const body = await res.json().catch(() => ({}));
    if (body.message) message = body.message;
  } catch (e) { message = "No connection. Try again."; }
  note.textContent = message;
  pin = ""; show();
  buttons.forEach((b) => { b.disabled = false; });
}
document.getElementById("pad").addEventListener("click", (event) => {
  const button = event.target.closest("button");
  if (!button) return;
  note.textContent = "";
  if (button.id === "back") pin = pin.slice(0, -1);
  else if (button.id === "go") { send(); return; }
  else if (pin.length < 12) pin += button.textContent;
  show();
});
document.addEventListener("keydown", (event) => {
  if (/^[0-9]$/.test(event.key) && pin.length < 12) pin += event.key;
  else if (event.key === "Backspace") pin = pin.slice(0, -1);
  else if (event.key === "Enter") { send(); return; }
  else return;
  note.textContent = ""; show();
});
</script>
</body>
</html>
"""

# The login page uses only its own inline style and script.
PAGE_HEADERS = {
    "Cache-Control": "private, no-store",
    "Content-Security-Policy": (
        "default-src 'none'; style-src 'unsafe-inline'; "
        "script-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; "
        "form-action 'none'; frame-ancestors 'none'"
    ),
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
}
