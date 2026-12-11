# Release device verification

Use the candidate AAB's generated splits or Play internal testing. Record the commit, package, version code, app and upload certificate where relevant, device, API, ABI, page size, available RAM and result for each run.

| Environment | Required coverage |
| --- | --- |
| API 24 or 25 | Launch and read with a compatible installed Android voice. Import a model and a document, attempt audio export, and verify that unavailable runtimes are explained. |
| Android 15 and 16, physical ARM64 | GitHub APK upgrade from a public release with data retention, Play side-by-side install and upgrade, notifications allowed and denied, playback in background, lock-screen transport, notification dismissal, audio focus, Bluetooth and Quick Settings. Check TalkBack, larger fonts, edge-to-edge/IME and predictive back. |
| 16 KB Android 15+ on ARM64 | Check `adb shell getconf PAGE_SIZE` returns 16384. Follow Google's instructions to exercise with page-size compatibility mode disabled. Generate and listen to real audio through each packaged inference backend using known-compatible test inputs. A binary alignment result alone cannot establish this. |
| Low-memory hardware and removable storage | Download and import a compatible small model, exercise memory messages, loss of access and removal/reinsertion of SD card. Back up and restore multi-file weights and preferences. Test out-of-space handling and a revoked or unavailable provider. |
| Reviewer setup | Start with a fresh install. Give exact taps for an installed offline system voice or an optional verified small model. Keep reviewer access independent of any login or multi-gigabyte download. |

## Synthesis and data checks

- Validate ONNX with real models, including one eSpeak-using model. Validate ExecuTorch, MediaPipe, and LiteRT/TensorFlow Lite with matching inputs. Validate Android system TTS in airplane mode with an offline voice. Optional CosyVoice and VoXtream3 binaries need separate audits and real-device tests when enabled.
- Play audio, export it, confirm an independent player decodes the file, and check playback from the notification, headset and lock screen. Exercise input formats TXT, PDF, EPUB and DOCX with harmless fixtures and reasonable sizes.
- Verify Browse queries, repository details, anonymous downloads, 401/403 on a gated repository, source/usage license display, and no synthesis-time network traffic for PhoneTTS model engines. Review test device traffic for third-party SDK endpoints. Verify explicitly chosen system TTS behavior separately.
- Test GitHub updater discovery, known-good download, verification, package-installer consent and in-place installation over a real released APK. Confirm Play settings contain no APK updater and Play's merged manifest has only the permission set captured by CI.
- Test backup export to an SD-card or provider folder and restore into the other distribution. Compare hashes of restored files and verify installed models appear in the existing catalog and speak without redownloading.
- Test About & Support, the public privacy URL and release history. Confirm the optional bug report is previewed and passing a report does not attach private files. If AI reporting is required, test in-app submission, optional attachment consent, offline behavior, and moderator follow-up separately.
- Test Tasker and MacroDroid with the signed Play candidate. Enable external synthesis in Settings and explicitly select the intended package if both flavors are installed. Send action `com.phonetts.action.SYNTHESIZE` with a `text` extra and a writable `content://` URI as intent data or ClipData plus `FLAG_GRANT_WRITE_URI_PERMISSION`. If using an `outputUri` extra, it must name the same granted URI. Verify denial without a grant and when external synthesis is disabled.

[Android 16 KB testing guidance](https://developer.android.com/guide/practices/page-sizes)
