# BeyGram KMP

An independent Compose Multiplatform Telegram client. This development build uses a new application ID and storage directory; it does **not** import or change an existing BeyGram session.

Java 21 and Gradle 9.9.3 (wrapper). `./gradlew :composeApp:run` opens the JVM app. `./gradlew :androidApp:assembleDebug` builds the Android APK. Enter your own Telegram application ID/hash on the device; no credentials belong in a commit. Android stores TDLib state under its private no-backup directory; desktop uses `~/.beygram-kmp/tdlib`. Keep this directory private. Do not log or share its contents.

The shared UI switches from a mobile conversation view to a two-pane workspace on a wide window. It uses the same shared application entry on Android and Desktop. The shared `Telegram` boundary isolates the typed [tdlib-kmp](https://github.com/td-kmp/tdlib-kmp) adapter. Upstream pins TDLib 1.8.71 and provides native Windows/Android binaries; the iOS source set provides a hosting entry point, not a signed iOS app. The initial UI supports existing accounts using phone/code/password: other authorization challenges show an explicit unsupported state. No message is sent automatically; tap Send in an open chat. A locally accepted send remains pending until TDLib confirms it; a delayed failure stays visible as Not sent. This does not indicate that a recipient received or read the message.

The workflow builds and opens the actual Windows window and disposable Android APK, checks the native library and verifies logged-out startup. It also exercises a scripted chat and composer against the actual shared application entry, without an account or external requests. It does not claim end-to-end authentication. Only accept a toolchain on a green exact revision of those jobs.

### Native provenance

The wrapper consumes [td-pack v1.8.71](https://github.com/td-kmp/td-pack/releases/tag/v1.8.71), with TDLib source [fb93d534](https://github.com/tdlib/td/commit/fb93d53452290a7d3baa471e0e527e2a81e3411d). The Android reference app's [audited native baseline](https://github.com/Beykus-Y/BeyGram/blob/407181bfc94060d0f286cd0d39ad3eb658a21388/docs/tdlib-reproducibility.md) uses a different upstream commit, [12 commits later](https://github.com/tdlib/td/compare/fb93d53452290a7d3baa471e0e527e2a81e3411d...d18edaa2992e9caf2968d44b5fb8bec52ebd1e66). Both report 1.8.71; this is **not** an existing-account database migration test or a promise of binary compatibility.

For anonymous CI artifacts, owner-local embedded identity, and signing without a public signed upload, see [the build and signing guide](docs/kmp-trusted-builds.md).
