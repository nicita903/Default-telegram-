# Development workflow

## Ownership

- `:app`: startup/Hilt, Android components, TDLib transport, native packaging, notifications/calls, persistence and platform-bound screens/media.
- `:default`: reusable presentation, appearance models, motion, grouping, icons, pressure/selection state. No imports from app or provider implementations. `AppearanceStore` remains app-owned.
- `:defaultcore`: qualified identity, account/provider contracts, engine, results and existing compatibility models/reducer. The legacy `SessionChatRepository`/`TelegramMessaging` boundary can move later with its callers/tests; do not duplicate it to make a diagram cleaner.
- `:providers:telegram`: adapters, mappings, permissions and routing over the existing session. No additional client, database, update reducer or login flow.

## Change a messaging operation

Trace the current UI → compatibility repository → engine → provider → session/client request path first. Extend an existing focused contract where possible. Validate qualified account/chat/message identities and retained-copy restrictions. Advertise a capability only after it calls a real implementation. Keep prepared-file/media processing outside core, cancellation explicit, and uncertain sends free from automatic retry. Add a focused regression for the failure or race being fixed.

## Change presentation

Put reusable state/components in `:default`; pass callbacks/state from app-owned services. Preserve package names and move the relevant tests/resources together. Do not move app manifests, encrypted stores or JNI classes just to satisfy a folder layout. Per-frame pressure state must remain local to the pressed row and read in draw/layer blocks. Preserve timing, haptic thresholds, selection behavior and reduced-motion handling.

Keep one authoritative source of messages. UI projections may stop while hidden; Telegram synchronization, notifications, calls and intentional music playback must retain their existing lifecycles. Projection caches are bounded to the current source list/window; never cache decoded media in core.

## Focused checks

```powershell
.\gradlew.bat :providers:telegram:test :default:testDebugUnitTest
.\gradlew.bat :defaultcore:test --tests 'com.vector.core.DefaultCore*' --tests com.vector.core.MessagingRepositoryTest
.\gradlew.bat :app:assembleDebug
```

Run only checks relevant to the change, then one final APK build. Provider tests cover real adapter/engine code with repository fixtures; they are not live Telegram verification. `:app` has older unrelated unit fixtures with obsolete constructors; do not run or repair them incidentally. Linux uses `bash ./gradlew` with the same arguments. Full setup is in [DEVELOPMENT.md](../DEVELOPMENT.md).

For isolated composer-document and Anti-Delete regressions on a connected device, use `.\gradlew.bat -I scripts/messaging-completion-tests.init.gradle :app:connectedDebugAndroidTest --max-workers=1`. This compiles only those fixtures and uses synthetic transport, isolated storage and a separate `com.vector.messenger.messagingcheck` application ID. The normal application ID and installed account data remain intact. It does not send Telegram messages.

## Native and diagnostics constraints

Keep pinned TDLib/calling/sticker sources, manifests, symbols and `app/build/generated` ownership unchanged unless native work is the explicit task. Avoid `clean` without regenerating required native outputs. Never replace reviewed hashes with arbitrary binaries. Do not print local credentials or upload account-bearing APKs inadvertently.

Use the existing debug `DefaultSession`/`DefaultCore` counters and [performance procedure](../PERFORMANCE.md). Queue delay measures dispatch backlog; projection latency measures local mapping/dispatch. Logs are aggregate/rate-limited and contain no private identifiers or content. Profile actual devices before claiming lower frame times, faster reconnects or battery gains.
