# Publishing PhoneTTS on Google Play

Use the [readiness report](readiness-report.md), [licensing review](licensing.md), and [store listing worksheet](store-listing.md) before the first upload.

## Establish the Play application and key custody

1. Register in Play Console and choose the account type that describes the publisher. Complete identity, contact and business verification where applicable. Newly created personal accounts must also verify access to a real Android device in the Play Console mobile app when prompted. [Get started](https://support.google.com/googleplay/android-developer/answer/6112435) · [Device verification](https://support.google.com/googleplay/android-developer/answer/14316361)
2. Approve a permanent application ID after reviewing the [package identity tradeoffs](readiness-audit.md#package-identity-and-signing-decision). The signed build requires a distinct Play ID. Local unsigned/development builds use a provisional `com.phonetts.play`. Google Play associates the first bundle's package with the listing. Record the approved package once. GitHub remains `com.phonetts`.
3. Create the Play Console app and enroll in Play App Signing. Keep the app signing certificate and the upload certificate distinct. Generate an owner-controlled upload key offline, store it and its passwords in a secure vault, and retain recovery instructions. Never use the public GitHub debug key. [Play App Signing](https://developer.android.com/studio/publish/app-signing)
4. Protect the `play-store` branch and configure the GitHub Actions environment `google-play-signing` with branch restrictions and reviewer approval. Restrict any release tag update or branch force push. Store these values on the environment, with the file bytes base64-encoded as a single line.

| Configuration | Meaning |
| --- | --- |
| Variable `PLAY_APPLICATION_ID` | Owner-approved Android package name |
| Secret `PLAY_UPLOAD_KEYSTORE_B64` | PKCS12 or JKS upload keystore bytes as base64 |
| Secret `PLAY_KEYSTORE_PASSWORD` | Password to open that keystore |
| Secret `PLAY_KEY_ALIAS` | Alias of the upload private key |
| Secret `PLAY_KEY_PASSWORD` | Password for that key |

## Produce and verify a bundle

Change shared code through reviewed pull requests to `main`. Open a normal merge from `main` to `play-store`; preserve the first-parent history of the release branch. Play version codes are 100,000 plus the first-parent commit count, so each forward first-parent release commit increases the code. Rebuilding the same commit retains its code. To ship a rollback, make a new revert commit and verify its higher code. The GitHub version calculation and package updater remain in place.

The Play workflow tests the flavor, builds the eSpeak-enabled release, validates its merged manifest and packaged native libraries, validates AAB/APK alignment, and uploads the bundle and `en-US` notes to the GitHub Actions run. Review the run before using the artifact. PR validation uses no Play credentials. Keep user-facing entries in `CHANGELOG.md`. The build uses a changed Unreleased section or groups relevant merged PR titles for notes. The workflow prepares artifacts for future testing-track upload and does not invoke Play publishing APIs.

For a local owner-authorized Release build, use JDK 17 and the Android SDK. Install the Gradle-pinned SDK/NDK and prepare eSpeak source and phoneme data with `scripts/prepare-android-native.sh`. Export `PLAY_APPLICATION_ID` and the four signing inputs listed by Gradle, using `PLAY_UPLOAD_KEYSTORE` for the local file path in place of the base64 secret. Load credentials from a vault or an interactive shell and keep them out of command history and project properties.

```sh
./gradlew :app:testPlayReleaseUnitTest
./gradlew :app:bundlePlayRelease -PwithEspeak=true
scripts/fetch-bundletool.sh /tmp/phonetts-bundletool.jar
python3 scripts/validate-android-release.py app/build/outputs/bundle/playRelease/app-play-release.aab \
  --bundletool /tmp/phonetts-bundletool.jar \
  --zipalign "$ANDROID_HOME/build-tools/35.0.0/zipalign" --signed
```

Verify the upload certificate with `keytool -printcert -jarfile app/build/outputs/bundle/playRelease/app-play-release.aab` and compare it to Play Console's upload certificate. The APK splits Google delivers use the Play **app signing** certificate. Confirm the signed release package, version code, and certificate before inviting users.

## Test tracks and production access

1. Complete App Content declarations and upload the first owner-signed AAB to internal testing. Test first-run use with an already installed offline Android voice and with a known compatible lightweight model. Review the Play pre-launch report. Test upgrades from an earlier Play build once two versions exist.
2. Follow the [device QA grid](device-qa.md), review issues [#186](https://github.com/calebhk98/PhoneTTS/issues/186)–[#189](https://github.com/calebhk98/PhoneTTS/issues/189), and collect tester feedback on device/Android version, feature used, outcome and any consented diagnostics. Document fixes and repeat failing scenarios.
3. For personal developer accounts created after November 13, 2023, run a closed test with at least **12 opted-in testers for 14 continuous days**. Keep a record of participation, issues discovered and changes made. Apply for production access after meeting the threshold and answer Play Console's testing and readiness questions. [Closed-testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
4. Enable GitHub Pages with **GitHub Actions** as the source and deploy the privacy workflow from `main`. Confirm the policy URL serves HTML publicly and anonymously and that the in-app link resolves. Submit the URL and the final [Data Safety answers](data-safety.md).
5. Complete listing artwork, content rating questionnaire, target audience and content declarations, ads and app access declarations, IP review, media playback foreground service declaration and demo, and applicable AI-generated-content reporting and safeguards. Review current policy pages at submission. [Foreground services](https://support.google.com/googleplay/android-developer/answer/13392821) · [Content ratings](https://support.google.com/googleplay/android-developer/answer/9859655) · [Target audience](https://support.google.com/googleplay/android-developer/answer/9285070) · [AI-generated content](https://support.google.com/googleplay/android-developer/answer/13985936)
6. Submit production only after owner review and production access. For subsequent updates, use staged rollout where available and monitor pre-launch/device feedback. Halt a rollout if needed and prepare a forward fix or revert with a greater code. Locally incrementing or reuploading a previously used code does not downgrade Play installations.

Future automated uploads should use an explicitly requested internal or closed track only, via the supported Android Publisher API, a scoped account with only testing-track permissions, and a protected GitHub environment. Keep production submission manual.

## Proposed media playback declaration

For the media playback foreground service, explain that a user starts speech in the Reader and can keep listening while the app is backgrounded or the screen is locked. The service keeps the active playback controls available through Android's media session. Interrupting the service can stop playback and remove those controls. Users can stop the session in the Reader or with the media controls. Record the demonstration from the actual device-tested release using the [store listing worksheet](store-listing.md).

To create a new upload key with JDK 17, run the following and enter the password at the prompt. Export the certificate if Play Console requests it.

```sh
keytool -genkeypair -storetype PKCS12 -keystore phonetts-upload.p12 \
  -alias phonetts-upload -keyalg RSA -keysize 2048 -validity 10000
keytool -exportcert -rfc -keystore phonetts-upload.p12 \
  -alias phonetts-upload -file phonetts-upload-certificate.pem
```
