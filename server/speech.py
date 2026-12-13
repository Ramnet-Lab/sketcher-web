import io
import os
import re
import threading

MODEL_DIR = os.environ.get("SKETCHER_MODELS", "/models")
MAX_SECONDS = 15
RATE = 16000  # faster-whisper decodes to 16 kHz mono.
BEAM_SIZE = 1  # Measured: beam 5 dropped repeated words, no faster.
THREADS = 16  # Measured on the 48-core Xeon: 1.0 s for a 2 s clip.


class Unreadable(ValueError):
    """The recording could not be decoded."""


_model = None
_lock = threading.Lock()


def model():
    """Load faster-whisper once, on the CPU so the GPU stays free."""
    global _model
    with _lock:
        if _model is None:
            from faster_whisper import WhisperModel

            _model = WhisperModel(
                "small",
                device="cpu",
                compute_type="int8",
                cpu_threads=THREADS,
                download_root=MODEL_DIR,
            )
        return _model


def transcribe(data: bytes) -> str:
    """Return the English transcript of a recording, cut to 15 s and 300 chars.
    Blocking: run it in a worker thread."""
    from faster_whisper import decode_audio

    try:
        audio = decode_audio(io.BytesIO(data), sampling_rate=RATE)
    except Exception as error:  # PyAV raises many types for bad input.
        raise Unreadable from error
    audio = audio[: MAX_SECONDS * RATE]
    segments, _ = model().transcribe(
        audio,
        language="en",
        beam_size=BEAM_SIZE,
        vad_filter=True,
        condition_on_previous_text=False,
        # No temperature fallback: repeated words set it off, taking 30 s
        # instead of 4 s for a 15 s clip.
        temperature=0.0,
    )
    text = " ".join(" ".join(segment.text for segment in segments).split())
    if len(text) > 300:
        text = text[:300].rsplit(" ", 1)[0]
    return text if re.search(r"\w", text) else ""
