# Compact music presentation (Android reference 0.0.9.0)

This is a **presentation adaptation**, not completion of Simple/Advanced Music or a new provider integration.

## Reference and scope

Read-only Android revision `776251b25e893456757954c0369eefd44b9913b8`:
- [Original music screenshot artifact](https://github.com/Beykus-Y/BeyGram/actions/runs/50903413908/artifacts/17482683031): `music_home_Default_dark.png` and `music_home_LiquidGlass_dark.png` (360×760dp, xhdpi) show a plain screen, pill search, one soft segmented source bar, grouped rounded cards with clear title hierarchy. The fixture is a real component screenshot, **not** a logged-in live music screen.
- [MusicHomeScreenshotTest](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/test/java/com/beykus/beygram/ui/screenshots/MusicHomeScreenshotTest.kt), [SimpleMusicHome](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/music/SimpleMusicHome.kt#L67-L265): pinned header and viewport, discovery tile rather than oversized hero, short actions, bottom player.
- [NowPlayingBar](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/playback/NowPlayingBar.kt): separate artwork/title/artist, optional Next, play/pause, stop; title area opens full player and bottom bar yields to IME.

KMP reference `20f224db7d23aad644d1555f0e965380321541d7`: actual
[Android music proof](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/52045474003/artifacts/17949314495) captures the previous *chat* music dock, not the music-home screen. Original/KMP fixtures differ; the library visual comparison uses exact KMP source rather than pretending these are equivalent before/after frames.

## Actual compact changes

- Below the existing 880dp safe-content workspace breakpoint, centered 19sp header, 48dp back target, flat screen and compact labelled local-file/diagnostic-demo shortcuts. No false favorites/recommendations/Telegram library tiles.
- The real Yandex/SoundCloud tabs share one soft segmented surface, using current theme ink; the same selected-provider state and panel remain composed on resize.
- Authorized Yandex search and its real results are presented before discovery on compact, with a pill input, IME/keyboard/click submit and clear. The existing radio start, pause/resume, settings, logout, playlist and like handlers are unchanged; discovery now uses the original-style soft wave tile, not a gradient billboard. SoundCloud gets the same real search input with its existing validation and resolver, without the giant orange banner. No added provider, authorization or network behavior.
- When a track is active, one compact bottom dock opens the existing full player route, exposes play/pause, stop, and Next only when available, and uses the existing artwork cache. It does not own another playback session. IME hides the dock, not playback. The desktop 880dp+ library/header/provider layout remains the existing one.
- This explicitly leaves original Telegram library, favorites/history/downloads/artist recommendations, complete Simple/Advanced modes, original full player visuals, chat mini-player variants, physical testing and complete design parity for other tasks.

## Verification

New `CompactMusicHomeTest` exercises actual common compact rendering/wide fallback, Yandex endpoints with a synthetic MockEngine, wave primary/settings and search/clear callbacks; it also exercises the existing session controls (fake deck) and route callback. The native Android smoke test now captures real app music-home frames (anonymous SoundCloud empty screen, then the existing original fixture demo with mini-player), while retaining the existing native playback/pause/resume proof. No provider credentials or real music/account are required. The screenshots are exported by the existing music-playback workflow; **pending exact CI**, not physical results.
