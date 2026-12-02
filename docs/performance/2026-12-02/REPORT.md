# Default performance pass — 2 December 2026

Build: `:app:assembleDebug` succeeded on the first attempt; installed in place on the Samsung. No native rebuild, dependency/toolchain change or unrelated test suite. Pre-existing floating-workspace/sticker-memory edits were preserved.

## Evidence and changes

- Chats: `scheduleChats` copied every projected chat whenever its TDLib position differed from the raw model. Projections now retain unchanged row identities, and are invalidated by record/rule/position changes and cleared with the authorization session. Filter work runs on Default, with one query trim per pass. Row keys include the session. Press-color reads occur during drawing.
- Conversations: heterogeneous content types enable appropriate lazy slot reuse; unchanged custom-emoji annotations/inline mappings are remembered. Existing grouping, unread anchoring, visibility reads and auto-scroll rules are unchanged.
- Stickers: the selected page no longer waits for installed/favorite metadata. Existing retained metadata is reused across openings and invalidated by real updates. Raster frame state is read in Canvas drawing rather than composition, with three reused ImageBitmap wrappers. Existing off-Main native decoding, TGS composition cache, original source timing, transparency and bounded playback slots are preserved.
- GIFs: session-owned caches retain saved/search results and grid positions across tab/window changes (eight cached queries). Saved-animation updates invalidate the saved page even while closed. Search refreshes inline-query IDs; current results remain visible during refresh. Grid deduplication is remembered. Existing visibility/focus cancellation and three-player limit remain.
- Emoji: the full Unicode catalog was already loaded once off Main. Its whitespace regex is now reused instead of compiled per line; emoji grids have content types. Existing families/skin tones, selected category, scroll state and composer/IME behavior remain.
- Blur: reuse the same BlurEffect at unchanged radius and derive maximum explicit strength only on changes. Existing blur strength, appearance and nested-window behavior remain; no conversation screenshots/snapshots or opaque replacement.
- Images/memory: avatars and static sticker previews decode for their rendered size. The existing sampled-image LRU uses 1/16 of the VM heap, bounded to 8–24 MiB. No new disk cache. No brand-specific quality reduction or unmeasured animation-concurrency policy was added.
- Diagnostics: debug-only main/floating Window FrameMetrics listeners use worker threads and bounded 2,048-sample rings, with durations, deadline overruns, callback drops and reported refresh rate. Listeners are removed and their threads stopped with their window. No message/account/media-path data is logged.

## Measurements

Samsung Galaxy S25; eight vertical Chats swipes of 250 ms each. HWUI elapsed is `FrameCompleted - IntendedVsync`; it is not an FPS estimate.

| Debug sample | Frames | P50 ms | P90 ms | P95 ms | Recorded deadline misses |
|---|---:|---:|---:|---:|---:|
| Installed baseline | 119 | 9.99 | 10.30 | 10.36 | 0 |
| Candidate | 117 | 10.30 | 11.28 | 11.36 | 1 |

Both samples reported ~8.33 ms frame intervals. **These samples do not demonstrate a frame-time improvement.** The baseline did not reproduce persistent stuttering. New instrumentation, cache state, uncontrolled chat updates, and pre-existing uncommitted changes prevent attributing differences to this patch. No optimized/profileable release comparison was performed; JNI/shrinking configuration was left unchanged.

Candidate-only floating-window summaries ranged from P95 7.09 to 29.20 ms. Some windows still exceeded their frame budgets; this is not a claim that media-library jank is eliminated. Full values are in `window-frame-metrics.log`; they use Window FrameMetrics, not the HWUI elapsed metric above. First-draw/transition frames are included.

Runtime smoke: emoji horizontal/vertical gestures, sticker/GIF opening, scrolling and reopening completed; no fatal exception was observed. No message was sent or call placed. After all windows closed, Android's active media-resource list contained zero clients for the app. Post-media idle PSS was 424,515 KiB; there is no matched memory baseline, so no memory-reduction or leak-free claim. The temporary screen timeout was confirmed restored.

## Remaining verification

MediaTek hardware was unavailable. Longer controlled release-like A/B runs, CPU/Perfetto/GPU and allocation profiling, cold/warm media-opening baselines, sustained TGS/WEBM/GIF playback/transparency, all themes, and messaging/calling/notification regressions remain. The GIF/transition tail latency needs deeper tracing; adaptive blur or decoder limits should follow that evidence rather than chipset branding. No Baseline Profile or new Settings page was introduced without release measurements.

## Changed source files

- [MainActivity.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/MainActivity.kt)
- [DefaultFloatingDialog.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/design/DefaultFloatingDialog.kt)
- [TelegramAvatar.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/design/TelegramAvatar.kt)
- [ChatScreens.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/ChatScreens.kt)
- [ChatsViewModel.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/ChatsViewModel.kt)
- [ConversationEmojiPicker.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/ConversationEmojiPicker.kt)
- [ConversationMediaPicker.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/ConversationMediaPicker.kt)
- [ConversationScreen.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/ConversationScreen.kt)
- [CustomEmojiText.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/CustomEmojiText.kt)
- [ExpressionMedia.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/media/ExpressionMedia.kt)
- [MediaImages.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/media/MediaImages.kt)
- [NativeSticker.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/media/NativeSticker.kt)
- [Models.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/core/src/main/kotlin/com/vector/core/Models.kt)
- [SessionChatRepository.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/core/src/main/kotlin/com/vector/core/messaging/SessionChatRepository.kt)
- [WindowFrameMetrics.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/performance/WindowFrameMetrics.kt)
- [StickerLibraryMemory.kt](D:/projects/custom_telegram/VectorMessenger_Starter/VectorMessenger_Starter/app/src/main/java/com/vector/messenger/feature/StickerLibraryMemory.kt)

## Evidence files

- `baseline-chats.json`, `candidate-chats.json`: hashes and scenario metadata.
- `library-smoke.json`: observed smoke results; resource-history mentions are explicitly not a leak counter.
- `window-frame-metrics.log`: non-sensitive window summaries.
- Android guidance: [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics), [deferring Compose state reads](https://developer.android.com/develop/ui/compose/performance/bestpractices).
