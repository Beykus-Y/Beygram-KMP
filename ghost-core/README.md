# ghost-core

Pure Kotlin Multiplatform module (Android, desktop JVM, iOS) for Ghost Mode / privacy switches and the Chat Memory
archive. It has no TDLib, Android or Compose dependencies; the TDLib adapter lives in `composeApp` under
`com.beykus.beygram.kmp.ghost`.

- `GhostModeConfig`, `GhostPreset`, `GhostChatException` — immutable flags, presets `Normal` / `HiddenReading` /
  `Maximum` (+ `Custom`), per-chat `Allow` / `Block` exceptions and `failClosed`. Defaults are all off (`Normal`).
- `GhostPolicy` / `GhostEffect` — pure decision whether a privacy effect is allowed for a chat.
- `GhostModeController` — `StateFlow<GhostModeConfig>` with `update`, `setPreset`, `setEnabled`, per-flag toggles and
  per-chat exceptions; the single hook for settings UI and the TDLib adapter.
- `GhostMessageArchive` — bounded in-memory archive: deleted incoming messages and earlier texts of edited messages
  (`preserveDeletedMessages` / `preserveEditedMessages`), returning plain current rows while flags are off.

Offline verification: `./gradlew :ghost-core:desktopTest`. See `docs/ghost-mode.md` in the repository root.
