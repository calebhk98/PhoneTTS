# Google Play readiness report

**Submission status: blocked.** Keep production submission pending the remaining release, licensing, policy and device evidence.

The [baseline audit](readiness-audit.md), [implementation plan](implementation-plan.md), [publishing guide](publishing.md), and [device QA grid](device-qa.md) describe the workflow and acceptance evidence. The [model transfer guide](model-storage.md), [software licensing review](licensing.md), [privacy policy](../privacy/index.md), [Data Safety proposal](data-safety.md), and [store listing worksheet](store-listing.md) support maintainer review.

## Maintainer actions before submission

- Approve the Play package ID, create the Play Console application, configure Play App Signing and a secure upload key, and protect the `play-store` branch and signing environment. Run branch CI with the developer's upload key and verify the Console certificate.
- Review eSpeak and all distributed build inputs, corresponding-source availability, and optional runtime licensing. Approve the release licensing approach before distributing a Play AAB. [#187](https://github.com/calebhk98/PhoneTTS/issues/187)
- Determine the AI-generated audio and voice-prompt applicability. If in scope, ship in-app reporting to an approved intake and moderation process. Design reports with categories, review, consent for any text/audio, delivery state, restricted access, retention and deletion. Keep ordinary synthesis available offline. [#188](https://github.com/calebhk98/PhoneTTS/issues/188)
- Verify physical ARM64, Android 16, 16 KB, low-memory, API 24 and accessibility in the device grid. Capture real screenshots and the media playback declaration demonstration. [#186](https://github.com/calebhk98/PhoneTTS/issues/186)
- Enable and verify the public privacy-policy page, confirm Data Safety and support contact, supply or approve Play icon and feature graphic, complete the listing and declarations, and complete the applicable testing and production-access process. [#189](https://github.com/calebhk98/PhoneTTS/issues/189)
