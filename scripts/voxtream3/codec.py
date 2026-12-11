"""Functional one-frame Mimi graphs with explicit convolution state."""

import torch
from torch import nn
from torch.nn import functional as F
from moshi.modules.conv import StreamingConv1d, StreamingConvTranspose1d


class CausalConv(nn.Module):
    def __init__(self, source):
        super().__init__()
        self.conv = source.conv
        self.replicate = source.pad_mode == "replicate"
        self.width = source._padding_total
        self.channels = source.conv.conv.in_channels

    def forward(self, x):
        prior = self.prior
        if self.replicate:
            prior = torch.where(self.initial, x[..., :1].expand_as(prior), prior)
        padded = torch.cat((prior, x), dim=-1)
        self.after = padded[..., -self.width:]
        return self.conv(padded)


class CausalTranspose(nn.Module):
    def __init__(self, source):
        super().__init__()
        self.conv = source.convtr
        self.width = source._kernel_size - source._stride
        self.channels = self.conv.convtr.out_channels

    def forward(self, x):
        y = self.conv(x)
        # The next chunk already includes bias in its overlapping samples.
        tail = y[..., -self.width:]
        bias = self.conv.convtr.bias
        self.after = tail if bias is None else tail - bias[:, None]
        overlap = F.pad(self.prior, (0, y.shape[-1] - self.width))
        return (y + overlap)[..., :-self.width]


def replace_streaming(module):
    for name, child in module.named_children():
        if isinstance(child, StreamingConv1d) and child._padding_total:
            setattr(module, name, CausalConv(child))
        elif isinstance(child, StreamingConvTranspose1d) and child._kernel_size > child._stride:
            setattr(module, name, CausalTranspose(child))
        else:
            replace_streaming(child)
    return module


class CodecGraph(nn.Module):
    def __init__(self, module):
        super().__init__()
        self.module = replace_streaming(module)
        self.state_layers = [layer for layer in module.modules() if isinstance(layer, (CausalConv, CausalTranspose))]
        self.state_size = 1 + sum(layer.width * layer.channels for layer in self.state_layers)

    def forward(self, inputs, state):
        initial = state[:1] == 0
        offset = 1
        for layer in self.state_layers:
            end = offset + layer.width * layer.channels
            layer.prior = state[offset:end].reshape(1, layer.channels, layer.width)
            layer.initial = initial
            offset = end
        result = self.module(*inputs)
        next_state = torch.cat((torch.ones_like(state[:1]), *(layer.after.reshape(-1) for layer in self.state_layers)))
        return result, next_state


class CodecStem(nn.Module):
    def __init__(self, mimi, reference_codebook_norm):
        super().__init__()
        quantizer = mimi.quantizer
        self.semantic = quantizer.rvq_first
        self.acoustic = quantizer.rvq_rest.output_proj
        cb = quantizer.rvq_rest.vq.layers[0]._codebook.embedding
        self.scale = cb.float().norm().item() / reference_codebook_norm
        self.upsample = mimi.upsample

    def forward(self, semantic, latent):
        embedding = self.semantic.decode(semantic) + self.acoustic(latent * self.scale)
        return self.upsample(embedding)
