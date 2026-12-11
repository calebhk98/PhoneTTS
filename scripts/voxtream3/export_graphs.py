#!/usr/bin/env python3
"""Export OFFLINE Android graphs for the operations outside the Q8_0 GGUFs."""

import argparse
import json
from pathlib import Path

import torch
from moshi.models import loaders
from safetensors import safe_open
from torch import nn
from voxtream.config import SpeechGeneratorConfig
from voxtream.resources import resource_path
from voxtream.utils.generator.setup import build_generator_model, load_generator_weights
from voxtream.utils.mog import q8_0_dequantize

from codec import CodecGraph, CodecStem


class Graph(nn.Module):
    def __init__(self, model, operation):
        super().__init__()
        self.model = model
        self.operation = operation

    def forward(self, *args):
        return self.operation(self.model, *args)


def phone(model, phones, languages):
    emb = model._embed_phone_tokens(phones, languages)
    pos = torch.arange(phones.shape[1], device=phones.device)
    delta = pos.unsqueeze(0) - pos.unsqueeze(1)
    mask = (delta <= model.config.max_look_ahead) & (delta > -model.config.phone_window_size)
    return model.phone_former(emb, input_pos=pos.unsqueeze(0), mask=mask.unsqueeze(0))


def prefill(model, codes, speaker, phones):
    audio = model._audio_input(model._embed_audio_tokens(codes), codes)
    return phones + audio, model.spk_emb_proj(speaker)


def embed(model, codes):
    shifts = model.config.audio_vocab_size * torch.arange(codes.shape[0])
    return model.audio_embeddings(codes + shifts)


def depth(model, hidden, level, gamma):
    mixed = hidden[0] * gamma[0] + hidden[1] * (1 - gamma[0])
    logits = mixed @ model.mog_ar_head[level[0]]
    code = logits[:model.config.mog_codebook_size].argmax().reshape(1)
    return code, model.mog_codebooks[level[0], code], model.audio_embeddings(code + (level + 1) * model.config.audio_vocab_size)


def mog_input(model, depth, temporal, prefix):
    return model._mog_input(depth, temporal, prefix)


def mog_output(model, features, prefix, gamma):
    head = model.mog_head
    h = features[1:] + gamma[0] * (features[:1] - features[1:])
    idx = head.proj_logits(h).argmax(-1)
    # Gather first, so only the selected int8 component is dequantized.
    proj = q8_0_dequantize(head.proj_mus_q8[idx], head.proj_mus_q8_scale[idx], h.dtype)
    low = q8_0_dequantize(head.low_mat_q8[idx], head.low_mat_q8_scale[idx], h.dtype)
    coordinates = proj @ h.unsqueeze(-1)
    mean = (low @ coordinates).squeeze(-1)
    tail = head._log_std(h).exp() * mean + head.proj_mu_res(h)
    return model.mog_input_proj(tail), prefix + tail


def export(model, args, out, name, inputs, outputs, dynamic=None):
    print(f"Exporting {name}", flush=True)
    torch.onnx.export(model.eval(), args, out / (name + ".onnx"), dynamo=False,
                      input_names=inputs, output_names=outputs, dynamic_axes=dynamic,
                      opset_version=17)


def export_voxtream(config, source, out):
    model, vocab, _ = build_generator_model(config, weights=False)
    model.mog_head.use_q8_tables()
    weights = load_generator_weights(config, str(source / "model_cpu.safetensors"), model.config)
    missing, unexpected = model.load_state_dict(weights, strict=False)
    gguf_prefix = ("temp_former.", "dep_former.", "mog_head.mlp.", "sem_head.")
    if unexpected or any(not key.startswith(gguf_prefix) for key in missing):
        raise ValueError(f"Unexpected CPU checkpoint layout: {missing}, {unexpected}")
    del weights
    model.eval()
    width = model.config.embedding_dim
    phones = torch.zeros(2, 16, vocab.num_streams, dtype=torch.long)
    speaker = torch.zeros(2, model.config.spk_embedding_dim)
    codes = torch.zeros(2, model.config.num_codebooks, 16, dtype=torch.long)
    latent = torch.zeros(1, model.config.mog_latent_dim)
    hidden = torch.zeros(2, width)
    gamma = torch.tensor([2.0])
    export(Graph(model, phone), (phones, torch.zeros(2, dtype=torch.long)), out, "phone", ["phones", "languages"], ["encoded"],
           {"phones": {1: "rows"}, "encoded": {1: "rows"}})
    export(Graph(model, prefill), (codes, speaker, torch.zeros(2, 16, width)), out, "prefill",
           ["codes", "speaker", "phones"], ["audio", "speaker_projected"],
           {"codes": {2: "frames"}, "phones": {1: "frames"}, "audio": {1: "frames"}})
    export(Graph(model, embed), (torch.zeros(4, dtype=torch.long),), out, "audio_embedding", ["codes"], ["embeddings"])
    export(Graph(model, depth), (hidden, torch.zeros(1, dtype=torch.long), gamma), out, "depth",
           ["hidden", "level", "gamma"], ["code", "prefix", "embedding"])
    export(Graph(model, mog_input), (hidden, hidden, latent), out, "mog_input", ["depth", "temporal", "prefix"], ["input"])
    export(Graph(model, mog_output), (hidden, latent, gamma), out, "mog_output",
           ["features", "prefix", "gamma"], ["next_latent", "acoustic"])


def export_mimi(config, checkpoint, out):
    mimi = loaders.get_mimi(filename=checkpoint, device="cpu", num_codebooks=config.num_codebooks).eval()
    with safe_open(str(Path(config.model_repo) / "model_cpu.safetensors"), framework="pt") as weights:
        reference_norm = weights.get_slice("mog_codebooks")[0].float().norm().item()
    stem = CodecGraph(CodecStem(mimi, reference_norm))
    decoder = CodecGraph(mimi.decoder)
    semantic = torch.zeros(1, 1, 1, dtype=torch.long)
    latent = torch.zeros(1, 256, 1)
    frame = torch.zeros(1, 512, 2)
    export(stem, ((semantic, latent), torch.zeros(stem.state_size)), out, "mimi_stem",
           ["semantic", "acoustic", "state"], ["frame", "next_state"])
    export(decoder, ((frame,), torch.zeros(decoder.state_size)), out, "mimi_pcm",
           ["frame", "state"], ["pcm", "next_state"])
    (out / "codec_state.json").write_text(json.dumps({"stem": stem.state_size, "pcm": decoder.state_size}) + "\n")


@torch.no_grad()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path, help="Directory containing the official Q8_0 release")
    parser.add_argument("mimi", type=Path, help="Official Moshi Mimi safetensors file")
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(2)
    settings = json.loads(resource_path("configs/generator.json").read_text())
    settings["model_repo"] = str(args.model)
    config = SpeechGeneratorConfig(**settings)
    export_voxtream(config, args.model, args.out)
    export_mimi(config, args.mimi, args.out)


if __name__ == "__main__":
    main()
