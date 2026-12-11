# Google Play readiness report

**Submission status: blocked.** Keep production submission pending the remaining release, licensing, policy and device evidence.

The [baseline audit](readiness-audit.md), [implementation plan](implementation-plan.md), [publishing guide](publishing.md), and [device QA grid](device-qa.md) describe the workflow and acceptance evidence. The [model transfer guide](model-storage.md), [software licensing review](licensing.md), [privacy policy](../privacy/index.md), [Data Safety proposal](data-safety.md), and [store listing worksheet](store-listing.md) support maintainer review.

## Build evidence

- A release-candidate AAB was assembled at `a0e98d1` using API 36, min API 24, AGP 8.13.2, NDK r28c, and eSpeak enabled. The bundle used a disposable upload verification certificate and the temporary `com.phonetts.play.verification` package. The owner must build again with the approved package and upload certificate.
- The AAB requests `PAGE_ALIGNMENT_16K` and contains ARM64 and ARMv7. All 11 packaged ARM64 libraries had `0x4000` ELF LOAD alignment. They include eSpeak and its JNI bridge, both ONNX and both MediaPipe libraries, ExecuTorch, fbjni, TensorFlow Lite, AndroidX graphics, and the NDK C++ runtime. The ARMv7 library list is a subset of ARM64. Bundletool generated 85 APKs. Each passed ZIP alignment and signature verification with a temporary split-test key. CosyVoice and VoXtream3 are optional native configurations and were outside that packaged library set.
- APK signature and metadata comparison against the public `v0.1.18` release confirmed the same `com.phonetts` application ID and certificate in the eSpeak-enabled GitHub test APK, with version code 1021 exceeding 1018. On-device update and data retention are separate checks in the device grid.
- The candidate manifest contains Internet and network state, notification, media playback foreground service, vibration, and the signature-protected AndroidX receiver permission. The APK installer, all-files access, APK update FileProvider and MediaPipe CCT backend registration were absent. A ZIP inventory found no packaged model weights in the supported inference formats.
- CI archives the PhoneTTS source, pinned eSpeak NG and Sonic checkouts, and build instructions. The tested archive records eSpeak `4870adfa25b1a32b4361592f1be8a40337c58d6c` and Sonic `fbf75c3d6d846bad3bb3d456cbc5d07d9fd8c104`. Corresponding-source and license compatibility approval remain release gates.
- Local Robolectric runs passed all 121 GitHub debug and 121 Play release tests, plus four focused Play debug manifest and storage tests. The core suite passed 902 tests. Core and integration ktlint and core detekt passed after formatting. Real-device verification remains separate.
- ADB found no attached device. Runtime engine audio, true 16 KB execution, system voices, external storage and the release upgrade path remain in the [device QA grid](device-qa.md).

## Maintainer actions before submission

- Approve the Play package ID, create the Play Console application, configure Play App Signing and a secure upload key, and protect the `play-store` branch and signing environment. Run branch CI with the developer's upload key and verify the Console certificate.
- Review eSpeak and all distributed build inputs, corresponding-source availability, and optional runtime licensing. Approve the release licensing approach before distributing a Play AAB. [#187](https://github.com/calebhk98/PhoneTTS/issues/187)
- Determine the AI-generated audio and voice-prompt applicability. If in scope, ship in-app reporting to an approved intake and moderation process. Design reports with categories, review, consent for any text/audio, delivery state, restricted access, retention and deletion. Keep ordinary synthesis available offline. [#188](https://github.com/calebhk98/PhoneTTS/issues/188)
- Verify physical ARM64, Android 16, 16 KB, low-memory, API 24 and accessibility in the device grid. Capture real screenshots and the media playback declaration demonstration. [#186](https://github.com/calebhk98/PhoneTTS/issues/186)
- Enable and verify the public privacy-policy page, confirm Data Safety and support contact, supply or approve Play icon and feature graphic, complete the listing and declarations, and complete the applicable testing and production-access process. [#189](https://github.com/calebhk98/PhoneTTS/issues/189)
