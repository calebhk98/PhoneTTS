# Google Play implementation plan

Changes land through review on `main`. After the release foundation is merged, merge `main` into `play-store` normally. Existing issue [#51](https://github.com/calebhk98/PhoneTTS/issues/51) covers signing, [#149](https://github.com/calebhk98/PhoneTTS/issues/149) covers backup, and [#153](https://github.com/calebhk98/PhoneTTS/issues/153) covers exported automation.

| Priority | Review unit | Acceptance |
| --- | --- | --- |
| 0 | Readiness audit and owner decisions | Confirm API 36, signing/package tradeoffs, eSpeak distribution obligations, AI reporting scope, a support contact and an upload-key custodian. |
| 0 | Build flavors, SDK, updater and signing | Preserve GitHub signing, APK names and update flow. Play release is unsigned without an explicit signing request, uses a dedicated upload key when requested, and packages no APK installer or all-files permission. Verify both output manifests and GitHub certificate. |
| 0 | Native audit and release CI | Inspect every packaged library and generated APK. Replace incompatible prebuilts. Gate Play artifacts on ELF, ZIP, manifest and signature checks. Run actual 16 KB and physical ARM64 engine smoke tests. |
| 0 | Scoped model storage and migration | Reuse the SAF importer, path-based loader, storage cap, catalog, and preference backup. Add user-selected SAF model backup/restore, scoped removable storage where usable, and failure tests. Verify ordinary updates and reinstall recovery. |
| 0 | Licensing and policy | Produce exact dependency and asset notices, corresponding-source procedure, privacy page and Data Safety proposal. Confirm whether neural audio and voice prompts require in-app reporting and approve moderation/receiving infrastructure if applicable. |
| 1 | Model metadata, About & Support, release notes | Surface upstream model cards and available license information. Add optional previewed diagnostics, separate support routes, and source-driven changelog and Play notes. |
| 1 | Device QA and store materials | Test API 24, modern Android and 16 KB devices, low memory and ARM64. Exercise the paired release upgrade paths, reviewer setup, playback controls and exports, accessibility, and approved real screenshots. |
| 1 | Owner release runbook | Configure protected signing and Play Console, test tracks, current testing thresholds, required declarations, staged rollout and rollback. Submit production only after owner approval. |
