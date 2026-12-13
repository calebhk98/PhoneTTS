# Models - what to download and how

PhoneTTS ships without model weights. Add a voice from Browse or import files you already have.
Help → Model file requirements lists recognized layouts and can copy them. Benchmarks records
measured performance on your device. Android TTS providers use Android-managed voice storage.

The models below include exports used in the [model verification runs](MODEL-VERIFICATION.md).
Compatibility depends on the graph, companions, runtime, and device resources.

## Three ways to add a model

1. **Recommended (one-tap)** - open **Browse models**; the top section lists curated, known-good
   models. Tap one and it downloads the exact files and configures itself. Easiest path.
2. **Browse Hugging Face** - search in-app and tap Download on any result. If a repo offers several
   weight precisions, you're asked which to fetch.
3. **Sideload a folder** - already downloaded a model on a computer? Copy the folder to the phone
   and pick it with **Sideload folder**. Same auto-detection as a download.

All three funnel through the same detect → resolve → register pipeline. A model the app can't
identify with confidence isn't guessed at - it asks you which engine to use, and remembers.

## What works, per engine

> **Auto-detection needs the companion files.** Each engine recognizes a model by its files (see
> "needs" below). A bare `.onnx` with nothing else usually can't be identified - that's deliberate
> (it fails closed and asks you), because the sample rate / vocab / voices live in those side files.

### Piper - the easy, broad choice
- **Repo:** [`rhasspy/piper-voices`](https://huggingface.co/rhasspy/piper-voices) - hundreds of
  voices across 30+ languages.
- **Needs:** the voice's `<name>.onnx` **and** its `<name>.onnx.json` sidecar (same base name). A compatible `config.json` also works for a single graph.
- **Size:** ~20–70 MB per voice in the documented layout.
- **Notes:** fast and clear; great default. Speed control is the model's own `length_scale`.

### KittenTTS
- **Repo:** [`KittenML/kitten-tts-nano-0.1`](https://huggingface.co/KittenML/kitten-tts-nano-0.1)
  (also `-nano-0.2`) - English, 8 expressive voices.
- **Needs:** the `<model>.onnx`, a `config.json` (its contents mention `kitten_tts`), and
  `voices.npz` (the marked configuration can also be `kitten_config.json`). The StyleTTS2 export
  with `voices/<name>.bin` also works when the voice IDs match the `expr-voice-*` signature.
  This runtime does not support the `ONNX2` graph contract found in some v0.8 exports.
- **Size:** ~24 MB for the documented nano export.

### Kokoro-82M - multi-voice
- **Repo:** [`onnx-community/Kokoro-82M-v1.0-ONNX`](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX)
  - 54 voices, several languages.
- **Needs:** `onnx/model.onnx`, `config.json`, `tokenizer.json`, and one or more `voices/<name>.bin`.
- **Size:** ~325 MB (fp32). **Use the fp32 `onnx/model.onnx`** - the `q8f16` quantized export
  **crashes** ONNX Runtime, so the one-tap download deliberately pulls fp32.

### MeloTTS - multi-speaker, no espeak needed
- **Repo:** [`MiaoMint/MeloTTS-ONNX`](https://huggingface.co/MiaoMint/MeloTTS-ONNX) - per-language
  exports (`en_v2`, `en_newest`, `es`, `fr`, `ja`, `ko`, `zh`).
- **Needs:** from a language folder: `model.onnx`, `tokens.txt`, `lexicon.txt`, `metadata.json`.
- **Size:** ~175 MB. Ships its own pronunciation dictionary, so it doesn't need the espeak add-on.
- **Notes:** **use this "sherpa-onnx"-style export, not the raw `myshell-ai/MeloTTS` repo** - that
  one has no ONNX + its symbol table is version-specific and produced silence in testing.

### CosyVoice3-0.5B - proven, opt-in native build
The model is real and excellent, and its **on-device native ggml path is now proven** (real 24 kHz
audio from the same C++/ggml code the app ships - `scripts/model-verify/run_cosy_native.sh`). It runs
via a separate native library that is **opt-in at build time** (`-PwithCosyVoice=true`); a standard
APK doesn't include it, so CosyVoice3 isn't in the one-tap list and won't auto-load in a normal build.
With that build, drop the four `cosyvoice3-*.gguf` files (from `cstr/cosyvoice3-0.5b-2512-GGUF`) in a
folder and sideload it. See [`COSYVOICE2.md`](COSYVOICE2.md).

## The one thing to install for Piper/Kitten/Kokoro: espeak

Those three turn text into sound using **espeak-ng** phonemes. The app works without it (it falls
back to a no-op and the audio will be wrong), so for real speech build with the espeak add-on -
run `scripts/fetch-espeak-ng.sh`, then build with `-PwithEspeak=true` (see
[`BUILDING.md`](BUILDING.md)). **MeloTTS doesn't need it** (it carries its own dictionary).

## FAQ / troubleshooting

**I downloaded a model but there's no sound, or it's garbled.**
Most likely the espeak add-on isn't built (Piper/Kitten/Kokoro need it). Or you grabbed the wrong
files - check the "Needs" list above; a lone `.onnx` isn't enough.

**Which Kokoro file do I pick?** The fp32 `onnx/model.onnx`. The `q8f16` one segfaults ONNX Runtime.

**My MeloTTS download doesn't work.** Use `MiaoMint/MeloTTS-ONNX` (the sherpa export with
`tokens.txt`/`lexicon.txt`), not the original `myshell-ai/MeloTTS`.

**Can I use a language other than English?** Check the chosen speaker’s language and use text
in that language. Piper, Kokoro, and MeloTTS offer language-specific choices.

**Will an unlisted model work?** Check the matching engine's file requirements in Help. A model
can be recognized before it is successfully loaded or used. Use a voice preview before generating
a long document.

**The app asked me to pick an engine - why?** It couldn't identify the model with confidence
(missing/foreign companion files). Pick the matching engine from the "per engine" section; it's
saved so you're not asked again.

**Where do models live / how do I free space?** In app-private storage. Use **Manage models** to
see each one's size and delete it.
