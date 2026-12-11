#!/usr/bin/env python3
"""Measure WER, enrollment similarity and voice drift from local WAV files."""

import argparse
import json
import re
from pathlib import Path

import jiwer
import soundfile as sf
import torch
import whisper
from redimnet2.redimnet2 import ReDimNet2Wrap
from torchaudio.functional import resample


def normalized(text):
    return " ".join(re.findall(r"[a-z0-9']+", text.lower()))


def read(path):
    samples, rate = sf.read(path, dtype="float32", always_2d=True)
    return resample(torch.from_numpy(samples.mean(axis=1)).unsqueeze(0), rate, 16000)


def speaker_model(path):
    checkpoint = torch.load(path, map_location="cpu", weights_only=True)
    model = ReDimNet2Wrap(**checkpoint["model_config"])
    model.load_state_dict(checkpoint["state_dict"])
    return model.eval()


def speaker_scores(encoder, prompt, signal):
    def embedding(wave):
        return torch.nn.functional.normalize(encoder(wave), dim=-1)

    ref = embedding(prompt)
    segments = signal.split(12 * 16000, dim=-1)
    vectors = [embedding(segment) for segment in segments if segment.shape[-1] >= 3 * 16000]
    return {
        "prompt_cosine_by_12s_window": [round((ref * vector).sum().item(), 4) for vector in vectors],
        "first_window_cosine": [round((vectors[0] * vector).sum().item(), 4) for vector in vectors],
    }


@torch.no_grad()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("asr_checkpoint", type=Path)
    parser.add_argument("speaker_checkpoint", type=Path)
    parser.add_argument("--sample", action="append", nargs=3, metavar=("WAV", "TRANSCRIPT_TXT", "PROMPT"), required=True)
    args = parser.parse_args()
    torch.set_num_threads(2)
    recognizer = whisper.load_model(str(args.asr_checkpoint), device="cpu")
    encoder = speaker_model(args.speaker_checkpoint)
    for wav, text, prompt in args.sample:
        signal = read(wav)
        transcript = recognizer.transcribe(signal.squeeze(0).numpy(), language="en", fp16=False,
                                           temperature=0, condition_on_previous_text=False)["text"].strip()
        report = {"wav": str(wav), "transcript": transcript,
                  "wer": jiwer.wer(normalized(Path(text).read_text()), normalized(transcript))}
        report.update(speaker_scores(encoder, read(prompt), signal))
        print(json.dumps(report), flush=True)


if __name__ == "__main__":
    main()
