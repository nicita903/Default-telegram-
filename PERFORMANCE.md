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

## Report a regression

Open a bug with baseline/candidate revisions, reproduction steps, device details, workload/data size, repeated comparable results and sanitized evidence. State whether it reproduces in debug and release-like builds, with media/blur enabled and after background restoration. Explain any missing comparison or trace coverage. A fix should preserve authorization, notification delivery, permissions and rich message behavior.
