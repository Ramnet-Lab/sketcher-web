// "Make a picture": a child says or taps an idea, the picture maker API
// (CONTRACT.md, "Picture maker API") draws a coloring page, and app.js turns
// it into a line drawing for the projector. The pure helpers at the top run in
// Node; initImagine() wires the panel in index.html.

export const PIN_KEY = "sketcher.pin";
export const MAX_TEXT = 300;
export const MAX_IDEAS = 3;

/** Idea buttons for children who can't type yet. */
export const IDEAS = Object.freeze([
  { emoji: "🐶", word: "dog", phrase: "a dog" },
  { emoji: "🐱", word: "cat", phrase: "a cat" },
  { emoji: "🦖", word: "dinosaur", phrase: "a dinosaur" },
  { emoji: "🦄", word: "unicorn", phrase: "a unicorn" },
  { emoji: "🚀", word: "rocket", phrase: "a rocket" },
  { emoji: "🏰", word: "castle", phrase: "a castle" },
  { emoji: "🚗", word: "car", phrase: "a car" },
  { emoji: "🐠", word: "fish", phrase: "a fish" },
  { emoji: "🌈", word: "rainbow", phrase: "a rainbow" },
  { emoji: "🤖", word: "robot", phrase: "a robot" },
  { emoji: "🐉", word: "dragon", phrase: "a dragon" },
  { emoji: "🦋", word: "butterfly", phrase: "a butterfly" },
]);

const REASONS = ["pin", "unsafe", "empty", "busy", "error", "network"];

/** Words to show and say when the server gives no message of its own. */
export const FALLBACK = Object.freeze({
  pin: "A grown-up needs to type the PIN.",
  unsafe: "Let's draw something else!",
  empty: "Tell me what to draw!",
  busy: "I'm still drawing another picture. Try again in a moment!",
  error: "Oops! My pencil broke. Let's try again!",
  network: "I can't reach the picture maker right now. Try again soon!",
});

export const EMOJI = Object.freeze({ pin: "🔑", unsafe: "🙂", empty: "🤔", busy: "🐢", error: "🙈", network: "😴" });

/**
 * How 🎤 Tell me! listens: "recognition" where the browser has SpeechRecognition,
 * else "keyboard" (focus the idea box so the on-screen keyboard's own dictation
 * can be used, e.g. iPad browsers such as Bluefy).
 */
export function speechMode(win) {
  return win && (win.SpeechRecognition || win.webkitSpeechRecognition) ? "recognition" : "keyboard";
}

/** True where an on-screen keyboard (with its dictation key) is likely: touch screens. */
export function hasOnScreenKeyboard(nav) {
  return Boolean(nav) && Number(nav.maxTouchPoints) > 0;
}

/** "a dog" / "a dog and a rocket" / "a dog, a cat and a rocket". */
export function combineIdeas(phrases) {
  const list = (phrases || []).filter(Boolean);
  if (list.length <= 1) return list[0] || "";
  return `${list.slice(0, -1).join(", ")} and ${list[list.length - 1]}`;
}

/** Tap an idea: add it (dropping the oldest past MAX_IDEAS) or take it away again. */
export function toggleIdea(selected, phrase, max = MAX_IDEAS) {
  if (selected.includes(phrase)) return selected.filter((p) => p !== phrase);
  return [...selected, phrase].slice(-max);
}

/** What is sent as the request text: trimmed, single spaces, at most MAX_TEXT characters. */
export function cleanText(text) {
  return String(text ?? "").replace(/\s+/g, " ").trim().slice(0, MAX_TEXT);
}

/** Only digits are kept (the PIN pad has nothing else), at most 12. */
export function cleanPin(pin) {
  return String(pin ?? "").replace(/\D/g, "").slice(0, 12);
}

/** GET /api/health as { awake, pinRequired }. */
export function readHealth(status, body) {
  const awake = status === 200 && Boolean(body) && body.ok === true;
  return { awake, pinRequired: !(body && body.pinRequired === false) };
}

/**
 * POST /api/imagine as { ok: true, image, title } or { ok: false, reason, message }.
 * status 0 means the request never got an answer.
 */
export function readResult(status, body) {
  const b = body && typeof body === "object" ? body : {};
  if (status === 200 && b.ok === true && typeof b.image === "string" && b.image.startsWith("data:image/")) {
    const title = typeof b.title === "string" && b.title.trim() ? b.title.trim().slice(0, 80) : "your picture";
    return { ok: true, image: b.image, title };
  }
  let reason = REASONS.includes(b.reason) ? b.reason : null;
  if (!reason) {
    if (status === 0) reason = "network";
    else if (status === 401) reason = "pin";
    else if (status === 429) reason = "busy";
    else reason = "error";
  }
  const message = typeof b.message === "string" && b.message.trim() ? b.message.trim().slice(0, 200) : FALLBACK[reason];
  return { ok: false, reason, message };
}

export async function checkHealth({ fetchFn = globalThis.fetch, timeoutMs = 8000 } = {}) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetchFn("/api/health", { signal: ctrl.signal, cache: "no-store" });
    let body = null;
    try {
      body = await res.json();
    } catch {
      // Not JSON (e.g. a plain static server's 404 page): asleep.
    }
    return readHealth(res.status, body);
  } catch {
    return readHealth(0, null);
  } finally {
    clearTimeout(timer);
  }
}

export async function requestPicture(text, pin, { fetchFn = globalThis.fetch, timeoutMs = 180000 } = {}) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  const headers = { "Content-Type": "application/json" };
  if (pin) headers["X-Sketcher-PIN"] = pin;
  try {
    const res = await fetchFn("/api/imagine", {
      method: "POST",
      headers,
      body: JSON.stringify({ text: cleanText(text) }),
      signal: ctrl.signal,
    });
    let body = null;
    try {
      body = await res.json();
    } catch {
      // No JSON: readResult falls back by status.
    }
    return readResult(res.status, body);
  } catch {
    return readResult(0, null);
  } finally {
    clearTimeout(timer);
  }
}

// ---------- page ----------

function readStore(key) {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStore(key, value) {
  try {
    if (value) localStorage.setItem(key, value);
    else localStorage.removeItem(key);
  } catch {
    // Storage blocked: the PIN is asked again next time.
  }
}

/** Read words aloud for children who can't read yet (where the browser can). */
function say(text) {
  const synth = window.speechSynthesis;
  if (!synth || typeof SpeechSynthesisUtterance === "undefined" || !text) return;
  try {
    synth.cancel();
    const u = new SpeechSynthesisUtterance(text);
    u.lang = "en-US";
    u.rate = 0.95;
    synth.speak(u);
  } catch {
    // Speaking is a nice extra only.
  }
}

/**
 * Wire the "Make a picture" panel.
 * hooks.onPicture({ blob, title }): turn the drawing into the projector picture and save it.
 * hooks.onShow(): connect if needed and send it; resolves to { ok, message? }.
 */
export function initImagine(hooks) {
  const $ = (id) => document.getElementById(id);
  const el = {
    asleep: $("im-asleep"),
    wake: $("im-wake"),
    ask: $("im-ask"),
    oops: $("im-oops"),
    oopsEmoji: $("im-oops-emoji"),
    oopsText: $("im-oops-text"),
    mic: $("im-mic"),
    micLabel: $("im-mic-label"),
    dictateHint: $("im-dictate-hint"),
    ideas: $("im-ideas"),
    text: $("im-text"),
    make: $("im-make"),
    wait: $("im-wait"),
    result: $("im-result"),
    title: $("im-title"),
    img: $("im-img"),
    show: $("im-show"),
    again: $("im-again"),
    showStatus: $("im-show-status"),
    pinDialog: $("pin-dialog"),
    pinForm: $("pin-form"),
    pinNote: $("pin-note"),
    pinWrong: $("pin-wrong"),
    pinDots: $("pin-dots"),
    pinPad: $("pin-pad"),
    pinOk: $("pin-ok"),
    saveNote: $("im-save-note"),
    pinChange: $("pin-change"),
  };

  // pin: the PIN typed this visit (localStorage may be blocked, so it is kept here too).
  const st = { health: null, view: "ask", selected: [], working: false, showing: false, listening: null, pin: "", pinEntry: "", pinResolve: null };
  const currentPin = () => st.pin || readStore(PIN_KEY) || "";

  function setView(view) {
    st.view = view;
    const awake = !st.health || st.health.awake;
    el.asleep.hidden = awake;
    el.ask.hidden = !awake || view !== "ask";
    el.wait.hidden = !awake || view !== "wait";
    el.result.hidden = !awake || view !== "result";
    // Nothing can be asked for until the health check says the picture maker is awake.
    el.make.disabled = st.working || !st.health?.awake;
  }

  function oops(reason, message) {
    if (!message) {
      el.oops.hidden = true;
      return;
    }
    el.oopsEmoji.textContent = EMOJI[reason] || "🙈";
    el.oopsText.textContent = message;
    el.oops.hidden = false;
    say(message);
  }

  // ----- ideas -----
  function buildIdeas() {
    el.ideas.replaceChildren(
      ...IDEAS.map((idea) => {
        const b = document.createElement("button");
        b.type = "button";
        b.className = "im-idea";
        b.dataset.phrase = idea.phrase;
        b.setAttribute("aria-pressed", "false");
        b.setAttribute("aria-label", idea.phrase);
        const e = document.createElement("span");
        e.className = "im-idea-emoji";
        e.setAttribute("aria-hidden", "true");
        e.textContent = idea.emoji;
        const w = document.createElement("span");
        w.className = "im-idea-word";
        w.setAttribute("aria-hidden", "true");
        w.textContent = idea.word;
        b.append(e, w);
        return b;
      }),
    );
  }

  function renderIdeas() {
    for (const b of el.ideas.children) b.setAttribute("aria-pressed", String(st.selected.includes(b.dataset.phrase)));
  }

  el.ideas.addEventListener("click", (e) => {
    const b = e.target.closest(".im-idea");
    if (!b) return;
    stopListening();
    showDictateHint(false);
    st.selected = toggleIdea(st.selected, b.dataset.phrase);
    el.text.value = combineIdeas(st.selected);
    renderIdeas();
    oops(null, "");
  });

  el.text.addEventListener("input", () => {
    // Typing or keyboard dictation takes over from the idea buttons and the microphone.
    if (st.listening) stopListening();
    if (el.text.value.trim()) showDictateHint(false);
    st.selected = [];
    renderIdeas();
    oops(null, "");
  });

  // ----- speech -----
  const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
  // Without working recognition, 🎤 uses the keyboard's own dictation instead.
  st.keyboard = speechMode(window) === "keyboard";

  function showDictateHint(yes) {
    el.dictateHint.hidden = !yes;
  }

  /** Focus the idea box (opens the on-screen keyboard; must run inside the tap) and point at its 🎤. */
  function useKeyboardDictation() {
    st.keyboard = true;
    oops(null, "");
    el.text.focus();
    if (hasOnScreenKeyboard(navigator)) {
      showDictateHint(true);
      say("Tap the microphone on the keyboard and say your idea!");
    }
  }

  function renderMic() {
    el.mic.classList.toggle("is-listening", Boolean(st.listening));
    el.mic.setAttribute("aria-pressed", String(Boolean(st.listening)));
    el.micLabel.textContent = st.listening ? "👂 I'm listening…" : "🎤 Tell me!";
  }

  /** Cancel listening; whatever that session still reports is ignored. */
  function stopListening() {
    const rec = st.listening;
    if (!rec) return;
    st.listening = null;
    renderMic();
    try {
      rec.abort();
    } catch {
      // Already stopped.
    }
  }

  el.mic.addEventListener("click", () => {
    if (st.listening) {
      st.listening.stop();
      return;
    }
    if (st.keyboard) {
      useKeyboardDictation();
      return;
    }
    oops(null, "");
    let rec;
    try {
      rec = new Recognition();
    } catch {
      useKeyboardDictation();
      return;
    }
    rec.lang = "en-US";
    rec.interimResults = true;
    rec.continuous = false;
    rec.maxAlternatives = 1;
    let heard = false;
    rec.onresult = (e) => {
      if (st.listening !== rec) return;
      let t = "";
      for (const r of e.results) t += r[0].transcript;
      heard = Boolean(t.trim());
      el.text.value = t;
      st.selected = [];
      renderIdeas();
    };
    rec.onerror = (e) => {
      if (st.listening !== rec) return;
      if ((e.error === "not-allowed" || e.error === "service-not-allowed") && hasOnScreenKeyboard(navigator)) {
        // A tablet browser that won't listen: use the keyboard's dictation from now on.
        stopListening();
        useKeyboardDictation();
      } else if (e.error === "not-allowed" || e.error === "service-not-allowed") {
        oops("error", "I can't hear you. Ask a grown-up to let me use the microphone.");
      } else if (e.error === "no-speech") {
        oops("empty", "I didn't hear anything. Press the microphone and talk!");
      } else if (e.error !== "aborted") {
        oops("error", "I couldn't hear that. Try again, or tap a picture!");
      }
    };
    rec.onend = () => {
      if (st.listening !== rec) return;
      st.listening = null;
      renderMic();
      if (heard) el.text.value = cleanText(el.text.value);
    };
    st.listening = rec;
    renderMic();
    try {
      rec.start();
    } catch {
      // This browser has the name but can't listen (e.g. some iPad browsers).
      st.listening = null;
      renderMic();
      useKeyboardDictation();
    }
  });

  // ----- PIN -----
  function renderPin() {
    const n = st.pinEntry.length;
    el.pinDots.textContent = n ? "●".repeat(n) : "– – – –";
    el.pinDots.classList.toggle("is-empty", n === 0);
    el.pinOk.disabled = n === 0;
  }

  /** Ask a grown-up for the PIN. Resolves to the new PIN (also stored) or null. */
  function askPin({ wrong = false, change = false } = {}) {
    if (st.pinResolve) st.pinResolve(null);
    st.pinEntry = "";
    el.pinWrong.hidden = !wrong;
    el.pinNote.textContent = change
      ? "Type the new PIN for the picture maker."
      : "The picture maker needs the PIN. Grown-ups only!";
    renderPin();
    return new Promise((resolve) => {
      st.pinResolve = resolve;
      if (!el.pinDialog.open) el.pinDialog.showModal();
      // Start on the dots, not a digit, so Enter never adds a digit.
      el.pinDots.focus();
    });
  }

  el.pinPad.addEventListener("click", (e) => {
    const b = e.target.closest("button");
    if (!b) return;
    if (b.dataset.digit) st.pinEntry = cleanPin(st.pinEntry + b.dataset.digit);
    else if (b.dataset.key === "back") st.pinEntry = st.pinEntry.slice(0, -1);
    else if (b.dataset.key === "clear") st.pinEntry = "";
    renderPin();
  });

  el.pinDialog.addEventListener("keydown", (e) => {
    if (/^\d$/.test(e.key)) st.pinEntry = cleanPin(st.pinEntry + e.key);
    else if (e.key === "Backspace") st.pinEntry = st.pinEntry.slice(0, -1);
    else if (e.key === "Enter") {
      if (st.pinEntry) el.pinDialog.close("ok");
    } else return;
    e.preventDefault();
    renderPin();
  });

  el.pinDialog.addEventListener("close", () => {
    const resolve = st.pinResolve;
    st.pinResolve = null;
    const pin = el.pinDialog.returnValue === "ok" ? cleanPin(st.pinEntry) : "";
    el.pinDialog.returnValue = "";
    st.pinEntry = "";
    if (pin) {
      st.pin = pin;
      writeStore(PIN_KEY, pin);
    }
    if (resolve) resolve(pin || null);
  });

  el.pinChange?.addEventListener("click", () => askPin({ change: true }));

  // ----- make -----
  async function make() {
    if (st.working || !st.health?.awake) return;
    const text = cleanText(el.text.value);
    if (!text) {
      oops("empty", "Tell me what to draw! Press the microphone or tap a picture.");
      return;
    }
    oops(null, "");
    stopListening();
    showDictateHint(false);
    let pin = currentPin();
    if (st.health.pinRequired && !pin) {
      pin = await askPin();
      if (!pin) return;
    }
    st.working = true;
    setView("wait");
    let res = await requestPicture(text, pin);
    let saveProblem = null;
    if (res.ok) {
      try {
        const blob = await (await fetch(res.image)).blob();
        ({ saveProblem = null } = (await hooks.onPicture({ blob, title: res.title })) || {});
      } catch {
        res = { ok: false, reason: "error", message: FALLBACK.error };
      }
    }
    st.working = false;
    if (res.ok) {
      el.img.src = res.image;
      el.img.alt = res.title;
      el.title.textContent = res.title;
      el.showStatus.textContent = "";
      el.saveNote.textContent = saveProblem || "";
      el.saveNote.hidden = !saveProblem;
      el.show.disabled = false;
      setView("result");
      say(`Ta-da! ${res.title}!`);
      return;
    }
    setView("ask");
    if (res.reason === "pin") {
      st.pin = "";
      writeStore(PIN_KEY, null);
      if (await askPin({ wrong: true })) make();
      else oops("pin", res.message);
      return;
    }
    oops(res.reason, res.message);
  }

  el.make.addEventListener("click", make);
  el.text.addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      make();
    }
  });

  el.show.addEventListener("click", async () => {
    // While it is sending, the drawing can't be swapped for a new one.
    st.showing = true;
    el.show.disabled = true;
    el.again.disabled = true;
    el.showStatus.textContent = "Sending it to the projector… 📽️";
    let res;
    try {
      // No await before this call: Connect needs the tap to open the chooser.
      res = await hooks.onShow();
    } catch {
      res = { ok: false };
    }
    st.showing = false;
    el.show.disabled = false;
    el.again.disabled = false;
    el.showStatus.textContent = res && res.ok
      ? "Look! It's on the projector! 🎉"
      : (res && res.message) || "The projector didn't get it. Ask a grown-up to press Connect.";
    if (res && res.ok) say("Look! It's on the projector!");
  });

  el.again.addEventListener("click", () => {
    if (st.showing) return;
    showDictateHint(false);
    el.text.value = "";
    st.selected = [];
    renderIdeas();
    oops(null, "");
    setView("ask");
  });

  // ----- health -----
  async function wake() {
    el.wake.disabled = true;
    st.health = await checkHealth();
    el.wake.disabled = false;
    setView(st.working ? "wait" : st.view === "wait" ? "ask" : st.view);
  }
  el.wake.addEventListener("click", wake);

  // Leaving the tab or the page stops the microphone.
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) stopListening();
  });

  buildIdeas();
  renderMic();
  setView("ask");
  wake();
  return { leave: stopListening };
}
