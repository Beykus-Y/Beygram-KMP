# Desktop inline video notes (M-22, partial)

This is the bounded Desktop playback path for **downloaded, permitted Telegram video notes**.
It does not add a generic video player, stream remote URLs, implement seeking/recording, or
make iOS video playback available.

- The existing design-ui coordinator owns actual play intent, play/pause, last-download
  ownership, and audio arbitration with the shared chat/music workspace.
- Real local MP4 decoding uses the **same pinned JAVE 4.2.0 packaging dependency (bundled FFmpeg)**
  as Desktop music; no PATH lookup, new FFmpeg distribution, VLC, or third-party audio engine.
- The decoder consumes the account-validated local file (≤32 MiB), does not persist decoded
  frames or another input copy, forces MOV/MP4 detection, limits pixel allocations, disables
  MOV external data references, only allows the file input protocol, and clears unnecessary
  subprocess environment variables. Diagnostic paths and FFmpeg metadata are not logged.
- One BMP frame (320×320, 25 FPS, fixed 307,254 bytes) is consumed at a time; an upcoming
  frame and the current displayed image are the only frame buffers retained by the application.
  The native pipe supplies backpressure when paused.
- PCM is decoded once for a **maximum two-minute note** (≤23,040,000 bytes of 48 kHz stereo
  signed 16-bit PCM passed to Clip, plus transient buffer/Java Sound copies). To handle AAC
  tail padding at a declared duration of exactly 120 s, a clean native decode may read one
  extra 1024-sample PCM frame (4096 bytes) and trim it to the same hard Clip cap. Unknown
  durations and longer/mislabelled audio streams cannot use a larger allowance; the video
  cap of 3000 actual frames remains independent. Actual Java Sound Clip position
  governs the video, with stale frames dropped when needed. A truly audio-less MP4 paces
  decoded frames with a monotonic clock, retaining and re-anchoring to the actual presented
  frame after a decoder/renderer stall rather than dropping all late frames. The same applies
  to a real end-of-audio tail, where no external audio master remains. Missing/failed audio device or failed PCM decode
  reports a playback error rather than simulating audio. A longer declared clip is explicitly
  marked unavailable before full-file download; an untrusted longer stream also fails at
  the decoder cap. Long experimental recording/playback in Android is not Desktop parity yet.
- Cancellation destroys the owned subprocess; IO cleanup closes streams/Clip and reaps it.
  The video read deadline is 10 s, audio decode deadline 30 s, and a real audio clock stall
  is reported after 4 s without progress. No background playback after disposing the note.

## Validation scope

Synthetic only: `design-ui/src/desktopTest/resources/video-note/` documents the red/blue
frame/tone fixture. The Java decoder class was compiled independently with the installed
OpenJDK 21 compiler module and exercised with **local system FFmpeg 7.1.6**: 100 confirmed
frames each for tone/silent variants (50 red + 50 blue), 770,048 decoded PCM bytes for
the 4 s clip (AAC padding, peak 3637), malformed/truncated/oversized rejection and child
cleanup after cancellation/EOF. After restoring the isolated candidate from the current
reviewed PR base, the exact fixtures produced the same 200 confirmed frames and PCM peak.
A genuinely stalled process timed out and was reaped in 155 ms (150 ms test deadline).
The system FFmpeg decode of a 120 s 44.1 kHz AAC input emitted 23,040,140 bytes before
the corrected bounded tail handling; the actual Java decoder then supplied exactly
23,040,000 bytes. It rejected the padded 120 s clip with unknown duration, the 121 s clip
mislabelled as 120 s, and the 121 s declared duration. The standalone proof exited 0 in
12.101 s on Linux; the child resource-counter peak RSS was 185,088 KiB (not concurrent
whole-tree RAM). This is real decoder evidence, **not** Gradle, bundled JAVE, physical
audio-device or Compose renderer verification.

The existing native voice workflow is extended to run `DesktopVideoNotePlaybackTest`
under the same Windows/Linux runner configurations. Required before acceptance:
bundled native byte/frame tests and silent-red/blue Compose playback on Windows and Linux;
actual Java Sound Clip playback on a configured mixer; pause/resume, position freeze,
one read marker and coordinator focus release on natural EOF (separate from explicit
arbiter cancellation); process stall/cancel cleanup and real 120/121-second AAC boundary.
Windows hosts without a mixer report the explicitly skipped audio-device UI test, not
successful sound. Physical Telegram account/camera, iOS, long recording, advanced
seek/scrubbing and device audio-quality/performance are not verified. Do not mark the
entire M-22 closed.

### CI5 and the silent-video timing follow-up

Native voice workflow [51933935318](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51933935318)
passed on Windows and Linux for head `8d2e46a`. Native report artifacts: Windows
[17906657392](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51933935318/artifacts/17906657392),
six video tests passed, two skipped (POSIX stall fixture and Java Sound mixer unavailable);
Linux [17906217968](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51933935318/artifacts/17906217968),
eight video tests passed, including the actual configured Java Sound Clip path. The Windows
voice suite passed three tests and skipped the audio-device UI test; the Linux voice suite
passed four. This is native Linux mixer / Windows decode and silent rendering evidence,
not a physical Windows audio-device claim.

The broad Windows KMP job
[160569033604](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51933935300/job/160569033604)
on that same head failed both silent-video UI cases with Compose timeouts. Its failed test
XML was not uploaded, so the exact wait condition cannot be established from the available
stack summary alone. Independently of the timeout, applying an audio-master late-frame
drop policy to a silent stream can starve real frame presentation after a slow decoder
or UI stall. The follow-up retains silent frames and re-anchors only after real frame
presentation; the native audio-master drop behavior is unchanged. The new deterministic
frame-decision assertion and existing silent real-native test with a 300 ms dispatcher
stall, named wait conditions and unchanged timeout bounds require CI verification.
