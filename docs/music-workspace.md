# Music workspace

Select **Music** in BeyGram. **Play Afterglow** plays a generated 12-second piece through the native audio path without an account or any network access. Return to chat to use the mini-player's pause/resume controls. Close discards the current track. Playback is foreground-only on Android.

| Action | Android | Windows JVM | Other desktop JVM |
| --- | --- | --- | --- |
| Play Afterglow / open local audio | System MediaPlayer; supported devices/codecs vary | PCM WAV via Java Sound (up to 16 MiB decoded); optional installed libVLC 3 | Local PCM WAV via Java Sound, requires an output mixer |
| Yandex Music | Authenticated catalog search | Authenticated catalog search | Authenticated catalog search |
| SoundCloud | Search and play a permitted AAC HLS stream (or labeled preview) | Search; stream playback requires an existing 64-bit VideoLAN VLC 3 installation under Program Files | Search only |
| LRCLIB | Explicit lookup for a confirmed-public catalog record | Same | Same |

Yandex audio hand-off is not implemented. Search visibility is not guessed: unknown/private records have no external lyrics action. The KMP client does not extract provider credentials, persist tokens, or run local lyrics recognition in these flows. Tokens supplied to the catalog screen are session-only and discarded on leaving the screen. No Telegram session is needed for the bundled original. iOS playback is not enabled here.

**Checking a build.** Test the same file and controls from the full-screen page and from chat. Supported media formats depend on the platform backend. Windows VLC is optional: BeyGram neither installs nor redistributes it. CI uses generated audio only. A software mixer, an emulator playback clock and decoded PCM callbacks prove different things; none is physical-speaker or live-catalog evidence.
