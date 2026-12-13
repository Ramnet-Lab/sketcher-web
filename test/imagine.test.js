import { test } from "node:test";
import assert from "node:assert/strict";
import {
  FALLBACK,
  IDEAS,
  MAX_TEXT,
  checkHealth,
  cleanPin,
  cleanText,
  combineIdeas,
  hasOnScreenKeyboard,
  speechMode,
  readHealth,
  readResult,
  requestPicture,
  toggleIdea,
} from "../src/imagine.js";

test("combineIdeas joins idea phrases like a sentence", () => {
  assert.equal(combineIdeas([]), "");
  assert.equal(combineIdeas(["a dog"]), "a dog");
  assert.equal(combineIdeas(["a dog", "a rocket"]), "a dog and a rocket");
  assert.equal(combineIdeas(["a dog", "a cat", "a rocket"]), "a dog, a cat and a rocket");
});

test("toggleIdea adds, removes and keeps only the newest few", () => {
  assert.deepEqual(toggleIdea([], "a dog"), ["a dog"]);
  assert.deepEqual(toggleIdea(["a dog", "a cat"], "a dog"), ["a cat"]);
  assert.deepEqual(toggleIdea(["a", "b", "c"], "d"), ["b", "c", "d"]);
});

test("every idea has an emoji, a word and a phrase with the right article", () => {
  assert.ok(IDEAS.length >= 10);
  for (const i of IDEAS) {
    assert.ok(i.emoji && i.word);
    assert.equal(i.phrase, `a ${i.word}`); // none of them needs "an"
  }
  assert.equal(new Set(IDEAS.map((i) => i.phrase)).size, IDEAS.length);
});

test("cleanText trims, squeezes spaces and caps the length", () => {
  assert.equal(cleanText("  a   big\n dog  "), "a big dog");
  assert.equal(cleanText(null), "");
  assert.equal(cleanText("x".repeat(400)).length, MAX_TEXT);
});

test("cleanPin keeps digits only", () => {
  assert.equal(cleanPin(" 12-34a "), "1234");
  assert.equal(cleanPin(undefined), "");
  assert.equal(cleanPin("1".repeat(20)).length, 12);
});

test("readHealth: awake only on 200 with ok, PIN required unless said otherwise", () => {
  assert.deepEqual(readHealth(200, { ok: true, model: "m", pinRequired: true }), { awake: true, pinRequired: true });
  assert.deepEqual(readHealth(200, { ok: true, pinRequired: false }), { awake: true, pinRequired: false });
  assert.deepEqual(readHealth(200, { ok: true }), { awake: true, pinRequired: true });
  assert.equal(readHealth(404, null).awake, false);
  assert.equal(readHealth(0, null).awake, false);
  assert.equal(readHealth(200, { ok: false }).awake, false);
});

test("readResult: success gives the image and a title", () => {
  const image = "data:image/png;base64,AAAA";
  assert.deepEqual(readResult(200, { ok: true, image, title: " a happy dinosaur ", ms: 4200 }), {
    ok: true,
    image,
    title: "a happy dinosaur",
  });
  assert.equal(readResult(200, { ok: true, image }).title, "your picture");
  // A 200 without a usable picture is an error, not a broken image.
  assert.equal(readResult(200, { ok: true, image: "http://x/y.png" }).reason, "error");
});

test("readResult: the server's message is shown as-is, with fallbacks by status", () => {
  assert.deepEqual(readResult(422, { ok: false, reason: "unsafe", message: "Let's draw a puppy!" }), {
    ok: false,
    reason: "unsafe",
    message: "Let's draw a puppy!",
  });
  assert.deepEqual(readResult(401, null), { ok: false, reason: "pin", message: FALLBACK.pin });
  assert.deepEqual(readResult(429, {}), { ok: false, reason: "busy", message: FALLBACK.busy });
  assert.deepEqual(readResult(502, "<html>"), { ok: false, reason: "error", message: FALLBACK.error });
  assert.deepEqual(readResult(0, null), { ok: false, reason: "network", message: FALLBACK.network });
  assert.equal(readResult(422, { reason: "empty", message: "  " }).message, FALLBACK.empty);
  assert.equal(readResult(500, { reason: "weird" }).reason, "error");
});

const reply = (status, body) => async () => ({ status, json: async () => (body === undefined ? Promise.reject(new Error("no json")) : body) });

test("requestPicture posts the cleaned text with the PIN header", async () => {
  let seen;
  const fetchFn = async (url, init) => {
    seen = { url, init };
    return { status: 200, json: async () => ({ ok: true, image: "data:image/png;base64,AA", title: "a dog" }) };
  };
  const res = await requestPicture("  a   dog ", "1234", { fetchFn });
  assert.equal(res.ok, true);
  assert.equal(seen.url, "/api/imagine");
  assert.equal(seen.init.method, "POST");
  assert.equal(seen.init.headers["X-Sketcher-PIN"], "1234");
  assert.equal(seen.init.headers["Content-Type"], "application/json");
  assert.deepEqual(JSON.parse(seen.init.body), { text: "a dog" });
});

test("requestPicture without a PIN sends no PIN header; failures become friendly results", async () => {
  let headers;
  await requestPicture("a cat", null, {
    fetchFn: async (_u, init) => {
      headers = init.headers;
      return { status: 401, json: async () => ({ ok: false, reason: "pin", message: "PIN please" }) };
    },
  });
  assert.equal("X-Sketcher-PIN" in headers, false);
  assert.equal((await requestPicture("a", "1", { fetchFn: reply(502) })).reason, "error");
  const offline = await requestPicture("a", "1", { fetchFn: async () => { throw new TypeError("Failed to fetch"); } });
  assert.deepEqual(offline, { ok: false, reason: "network", message: FALLBACK.network });
});

test("checkHealth: awake, asleep on a 404 page, asleep when unreachable", async () => {
  assert.deepEqual(await checkHealth({ fetchFn: reply(200, { ok: true, pinRequired: true }) }), { awake: true, pinRequired: true });
  assert.equal((await checkHealth({ fetchFn: reply(404) })).awake, false);
  assert.equal((await checkHealth({ fetchFn: async () => { throw new TypeError("x"); } })).awake, false);
});

test("speechMode: recognition where the browser has it, else the keyboard's dictation", () => {
  assert.equal(speechMode({ SpeechRecognition: class {} }), "recognition");
  assert.equal(speechMode({ webkitSpeechRecognition: class {} }), "recognition");
  assert.equal(speechMode({}), "keyboard");
  assert.equal(speechMode(undefined), "keyboard");
});

test("hasOnScreenKeyboard: touch screens only", () => {
  assert.equal(hasOnScreenKeyboard({ maxTouchPoints: 5 }), true);
  assert.equal(hasOnScreenKeyboard({ maxTouchPoints: 0 }), false);
  assert.equal(hasOnScreenKeyboard({}), false);
  assert.equal(hasOnScreenKeyboard(null), false);
});
