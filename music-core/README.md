# music-core

Kotlin Multiplatform library for Android, desktop JVM, and iOS. It imports neither Android SDK nor Media3 in common code.

- **Catalog:** authenticated Yandex Music track search; SoundCloud track search and official AAC HLS/preview stream selection. Applications inject credentials and an HTTP engine. No web-client credential discovery, extraction of signing keys, or embedded access tokens. Returned stream URLs are ephemeral and should never be logged, persisted, or used as track identities.
- **Lyrics:** LRCLIB exact lookup using the same public metadata and opt-in checks as BeyGram Android. Protected, unknown-privacy and private tracks never send a network request. Local speech recognition settings and flags are not evaluated or overridden by this module.
- **Queue:** provider-scoped IDs, selection-preserving pagination, generation tickets to invalidate stale account/playlist results.
- **BG Kinetic:** phrase clock, scene and word movement, wide-line fallback, and instrumental-gap behavior. Android Compose geometry has been replaced with renderer-independent value types; a renderer consumes the results.
- **BG Mix:** common handover gate and alignment safety rules, typed native engine factory and expect/actual target selection. The host must provide an actual audio adapter; no renderer, native audio library or simulated playback is shipped in this module.

Offline verification: run `./gradlew :music-core:desktopTest :music-core:compileAndroidMain`. The fixtures exercise the public provider entry points, with no provider login, live audio or device account. Not yet equivalent to the full Android app: library and radio browsing, Yandex stream hand-off, provider account management, LRCLIB fuzzy matching and the physical audio engines are not wired.
