# PhoneTTS and third-party software

PhoneTTS source is available under the repository's MIT license. See the copyright notice in the accompanying PhoneTTS license. See the source repository and the accompanying PhoneTTS license.

Android releases use AndroidX and Compose, Kotlin libraries, PDFBox-Android and several local inference runtimes. Bundled license and notice files accompany these libraries as provided by their licensors.

- ONNX Runtime, Microsoft and contributors. MIT.
- ExecuTorch, Meta and contributors. BSD-3-Clause. Its Android package uses fbjni, Apache-2.0.
- MediaPipe Tasks, TensorFlow Lite, and AndroidX, Google and contributors. Apache-2.0 with separate bundled third-party notices.
- PDFBox-Android, Tom Roush and contributors, includes Apache PDFBox and associated font and imaging resources. Apache-2.0 with additional license and notice terms.
- Android NDK C++ runtime, LLVM Project. Apache-2.0 with LLVM exceptions and additional notices.
- eSpeak NG, Jonathan Duddington, Reece H. Dunn, and contributors. Builds with eSpeak NG include the GPL license text, accompanying language-data licenses, and source reference. Different files carry different licenses.
- Builds with optional CosyVoice or VoXtream3 native integrations also include separately licensed upstream components. See the source build instructions for those builds.

Third-party model files are selected by users and have their own terms. The app does not ship model weights.
