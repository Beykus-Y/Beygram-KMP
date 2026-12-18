# BG Media in BeyGram KMP

BeyGram Android ships BG Mix behind a native JNI library (`bgbeat_jni`) from the BG-Media
project. That native renderer is not part of this KMP repository, so KMP ports the deterministic
Kotlin logic and wires it into the shared player session without pretending a native engine exists.

## Ported logic (`music-core`, `BgMedia.kt`)

- `BgMixStatus` / `BgMixDeck` / `BgMixQueueItem` JSON model and the `parseMasterPosition` fast path.
- `nextBgMixTransition` transition-pair tracking (progress never runs backwards, pause carried over,
  back-to-back transitions take a new pair).
- `bgMixDeferredMasterMatches` terminal-action guard.
- `BgMediaEligibility` music/private/growing/missing/format checks and BG Mix WAV/MP3/FLAC rules.
- Queue planning: `bgMixWindowEndExclusive`, `uniqueBgMixQueueIndices`, `bgMixLogicalIndex`,
  `bgMixRetargetPlan`, `bgMixReadyPrefix`, alignment offset/seek formulas, endless-queue waiting
  rule and tempo-prior selection.
- Crossfade ownership/envelope helpers: switch point, progress clamping, equal-power outgoing/incoming
  gains, handoff gains, backward-seek detection, same-release overlap rule.

## Integration with the player session

- `MusicSession` exposes `bgMixEnabled`, `bgMixPreparing`, `bgMixActive`, `bgMixBlockReason` and
  `bgMixTransition`. Every state update feeds the ported `bgMixHandoverBlockReason` gate
  (`enabled`, native availability, eligibility, playing state, seek window, speed, file readiness).
- When a host injects a `BgMixEngine` (see `openBgMix` / `BgMixFactory` in `music-core`), the first
  time a local eligible queue track reaches the `Ready` handover state the session calls
  `prepare(current)` and `enqueue(nextEligible)`; `transitionProgress()` feeds the BG transition line.
- Without a native engine the session reports `NativeUnavailable` instead of simulating audio. The
  full player shows a BG Media chip with the real block reason and allows toggling BG Mix; the
  mini-player shows a `BG` marker while preparing/active, matching the Android reference.
- Queue/edit rules are verified by ported unit tests (`BgMediaTest`, `MusicPlayerSessionTest`).
