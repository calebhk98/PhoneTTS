"""Generate a real-weight sample with MediaPipe Tasks Audio on a Linux CPU.

Use mediapipe==1.3.0 and a local, SHA-256-checked .litertlm file. Output is a
host reference for PhoneTTS's Android runtime, measured in a fresh process.
"""

import argparse
import hashlib
import resource
import time
import wave
from pathlib import Path

import numpy as np
from mediapipe.tasks.python.audio import text_to_speech
from mediapipe.tasks.python.core.base_options import BaseOptions

TEXT = "The morning train crossed the river as the sun rose over the city. A light rain began to fall."


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("voice")
    parser.add_argument("sha256", help="Full-file hash of the pinned upstream export")
    parser.add_argument("output", type=Path)
    parser.add_argument("--text", default=TEXT)
    parser.add_argument("--locale")
    args = parser.parse_args()

    with args.model.open("rb") as model_file:
        actual = hashlib.file_digest(model_file, "sha256").hexdigest()
    if actual != args.sha256.lower():
        parser.error(f"model SHA-256 mismatch: {actual}")

    options = text_to_speech.TextToSpeechOptions(
        base_options=BaseOptions(model_asset_path=str(args.model), delegate=BaseOptions.Delegate.CPU),
    )
    timer = time.perf_counter()
    with text_to_speech.TextToSpeech.create_from_options(options) as engine:
        init_seconds = time.perf_counter() - timer
        timer = time.perf_counter()
        chunks = list(engine.synthesize_stream(args.text, voice_id=args.voice, locale=args.locale))
        inference_seconds = time.perf_counter() - timer

    sample_rates = {chunk.sample_rate_hz for chunk in chunks if chunk.samples.size}
    if len(sample_rates) != 1 or min(sample_rates) <= 0:
        raise RuntimeError("Expected nonempty audio at one positive sample rate")
    sample_rate = sample_rates.pop()
    pcm = np.concatenate([chunk.samples for chunk in chunks])
    if not np.isfinite(pcm).all() or np.max(np.abs(pcm)) < 0.01:
        raise RuntimeError("Expected finite and audible PCM")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(args.output), "wb") as wav:
        wav.setparams((1, 2, sample_rate, 0, "NONE", ""))
        wav.writeframes((np.clip(pcm, -1, 1) * 32767).astype("<i2").tobytes())

    seconds = pcm.size / sample_rate
    print(f"init_s={init_seconds:.3f} inference_s={inference_seconds:.3f} audio_s={seconds:.3f}")
    print(f"rtf={inference_seconds / seconds:.3f} peak_rss_kib={resource.getrusage(resource.RUSAGE_SELF).ru_maxrss}")
    print(f"storage_bytes={args.model.stat().st_size} sample_rate={sample_rate}")


if __name__ == "__main__":
    main()
