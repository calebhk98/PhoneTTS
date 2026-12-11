# AI-generated audio policy review

PhoneTTS covers several uses. Conventional Android system voices read the supplied text. PhoneTTS neural engines synthesize speech locally. Some supported bundle formats and runtimes can use a reference voice or prepared voice prompt. That last case can produce audio resembling a real person and needs separate review.

Google Play's AI-generated content guidance requires covered apps to prevent prohibited content and to let users flag offensive generated content for the developer without leaving the app. Its published examples do not settle every offline speech or voice-reference use case. The maintainer should confirm which engines and inputs are covered, ask Google Play for clarification when needed, and review deceptive behavior, intellectual property and consent for narrowly scoped voice prompts. Track the decision on issue [#189](https://github.com/calebhk98/PhoneTTS/issues/189). [Google Play guidance](https://support.google.com/googleplay/android-developer/answer/13985936)

## Proposed safeguards and reporting

- Explain the requirement to have permission to use a reference recording or another person's voice at relevant import and playback controls. Review model and voice attribution, indicate when speech is synthesized, and discourage fraudulent impersonation and abuse in app guidance. Keep the safeguards close to voice-reference features so reading text with local voices remains straightforward.
- If the policy applies, expose **Report this audio** alongside playback or export. Let the user identify the category, describe their concern, and preview exactly what will be sent before submitting in the app. Reasons can include impersonation, privacy, and other prohibited content. Require deliberate, separate consent for any attachment. Text, reference recordings and generated audio start excluded.
- Use owner-approved intake with restricted access, a report acknowledgment, moderation review, and a clear retention and deletion process. Report delivery needs a network connection. Preserve offline synthesis and avoid silently sending queued reports when connectivity changes.
- Review the reports and use them to improve safeguards. Test submission responses, cancellation, denied attachment consent, and the offline reporting path, then revisit the privacy and Data Safety forms.

PhoneTTS's GitHub model and bug links support separate issue workflows. In-app generated-content reporting and moderation intake remain pending the policy and design decision.
