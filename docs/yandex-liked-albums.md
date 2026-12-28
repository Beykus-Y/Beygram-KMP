# Яндекс Музыка: альбомы в стабильной версии

Read-only эталон `Beykus-Y/BeyGram@776251b25e893456757954c0369eefd44b9913b8`:
`YandexMusicHost.kt` (library, lines 281–299, 796–833, album cards 1634–1665),
`YandexCollectionScreen.kt` (albumDetails lines 249–262),
`YandexMusicProvider.kt` (likedAlbums/albumDetails lines 559–566) and
`YandexApi.kt` (liked albums and album details, lines 374–403).
Stable does expose the liked albums collection and the track overflow's album
navigation. Search sections, artist pages, extra filtering/collection writes
are gated DEV in this source; they are outside this parity slice.

- Reads the viewer's album library using GET `/users/{uid}/likes/albums?rich=true`,
  supports native wrapped/direct rows, rejects unsafe IDs and avoids duplicate
  cards. Missing/invalid/error states do not masquerade as an empty collection.
- Opens GET `/albums/{id}/with-tracks`; the response must identify that album.
  Keeps native volume order and duplicates, skips unavailable and malformed
  tracks, reads actual title, artwork, year, artists, genre, labels and track
  count when supplied. Existing authenticated player and queue are reused; a
  catalogue read does not resolve or download audio. The current view is
  flattened in authored order (individual disc headings are not implemented).
  Duplicate tracks are distinct queue occurrences; selection/highlighting uses
  the explicit index and exact live queue identity, not only provider track ID.
  Wholly malformed nonempty volumes fail explicitly; valid empty/unavailable
  volumes remain empty and valid mixed rows retain authored order.
- Current library authority (generation, verified viewer UID, reload
  revision), page ticket, source shelf/search membership and current panel
  scope fence callbacks. Opening another collection or Back cancels the last
  request. Search-driven album action only appears for positively
  owner-bound results of the current query, and is invalidated on change.
- The compact shelf uses two columns, wide layout a horizontal shelf.
  Read-only bounds: 256 album rows, 64 volumes, 512 track rows, existing
  transport response budget. Oversized responses fail explicitly.
- Regression tests: `YandexLibraryTest.stableLikedAlbumsAndNativeDiscVolumesUseExactCatalogPaths`
  exercises mock HTTP paths, OAuth, identity, authored volume order, invalid
  and unavailable rows; `YandexMusicPanelTest.likedAlbumsAndSearchTrackOpenExactCollectionsWithoutLatePageReplacement`
  exercises actual Compose shelf and search navigation, Back, delayed
  cancelled result, malformed response recovery and no audio download.
  `albumOccurrencesUseExactIndexQueueIdentityAndRetireLateResolutionOnBackOrLogout`
  exercises duplicate indices, exact toggle, another album with the same ID,
  stale callbacks/late resolution using a synthetic in-memory deck (no audio
  bytes fetched or played). Run existing music-core and Compose
  Desktop tests on CI. No live provider credentials, physical-device playback,
  official Android UI pixel parity or full catalogue claim. 
