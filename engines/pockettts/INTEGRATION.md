# Pocket TTS

The engine uses the English INT8 LiteRT-LM export from [Google AI Edge](https://huggingface.co/litert-community/pocket-tts). The MediaPipe runtime owns tokenization, the autoregressive flow model, Mimi decoding, and voice conditioning. The provider contributes a pinned download and recognizes the same export on folder import. Place one `.litertlm` file in each import folder.

The English export has eight exposed English presets. The public Tasks Audio API provides voice selection and cancellation for this export. Temperature, denoising steps, and enrollment are available in other Pocket runtimes and are absent from this integration's public API.

The earlier community ONNX layout requires a different runtime. Replace those files with the LiteRT-LM package to use the Pocket TTS engine. See [model verification](../../docs/research/offline-models-2026-12.md) for the upstream revision, license, audio and benchmark results.
