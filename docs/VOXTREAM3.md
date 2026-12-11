# VoXtream3 on Android

PhoneTTS runs the official VoXtream3 Q8_0 stacks through llama.cpp and runs the remaining generation graphs through its existing ONNX Runtime CPU backend. The ARM64 build is opt-in. The initial bundle format supports English and prepared prompts. [Build and sideload instructions](../engines/voxtream3/INTEGRATION.md)

## Upstream coverage

The upstream release supplies a Python CPU reference and four GGUF files. I found no complete VoXtream3 Android ARM64 implementation in the upstream repository, GitHub repository results for `voxtream3`, or the CrispASR backend search. llama.cpp has Android build instructions and Kyutai's Moshi repository has a native Rust Mimi implementation. A complete VoXtream3 port still needs the model-specific phoneme attention, duration sampler, acoustic heads, and continuous-latent Mimi path. [VoXtream source](https://github.com/herimor/voxtream/tree/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad) · [llama.cpp Android](https://github.com/ggml-org/llama.cpp/blob/b3fed31b99f9bd37725833674252bccb429bb183/docs/android.md) · [Moshi Rust Mimi](https://github.com/kyutai-labs/moshi/blob/e6a55d2722a65870ef52a6c9f6ecfc0e90f38362/rust/moshi-core/src/mimi.rs)

The CPU path in the paper takes an initial text string and streams the output. It conditions on both acoustic prompt frames and a speaker embedding. The decoder synthesizes 80 ms of audio per frame. At 24 kHz that is 1,920 samples. [Paper, sections 2 and 3](https://arxiv.org/abs/2612.07804) · [Released weights](https://huggingface.co/herimor/voxtream3/tree/80b7ba4b2f63a97942408ba07ededdefe1b30f6b)

## Model execution

| Stage | PhoneTTS implementation |
| --- | --- |
| Text and IPA | PhoneTTS sentence chunker, shared eSpeak NG 1.52.0 with phoneme delimiters, and VoXtream3's seven vocabulary streams. Compound phones, stress, length, punctuation and word boundaries reach the model. English text goes directly through eSpeak with punctuation normalization. Upstream's broader English text normalizer and language-specific frontends remain distinct. |
| Phoneme transformer | FP32 ONNX graph from `model_cpu.safetensors`, with bounded text windows and look-ahead. A single audio generation stream consumes these rows across the document. |
| Temporal transformer | `temp_former-q8_0.gguf` reads embeddings with conditional and unconditional sequences. Its folded output contains 12,300 joint semantic/duration logits and the 1,024-dimensional hidden state. The sampler applies duration distribution guidance and then samples the semantic token. |
| Depth and acoustic mixture | `dep_former-q8_0.gguf` predicts three acoustic codebooks greedily. `mog_head-q8_0.gguf` supplies mixture features. The auxiliary ONNX graphs apply classifier-free guidance, select the mixture component, gather its Q8 tables and recover the continuous acoustic latent. The next temporal input gets the projected residual. |
| Mimi | The first ONNX graph combines the delayed semantic token and the continuous acoustic latent and upsamples to the internal codec frame rate. `mimi_decoder_transformer-q8_0.gguf` applies the streaming decoder transformer, including the widened GGUF layout and inverse normalization. The second ONNX graph runs SEANet with explicit convolution and overlap state and returns PCM. |
| Voice preparation | The desktop preparation tool uses the original Mimi encoder and ReDimNet2 B3 checkpoint on a loudness-normalized prompt. It stores the 32 codebook sequences and normalized 192-dimensional speaker vector in a versioned binary cache. Android reads that cache locally. |

The CPU checkpoint, Mimi checkpoint and speaker encoder are conversion inputs. Android uses the four official Q8_0 files, eight exported ONNX graphs and the bundle's configs and voice caches. The separate `kyutai/mimi` repository publishes a Transformers checkpoint layout. The release config instead pins `tokenizer-e351c8d8-checkpoint125.safetensors` from `kyutai/moshiko-pytorch-bf16`, which is the codec checkpoint used here. [Upstream generator config](https://github.com/herimor/voxtream/blob/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad/configs/generator.json) · [Mimi model card](https://huggingface.co/kyutai/mimi)

A native Mimi port could reuse Kyutai's Rust SEANet and quantizer implementations. It would need a continuous-latent decoder entry point that preserves the release's acoustic scaling, streaming overlap, and two encoder-rate positions per output frame. The ONNX graphs retain those operations alongside the official decoder GGUF and use PhoneTTS's existing runtime. On-device prompt enrollment would also need Mimi encoding, ReDimNet2 feature extraction and inference, and prompt-only resampling and loudness normalization. The checked-in tool prepares these reusable caches offline from local assets. [Moshi Mimi code](https://github.com/kyutai-labs/moshi/blob/e6a55d2722a65870ef52a6c9f6ecfc0e90f38362/rust/moshi-core/src/mimi.rs) · [ReDimNet2](https://github.com/PalabraAI/redimnet2/tree/c5bbe0b76e37df698c403f8844e41304ceab6307)

The release's non-English frontends include eSpeak-based languages and dedicated frontends for Mandarin, Cantonese, Japanese, Thai, Hebrew, Arabic, Maltese, Mongolian and Russian stress. Supporting those languages needs per-language preprocessing and pronunciation validation. PhoneTTS's previous flat IPA path strips tie bars for codepoint-oriented engines. The segmented path preserves phone units before VoXtream3 factors them. [Upstream language frontend table](https://github.com/herimor/voxtream/tree/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad#language-front-ends)

## Context and resources

The temporal cache keeps the acoustic prompt and a tail of recent audio embeddings. It replays both when the bounded KV context fills. Prompt attention bias starts after 50 seconds of generated audio and uses KV copies in the unified llama.cpp cache, including when replay crosses the bias transition. Mimi keeps its own rolling transformer cache and convolution state. PhoneTTS gets sentence positions with the PCM frames so the reader can seek by sentence. A new request starts with fresh generation and codec state. The release limits a request to 6,000 phone rows including the prompt and five minutes of audio. PhoneTTS surfaces a limit error if it would otherwise truncate the requested text. [Upstream sink attention](https://github.com/herimor/voxtream/blob/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad/voxtream/utils/sink_attention.py)

Model loading and synthesis run on worker dispatchers. Synthesis checks cancellation between frames and serializes access to each model's mutable contexts. Unload releases the mmap-backed GGUF models, four llama.cpp contexts, and ONNX sessions. A switch can wait for a frame or a prompt prefill already in native code. Memory depends on ONNX allocations, resident GGUF pages, KV size and the live playback buffer. The voice bundle has no device RAM eligibility threshold. [PhoneTTS engine contract](SPEC.md#55-the-enginemanager-memory)

## Verification

Desktop Linux x86-64, AMD EPYC 9V74 VM with a two-CPU quota. JVM ONNX Runtime 1.20.0, eSpeak NG 1.52.0 and llama.cpp `b3fed31b99f9bd37725833674252bccb429bb183`. Measurements use local weights and the English prompts from the official dataset. First PCM is elapsed time from synthesis request to the first emitted frame after voice loading. Wall time includes draining the stream to WAV. RSS is the process high-water mark and stays cumulative during the JVM run.

| Run | Audio | First PCM | RTF | Peak RSS |
| --- | ---: | ---: | ---: | ---: |
| Official desktop CPU reference, cached female prompt | 6.72 s | 3.86 s | 2.20 | 2.60 GiB |
| PhoneTTS initial two-sentence render | 6.56 s | 1.72 s | 3.21 | 1.76 GiB |
| Native 2 syllables/s target | 8.40 s | 2.21 s | 2.22 | 1.79 GiB |
| Native 6 syllables/s target | 5.12 s | 1.57 s | 2.20 | 1.82 GiB |
| Repeat at default rate | 6.24 s | 1.71 s | 1.96 | 1.82 GiB |
| Fresh stream after cancelling at first PCM | 6.32 s | 1.89 s | 2.08 | 1.83 GiB |
| Long fixture, female prompt | 70.08 s | 2.56 s | 1.97 | 1.93 GiB |
| Unload, reload and select male prompt | 6.88 s | 2.48 s | 2.20 | 1.93 GiB |

The measured PhoneTTS model load was 4.91 s. The reference load and separate prompt encoding were 17.98 s and 11.51 s. The initial short render shared CPU with an ARM64 build, so these runs give observed latency and memory rather than a controlled speed comparison. The long render exercised temporal cache rebuilds, delayed prompt bias activation, and streaming Mimi state through 16 sentences.

Offline Whisper `base.en` gave 0–6.25% WER on the six short PhoneTTS renders, including the repeat, post-cancellation and reload runs. The first short render had one extra closing word. The 212-word long fixture measured 0.94% WER (two inserted words). Across its six 12-second windows, ReDimNet2 cosine similarity to the prompt ranged from 0.850 to 0.881. Similarity to the first generated window ranged from 0.941 to 0.955 for the subsequent windows. The four short renders at the same nominal default rate span 6.24–6.88 seconds, with the 6.88-second render using the male prompt after reload. These are sample measurements, using the same encoder family as the prompt preparation stage.

A final short-corpus replay with the packaged JNI interface repeated synthesis, cancellation and reload. Peak RSS before unload was 1.85 GiB in that run. Current process RSS after unload was 0.74 GiB, and a fresh load synthesized the male prompt successfully.

The opt-in debug APK assembled with NDK r27, minimum API 24 and `arm64-v8a`. APK signature and 16 KiB ZIP alignment checks passed. The APK contains the VoXtream3 and eSpeak JNI libraries, eSpeak data, the ONNX Runtime libraries and the engine provider. The prepared model bundle is stored separately and occupies 1,065 MiB. ADB found no attached phone. On-device intelligibility, latency, Android PSS, cancellation and performance remain unmeasured. The curated download remains gated on verified Android playback.

## Licensing

| Component | Published terms |
| --- | --- |
| VoXtream code | MIT. The upstream Sesame CSM notice relates to older VoXtream releases. [MIT license](https://github.com/herimor/voxtream/blob/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad/LICENSE-MIT) |
| VoXtream3 weights and derivative graphs | CC BY-NC 4.0. Retain attribution, indicate conversions, and limit use and distribution to the license terms. [Weight card](https://huggingface.co/herimor/voxtream3) · [Training data attribution](https://github.com/herimor/voxtream/blob/432c06c6ef7b0afffbbfebb3c88d116afb78e7ad/ATTRIBUTION.md) |
| Mimi weights and Moshi code | The selected Moshi checkpoint is CC BY 4.0. The Moshi code is MIT and includes a separate Audiocraft MIT notice. The Mimi transformer GGUF in VoXtream3 comes from the VoXtream3 distribution. [Checkpoint card](https://huggingface.co/kyutai/moshiko-pytorch-bf16) · [Moshi code](https://github.com/kyutai-labs/moshi) |
| ReDimNet2 | The upstream repository labels the project MIT and publishes the B3 checkpoint through its v1.0.0 release. I found no separate weight license in that release. The B3 checkpoint is used during local voice preparation. [ReDimNet2 license](https://github.com/PalabraAI/redimnet2/blob/c5bbe0b76e37df698c403f8844e41304ceab6307/LICENSE) |
| Prompt dataset | CC BY 4.0. Both English fixtures used here are from FLEURS-R. Preserve the dataset card and source attribution with redistributed prompt derivatives. [Prompt dataset and attribution](https://huggingface.co/datasets/herimor/voxtream3-prompts) |
| Android runtimes | llama.cpp and ONNX Runtime are MIT. The existing eSpeak NG dependency is GPL-3.0-or-later. APK distribution needs the relevant code notices and fulfillment of the eSpeak source obligations. [llama.cpp](https://github.com/ggml-org/llama.cpp/blob/b3fed31b99f9bd37725833674252bccb429bb183/LICENSE) · [ONNX Runtime](https://github.com/microsoft/onnxruntime/blob/v1.20.0/LICENSE) · [eSpeak NG](https://github.com/espeak-ng/espeak-ng/blob/1.52.0/COPYING) |
