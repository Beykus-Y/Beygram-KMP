# BeyGram KMP

An independent Compose Multiplatform Telegram client. This development build uses a new application ID and storage directory; it does **not** import or change an existing BeyGram session.

Java 21 and Gradle 9.9.3 (wrapper). `./gradlew :composeApp:run` opens the JVM app. `./gradlew :androidApp:assembleDebug` builds the Android APK. Enter your own Telegram application ID/hash on the device; no credentials belong in a commit. Android stores TDLib state under its private no-backup directory; desktop uses `~/.beygram-kmp/tdlib`. Keep this directory private. Do not log or share its contents.

The shared `Telegram` boundary isolates the typed [tdlib-kmp](https://github.com/td-kmp/tdlib-kmp) adapter. Upstream pins TDLib 1.8.71 and provides native Windows/Android binaries; the iOS source set provides a hosting entry point, not a signed iOS app. The initial UI supports existing accounts using phone/code/password: other authorization challenges show an explicit unsupported state. No message is sent automatically; tap Send in an open chat.

The workflow builds and opens the actual Windows window and disposable Android APK, checks the native library and verifies logged-out startup. It does not use real Telegram accounts or claim end-to-end authentication. Only accept a toolchain on a green exact revision of those jobs.
