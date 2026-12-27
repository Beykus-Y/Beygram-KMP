# Music workspace

Select **Music** in BeyGram. **Play Afterglow** plays a generated 12-second piece through the native audio path without an account or any network access. Return to chat to use the mini-player's pause/resume controls. Close discards the current track. Playback is foreground-only on Android.

| Action | Android | Windows JVM | Other desktop JVM |
| --- | --- | --- | --- |
| Play Afterglow / open local audio | System MediaPlayer; supported devices/codecs vary | Bundled FFmpeg decoder (JAVE): WAV, MP3, M4A/AAC, FLAC, OGG through Java Sound; no separate VLC install | Same bundled decoder for the host OS/arch (Linux/macOS builds); WAV-only Java Sound fallback if no native jar is bundled |
| Yandex Music | Authenticated catalog search | Authenticated catalog search | Authenticated catalog search |
| SoundCloud | Search and play a permitted AAC HLS stream (or labeled preview) | Search; play permitted AAC HLS / MP3 preview streams through the bundled decoder (no VLC) | Search; play permitted HLS / MP3 preview streams through the bundled decoder (no VLC) |
| LRCLIB | Explicit lookup for a confirmed-public catalog record | Same | Same |

The desktop backend is self-contained in the app image: it bundles an FFmpeg decoder per build host and plays HLS (fMP4/MPEG-TS AAC), HTTP MP3 and local WAV/MP3/M4A/AAC/FLAC/OGG files without VLC, JNA or PATH setup. Architecture, licensing (JAVE/FFmpeg GPLv3), bundle size and checks are in [desktop-audio.md](desktop-audio.md). Position and duration come from the decoder/audio sink, not a UI timer; streams without a declared duration report 0. A host with no audio output mixer still advances the clock by pacing decoded PCM (useful for CI, not audible).

Yandex audio hand-off is not implemented. Search visibility is not guessed: unknown/private records have no external lyrics action. The KMP client does not extract provider credentials, persist tokens, or run local lyrics recognition in these flows. Tokens supplied to the catalog screen are session-only and discarded on leaving the screen. No Telegram session is needed for the bundled original. iOS playback is not enabled here.

## SoundCloud stream-resolution recovery

Android stable 0.0.9.0 (`776251b`) uses a single bounded retry in
`SoundCloudStreamingSource.resolveSoundCloudWithRetry` and distinguishes
track absence from a missing selected rendition in `SoundCloudApi`.

KMP resolves a fresh track and rendition at most twice, with a 350 ms backoff
and an 18-second overall resolver deadline, only for transient network,
HTTP 408/425 or 5xx failures. A blocked/missing track (including 404/410), selected rendition
404/410, final anonymous-auth refusal, invalid payload or 429 is not automatically
retried. Selected rendition 404/410 is reported as an unavailable audio stream,
not a missing track. A playback-only 429 records a process-shared monotonic
cooldown (delta-seconds or HTTP-date, 1 second to 24 hours; default 2 seconds).
This gates subsequent SoundCloud playback-resolution requests, not catalog
browse/search, Telegram or Yandex requests. Requests already in flight
cannot be recalled. The pre-existing shared client-ID discovery throttle
(30 seconds between attempts) remains: if playback discovery gets 429 with
no cached ID, catalog discovery may also wait for that existing throttle;
the new playback gate itself never gates catalog requests.

The player keeps its anonymous resolver and fallback HTTP transport across
catalog panel remounts. Reconnect for SoundCloud never reloads the previous
signed URL if fresh resolution fails; the current queue item remains available
for explicit retry and the player shows a fixed, secret-free error. Queue
order, Play next, allowed media hosts, existing preview eligibility,
other-provider resolution and existing EOF retry limits are unchanged.

This is the API-resolution/reconnect slice, not full parity with Android's
Media3 CDN request interceptor: HTTP status/Retry-After received inside
platform decoders are not yet fed back into the shared gate. No real catalog,
credentials, protected audio or physical playback was used for the regression
fixtures.

**Checking a build.** Test the same file and controls from the full-screen page and from chat. Supported media formats depend on the platform backend; on desktop the picker offers WAV, MP3, M4A, AAC, FLAC and OGG. CI uses generated audio only. A software mixer, an emulator playback clock, paced PCM fallback and decoded PCM callbacks prove different things; none is physical-speaker or live-catalog evidence.
