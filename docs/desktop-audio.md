# Desktop audio backend

BeyGram's desktop/JVM Music workspace decodes and plays audio through a bundled FFmpeg decoder
(`ws.schild:jave-core` plus one `ws.schild:jave-nativebin-*` artifact). Users do not install VLC,
codec packs or another external player; the Windows Portable image works after extraction with no
separate Java, VLC or PATH setup.

## Why VLC is gone

The previous backend loaded `libvlc.dll` 3.x from `Program Files\VideoLAN\VLC` through JNA and fell
back to `javax.sound.sampled.Clip` for PCM WAV (16 MiB limit, no catalog streams). A clean Windows
machine without VLC could not play SoundCloud HLS streams or compressed local files, and the
portable image was not self-contained for audio. `MusicWindows.kt` and the JNA dependency were
removed.

## Components and dependency

| Component | Coordinate | Size (jar) | License |
| --- | --- | --- | --- |
| JAVE core (FFmpeg process wrapper/locator) | `ws.schild:jave-core:4.2.0` | ~0.1 MB | GPL-3.0 |
| FFmpeg binary for the build host | `ws.schild:jave-nativebin-*:4.2.0` | win64 37.7 MB; linux64 24.9 MB; osx64 26.9 MB; osxm1 22.6 MB; win-arm64 37.5 MB; linux-arm64 25.0 MB | GPL-3.0 (FFmpeg 9.0.1, `--enable-gpl --enable-version3`) |
| SLF4J API and no-op provider | `org.slf4j:slf4j-api:2.0.18`, `org.slf4j:slf4j-nop:2.0.18` | <0.1 MB | MIT |

`composeApp/build.gradle.kts` adds `jave-core` to `desktopMain` and resolves **one** native
classifier for the host OS/architecture (`audioOs`/`audioArch`) as `runtimeOnly`: Windows
x64/arm64, Linux x64/arm64, macOS x64/arm64. The Windows Portable image therefore contains only
`jave-nativebin-win64` (plus `jave-core`), not the other platforms. The native jar carries
`ws/schild/jave/nativebin/ffmpeg-<arch>[.exe|-osx]`; JAVE's `DefaultFFMPEGLocator` extracts it to
`<java.io.tmpdir>/jave/ffmpeg-<arch>-4.2.0[.exe]` on first use (~103 MB on Windows x64). Extraction
runs lazily in `Dispatchers.IO` on the first `load`, inside MusicSession's 25 s preparation timeout.
See **Licensing** below before distributing a build.

## Engine (`DesktopAudioDeck`)

`composeApp/src/desktopMain/kotlin/com/beykus/beygram/kmp/DesktopAudioDeck.kt` implements the
unchanged `MusicDeck` contract and sets `supportsCatalogStreams = true`.

- **Sources**: `MusicMedia.Demo` writes `afterglowWav()` to a temporary WAV file (deleted on clear);
  `MusicMedia.Local` accepts WAV, MP3, M4A/AAC, FLAC and OGG; `MusicMedia.Stream` accepts only
  `http://`/`https://` URLs and handles HLS (fMP4/MPEG-TS, AAC) and progressive HTTP MP3 through
  FFmpeg's format probing. Remote inputs get `-protocol_whitelist http,https,tcp,tls,crypto`, so a
  remote playlist cannot reference local files. The file picker filters WAV, MP3, M4A, AAC, FLAC
  and OGG.
- **Decode command**: `ffmpeg -hide_banner -nostdin -nostats -loglevel info -i <source> -vn -sn -dn
  -f s16le -acodec pcm_s16le -ac 2 -ar 48000 pipe:1`.
- **Position**: sampled from the audio sink, never a UI clock. `JavaSoundSink` uses
  `SourceDataLine.longFramePosition` (48 kHz stereo S16LE, ~250 ms buffer, frozen while stopped);
  `PacedAudioSink` (tests and fallback when Java Sound has no output mixer) advances only while
  decoded PCM is actually written, in real time. `DeckState.positionMs` is clamped to the known
  duration.
- **Duration**: parsed from FFmpeg's input header (`Duration: HH:MM:SS.xx`, e.g. 12.03 s for the
  fMP4 HLS fixture, 12.00 s for Afterglow). Streams without a declared duration (live or unknown
  length) honestly report `0`; position still advances from the sink.
- **Preparing/loading**: `load` starts FFmpeg, waits for the first decoded PCM chunk (8 KiB = 2048
  stereo frames, ~43 ms) and the stderr probe header, then returns. Decode errors throw, so
  `MusicSession` shows its error state and clears the deck. Cancellation (Stop during load, 25 s
  timeout) closes the process and removes temporary files.
- **Starting gate**: `PlaybackGate` (25 s timeout) mirrors the old VLC gate. After `resume()`,
  `DeckState.starting` is true until the worker delivers the first PCM chunk to the sink; then
  `playing = true, starting = false`. Pausing resets the gate, and a stalled start makes
  `snapshot()` throw `"Mixer did not start"`.
- **Pause/resume**: `pause()` stops the sink and freezes position; FFmpeg stays alive and its stdout
  pipe fills (bounded backpressure, no unbounded buffering). `resume()` restarts the sink and
  playback continues from the same position. Pausing during a chunk freezes both Java Sound frames
  and the paced sink. At natural EOF the deck reports `position = duration`, `playing = false`;
  calling `resume()` again restarts the source from the beginning.
- **Clear**: destroys the process (forcibly if needed), closes the audio line, joins the worker
  briefly, deletes the Afterglow temp file, and returns the deck to `DeckState(0, 0, false)`. No
  PCM is delivered after `clear()` returns.
- **Output fallback**: `AutoAudioSink` tries Java Sound first. If no output mixer/line exists (some
  headless CI runners), it falls back to `PacedAudioSink`: decoded PCM still flows, the UI clock
  advances in real time and pause/resume work, but no sound reaches a device. `JvmClipDeck` remains
  only as a WAV-only fallback when a build has no bundled native decoder for its host.

## Testing and diagnostics

The deck supports a PCM tap (`PcmTap`) and an injectable sink (`AudioSinkProvider`), so tests verify
real decoded samples without a sound card:

- `MusicWindowsTest.fmp4HlsReachesDecodedPcmAndPausesOnWindows` (runs when
  `BEYGRAM_WINDOWS_HLS_PROOF=1` and `BEYGRAM_HLS_DIR=<dir>`): serves `tone.m3u8`, `init.mp4` and
  `*.m4s` from a local HTTP server, loads via `MusicMedia.Stream(..., hls = true)`, uses
  `PacedAudioSink` + tap, asserts non-zero sample energy and frame counts, pauses, checks that
  position does not drift (<150 ms over 650 ms), resumes and checks that it advances. It uses
  neither VLC nor an audio device.
- `MusicWindowsTest` also covers HTTP MP3 streaming, local MP3/M4A/FLAC/OGG/WAV (Afterglow),
  natural end plus replay, and failed loads (HTTP 404, missing file, non-HTTP URL).
- `MusicStartGateTest` covers `PlaybackGate` semantics and the real Demo deck: duration, starting
  state, frozen pause position, resume and clean clear.
- `composeApp/src/desktopTest/resources/music/` holds four tiny generated sine-tone fixtures
  (`tone.mp3`, `tone.m4a`, `tone.flac`, `tone.ogg`, 4.5–15.7 KB each, 1.2 s, produced locally with
  FFmpeg); no third-party audio is committed.
- `DesktopAppTest.nativeAudioMiniPlayerSurvivesReturningToChat` (with
  `BEYGRAM_MUSIC_SOUND_PROOF=1`) exercises the full Compose flow with the default Java Sound sink
  (CI Linux uses a PulseAudio null sink; a runner without an output device falls back to pacing).

Commands (from the repository root; adjust `JAVA_HOME`):

```powershell
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
.\gradlew.bat :composeApp:desktopTest --console=plain
.\gradlew.bat :composeApp:createDistributable --console=plain
```

Local HLS proof with a fixture generated outside the repository:

```powershell
$hls = Join-Path $env:TEMP 'beygram-hls'
New-Item -ItemType Directory -Force $hls | Out-Null
Push-Location $hls
ffmpeg -hide_banner -loglevel error -f lavfi -i 'sine=frequency=330:duration=12' -c:a aac -b:a 96k -hls_time 2 -hls_list_size 0 -hls_segment_type fmp4 -hls_fmp4_init_filename init.mp4 tone.m3u8
Pop-Location
$env:BEYGRAM_HLS_DIR = $hls
$env:BEYGRAM_WINDOWS_HLS_PROOF = '1'
.\gradlew.bat :composeApp:desktopTest --tests '*MusicWindowsTest*' --rerun-tasks --console=plain
```

CI note: `.github/workflows/music-playback-smoke.yml` still installs libVLC in the Windows job, but
the engine and tests no longer read or require it; the workflow owner can remove that setup step.

## Packaging

`createDistributable` copies `jave-core-4.2.0-*.jar`, `jave-nativebin-win64-4.2.0-*.jar` (~37.7 MB)
and the SLF4J jars into `composeApp/build/compose/binaries/main/app/BeyGram-KMP/app/`. The jlink
runtime already includes `java.desktop` (Java Sound); JAVE runs FFmpeg as an external process, so
no extra JDK module or JNA native is needed. The packaged executable launches with a cleared
`JAVA_HOME`/restricted `PATH` (`--smoke`); first playback extracts FFmpeg from the bundled jar.
JNA is no longer in the distribution.

## Limitations and risks

- **Licensing**: JAVE 4.2.0 is GPL-3.0 and its bundled FFmpeg build is GPL-3.0. Adding them makes
  the distributed application subject to GPLv3 obligations (source availability, notices, etc.)
  unless replaced by an LGPL-compatible FFmpeg build or another decoder. Confirm this with the
  project owner before a public release.
- **Bundle size / first-use extraction**: Windows adds ~38 MB to the app image and extracts ~103 MB
  to `%TEMP%\jave` on first decode. JAVE caches that extracted executable; it is not removed on exit.
- **Host-specific native jar**: only the build host's OS/architecture decoder is bundled. Build each
  platform on its own runner (or change classifiers). A build without a matching native jar falls
  back to the WAV-only `JvmClipDeck` (`supportsCatalogStreams = false`).
- **Seeking and volume**: `MusicDeck.seekTo` restarts the decoder at the target timestamp (`-ss`
  input option) and keeps the original duration; output gain is applied to PCM before the sink.
  The mini-player and full-screen player expose interactive seek, Previous/Next, shuffle/repeat,
  queue, like and desktop volume controls. Resume after EOF still restarts from the beginning.
- **Pause holds the network/process**: long pauses on remote HLS/MP3 can outlive server timeouts;
  the next decoder error surfaces through `snapshot()` and stops playback.
- Protected streams and non-HTTP(S) schemes are rejected. Custom HTTP headers/Referer for catalog
  streams are not supported (same as the previous VLC backend).
- `MusicCatalogPanel` still contains the old "Local PCM WAV files are supported on desktop" hint;
  updating that text belongs to the catalog UI owner.
