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
  HEARD_NOTHING,
  audioType,
  listenMode,
  pickRecorderType,
  readListen,
  requestTranscript,
  rms,
  silenceTracker,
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
  assert.deepEqual(readHealth(200, { ok: true, model: "m", pinRequired: true }), { awake: true, pinRequired: true, setUp: true });
  assert.deepEqual(readHealth(200, { ok: true, pinRequired: false }), { awake: true, pinRequired: false, setUp: true });
  assert.deepEqual(readHealth(200, { ok: true }), { awake: true, pinRequired: true, setUp: true });
  assert.deepEqual(readHealth(200, { ok: true, model: null, pinRequired: true, pictures: false }), {
    awake: false,
    pinRequired: true,
    setUp: false,
  });
  assert.equal(readHealth(404, null).setUp, true);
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
  assert.deepEqual(await checkHealth({ fetchFn: reply(200, { ok: true, pinRequired: true }) }), { awake: true, pinRequired: true, setUp: true });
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

test("listenMode: recorder first (needs an awake server), then recognition, then keyboard", () => {
  const rec = { navigator: { mediaDevices: { getUserMedia() {} } }, MediaRecorder: class {}, SpeechRecognition: class {} };
  assert.equal(listenMode(rec, { awake: true }), "recorder");
  assert.equal(listenMode(rec, { awake: false }), "recognition");
  assert.equal(listenMode(rec, { awake: true, recorderBroken: true }), "recognition");
  assert.equal(listenMode(rec, { awake: true, recorderBroken: true, recognitionBroken: true }), "keyboard");
  assert.equal(listenMode({ navigator: {}, MediaRecorder: class {} }, { awake: true }), "keyboard");
  assert.equal(listenMode({ navigator: { mediaDevices: { getUserMedia() {} } } }, { awake: true }), "keyboard");
});

test("pickRecorderType prefers webm, then mp4 (iPad); empty when it can't tell", () => {
  assert.equal(pickRecorderType({ isTypeSupported: () => true }), "audio/webm;codecs=opus");
  assert.equal(pickRecorderType({ isTypeSupported: (t) => t === "audio/mp4" }), "audio/mp4");
  assert.equal(pickRecorderType({ isTypeSupported: () => false }), "");
  assert.equal(pickRecorderType(class {}), "");
  assert.equal(pickRecorderType(undefined), "");
});

test("audioType drops parameters", () => {
  assert.equal(audioType("audio/webm;codecs=opus"), "audio/webm");
  assert.equal(audioType("audio/mp4"), "audio/mp4");
  assert.equal(audioType(""), "audio/webm");
});

test("rms and silenceTracker: stop after something was heard and then 1.5 s of quiet", () => {
  assert.equal(rms([]), 0);
  assert.ok(Math.abs(rms([0.5, -0.5]) - 0.5) < 1e-9);
  const t = silenceTracker({ threshold: 0.02, quietMs: 1500 });
  assert.equal(t.update(0, 0), false); // nothing heard yet: keep waiting
  assert.equal(t.update(0, 5000), false);
  assert.equal(t.update(0.2, 5100), false);
  assert.equal(t.update(0.001, 5200), false);
  assert.equal(t.update(0.001, 6600), false);
  assert.equal(t.update(0.3, 6650), false); // talking again resets
  assert.equal(t.update(0, 6700), false);
  assert.equal(t.update(0, 8200), true);
});

test("readListen: text, empty, and errors like /api/imagine", () => {
  assert.deepEqual(readListen(200, { ok: true, text: "  a  dinosaur ", ms: 900 }), { ok: true, text: "a dinosaur" });
  assert.deepEqual(readListen(200, { ok: true, text: " " }), { ok: false, reason: "empty", message: HEARD_NOTHING });
  assert.deepEqual(readListen(422, { ok: false, reason: "empty", message: "Nothing!" }), { ok: false, reason: "empty", message: "Nothing!" });
  assert.equal(readListen(422, { reason: "empty" }).message, HEARD_NOTHING);
  assert.equal(readListen(401, null).reason, "pin");
  assert.equal(readListen(429, null).reason, "busy");
  assert.equal(readListen(503, null).reason, "error");
  assert.equal(readListen(200, { ok: false }).reason, "error");
  assert.equal(readListen(0, null).reason, "network");
});

test("requestTranscript posts the raw recording with its type and the PIN", async () => {
  let seen;
  const blob = new Blob([new Uint8Array([1, 2, 3])], { type: "audio/mp4" });
  const res = await requestTranscript(blob, "1234", {
    fetchFn: async (url, init) => {
      seen = { url, init };
      return { status: 200, json: async () => ({ ok: true, text: "a cat" }) };
    },
  });
  assert.deepEqual(res, { ok: true, text: "a cat" });
  assert.equal(seen.url, "/api/listen");
  assert.equal(seen.init.method, "POST");
  assert.equal(seen.init.body, blob);
  assert.equal(seen.init.headers["Content-Type"], "audio/mp4");
  assert.equal(seen.init.headers["X-Sketcher-PIN"], "1234");
  const offline = await requestTranscript(blob, "", { fetchFn: async () => { throw new TypeError("x"); } });
  assert.equal(offline.reason, "network");
});

test("requestTranscript sends a parameterised recording type as its plain MIME type", async () => {
  let headers;
  const blob = new Blob([new Uint8Array([1])], { type: "audio/webm;codecs=opus" });
  await requestTranscript(blob, "1", {
    fetchFn: async (_u, init) => {
      headers = init.headers;
      return { status: 200, json: async () => ({ ok: true, text: "x" }) };
    },
  });
  assert.equal(headers["Content-Type"], "audio/webm");
});
