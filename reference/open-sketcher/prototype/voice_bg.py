"""Bulgarian voice capture (macOS native AVFoundation) and speech-to-text.

macOS's built-in SFSpeechRecognizer does not support Bulgarian (bg-BG), so this
module records 16 kHz mono WAV audio using Apple's native AVAudioRecorder (via a
small compiled Swift helper) and transcribes Bulgarian using either:
- Gemini native audio (`gemini-2.5-flash`, when GEMINI_API_KEY is set), or
- Local offline Whisper (`mlx_whisper` or `faster_whisper` with language='bg').

Audio clips are temporary and deleted immediately after transcription unless
`--keep-audio` is specified. Never commit personal audio to Git.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from env_loader import get_gemini_api_key

SWIFT_RECORDER_SOURCE = r"""
import AVFoundation
import Foundation

let args = CommandLine.arguments
guard args.count >= 2 else {
    fputs("Usage: mac_record_wav <output.wav> [seconds]\n", stderr)
    exit(2)
}

let outputPath = args[1]
let fixedSeconds: Double? = args.count >= 3 ? Double(args[2]) : nil

// Request microphone permission if needed
let sem = DispatchSemaphore(value: 0)
var micGranted = false
switch AVCaptureDevice.authorizationStatus(for: .audio) {
case .authorized:
    micGranted = true
case .notDetermined:
    AVCaptureDevice.requestAccess(for: .audio) { ok in
        micGranted = ok
        sem.signal()
    }
    sem.wait()
default:
    micGranted = false
}

guard micGranted else {
    fputs("Microphone permission denied. Grant Microphone access in System Settings -> Privacy & Security -> Microphone.\n", stderr)
    exit(3)
}

let url = URL(fileURLWithPath: outputPath)
let settings: [String: Any] = [
    AVFormatIDKey: Int(kAudioFormatLinearPCM),
    AVSampleRateKey: 16000.0,
    AVNumberOfChannelsKey: 1,
    AVLinearPCMBitDepthKey: 16,
    AVLinearPCMIsBigEndianKey: false,
    AVLinearPCMIsFloatKey: false,
]

do {
    let recorder = try AVAudioRecorder(url: url, settings: settings)
    recorder.prepareToRecord()
    guard recorder.record() else {
        fputs("Failed to start AVAudioRecorder.\n", stderr)
        exit(4)
    }
    if let secs = fixedSeconds, secs > 0 {
        fputs("Recording for \(secs)s...\n", stderr)
        Thread.sleep(forTimeInterval: secs)
    } else {
        fputs("Recording... Press ENTER to stop.\n", stderr)
        _ = readLine()
    }
    recorder.stop()
    fputs("Saved WAV to \(outputPath)\n", stderr)
} catch {
    fputs("AVAudioRecorder error: \(error)\n", stderr)
    exit(5)
}
"""


def _ensure_mac_recorder_binary() -> Path:
    if sys.platform != "darwin":
        raise RuntimeError("Native macOS recorder requires macOS (darwin).")
    cache_dir = Path(tempfile.gettempdir()) / "smart-sketcher-kids-bin"
    cache_dir.mkdir(parents=True, exist_ok=True)
    binary = cache_dir / "mac_record_wav"
    src_file = cache_dir / "mac_record_wav.swift"
    if binary.exists() and src_file.exists() and src_file.read_text(encoding="utf-8") == SWIFT_RECORDER_SOURCE:
        return binary
    swiftc = shutil.which("swiftc")
    if not swiftc:
        raise RuntimeError("swiftc not found; install Xcode Command Line Tools to record audio on macOS.")
    src_file.write_text(SWIFT_RECORDER_SOURCE, encoding="utf-8")
    subprocess.run(
        [swiftc, "-O", str(src_file), "-o", str(binary)],
        check=True,
    )
    return binary


def record_wav_macos(output_wav: Path, seconds: float | None = None) -> Path:
    binary = _ensure_mac_recorder_binary()
    output_wav.parent.mkdir(parents=True, exist_ok=True)
    cmd = [str(binary), str(output_wav)]
    if seconds is not None:
        cmd.append(str(seconds))
    subprocess.run(cmd, check=True)
    if not output_wav.exists() or output_wav.stat().st_size < 100:
        raise RuntimeError("Audio recording was empty.")
    return output_wav


def transcribe_with_gemini(
    audio_path: Path,
    model: str = "gemini-2.5-flash",
    api_key: str | None = None,
) -> dict[str, str]:
    key = get_gemini_api_key(api_key)
    if not key:
        raise RuntimeError("Set GEMINI_API_KEY to use Gemini Bulgarian audio transcription.")
    from google import genai
    from google.genai import types

    suffix = audio_path.suffix.lower()
    mime_map = {
        ".wav": "audio/wav",
        ".mp3": "audio/mp3",
        ".m4a": "audio/mp4",
        ".ogg": "audio/ogg",
        ".flac": "audio/flac",
    }
    mime_type = mime_map.get(suffix, "audio/wav")
    audio_bytes = audio_path.read_bytes()

    prompt = (
        "Listen to this short Bulgarian voice clip (possibly spoken by a parent or a 5-year-old child) "
        "asking what to draw.\n"
        "1. Transcribe the exact Bulgarian words heard (`transcript`).\n"
        "2. Extract a clean, short, child-safe Bulgarian drawing subject (`idea`), removing filler like "
        "'искам да нарисувам' or 'нарисувай ми' (e.g., 'котка с шапка', 'ракета в космоса').\n"
        'Return ONLY valid JSON: {"transcript": "...", "idea": "..."}'
    )

    client = genai.Client(api_key=key, http_options={"timeout": 45_000})
    response = client.models.generate_content(
        model=model,
        contents=[
            prompt,
            types.Part.from_bytes(data=audio_bytes, mime_type=mime_type),
        ],
        config=types.GenerateContentConfig(
            response_mime_type="application/json",
            temperature=0.0,
        ),
    )
    data = json.loads((response.text or "").strip())
    return {
        "backend": f"gemini:{model}",
        "transcript": str(data.get("transcript") or "").strip(),
        "idea": str(data.get("idea") or data.get("transcript") or "").strip(),
    }


def transcribe_with_local_whisper(audio_path: Path, whisper_model: str = "small") -> dict[str, str]:
    """Offline Bulgarian transcription via mlx-whisper or faster-whisper (if installed)."""
    try:
        import mlx_whisper  # type: ignore

        repo_map = {
            "tiny": "mlx-community/whisper-tiny-mlx",
            "base": "mlx-community/whisper-base-mlx",
            "small": "mlx-community/whisper-small-mlx",
            "medium": "mlx-community/whisper-medium-mlx",
        }
        result = mlx_whisper.transcribe(
            str(audio_path),
            path_or_hf_repo=repo_map.get(whisper_model, whisper_model),
            language="bg",
        )
        text = str(result.get("text") or "").strip()
        return {"backend": f"mlx-whisper:{whisper_model}", "transcript": text, "idea": _strip_bg_filler(text)}
    except ImportError:
        pass

    try:
        from faster_whisper import WhisperModel  # type: ignore

        model = WhisperModel(whisper_model, device="cpu", compute_type="int8")
        segments, _info = model.transcribe(str(audio_path), language="bg")
        text = " ".join(seg.text.strip() for seg in segments).strip()
        return {"backend": f"faster-whisper:{whisper_model}", "transcript": text, "idea": _strip_bg_filler(text)}
    except ImportError as exc:
        raise RuntimeError(
            "No offline Whisper backend installed. Install either `mlx-whisper` (Apple Silicon) "
            "or `faster-whisper`, or use `--backend gemini` with GEMINI_API_KEY."
        ) from exc


def _strip_bg_filler(text: str) -> str:
    lowered = text.strip()
    prefixes = (
        "искам да нарисувам ",
        "искам да нарисуваме ",
        "нарисувай ми ",
        "нарисувай ",
        "може ли ",
        "хайде да нарисуваме ",
    )
    for pref in prefixes:
        if lowered.lower().startswith(pref):
            return lowered[len(pref) :].strip(" .!?")
    return lowered.strip(" .!?")


def capture_and_transcribe_bg(
    audio_file: Path | None = None,
    seconds: float | None = None,
    backend: str = "auto",
    gemini_model: str = "gemini-2.5-flash",
    whisper_model: str = "small",
    keep_audio: bool = False,
    api_key: str | None = None,
) -> dict[str, str]:
    created_temp = False
    if audio_file is None:
        fd, tmp_name = tempfile.mkstemp(prefix="sketcher-bg-", suffix=".wav")
        os.close(fd)
        audio_file = Path(tmp_name)
        created_temp = True
        record_wav_macos(audio_file, seconds=seconds)

    try:
        chosen = backend
        if chosen == "auto":
            chosen = "gemini" if get_gemini_api_key(api_key) else "local-whisper"
        if chosen == "gemini":
            return transcribe_with_gemini(audio_file, model=gemini_model, api_key=api_key)
        if chosen == "local-whisper":
            return transcribe_with_local_whisper(audio_file, whisper_model=whisper_model)
        raise ValueError(f"Unsupported backend: {backend}")
    finally:
        if created_temp and not keep_audio and audio_file.exists():
            audio_file.unlink(missing_ok=True)


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--audio", type=Path, default=None, help="Existing WAV/M4A/MP3 file instead of live mic recording")
    p.add_argument("--seconds", type=float, default=None, help="Record fixed duration instead of press-Enter push-to-talk")
    p.add_argument("--backend", choices=("auto", "gemini", "local-whisper"), default="auto")
    p.add_argument("--gemini-model", default="gemini-2.5-flash")
    p.add_argument("--whisper-model", default="small")
    p.add_argument("--keep-audio", action="store_true")
    p.add_argument("--record-only", type=Path, default=None, help="Only record a WAV clip and exit (test mic)")
    args = p.parse_args()

    if args.record_only is not None:
        record_wav_macos(args.record_only, seconds=args.seconds)
        return

    res = capture_and_transcribe_bg(
        audio_file=args.audio,
        seconds=args.seconds,
        backend=args.backend,
        gemini_model=args.gemini_model,
        whisper_model=args.whisper_model,
        keep_audio=args.keep_audio,
    )
    print(json.dumps(res, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
