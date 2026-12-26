# M-37 renderer allocation and chat coexistence proof

Status: **measurement pending**. Do not report a performance improvement until the paired proof actually runs successfully and the raw XML and summary are available. The [first hosted proof](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51972552905) stopped before rendering at standalone ImageBitmap creation (Skiko platform registration); no A/B measurements were produced.

## Renderer allocation A/B

Run on a supported Linux test machine or a single GitHub Actions runner (not the production panel), with JDK 21, Python 3, Git, the full two commit objects and the pinned Gradle dependencies. From the checkout containing this harness:

```bash
bash scripts/measure-m37.sh
```

Optional: pass an existing output directory as argument, or set `M37_GRADLE_OFFLINE=1` when the required Gradle cache is ready.

- A = exact PR #42 original head `87f676190d1907b9180fb902da999f105c0e4de9`: `drawLayers` constructs the layer index and each ancestor chain while drawing frames and precompositions.
- B = merged Stage 0 main `7fcdc9d8f1172d486bff44b2d411e8ac573f9f28`: the parsed animation prepares layer/ancestor relationships once; drawing still allocates other objects and also bounds malformed recursive graphs.
- The script creates an isolated detached B worktree, retrieves exact A engine source into the generated test-only package (package declaration is the only change), then compiles both complete engine implementations against the **same B dependency set**. It disables the Gradle build cache for this fresh detached worktree and writes XML to a unique result directory, so cached test XML cannot be accepted as a fresh measurement. It does not modify any existing branch, replace dependencies, publish or open a PR.
- The isolated JDK test explicitly registers the real Skiko Compose implementation before creating graphics primitives, following the [Compose Skiko primitive-test initialization](https://github.com/JetBrains/compose-multiplatform-core/blob/jb-main/compose/ui/ui-skiko/src/nonAndroidTest/kotlin/androidx/compose/ui/text/SkikoComposeTestBase.kt). One JDK 21/Skia raster canvas, one thread and an original 192×192 geometric Lottie fixture: 8 shape layers under nested parent chains, repeated precompositions and moving transforms. Five exact A/B raster frame comparisons must agree pixel-for-pixel and the fixture must visibly animate.
- Warm each variant 480 frames; five ABBA blocks, 180 frames per batch. Java ThreadMXBean reports allocation bytes of this thread only. Wall time is batch elapsed time, not individual device frame latency. Parsing, printing and pixel readback are outside the measured batches.
- Report median and min/max of batch-normalized bytes/frame and ns/frame, worst within-block A/A spread; flag clear allocation gain only if greater than max(10%, twice A/A spread). Wall-time regression signal uses max(5%, twice time A/A spread). These are not measurements of native Skia allocation, total memory, actual device FPS or user-visible latency.
- Preserve the generated local `source-proof.txt`, `allocation.xml`, `summary.txt`, and `exit-status.txt` as evidence. On Gradle failure the script preserves the exact fixture XML if produced, logs Gradle/tee statuses, and returns the failing exit code without computing a summary. A failed/missing report is not a zero or a success. The optional proof is separate from required default tests and does not skip existing tests.

## Simultaneous chat and local decoded audio

In the candidate checkout (not the detached B renderer-only tree), run:

```bash
./gradlew :composeApp:desktopTest --tests '*ChatMusicCoexistenceTest'
```

This regular desktop regression exercises actual `ChatWorkspace`, composer, TGS renderer and music dock with `MusicSession` and packaged FFmpeg; a generated one-frequency PCM WAV (no copyrighted music or external provider) is decoded and sent to the real-time paced test sink. Check sticker motion, user send, incoming-message rendering, switching two chats, retained player and positively advancing decoded PCM and clock. The sink is not a physical audio output and the chat backend uses synthetic data. Existing raw TGS decode and hidden-render pause tests remain unchanged.

The [first full desktop CI](https://github.com/Beykus-Y/Beygram-KMP/actions/runs/51972552759) timed out on both Linux and Windows inside composeApp:desktopTest after compilation; the failing class was not recorded. The animated-chat proof now sets its manual Compose clock before mounting, verifies actual colored sticker pixels and real PCM, and unmounts/stops playback explicitly. Each new synthetic test has a 120-second upper bound. The existing Windows/Linux jobs run these six methods as a bounded isolated preflight (five M-34 panels across all three styles, one coexistence test), save their exact fresh XML and exit status before the full unfiltered suite, and require **both** results to pass. Scoped test phase/start/end logging identifies the stalled phase without logging provider or user data.

The test reports continued positive decoded output and clock progress after chat interactions. It does not measure uninterrupted PCM delivery, zero restarts or dropouts, physical audio, network/session safety, full App navigation latency, or a before/after speedup. Run the existing full Desktop CI (Windows/Linux), alongside the isolated A/B proof. Do not merge on a fabricated metric or absent frame/PCM evidence.
