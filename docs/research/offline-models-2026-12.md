# Offline speech models, December 2026

## What runs through PhoneTTS

The Qwen3-TTS 0.6B, Pocket TTS, Phonon 31M and Kokoro LiteRT-LM providers use MediaPipe Tasks Audio 1.3.0. A provider can recognize an exact export from its file length and 16 KiB header fingerprint even when Android cannot load the runtime. The recommended downloads use immutable upstream revisions and full SHA-256 hashes. Each file below was downloaded and hashed. Place one export per folder for sideloading. The same resolver handles the recommended downloads and sideloads.

MediaPipe Tasks Audio ships `TextToSpeech`, `TtsStream`, and the ARM64 LiteRT-LM Omni engines in its AAR. It reads the local file and uses its embedded assets. PhoneTTS requires Android 9 and an ARM64 process for this backend. Qwen's descriptor offers CPU and GPU with CPU as the default. Kokoro has a separate GPU export and Pocket TTS and Phonon use CPU. Kokoro's GPU file is available by sideload. NPU builds require separate hardware-specific exports and were outside this verification. The rest of PhoneTTS keeps its Android 7 installation minimum. [MediaPipe API](https://ai.google.dev/edge/mediapipe/solutions/audio/text_to_speech) · [Official Android example](https://github.com/google-ai-edge/mediapipe-samples/tree/4a99a2f51c0e91643956a5bce5870fee6251a335/examples/text_to_speech/android) · [AI Edge Gallery Android TTS](https://github.com/google-ai-edge/gallery/tree/dbfb8ad6b20d0da060748d52b18de048829c537d/Android/src/app/src/main/java/com/google/ai/edge/gallery/services/tts)

Google's LiteRT-LM v0.20.2 source has a native Omni Qwen TTS example. The Maven LiteRT-LM Android AAR inspected was 0.20.1 and exposes the conversational API. MediaPipe's independently published Android AAR includes the Qwen3-TTS native implementation and its public TTS API. INT8 v2 is the default recommendation. INT4 v2 reduces model storage by 206 MB and was slower on the cloud CPU. The v2 packages include the talker, MTP drafter, tokenizer, codec and one embedded speaker. Tests used the supplied speaker. [LiteRT-LM release](https://github.com/google-ai-edge/LiteRT-LM/releases/tag/v0.20.2) · [Official Qwen export and native Android runner](https://huggingface.co/litert-community/Qwen3-TTS-12Hz-0.6B-Base/blob/3993383816e7108c6c57cf9329e6446e55fd3bde/README.md)

One native stream produces each bounded PhoneTTS sentence. The runtime maintains its decoder state within the sentence. PhoneTTS releases the stream on completion, cancellation or model switch, and uses its existing sentence progress, playback and file export over the same PCM flow. Cross-sentence or paragraph context would require a native API that preserves state and identifies sentence boundaries in its PCM, so seek and resume can keep using sentence indices. The current adapter restarts the stream at each boundary. The MediaPipe speaking-rate option applies to synthesized audio, so these descriptors leave native speed locked. Qwen exposes language and inference hardware. The public API used here does not expose temperature, custom voice enrollment, emotion prompts or step counts. Supertonic's native inference steps are available from 1 through 100, with the upstream default of 8. [MediaPipe API](https://ai.google.dev/edge/mediapipe/solutions/audio/text_to_speech) · [Supertonic SDK configuration](https://github.com/supertone-inc/supertonic-py/blob/main/supertonic/config.py)

## Pinned files and licenses

MediaPipe and LiteRT-LM are Apache-2.0. The Android AAR `com.google.mediapipe:tasks-audio:1.3.0` has SHA-256 `0fc992f9448204faf079ba4eb4600e67f7ec3a0718e79fd33b58049021211a35`. The Java/Kotlin TTS API is compatible with the app compiler. [MediaPipe source and license](https://github.com/google-ai-edge/mediapipe/tree/v1.3.0) · [LiteRT-LM source and license](https://github.com/google-ai-edge/LiteRT-LM/tree/v0.20.2)

| Export | Bytes | SHA-256 | Weights |
| --- | ---: | --- | --- |
| [Qwen INT8 v2](https://huggingface.co/litert-community/Qwen3-TTS-12Hz-0.6B-Base/resolve/3993383816e7108c6c57cf9329e6446e55fd3bde/qwen3_tts_int8_v2.litertlm) | 2,444,070,912 | `467b160502ad945e7abe2b4ce012c393b143d0ee5bdc20f115d80b95e39ebca7` | Apache-2.0 |
| [Qwen INT4 v2](https://huggingface.co/litert-community/Qwen3-TTS-12Hz-0.6B-Base/resolve/3993383816e7108c6c57cf9329e6446e55fd3bde/qwen3_tts_int4_v2.litertlm) | 2,237,911,040 | `516a09d05911b2a1681e810b24b120a894099f288ddf6db307a8be6be315e49f` | Apache-2.0 |
| [Pocket English INT8](https://huggingface.co/litert-community/pocket-tts/resolve/00c866f2397788f514ab6bbcb931be22afc3b58f/pocket_tts_en_int8.litertlm) | 162,766,856 | `465e0083cd61188772aed76160b07af0dcf59057497d7659f43f3f2b13a174a1` | CC BY 4.0, Kyutai Pocket TTS |
| [Phonon 31M English INT8](https://huggingface.co/litert-community/phonon-31m-en/resolve/ee374c33f0f6f8ed1d9f761e21cdb97df6accfe8/phonon_int8.litertlm) | 87,205,888 | `b33a9a0d65acec36762db38a2bff6d899f4aab34b196bb56d89fab5665eabebe` | Apache-2.0 |
| [Kokoro INT8/FP16 CPU](https://huggingface.co/litert-community/Kokoro-82M/resolve/bdb0c6b9f81ad6622711236de0d1f1188b296fca/kokoro_int8_fp16.litertlm) | 294,783,298 | `e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1` | Apache-2.0 |
| [Kokoro INT8/FP16 GPU](https://huggingface.co/litert-community/Kokoro-82M/resolve/bdb0c6b9f81ad6622711236de0d1f1188b296fca/kokoro_int8_gpu_fp16.litertlm) | 294,750,530 | `1ef178b127ec48c737daf17eabb4cea5f6b3ffbc510aced270fe5c267bbeac52` | Apache-2.0 |

Pocket's original code is MIT and the converted weights are CC BY 4.0. The supported English package includes eight English speaker presets. Sherpa-ONNX v2.0.4 also has an Android ARM64 CPU distribution, a Pocket Kotlin example and official community ONNX artifacts with reference-audio conditioning, temperature and denoising steps. Its weight layout and runtime differ from the earlier PhoneTTS recognition-only ONNX path. Phonon 31M code and the English weights have permissive terms. Gradium lists the separate 40M weights under CC BY-NC 4.0. Kokoro and Qwen upstream code are Apache-2.0. [Kyutai code](https://github.com/kyutai-labs/pocket-tts) · [Pocket export and attribution](https://huggingface.co/litert-community/pocket-tts/blob/00c866f2397788f514ab6bbcb931be22afc3b58f/README.md) · [Sherpa Kotlin example](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.4/kotlin-api-examples/test_pocket_tts.kt) · [Gradium Phonon 31M terms](https://huggingface.co/gradium/phonon-31m-en/blob/0a1604157a6c659480e779361a61f809451d0d49/README.md) · [Kokoro code](https://github.com/hexgrad/kokoro) · [Qwen code](https://github.com/QwenLM/Qwen3-TTS)

### Supertonic 3 ONNX

Supertone's latest published series is Supertonic 3. The [MIT reference code](https://github.com/supertone-inc/supertonic) is archived. The [model weights](https://huggingface.co/Supertone/supertonic-3/blob/3cadd1ee6394adea1bd021217a0e650ede09a323/LICENSE) use BigScience Open RAIL-M and include use restrictions. Import the following files with their original paths from [revision `3cadd1ee6394adea1bd021217a0e650ede09a323`](https://huggingface.co/Supertone/supertonic-3/tree/3cadd1ee6394adea1bd021217a0e650ede09a323). This is the F1 set used for verification. Other styles can be imported with the same pipeline.

| File | SHA-256 |
| --- | --- |
| `onnx/duration_predictor.onnx` | `c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db` |
| `onnx/text_encoder.onnx` | `c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff` |
| `onnx/vector_estimator.onnx` | `883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c` |
| `onnx/vocoder.onnx` | `085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba` |
| `onnx/tts.json` | `42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09` |
| `onnx/unicode_indexer.json` | `9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f` |
| `voice_styles/F1.json` | `bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2` |

## Android v0.1.16 investigation

Google's Android sample uses Tasks Audio 1.3.0, an absolute model path, an app cache directory, a
target bucket of 64, and a unary warm-up before the first user request. Streaming supplies the
selected voice ID and lets the SDK infer its locale. PhoneTTS now uses bucket 64 and the same locale
inference for voices whose descriptor has no independent language control. Explicit language
choices still reach the SDK. PhoneTTS starts inference on the first real utterance. The manual
stream path lets the app cancel a blocked read when the user stops or changes models.
[Android sample helper](https://github.com/google-ai-edge/mediapipe-samples/blob/4a99a2f51c0e91643956a5bce5870fee6251a335/examples/text_to_speech/android/app/src/main/java/com/google/mediapipe/tasks/audio/texttospeech/examples/TextToSpeechHelper.kt)

Both stream APIs pass complete initial text and `finishInput=true` to the same JNI entry point.
`readNext()` returning null ends the stream. The Kotlin binding has no separate terminal status
getter. PhoneTTS records native exceptions and the last chunk's final flag, sample rate, and
chunk and sample counts, and fails an utterance that ends without samples.
[MediaPipe 1.3.0 Android binding](https://github.com/google-ai-edge/mediapipe/blob/v1.3.0/mediapipe/tasks/java/com/google/mediapipe/tasks/audio/texttospeech/TextToSpeech.kt)

All five recommended URLs returned the expected total size in range probes and matched their full
pinned SHA-256 when fetched from the cloud host. The v0.1.16 required-file wrapper discarded the
original failure. The downloader now checks the remaining storage budget throughout the
transfer, validates response sizes and ranges, and keeps each failed attempt and its exception
in the shared error log. URL encoding
also uses the overload available on older Android versions. The old overload required API 33.
The cause of the original phone download failures remains unknown.

On the v0.1.16 Home screen, IME visibility hides the voice picker row. The row also owned the open
sheet, so opening the keyboard for search removed the sheet from composition. The reader now owns
the sheet at screen level and only hides the row while the keyboard is visible.

A Linux CPU reference run with verified weights produced 24 kHz PCM for Phonon Freya (5.920 s),
Pocket TTS Alba (5.440 s), and Kokoro Heart (6.475 s). Both the v0.1.16 and the sample's bucket and
locale settings also produced PCM on Linux for a short and a 192-character single sentence.
The workspace had no physical Android device
attached. Android inference, model downloading from the phone, and the Home voice picker with the
phone keyboard open still require physical-device verification.

## Verification

The cloud host was Linux x86-64 with three virtual CPUs on an AMD EPYC 9V74. Each MediaPipe CPU measurement used a fresh Python 3.12 process with MediaPipe 1.3.0. Initialization is task construction time. Generation time includes the first stream's initialization and excludes WAV encoding. Peak RSS is the process high-water mark including runtime overhead. RTF is elapsed generation time divided by generated audio duration. The media samples used the text “The morning train crossed the river as the sun rose over the city. A light rain began to fall.”

| Model / voice | Init (s) | Audio (s) | RTF | Peak RSS (MiB) | Storage (MB, decimal) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Qwen 0.6B INT8 / demo speaker | 1.425 | 5.44 | 2.731 | 1,990 | 2,444.07 |
| Qwen 0.6B INT4 / demo speaker | 5.253 | 5.28 | 3.195 | 1,744 | 2,237.91 |
| Pocket TTS INT8 / Alba | 0.461 | 5.44 | 2.975 | 730 | 162.77 |
| Phonon 31M INT8 / Freya | 0.410 | 5.92 | 2.911 | 464 | 87.21 |
| Kokoro CPU / Heart | 0.700 | 6.475 | 1.234 | 1,008 | 294.78 |
| Supertonic 3 / F1 at 12 steps | 5.188 | 6.785 | 1.694 | 744 | 398.67 |

Supertonic used PhoneTTS’s resolver, engine, and WAV consumer with ONNX Runtime 1.20.0 on the desktop JVM. Its timing includes WAV export and its RSS includes the test worker. The Pocket TTS runtime also returned a cancellation result on a stopped stream and generated audio from a new request without reloading the model.

Vosk small-en-us 0.15 transcribed both sentences from all English CPU samples. It recovered the complete prompt for Qwen INT8 and Supertonic, and heard “cross” for “crossed” in the Qwen INT4, Pocket, Phonon and Kokoro samples. This checks intelligibility for one prompt. Naturalness, long-form behavior, additional voices and locales still need evaluation. A short French request also produced PCM through the official Qwen INT4 runtime.

The Android build tests packaging and seam behavior. The Linux MediaPipe runs verified the same real weights and upstream inference API through its Python binding. ADB listed no attached devices, so PhoneTTS's Android synthesis, device-side cancellation, GPU performance and Android memory measurements remain unverified. Google reports real Android Qwen INT8 v2 on Galaxy S26 at 0.5 s initialization, 1.29 RTF and 1,898 MB peak RSS on CPU. Its GPU numbers were 2.0 s, 1.24 RTF and 1,441 MB, measured with the upstream `omni_runner`. [Google's methodology and Android results](https://huggingface.co/litert-community/Qwen3-TTS-12Hz-0.6B-Base/blob/3993383816e7108c6c57cf9329e6446e55fd3bde/README.md#performance)

The [Linux verification script](../../scripts/model-verify/run_mediapipe.py) takes a local model, voice ID, expected SHA-256 and output path. For Supertonic, set `PHONETTS_SUPERTONIC_MODEL_DIR` to the imported files and optionally set `PHONETTS_SUPERTONIC_WAV`, then run `gradle -PskipApp=true :integration:test --tests '*RealSupertonicModelTest'`. On an Android ARM64 device, install the APK, import one pinned variant per folder, switch off connectivity and export the same text to WAV. Use the installed app's Benchmarks screen for cold initialization and RTF, the model directory byte count for storage, and `VmHWM` under `/proc/<pid>/status` on a debug build for process peak RSS. Restart the app between variants for a fresh peak. Test stopping synthesis and switching models before taking measurements.

## Remaining release candidates

| Candidate | Current evidence and next integration requirement |
| --- | --- |
| Qwen3-TTS 1.7B | Apache-2.0 code, talker and codec. `cstr` 1.7B CustomVoice Q8 is 2,042,225,952 bytes and pairs with the corresponding codec, 290,623,616 bytes at Q8. `Serveurperso` publishes a 1,182,631,296-byte CustomVoice Q4_K_M talker plus 254,974,752-byte Q4_K_M codec for its own runtime contract. Community 1.7B VoiceDesign LiteRT INT4 exports are split graph sets with host-side orchestration. PhoneTTS's existing generalized GGUF Android adapter needs a verified native backend and matching assets before it can synthesize these files. CrispASR v0.8.58 has a prebuilt ARM64 CPU archive with `libcrispasr.so`, the ggml libraries and the C ABI headers. [CrispASR TTS](https://github.com/CrispStrobe/CrispASR/blob/v0.8.58/docs/tts.md) · [CustomVoice GGUF](https://huggingface.co/cstr/qwen3-tts-1.7b-customvoice-GGUF/tree/4b5b1f6433ab161098601c0bcdc8a69dbf0830ad) · [Alternate GGUF](https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/tree/b7ee2e8c7459c3bea99da23e3d178125a7d1713c) · [Split LiteRT graphs](https://huggingface.co/Serkali-sudo/Qwen3-TTS-1.7B-VoiceDesign-LiteRT-INT4/tree/2a45fea6dd27b588fdfe448c7ed7f9851594c9d1) |
| OmniVoice | The upstream code is Apache-2.0. The current OmniVoice model terms are CC BY-NC and its bundled Higgs audio tokenizer has separate Boson community terms. VocoLoco uses its own Apache-2.0 WebGPU pipeline, includes a CPU ONNX fallback and reports phone support. Its split external-data ONNX set includes the masked predictor, codec decoder and optional reference encoder. The portable Android options are a local WebGPU integration with tested driver and memory support, or reusing the existing native orchestration with its matching bundle. Conversion labels alone do not establish weight rights or runtime compatibility. [OmniVoice code](https://github.com/k2-fsa/OmniVoice) · [Weights and codec terms](https://huggingface.co/k2-fsa/OmniVoice/tree/3fc979d1cd72492cd679c5ac2611e0d7ac047ba1) · [VocoLoco](https://github.com/Magkino/vocoloco_tts/tree/7fa8601b9864005e473e14b41756d6e963211d97) · [ONNX/export files](https://huggingface.co/Gigsu/vocoloco-onnx/tree/2c301ff95a826f76ec9ff3d93233318f91362bf5) |
| VibeVoice-Realtime-0.5B | Microsoft code and weights are MIT. The ONNX Community CPU INT4 export quantizes the LM and retains large full-precision components. A second INT4/WebGPU export provides separate text LM, TTS LM, diffusion, connector, EOS and streaming decoder graphs. It includes a voice prompt cache. The paired runner must preserve conditional and unconditional KV state and VAE state across text/audio steps. Validate ARM64 kernels and ONNX external data together, or reuse a native runner with its own matching weights. [Microsoft model](https://huggingface.co/microsoft/VibeVoice-Realtime-0.5B) · [CPU INT4 export](https://huggingface.co/onnx-community/VibeVoice-Realtime-0.5B-Onnx/tree/08811b5212249880251106f00200c857f28e5f39/cpu_int4) · [WebGPU INT4 export](https://huggingface.co/danyalmalik/VibeVoice-Realtime-0.5B-ONNX-WebGPU/tree/dd90d22e261c323a70cade8de3291a36ff990c9f) |
| Spero v1 | Apache-2.0 code and weights. The adapters target Qwen3-TTS 1.7B Base. The full pipeline samples six takes and selects them using Whisper large-v3, wav2vec2, defect detection and prosody scoring. The published runtime depends on CUDA/Triton, including its single-take mode. A local quantized Qwen adapter backend and an ARM64 scorer need separate validation to make the quality-selection mode real. [Spero code](https://github.com/0daycloud/spero-1/tree/49bab8e6a58e1cbc6d2b95ee8f1695563ec81cb7) · [Adapters](https://huggingface.co/cloud0day3/spero-1/tree/3c4be12904574d401da66b390db6e621a98b35f6) |
| Kokoro v1.1-zh | This Apache-2.0 sibling has different voice coverage and Chinese tokenization. ONNX Community publishes fp32, INT8 and Q4 variants. Verify the Chinese frontend and the exact export's tokenizer, graph and voice vectors together before advertising full v1.1-zh support. The MediaPipe Kokoro export verified here has the multilingual v1.0-style 54-voice bank. [Upstream v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh) · [ONNX variants](https://huggingface.co/onnx-community/Kokoro-82M-v1.1-zh-ONNX/tree/6cc0f0d2ebe369a68b0df87c2b65c1af8c0ac3e3) |

The Qwen 1.7B CustomVoice Q8 research run used CrispASR v0.8.58, CPU only, with three threads on the same AMD EPYC host. Ryan's output was 6.16 s. Generation took 24.72 s (RTF 4.01), total process wall time was 28.11 s, and peak RSS was 3,257 MiB. Total weight storage was 2,332,849,568 bytes. The profiler reported generation separately and the remaining 3.39 s includes process startup, initialization and WAV output. Vosk recovered both sentences, with “cross” for “crossed” and “far” for “fall.” This was a reference CLI run. The Android app has no verified 1.7B integration.

| Qwen 1.7B reference file | SHA-256 |
| --- | --- |
| [CustomVoice Q8 talker](https://huggingface.co/cstr/qwen3-tts-1.7b-customvoice-GGUF/resolve/4b5b1f6433ab161098601c0bcdc8a69dbf0830ad/qwen3-tts-12hz-1.7b-customvoice-q8_0.gguf) | `3985813e21a3f27407110ba3afcd8f12ebc19734a5160ec31992637cd62aa67e` |
| [Q8 codec](https://huggingface.co/cstr/qwen3-tts-tokenizer-12hz-GGUF/resolve/344e279551177654762e5c7d39e217834325f222/qwen3-tts-tokenizer-12hz-q8_0.gguf) | `f6d22c592c456092682796435a34e26af4a0932e162402d0a17780137358d55b` |

PhoneTTS's built-in catalog adds the five MediaPipe CPU exports that generated intelligible audio through engine discovery. Its resource hints leave the load decision to the user.
