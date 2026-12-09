# Performance

Performance changes need comparable measurements; successful compilation does not establish a speedup. Historical evidence lives in [motion measurements](docs/MOTION_PERFORMANCE.md) and the [December 2 report](docs/performance/2026-12-02/REPORT.md). These are workload-specific snapshots, not current whole-app guarantees.

## Areas to watch

- Chat bursts: preserve TDLib update ordering, row identity, coalescing and existing position ordering; avoid repeated full sorting.
- DefaultCore: its extra list projections must remain shared, bounded by the source data and free from a second transport subscription. Profile large account lists before expanding this path.
- Conversation history: preserve the bounded loaded window, stable keys, paging anchors and pending-send reconciliation.
- Stickers, GIFs and media: retain visibility/focus cancellation, bounded decoder/player concurrency, sampled images and bounded caches. Do not decode invisible media.
- Blur, overlay transitions and gesture animations: monitor UI/RenderThread cost at the device's actual refresh rate and when several windows are active.
- Background behavior: measure push delivery, reconnects, battery and process restoration without suspending existing synchronization when UI subscribers disappear.
- Builds: native preparation is expensive and separate. Gradle verifies native checksums each build and regenerates sensitive local configuration without caching it. Do not remove integrity checks or cache credential-bearing assets for speed.

## Profiling workflow

1. Record baseline and candidate commits, device/Android version, refresh rate, build type, dataset size, network state, thermal state and animation/appearance settings. Use sanitized fixtures or your own test account.
2. Install in place with a compatible signing key. Keep the same native libraries and data between runs. Distinguish cold launch, warm launch, empty fixture lists and large live lists.
3. In Android Studio Profiler inspect CPU/system traces, memory and allocations for a defined workload: chat scrolling, message bursts, old-history paging, sticker/GIF panel, media playback, overlay transitions or background/resume.
4. Capture Android system traces/Perfetto and inspect FrameTimeline, Main and RenderThread. A simple additional sample is `adb shell dumpsys gfxinfo com.vector.messenger framestats`; reset statistics before each comparable trial with `adb shell dumpsys gfxinfo com.vector.messenger reset`. These statistics do not cover every separate surface equally.
5. Repeat trials on the same device, then include a weaker device as well as a flagship. Report frame count, frame-time percentiles, deadline misses, memory/GC and workload duration. Raw recomposition counts or average FPS alone are insufficient.
6. Sanitize captures before sharing. Traces, heap dumps, screenshots and bugreports may contain private content or paths. Large/raw captures belong in ignored `artifacts/`; preserve small reviewed aggregate results under `docs/performance/` with an explanation.

Use release-like builds for product conclusions, but do not change production signing or package settings just to collect a trace. Existing debug diagnostics can help localize issues; record their overhead and avoid comparing different instrumentation levels.

## Repeatable Windows runs

Build the profileable APK and independent test APK:

```powershell
.\gradlew.bat :app:assembleBenchmark :macrobenchmark:assembleBenchmark
```

The benchmark app is non-debuggable and uses release settings, debug signing and the existing application ID. It includes a shell-only fixture activity. The regular release build does not expose that activity. Install with `adb install -r` only when signatures match. If Android rejects the update, keep the installed application and use a separate test device with a compatible build.

```powershell
adb -s SERIAL install -r app\build\outputs\apk\benchmark\app-benchmark.apk
adb -s SERIAL install -r macrobenchmark\build\outputs\apk\benchmark\macrobenchmark-benchmark.apk
.\scripts\Measure-AndroidPerformance.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\baseline
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\baseline-hwui
```

Use the same commands and a new output directory after installing the candidate. Keep the device unlocked, match display mode and thermal conditions, and use the same ART compilation state on both passes. The runner uses `CompilationMode.Ignore` to avoid resetting profiles or reinstalling the target. For a single Macrobenchmark scenario, pass `-Method conversation1000`. Use `-DryRun` to check selectors and test setup without reporting performance values.

The Macrobenchmark runner exercises fixture cold and warm starts, list and conversation scrolling, repeated navigation, both composers, the keyboard, synthetic arrivals and pagination, photos, stickers and GIFs, the media viewer, context menus, the sticky appearance preview, and sustained scrolling. On devices that block injected input, the HWUI script runs three cold launches per screen followed by eight identical scroll animations inside the actual lazy lists. It verifies completion before accepting a trial. These programmatic scrolls measure rendering and layout; they do not measure touch or IME latency.

For baseline profile collection, use `Measure-AndroidPerformance.ps1 -GenerateProfile` on a dedicated Android 13+ test device. Review the generated rules before bundling them in `app/src/main/baseline-prof.txt`. Compilation may affect subsequent timing, so collect profiles after the matched comparison. Existing R8 and JNI rules are shared with the release variant.

## POCO X6 Pro comparison

Measured December 9, 2026 on a POCO X6 Pro (2311DRK48G), Android 15, with a 1220 × 2712 display reporting 120 Hz and thermal status 0 at the start of both passes. The nominal frame budget was 8.33 ms. The two APKs were non-debuggable and shell-profileable. Android's installed ART state was left in place. Each run used a new process and eight 250 ms programmatic scrolls in the real lists. Three runs per screen, baseline first. The comparison does not control persistent shader caches or software state after each package update.

| Metric | Baseline | Candidate | Relative change |
|---|---:|---:|---:|
| 500-chat list, Android janky frames pooled across runs | 31 / 711 (4.36%) | 27 / 708 (3.81%) | 12.5% fewer |
| Chat list frame time, median run P95 | 10 ms | 10 ms | 0% |
| 1,000-message conversation, Android janky frames pooled across runs | 24 / 709 (3.39%) | 22 / 716 (3.07%) | 9.2% fewer |
| Conversation frame time, median run P95 | 11 ms | 12 ms | 9.1% higher |
| Cold launch to Chats fixture, median `am start -W` TotalTime | 411 ms | 361 ms | 12.2% lower |
| Cold launch to conversation fixture, median TotalTime | 856 ms | 491 ms | 42.6% lower |
| Memory after conversation, single PSS snapshot | 168,844 KiB | 181,398 KiB | 7.4% higher |

These are small, sequential samples. The first Chats launch after installation went from 1,050 ms to 1,884 ms. Startup ranges overlapped and scroll P95 did not improve overall, so the data does not establish a general startup or smoothness win. The PSS values are single snapshots and cannot establish memory growth or a leak. Raw timing summaries are under `artifacts/performance/baseline-hwui` and `artifacts/performance/candidate-hwui`.

The audit found repeated visibility scans per scroll frame, message-window sorting when IDs changed, repeated creation of backdrop effects and animated library sizes that remeasured media grids. The comparison measures the combined changes and cannot isolate how much each cost. The candidate consolidates visibility work in `ConversationScreen.kt`, retains sorted keys in `SessionChatRepository.kt`, quantizes and reuses backdrop effects and transforms fixed-size workspaces in `DefaultFloatingDialog.kt`. `DeviceMotion.kt` selects lighter effects using resource and display budget signals, with a frame-based GPU fallback for sustained misses. It uses no model or chipset rule and does not change the display refresh rate.

Verification: the optimized APK and Macrobenchmark runner built. All 26 focused tests passed, including 14 messaging repository tests and 12 scroll, personalization and interaction tests. The optimized APK installed in place on the POCO. HyperOS rejected injected input and returned `INSTALL_FAILED_USER_RESTRICTED` when installing the separate runner. The in-app HWUI driver completed without injected input. The full Macrobenchmark and stress suite, production Baseline Profile generation, CPU and GC comparisons, and functional verification of real Telegram, calling, notifications and media sessions remain pending. A representative lower-end device was not available.

## Snapdragon and Adreno follow-up

The same APK and graphics-budget policy apply across Adreno and Mali. The existing display and GPU deadline signals drive quality decisions. There is no processor-brand rule or refresh-rate override.

- Image wallpaper draws skip the covered color fill and the dim pass when dimming is zero. Reduced quality caches a smaller photo texture separately. The existing wallpaper blur now uses sliding channel sums with the same edge handling and pass count. Work is linear in pixel count and the mutable decode buffer is reused for the final bitmap.
- Sticker vectors, video stickers, GIFs, and looping video share two playback slots in reduced quality. Waiting items keep their poster where available and do not hold a playback decoder. Full quality preserves the existing native sticker and video limits, with separate bounds for animated-image decoding and playback.
- The same portrait fixture driver works without touch injection. Choose the same scenes, durations, display and thermal conditions for each device. The scripted scrolls measure rendering and layout; use the Macrobenchmark runner for gestures, keyboard latency and startup-mode comparisons.

```powershell
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\device-short
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\device-5m -Scenarios photos -Iterations 1 -DurationMinutes 5
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\device-15m -Scenarios animations -Iterations 1 -DurationMinutes 15
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\device-30m -Scenarios conversation -Iterations 1 -DurationMinutes 30
```

Duration values are per scenario and iteration. Sustained runs log cumulative HWUI frame and GPU percentiles when available, CPU snapshots, PSS and RSS, thermal status, and fixture-process ART garbage collection counters. Compare the sampled trends as well as the final totals.

## Deep performance pass on the Galaxy S25

The matched short runs were on an SM-S9310 with Snapdragon SM8750 and Adreno 830, Android 16, 1080 × 2340 and a reported 120 Hz display mode. Both APKs were non-debuggable and profileable. The archived cross-GPU APK ran first. Each data point below is the median of three process-cold runs unless stated otherwise. The scroll driver uses eight 250 ms scrolls in the real lists with stable synthetic data. HWUI percentiles and Android-classified jank are distinct measures.

| Short synthetic workload | Before | After | Change |
|---|---:|---:|---:|
| 500-chat list P95 frame time | 8 ms | 9 ms | 1 ms higher |
| 500-chat list jank, pooled | 0 / 1,426 | 2 / 1,387 | 0.14 percentage points higher |
| 1,000-message conversation P95 frame time | 14 ms | 13 ms | 7.1% lower |
| 1,000-message conversation P99 frame time | 18 ms | 17 ms | 5.6% lower |
| 1,000-message conversation jank, pooled | 1 / 1,385 | 3 / 1,366 | 0.15 percentage points higher |
| Cold launch to Chats fixture | 142 ms | 159 ms | 17 ms higher |
| Cold launch to conversation fixture | 181 ms | 184 ms | 3 ms higher |
| Post-conversation PSS, one snapshot | 208,571 KiB | 177,029 KiB | 15.1% lower in this sample |

These runs did not reproduce sustained application-wide lag. The comparison script flagged none of the short-run deltas against its review bands. Those bands require three matched trials and flag changes exceeding 20% and an absolute floor. They are triage thresholds, and the pooled jank percentages do not imply that individual frames stayed within 8.33 ms. The single PSS sample is insufficient to establish memory growth or a memory improvement.

On the candidate, independently switching off composer blur reduced conversation P95 from 13 to 11 ms. Static Aurora and the synthetic gradient wallpaper each measured 15 ms. The lower-transparency setting measured 14 ms. Static Aurora also changed the number of frames emitted, so its jank percentage is not directly comparable to the moving variant. The sample supports composer blur as an ongoing cost, not a diagnosis of every lag report.

The Galaxy also ran five gesture-driven AndroidX Macrobenchmark iterations per APK with `CompilationMode.Ignore` and thermal status 0 at the start. Positive frame overrun means the frame exceeded its Android deadline.

| Gesture scroll metric | Archived baseline | One fewer compositing buffer | Smaller blur target, reverted |
|---|---:|---:|---:|
| Frame duration CPU P50 | 6.26 ms | 6.41 ms | 6.35 ms |
| Frame duration CPU P90 | 10.81 ms | 11.37 ms | 11.39 ms |
| Frame duration CPU P95 | 12.50 ms | 13.27 ms | 13.85 ms |
| Frame duration CPU P99 | 15.95 ms | 17.09 ms | 18.36 ms |
| Deadline overrun P50 | +3.31 ms | +3.70 ms | +3.54 ms |
| Deadline overrun P90 | +8.12 ms | +8.29 ms | +8.70 ms |
| Deadline overrun P95 | +9.75 ms | +9.71 ms | +10.87 ms |
| Deadline overrun P99 | +13.73 ms | +13.84 ms | +15.76 ms |

The one-buffer change improved scripted scroll P95 but did not improve gesture P95 overrun meaningfully. The smaller target experiment made overruns worse and was reverted. In the gesture traces, median main-thread CPU was 1,947 → 2,033 ms and median RenderThread CPU was 1,633 → 1,722 ms for the first two builds. The traces show that the remaining cost is split between main and renderer work. They do not establish that blur alone caused the gesture stalls. Per-iteration traces and summaries are under `artifacts/performance/deep-s25-macro-baseline`, `deep-s25-macro-conversation` and `deep-s25-macro-final` (the reverted smaller-target experiment).

`ComposerBackdrop.kt` removes one intermediate compositing target while retaining the two complementary fade weights. The scene is recorded as reusable drawing commands. The hardware blur and alpha composition are restricted to the strip around the input. `ConversationScreen.kt` stops restarting selection cleanup on content-only changes. `NowPlaying.kt` keeps playback position reads in the progress control, and `MediaImages.kt`, `MediaViewer.kt`, and `ExpressionMedia.kt` reuse decoded bitmap wrappers. The cross-GPU wallpaper and playback budget changes are included. No native libraries or release shrinking configuration changed.

The baseline and candidate system traces are in `artifacts/performance/default-deep-s25-baseline.perfetto-trace` and `artifacts/performance/default-deep-s25-candidate.perfetto-trace`. The baseline showed 3,442 ms of RenderThread CPU against 656 ms of main-thread CPU over its capture. The two captures contain different numbers of frames and different startup/idle spans, so totals alone do not quantify a speedup. `scripts/Summarize-DefaultTrace.py` extracts app CPU and graphics slices using the Perfetto Python package.

```powershell
.\gradlew.bat :app:assembleBenchmark :macrobenchmark:assembleBenchmark
.\scripts\Measure-AndroidPerformance.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\s25-gesture -Method conversation1000
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\s25-blur-off -Scenarios conversation -Effect composer-blur-off
.\scripts\Measure-FixtureHwui.ps1 -Serial SERIAL -OutputDirectory artifacts\performance\s25-idle -Scenarios idle -Iterations 1 -DurationMinutes 5
python scripts/Compare-FixturePerformance.py artifacts/performance/deep-s25-baseline/hwui.json artifacts/performance/deep-s25-candidate/hwui.json --check
```

The expanded suite adds 1,000 chats, 5,000 available messages, and a 50,000-message pagination source that generates 40 at a time and retains at most 1,000 loaded messages. The runner also offers sustained arrivals, multiline typing, 50 keyboard cycles, 50 context menu cycles and 100 conversation navigation cycles. Photo, animated media and media viewer scenarios remain available from the previous suite.

### Idle rendering

The five-minute Galaxy idle fixture ran without injected input. Before the Aurora change, the window kept rendering near its display rate even when the scene was idle. `AuroraField.kt` and `DefaultTheme.kt` now retain the color field at its last position after roughly four seconds without pointer input. Input resumes drift from that position. Active motion uses the Compose frame clock and system animation scale.

| Five-minute idle metric | Before parking Aurora | Aurora parks when idle |
|---|---:|---:|
| HWUI frames rendered | 36,285 | 1,345 |
| Deadline misses | 8 | 6 |
| ART GC events | 9 | 9 |
| Cumulative GC time | 253 ms | 241 ms |
| Post-run PSS | 170,551 KiB | 145,650 KiB |
| Post-run swap PSS | 54 KiB | 11,049 KiB |

This was one same-device comparison with thermal status 0 throughout. The 96.3% reduction is in idle frames rendered, not a measured reduction in energy use or gesture latency. Some frames still arrived late in the candidate idle window. The memory snapshots differ in resident and swapped memory and do not establish a leak outcome. Logs are in `artifacts/performance/deep-s25-idle` and `artifacts/performance/deep-s25-idle-after`.

The final idle-aware APK also completed five gesture-scroll iterations. CPU frame time P50/P90/P95/P99 was **6.61 / 11.49 / 13.33 / 17.09 ms**. Deadline overrun P50/P90/P95/P99 was **+4.32 / +8.97 / +10.88 / +14.48 ms**. Compared with the archived baseline's +9.75 ms P95, the final build's touch-scroll P95 overrun was 1.13 ms higher. Idle work fell substantially, while the touch-scroll timing problem remains. The final gesture output and five traces are in `artifacts/performance/deep-s25-aurora-gesture`.

The final profileable APK is `artifacts/performance/default-deep-final.apk`. Its Gradle build, release lint checks and the separate Macrobenchmark APK build passed. Existing focused tests reported 26 passes across messaging, personalization and interaction. The larger gesture cycles, 30-minute stress run, media and wallpaper comparisons, real Telegram with calls and notifications, and an equivalent MediaTek device pass are still unverified in this round.

The Galaxy completed the profile collection test and exported a 25,728-rule synthetic startup profile under `artifacts/performance/deep-s25-profile`. It is kept as a candidate artifact. It was generated after the measurements and is not bundled into the measured APK. Review and test its startup coverage using the normal launcher before shipping it.

## Report a regression

Open a bug with baseline/candidate revisions, reproduction steps, device details, workload/data size, repeated comparable results and sanitized evidence. State whether it reproduces in debug and release-like builds, with media/blur enabled and after background restoration. Explain any missing comparison or trace coverage. A fix should preserve authorization, notification delivery, permissions and rich message behavior.
