#!/usr/bin/env python3
"""Build a sideloadable PhoneTTS bundle from locally downloaded release files."""

import argparse
import hashlib
import json
import logging
import os
import re
import shutil
import struct
from pathlib import Path

import torch
from moshi.models import loaders
from redimnet2.redimnet2 import ReDimNet2Wrap
from voxtream.config import SpeechGeneratorConfig
from voxtream.resources import resource_path
from voxtream.utils.generator.prompt import encode_prompt_audio

from export_graphs import export_mimi, export_voxtream


RELEASE = "80b7ba4b2f63a97942408ba07ededdefe1b30f6b"
MODEL_FILES = {
    "config.json": "4e7f879c067ed500440f3212bccf9246603821f899eb381a87182e5b90c2ebe8",
    "phoneme_vocab.json": "d43e2519bf51d76633ed1761e21bf6948a59abd568b44996590deee921c94eb5",
    "voxtream_gguf.json": "733dfeea235ab859100dac25f9e359e7fab09642992a85a1b2c253ac515a31c3",
    "temp_former-q8_0.gguf": "e6c513502a32be1fddf4b7b969131c4539fbaa0b0dfdece32dcda51e30dca70c",
    "dep_former-q8_0.gguf": "735f1b2c350a79b52e5c5a489c49ea2fd9365a9129bb903a053bc2db3b47239d",
    "mog_head-q8_0.gguf": "45703d6b0a57e36d201ff645acca59730b37f51caa2f54147218d7817f9d7b7c",
    "mimi_decoder_transformer-q8_0.gguf": "06ba761dd3fae19c3e5e0c294348bc42dc5d17f140bcdd9940584c28352b5875",
    "model_cpu.safetensors": "0d2aafec578022c351af8d2fa8ab9f11fa5046ee1b9639de3f77d99f0be1d3d7",
}
MIMI_HASH = "09b782f0629851a271227fb9d36db65c041790365f11bbe5d3d59369cf863f50"
SPEAKER_HASH = "b64989536ef8822447d72517ad9019b870a951e85a3f176f0ed42d2a4c3d811d"


def verify(path, expected):
    with path.open("rb") as f:
        digest = hashlib.file_digest(f, "sha256").hexdigest()
    if digest != expected:
        raise ValueError(f"SHA-256 mismatch for {path.name}: {digest}")


def write_cache(out, cache):
    codes, speaker = cache
    with out.open("wb") as f:
        f.write(struct.pack("<4sI", b"VX3P", codes.shape[-1]))
        f.write(codes.cpu().numpy().astype("<u2").tobytes())
        f.write(speaker.cpu().numpy().astype("<f4").tobytes())


def encode_voices(out, voices, config, mimi, speaker):
    codec = loaders.get_mimi(filename=mimi, device="cpu", num_codebooks=config.num_codebooks).eval()
    checkpoint = torch.load(speaker, map_location="cpu", weights_only=True)
    encoder = ReDimNet2Wrap(**checkpoint["model_config"])
    encoder.load_state_dict(checkpoint["state_dict"])
    encoder.eval()
    entries = []
    for voice, label, audio in voices:
        print(f"Encoding {voice}", flush=True)
        cache = encode_prompt_audio(
            Path(audio), config, logging.getLogger(__name__), "cpu", torch.float32, codec, encoder,
            sidon_se=None, vad=None, enhance_prompt=False, apply_vad=False, normalize_loudness=True,
        )
        write_cache(out / f"{voice}.vxprompt", cache)
        entries.append({"id": voice, "name": label, "language": "en"})
    return entries


def install_asset(source, destination):
    # All verified sources are immutable inputs. Linking saves a second local copy while preparing.
    try:
        os.link(source, destination)
    except OSError:
        shutil.copy2(source, destination)


@torch.no_grad()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("mimi", type=Path)
    parser.add_argument("speaker", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--voice", nargs=3, metavar=("ID", "LABEL", "AUDIO"), action="append", required=True)
    args = parser.parse_args()
    ids = [voice for voice, _, _ in args.voice]
    if any(not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", voice) for voice in ids) or len(set(ids)) != len(ids):
        parser.error("voice IDs must be unique lowercase names using letters, numbers, underscores and hyphens")
    for name, digest in MODEL_FILES.items():
        verify(args.model / name, digest)
    verify(args.mimi, MIMI_HASH)
    verify(args.speaker, SPEAKER_HASH)
    args.out.mkdir(parents=True, exist_ok=False)
    torch.set_num_threads(2)
    generator = resource_path("configs/generator.json")
    rates = resource_path("configs/speaking_rate.json")
    settings = json.loads(generator.read_text())
    settings["model_repo"] = str(args.model)
    config = SpeechGeneratorConfig(**settings)
    export_voxtream(config, args.model, args.out)
    export_mimi(config, args.mimi, args.out)
    entries = encode_voices(args.out, args.voice, config, args.mimi, args.speaker)
    for name in MODEL_FILES:
        if name != "model_cpu.safetensors":
            install_asset(args.model / name, args.out / name)
    shutil.copy2(generator, args.out / "generator.json")
    shutil.copy2(rates, args.out / "speaking_rate.json")
    codec = args.out / "codec_state.json"
    manifest = {"version": 1, "release": RELEASE, "rate": 4.0, "codec": json.loads(codec.read_text()), "voices": entries}
    (args.out / "voxtream3-mobile.json").write_text(json.dumps(manifest, indent=2) + "\n")
    codec.unlink()


if __name__ == "__main__":
    main()
