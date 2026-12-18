# Shared chat media

Android and Windows/JVM show chat avatars (initials when not available), photo thumbnails and a full-screen photo view, plus voice/audio/document cards with download state. Click the photo to view it. Spoilers do not load a preview; the viewer requires an explicit reveal. A voice or audio download is not playback. In this slice iOS displays the media summaries without downloading files.

TDLib requests are isolated to the application's own account storage, coalesced by file, and limited to four concurrent transfers. Automatic previews are low priority and capped at 2 MiB; explicit photos at 8 MiB, documents and audio at 32 MiB. Unknown sizes are still bounded by the native offset/limit and by local file length; decoder dimensions/pixel count are checked separately. Cancel or close stops the transfer once no consumer remains. The private cache contains no exported paths or links. Secret, protected, ephemeral and unverified media are not downloaded. In-flight views and cached grants are revoked when content is known to have changed, been deleted, or become inaccessible.

CI installs/opens the ordinary app without an account. It additionally runs a typed TDLib protocol fixture and offline UI fixtures with generated images and download progress. This does not establish real catalogue/network performance, delivery or physical-device acceptance.
