# Shared chat media

Android and Windows/JVM show chat avatars (initials when not available), photo thumbnails and a full-screen photo view, plus voice/audio/document cards with download state. Click the photo to view it. Spoilers do not load a preview; the viewer requires an explicit reveal. A voice or audio download is not playback. In this slice iOS displays the media summaries without downloading files.

TDLib requests are isolated to the application's own account storage, coalesced by file, and limited to four concurrent transfers. Automatic previews are low priority and capped at 2 MiB; explicit photos at 8 MiB, documents and audio at 32 MiB. Unknown sizes are still bounded by the native offset/limit and by local file length; decoder dimensions/pixel count are checked separately. Cancel or close stops the transfer once no consumer remains. The private cache contains no exported paths or links. Secret, protected, ephemeral and unverified media are not downloaded. In-flight views and cached grants are revoked when content is known to have changed, been deleted, or become inaccessible.

CI installs/opens the ordinary app without an account. It additionally runs a typed TDLib protocol fixture and offline UI fixtures with generated images and download progress. This does not establish real catalogue/network performance, delivery or physical-device acceptance.


### In-chat voice notes (Android and Desktop)

Voice playback starts only from the Play button of an eligible message. No download on open,
no shared/exported path, no new account/permission. The transfer remains bound to that
message's current authorization, and loses the ability to load or play if access vanishes.
One note at a time; when a note starts it pauses existing music, and opening another chat or
the music route releases the note. Android audio-focus loss/background pauses without auto-resume.
This build plays ordinary Ogg Opus mapping-0 notes (up to 2 MiB / two minutes). Desktop uses
Concentus Opus (BSD 3-Clause) + the installed Java Sound mixer; it does not require VLC, FFmpeg or
a downloaded executable. FFmpeg is only the provenance of the committed original test tone.
No tested iOS voice backend: the existing unsupported-media behavior remains.

Timeline pages request at most 51 native rows, deduplicate around the oldest stable key,
and retain at most 250 messages without silently evicting the displayed newest end in order to
load older ones. Status is marked Read only for server-accepted outgoing messages covered by
TDLib's `lastReadOutboxMessageId`; this never sends a read action. The clock uses local time.

Desktop dependency: Maven Central `io.github.jaredmdobson:concentus:1.0.2` (no JitPack); exact JAR hash and BSD notice are included with the portable image and desktop application JAR. The fixture at `composeApp/src/desktopTest/resources/chat-voice.ogg.b64` contains an original generated 428 Hz, 5.2-second tone, not a user's speech or an online recording.

Voice, music, and the persistent music dock arbitrate playback on the same foreground
dispatcher. A pending voice download is cancelled when leaving the foreground, and the
player repeats native authorization before resume. TDLib is told a voice note was
listened to only after native playback reported positive position; the acknowledgement
never substitutes for playback or changes chat read handling. With no Java Sound mixer,
the Windows CI runner records a specific skipped output test; it still verifies real
Opus decoding to nonzero PCM and starts the extracted portable application.

The 250-row cap stays closed for the rest of the open thread after the cap is first reached. Deleting a retained message therefore cannot skip over rows that were clipped when applying the last page. Reopening begins a fresh bounded timeline.
