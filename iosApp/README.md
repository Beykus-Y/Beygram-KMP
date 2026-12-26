# BeyGram iOS host

The iPhone/iPad host embeds the existing shared Compose workspace and its TDLib framework. It has a separate app identifier (`com.beykus.beygram.kmp.ios`). Storage is app-private and excluded from iCloud backup; it does not migrate or access another client's login.

This lane produces an **unsigned device archive for installer QA**, not an App Store, TestFlight, or directly installable distribution. It must not import certificate or provisioning-profile material or embed service credentials. See the dedicated `ios-ipa.yml` workflow for evidence of the exact build. A simulator build or archive inspection does not prove installation, physical audio output or login on an iPhone.

## Build locally on macOS

Use Java 21 and Xcode; no special account, provisioning profile or certificate is needed. From the repository root:

```sh
bash gradlew :composeApp:linkReleaseFrameworkIosArm64
xcodebuild -project iosApp/BeyGram.xcodeproj -scheme BeyGram -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath ./build/ios-host \
  KMP_FRAMEWORK_DIR="$PWD/composeApp/build/bin/iosArm64/releaseFramework" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build
bash iosApp/scripts/package-device.sh build/ios-host/Build/Products/Release-iphoneos/BeyGram.app build/ipa
```

The `BeyGram-unsigned-iphoneos-arm64` Actions artifact contains `BeyGram.ipa`, `SHA256SUMS`, `REVISION` and device binary validation. There is no signing identity, distribution profile, credential embedding or auto-publication. The Simulator builds its *own* framework and app; it does not install this device IPA.

## Offline simulator workspace checks

The normal simulator launch uses the same native TDLib host and private storage as the device; the fresh UI test verifies the empty API ID/hash screen and keyboard without entering credentials. For the Ready workspace/keyboard/player UI tests, build a **separate Debug simulator framework**:

```sh
bash gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64 -PbeygramSimulatorUiTestFixture=true
xcodebuild -project iosApp/BeyGram.xcodeproj -scheme BeyGram -configuration Debug \
  -destination 'id=<booted-simulator-UUID>' -derivedDataPath ./build/ios-simulator-tests \
  KMP_FRAMEWORK_DIR="$PWD/composeApp/build/bin/iosSimulatorArm64/debugFramework" \
  BEYGRAM_SIM_UI_TEST_SWIFT_CONDITIONS=BEYGRAM_UI_TEST_FIXTURE \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO test
```

Only that exact Debug simulator Gradle task may include the fixture source. The Swift shell requires the matching simulator Debug build condition **and** the explicit `--beygram-ui-test-fixture` launch argument; without it the app always uses the real native gateway. The fixture supplies one synthetic Ready chat to the real Compose workspace, never opens a TDLib database or sends/authenticates, and disables notifications. The pause/freeze/resume/close test runs the actual Apple audio transport on the original generated 12-second Afterglow chime. Only the background test additionally opts into `--beygram-ui-test-background-tone`, replacing the exact demo PCM bytes with a generated 60-second low-volume single-frequency WAV so slow simulator Home/reactivation transitions do not exhaust the clip. It checks the real running-background state and native clock; the normal demo, device builds and other tests are unchanged. Normal simulator/device frameworks and the packaged device host are checked for fixture exclusion. This does not establish physical-device login or audio output.

## Native audio

`iosMain` contains the Compose deck and native AVPlayer transport. The Swift shell installs the transport and security-scoped Files picker once. The existing music UI drives a real native clock for the original Afterglow demo and user-selected audio. The playback category is activated on explicit Play, not launch; leaving the app does not intentionally stop music. Loss of route/interruption pauses audio and requires explicit resume. Closing releases the session, player item, temporary input and any security-scoped grant. The common catalogue’s iOS Ktor engine remains unavailable; no alternative credential/network route is used. Physical speakers, interruptions, Bluetooth and a live Telegram account need separate acceptance.

Chat media reads are account-scoped, bounded and based on an opened regular file. The native voice fixture is a repository-generated public test tone, not a Telegram message or user recording. In-chat Ogg/Opus playback is exposed only on iOS 18.4 or newer and uses the same native transport through the shared voice controller. The app’s iOS 16 deployment target is not a claim of Ogg/Opus support on older versions. Existing per-chat grants, revocation, listened receipts and the duration limit stay in that controller; a file path never reaches the UI. The hosted voice fixture exercises native playback only, not a live-account TDLib download or receipt.
