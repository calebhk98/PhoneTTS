# VoXtream3 Q8_0 in PhoneTTS

PhoneTTS has an opt-in ARM64 CPU build and a sideloadable model format. The initial frontend supports English with prepared voice caches. It emits mono 24 kHz PCM in 1,920-sample frames and keeps one stream across sentence boundaries. See [research, licensing, and verification](../../docs/VOXTREAM3.md).

## Build the Android app

Fetch the pinned native source trees and generate eSpeak NG data using the existing [eSpeak build instructions](../../docs/espeak-ng-integration.md). The app build uses NDK `27.0.12077973` and CMake `3.22.1`.

```sh
sh scripts/fetch-espeak-ng.sh
scripts/fetch-voxtream3-llama.sh
./gradlew :app:assembleDebug -PwithVoXtream3=true
```

`withVoXtream3` includes the eSpeak bridge and selects `arm64-v8a`. Put the generated `espeak-ng-data` directory under `app/src/main/assets` before assembling. The model files are sideloaded separately.

## Prepare and import the model

Use upstream VoXtream source at `432c06c6ef7b0afffbbfebb3c88d116afb78e7ad` and ReDimNet2 at `c5bbe0b76e37df698c403f8844e41304ceab6307` on `PYTHONPATH`. The tested export uses PyTorch and torchaudio 2.8.0, Moshi 0.2.13, torchtune 0.4.0, torchao 0.9.0 and ONNX opset 17. Install the upstream dependencies before converting. Download these source files once.

- The four `*-q8_0.gguf` files, `model_cpu.safetensors`, `config.json`, `phoneme_vocab.json` and `voxtream_gguf.json` from [VoXtream3 at the pinned model revision](https://huggingface.co/herimor/voxtream3/tree/80b7ba4b2f63a97942408ba07ededdefe1b30f6b).
- The exact [Mimi checkpoint from the official generator config](https://huggingface.co/kyutai/moshiko-pytorch-bf16/resolve/2bfc9ae6e89079a5cc7ed2a68436010d91a3d289/tokenizer-e351c8d8-checkpoint125.safetensors).
- The [ReDimNet2 B3 checkpoint](https://github.com/PalabraAI/redimnet2/releases/download/v1.0.0/b3-vb2%2Bvox2%2Bcnc2_v0-lm.pt).
- The FLAC fixtures from [VoXtream3 English prompts](https://huggingface.co/datasets/herimor/voxtream3-prompts/tree/4a5ec4e45db13c1f0c27c9b406fbe7f96dcc82e4/en), or a recording you have permission to use.

```sh
python scripts/voxtream3/prepare_bundle.py \
    "$VOXTREAM_WEIGHTS" "$MIMI_CHECKPOINT" "$REDIMNET_CHECKPOINT" \
    "$OUTPUT_DIR/voxtream3-q8" \
    --voice en-female 'English female' "$ENGLISH_FEMALE_FLAC" \
    --voice en-male 'English male' "$ENGLISH_MALE_FLAC"
```

The preparation command checks the downloaded model and codec checkpoints against pinned SHA-256 digests, exports the ONNX graphs and encodes each voice. Import the resulting folder through PhoneTTS's existing model sideload flow. You can reuse the folder and voice caches across installs with this model revision. Playback and WAV export read the same PCM stream. The source checkpoints and original prompt recordings are only needed when preparing or adding caches.

The model's speed slider is expressed relative to a 4 syllables/second target. The `0.5×–1.5×` control passes targets of 2–6 syllables/second into duration distribution guidance. Each request uses the selected target throughout its stream.

## Desktop verification

Build the same JNI bridge for the host and use the opt-in JVM integration test. The test uses the desktop ONNX Runtime 1.20.0 binding and eSpeak NG 1.52.0. It loads real weights, writes WAVs and logs first emitted PCM latency, wall time, RTF, and Linux process peak RSS. It cancels one stream after the first frame and starts another, runs the long fixture and unloads and reloads the model to test a second prompt.

```sh
cmake -S app/src/main/cpp/voxtream3 -B /tmp/voxtream3-host -DCMAKE_BUILD_TYPE=Release
cmake --build /tmp/voxtream3-host --target phonetts_voxtream3
LD_LIBRARY_PATH="/tmp/voxtream3-host${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" \
    PHONETTS_VOXTREAM_BUNDLE="$OUTPUT_DIR/voxtream3-q8" \
    PHONETTS_VOXTREAM_RESULTS="$OUTPUT_DIR/desktop-results" \
    PHONETTS_VOXTREAM_LONG_TEXT="$PWD/scripts/voxtream3/long-form.txt" \
    ./gradlew -PskipApp=true :integration:test --tests '*RealVoXtream3Test'
```

The test finds `espeak-ng` on `PATH` or uses `PHONETTS_VOXTREAM_ESPEAK`. The supplemental `scripts/voxtream3/measure_audio.py` takes a local Whisper checkpoint, the local speaker encoder checkpoint and one or more `--sample WAV TRANSCRIPT_TXT PROMPT` arguments.
