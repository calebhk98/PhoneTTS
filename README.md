# PhoneTTS

A standalone, **fully-offline** Android text-to-speech app for personal use. It runs several
neural TTS models entirely on-device - **no network calls at inference time** - lets you pick
a model and voice, adjust speed, and either stream playback in real time or export to an
audio file.

Built to run on budget hardware (developed against a Samsung Galaxy A16, ~4 GB RAM, no NPU),
but designed to run unmodified on better and worse phones.

> **Status: in development.** The deterministic "seams" (`:core`) and a growing set of engine
> modules under `:engines:*` are implemented and unit-tested on the JVM, and the `:app` module
> compiles into an installable APK. The ONNX engines are verified to produce real audio off-device
> (see [`docs/MODEL-VERIFICATION.md`](docs/MODEL-VERIFICATION.md)); the espeak-ng phonemizer now
> ships in every CI-published release APK (built with `-PwithEspeak=true` automatically), while the
> native ggml CosyVoice runtime stays an opt-in build (`-PwithCosyVoice`) not included by default.
> On-device verification of both native bridges is the remaining work. New engines are added as
> self-contained modules - see the full [engineering spec](docs/SPEC.md).

## Download

Grab the latest APK from the [**Releases page**](https://github.com/calebhk98/PhoneTTS/releases)
(built by CI - see [`.github/workflows/android.yml`](.github/workflows/android.yml)).

1. Download `phonetts-*.apk` from the newest release.
2. On your phone, allow "install unknown apps" for your browser or files app.
3. Open the APK to install.

It's a **debug-signed** build (a stable, committed debug key, so updates install over older
versions without an uninstall - ideal for personal/sideload use). Most on-device engines are
included by default (Piper, Kokoro, KittenTTS, MeloTTS, MMS, F5-TTS, plus the ExecuTorch/LiteRT
backends), **and so is the espeak-ng phonemizer** those first three need for real phonemes - CI
builds every published release with `-PwithEspeak=true`, so you don't need to build from source for
that. The CosyVoice **native** runtime is the one piece that stays an **opt-in native build**, not
bundled in this baseline APK (the CosyVoice engine class ships, but its native backend does not) -
build from source with `-PwithCosyVoice=true` to include it (see
[`docs/COSYVOICE2.md`](docs/COSYVOICE2.md); `-PwithEspeak=true` is also available for anyone
building from source, see [`docs/espeak-ng-integration.md`](docs/espeak-ng-integration.md)).

No release yet? Push a `v*` tag (or run the **Android CI + APK release** workflow manually) and CI
publishes the APK; every push also attaches the APK to its Actions run as a build artifact.

## Highlights

- **A registry of engines, not a fixed list:** models ship as self-contained modules
  (Piper, Kokoro-82M, KittenTTS, MeloTTS, CosyVoice3-0.5B, and more) - adding one is dropping in a
  module, and the UI recomputes itself.
- **Two output modes:** real-time streaming playback, and export-to-file (the escape hatch
  for models too slow for real-time).
- **Native speed control** on every model - via the model's own duration/speed parameter,
  never by resampling (which would shift pitch).
- **Per-model voice selection.**
- **System-TTS fallback:** can also speak through the phone's built-in OS voices (Google/Samsung
  TTS) with no model download at all.
- **Drop-in models:** download a model from Hugging Face onto the device and the app
  configures it automatically when it recognizes the family - a sideloaded model is a
  first-class citizen. If it can't identify the model, it asks you once which engine to use
  and remembers.
- **Single source of truth:** to add a model, a voice, or a parameter you edit *one* place;
  dropdowns, labels, sliders and playback config update themselves.
- **Bottom navigation:** four reachable places - Home, Library, Voices, Settings - in a Material 3
  navigation bar; a Stats screen (under Settings) shows listening time, model/storage usage,
  benchmarks, and download history, all read from what the app already tracks.
- **Self-updating, safely:** the app checks GitHub Releases for a newer build and, if one exists,
  offers it via a dismissible banner - it never force-updates. Tapping Download fetches and
  SHA-256-verifies the APK itself (not the browser), then hands it to the system installer;
  nothing installs until you tap Install.

## Architecture in one paragraph

The app doesn't hardcode a list of models. It holds a **registry of engines**; each engine
advertises what it can do through a **descriptor**, and the entire UI is *derived at runtime*
from that registry and those descriptors. Four abstractions carry it: `VoiceEngine` (loads
weights, runs inference), `TextFrontend` (text → phonemes/tokens, kept separate because it
varies hardest between models), `Runtime` (pluggable inference backends - ONNX for most, plus a
native/ggml one, ExecuTorch, and LiteRT), and `ModelDescriptor` (the sole authority for every
user-visible model fact). Adding, removing, or auto-detecting a model are the same operation
seen from different entry points. Full detail in [`docs/SPEC.md`](docs/SPEC.md).

## Project layout

| Module | What | Buildable without Android SDK? |
|---|---|---|
| `:core` | Pure Kotlin/JVM. Contracts, registry, resolver, descriptors, WAV encoder, streaming driver, manifest + SHA-256. All the testable "seam" logic. | **Yes** - its unit tests run on any JVM. |
| `:engines:*` | One module per model engine (kokoro, kittentts, cosyvoice2, melotts, …) + `:engines:common` shared plumbing; discovered at runtime via `ServiceLoader`. | **Yes** - pure Kotlin/JVM. |
| `:integration` | Cross-module JVM integration tests - the one place all engines share a classpath. | **Yes**. |
| `:app`  | Android app: Compose UI (bottom navigation, Stats screen), `AudioTrack` playback, ONNX/native/ExecuTorch/LiteRT runtime implementations, downloader. Has its own Robolectric test source set (`app/src/test`). | No (needs the SDK). `settings.gradle.kts` includes it automatically when an SDK is present. |

## Building

Requires a JDK (17+). The pure-JVM modules build and test with **no Android SDK**:

```bash
./gradlew :core:test :integration:test   # the seam tests
./gradlew ktlintCheck detekt             # formatting + never-nesting / size rules
```

The Android `:app` module needs the Android SDK; it's included in the build **automatically
when an SDK is detected** (via `ANDROID_HOME`/`ANDROID_SDK_ROOT` or a `local.properties` with
`sdk.dir`). With an SDK present, `./gradlew :app:assembleGithubDebug` produces the APK. Full details,
including installing just the SDK command-line tools, are in [`docs/BUILDING.md`](docs/BUILDING.md).

## Installing on your phone

PhoneTTS is distributed through GitHub Releases. You can also build and sideload a GitHub APK.
See the [Google Play preparation documents](docs/play/readiness-report.md) for the Play distribution. **Full step-by-step instructions (building, installing over `adb`, the optional
native espeak-ng phonemizer, getting models onto the device, and the permissions the app
requests) are in [`docs/BUILDING.md`](docs/BUILDING.md#getting-the-app-onto-a-phone-step-by-step).**

Short version:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk gradle :app:assembleGithubDebug   # -> app-github-debug.apk
adb install -r app/build/outputs/apk/github/debug/app-github-debug.apk
```

Then open PhoneTTS and download a voice model from inside the app (models are never bundled in
the APK - you pick and download them on first use, and they're stored privately on the device).
You can also sideload a model folder, or import a document (.txt/.md/.html/.docx/.pdf) to read
aloud. PhoneTTS model synthesis runs offline after installation. Model browsing and downloads contact Hugging Face. Installed Android system voices use their provider's behavior.

**Which models to download - and the gotchas** (which Hugging Face repos work, the exact files
each engine needs, sizes, and troubleshooting) are in **[`docs/MODELS.md`](docs/MODELS.md)**.

### Pre-commit hook

Commits are gated on **ktlint + detekt + `:core` tests** (see `scripts/`). Install the hook
as described in [`docs/SPEC.md` §8.1](docs/SPEC.md).

## Models

The engines that currently ship with verified model facts (the set grows as modules are added):

| Model | Params (approx) | Sample rate | Notes |
|---|---|---|---|
| Piper | ~5-30M / voice | 16k or 22.05k | Voices are independent ONNX files |
| KittenTTS | 15M / 40M / 80M | 24k | Dev-preview; English-only for now |
| Kokoro-82M | 82M | 24k | 54 voices, 8 languages; own g2p (misaki) w/ espeak fallback |
| MeloTTS | small core + ~110M BERT | 44.1k | Multilingual; heavier real footprint |
| CosyVoice3-0.5B | ~500M | 24k | Autoregressive, non-deterministic, multi-component |

Per-model facts are confirmed against the actual shipped files and recorded in descriptors -
see `docs/research/model-facts.md`. Additional engine modules (e.g. MMS, F5-TTS, and native-runtime
experiments) ship under `engines/` beyond the five detailed above - see `settings.gradle.kts` for the
full set. **Model weights are never bundled in the app**; they are downloaded into app-private storage
and verified by SHA-256 before use.

## Adding a model

Models aren't a hardcoded list - each is a self-contained module under `engines/` that advertises
itself through a descriptor and is discovered at runtime via `ServiceLoader`. Adding one means
creating `engines/<name>/` (mirroring an existing engine of the same runtime family) - **there is no
`include` line to add**: `settings.gradle.kts` auto-discovers every directory under `engines/` that
has its own `build.gradle.kts`, and `app/build.gradle.kts`/`integration/build.gradle.kts` derive
their engine dependency lists from `rootProject.subprojects` the same way. The registry, dropdowns,
sliders, and playback config all recompute themselves. Removing one is deleting that module,
full stop. No shared list, no `when(model)` switch. Auto-loading a sideloaded model is the same
`inspect() → resolve → register` pipeline seen from a different entry point.

## Development

Work is tracked as [GitHub issues](https://github.com/calebhk98/PhoneTTS/issues), one per
ticket. See [`CLAUDE.md`](CLAUDE.md) for the invariants and conventions that govern changes.

## License

[MIT](LICENSE) © Caleb Kirschbaum. Note that some models/frontends carry their own licenses
(e.g. espeak-ng is GPLv3; check each model before relying on it) - the app's clean-removal
design exists so any component can be pulled without collateral damage.
