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

## Report a regression

Open a bug with baseline/candidate revisions, reproduction steps, device details, workload/data size, repeated comparable results and sanitized evidence. State whether it reproduces in debug and release-like builds, with media/blur enabled and after background restoration. Explain any missing comparison or trace coverage. A fix should preserve authorization, notification delivery, permissions and rich message behavior.
