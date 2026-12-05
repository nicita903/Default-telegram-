# DefaultCore foundation

DefaultCore now lives in the existing **`:core` Kotlin/JVM module**. The earlier separate `:defaultcore` module and its app adapter package were consolidated; there is one foundation. Default currently connects to **Telegram only**, using one existing TDLib session. This pass prepares routing for multiple real accounts; it does not implement another TDLib session, account switching, Signal or WhatsApp.

## Architecture and inspected ownership

```text
Existing Compose / ChatsViewModel / ChatRepository consumers
    |
    v
CoreChatRepository (lossless compatibility boundary)
    |
    v
MessagingEngine ---- AccountManager ---- ProviderRegistry
    |                                     |
    +-------------- TelegramProvider -----+
                         |
                         v
             singleton SessionChatRepository
                         |
                         v
               existing TdlibMessagingClient
                         |
                         v
               existing TdlibClientManager
       existing authorization / database / ordered receive loop
```

Inspected `Models.kt`, `Repositories.kt`, `SessionChatRepository`, `SessionEvent`, `TelegramMessaging`, the manager/client/mappers/Hilt modules, authentication/profile state, ChatsViewModel/conversation UI, media repository, encrypted AntiDeleteStore, notification and native calling lifecycles. The authoritative update reducer remains `SessionChatRepository`. No provider independently consumes the manager's single-consumer messaging channel.

`DefaultApplication` still initializes the existing authentication/calling/notification infrastructure. Hilt reuses its process Main-immediate scope, manager, authentication repository, profile repository and session repository. Notifications keep their dedicated TDLib notification stream and FCM/worker handling; calling keeps its existing signaling/native lifecycle. Closing a conversation affects its existing open/history lifecycle, never authorization or the TDLib connection.

## Structure

| Package/path | Implemented responsibility |
| --- | --- |
| `core/.../identity/CoreIdentity.kt` | ProviderId, AccountId, CoreChatId, CoreMessageId, CoreUserId and typed persistence codec |
| `core/.../account/` | Account/authentication/connection state, AccountManager aggregation and account lifecycle events |
| `core/.../provider/` | Provider registry, capability vocabulary, small optional command interfaces, results and error categories |
| `core/.../model/CoreModels.kt` | Provider-neutral chat/message/content/permission/retention models and typed provider extension marker |
| `core/.../messaging/MessagingEngine.kt` | Account-aware routing, shared multi-account-ready chat aggregation, command validation and diagnostics snapshot |
| `core/.../messaging/CoreDiagnostics.kt` | Bounded aggregate counters and projection timings, no payload logging |
| `app/.../telegram/provider/` | Telegram ID conversion, chat/message mapping, real provider and compatibility repository |

Provider-neutral packages do not depend on Android, Compose, TDLib or the legacy Telegram-oriented models. Existing legacy models and repositories remain available. No dependency or native toolchain upgrade is part of this pass.

## Identity and storage

Every account is `(providerId, accountKey)`; a chat adds its original remote ID; a message adds its original remote message ID. User identity is account-qualified. User senders and chat senders are distinguished rather than sharing an unqualified numeric namespace.

Telegram uses provider `telegram`, the real authorized Telegram user ID and canonical decimal Long chat/message IDs (including negative chat IDs and large int64 values). `TelegramIds` is the single conversion boundary. It rejects zero/malformed/noncanonical remote IDs and cross-provider conversion. Replies and selections must match the target chat/account. IDs are never randomized or inferred from a temporary authorization epoch.

`CoreIdentityCodec` supplies typed, versioned, length-prefixed encodings for account/chat/message/user keys. Unicode and delimiters cannot collide; malformed lengths, trailing data and wrong identifier types are rejected. These encodings are suitable for future provider/account-qualified local key scopes, **not filesystem paths or content encryption**.

Existing storage was inspected and preserved:

- AntiDeleteStore uses account/chat/message scope, Keystore AES-GCM content protection, retention limits and its existing database/index keys. No migration or key/schema change was made.
- Draft/reply/edit state currently uses Compose saveable state keyed by chat and authorization session; it is not a new provider-neutral durable draft database.
- Appearance preferences remain app-scoped (`appearance_v2`). Local music playlists/queue remain local-library state (`music_library_v1` / `music_playback_v1`), not fake messaging accounts.
- Future messaging-specific durable records must use qualified identities and appropriate encrypted content storage. Do not silently rewrite existing preferences, retained content, playlists or session files.

## Accounts, provider registration and lifecycle

`CoreAccount` includes identity, display name, avatar reference, account status, independent authorization/connection state and account capabilities. Supported status vocabulary includes Disconnected, Connecting, Authenticating, Connected, Reconnecting and Unavailable.

`AccountManager` aggregates provider account StateFlows once, resolves account identities and exposes authorized accounts plus Added/Changed/Removed events. Network reconnection does not remove an authorized account. Only actual known provider identities appear; no demonstration account is registered. Logout removes the Telegram account, while initial authorization/identity restoration can temporarily expose no account until its real ID is available.

`ProviderRegistry` supports explicit registration/resolution/removal and rejects duplicates. Providers declare borrowed application-session ownership. Removing a registry entry cancels its routed observations through structured Flow cancellation; it does not log out, close or reconnect its externally owned TDLib session. Authentication remains the existing UI/repository responsibility. Additional account-specific providers/sessions can later use the same contract without changing ID semantics.

The Telegram adapter observes the existing manager's authorized identity/connection StateFlows, authentication state and existing profile state. It makes no independent login/getMe request and creates no client/database. Connection status distinguishes waiting for network from signed-out state.

## Models and rich content

Chats retain qualified account association, type, title, avatar reference, preview/display time, unread count, archive/pin state, provider order, last-activity timestamp and current chat permission flags. Last-message timestamps are now carried as metadata through the existing snapshot/preview reducer path.

Messages represent structured text/custom-emoji spans; photo, video, audio, voice, video-note, sticker, animation/GIF, animated emoji and file metadata; service and unsupported content. Replies, reactions, album grouping, timestamps, delivery state, sender kind, known forwarded/edited metadata and local-retention origin are preserved. Existing content/edit updates refresh metadata through the same authoritative reducer.

`TelegramChatData` and `TelegramMessageData` reference the original rich objects, including existing media metadata; the bridge returns those exact objects to the existing UI. No bitmap/frame/file decoding occurs here and media payloads are not deeply copied. The legacy model does not expose every original TDLib formatted-text entity or full forwarding origin. Those details are not invented or used to replace existing rendering; enriching them further is future work.

Origins distinguish Provider, LocalOnly and AntiDelete. Status independently distinguishes pending, failed, received, sent, read and local-only messages. A retained copy is never a live Telegram target for editing, reactions or read receipts. Local deletion refs are checked against the actual repository window; spoofing their origin fails.

## Working command contracts and UI integration

The provider contract contains identity/accounts/connection/capabilities/observations and deferred error observation. Commands are split into optional TextMessaging, MessageEditing, MessageDeletion, MessageReactions, ConversationCommands and MessageForwarding interfaces. The engine resolves the provider and actual account, checks integrated account/provider capability, validates identity/selection, preserves cancellation and returns typed failures for normal unsupported or unavailable cases.

| Operation | Current Telegram implementation and receipt |
| --- | --- |
| Chat observation | Shared engine stream, source ordering preserved for the real Telegram account |
| Message observation | Existing loaded, bounded conversation window; does not open/fetch a chat by observation alone |
| Send text / reply | Existing repository send once; Submitted means TDLib accepted the submission, not recipient delivery |
| Edit text | Existing repository validation and request; local copies rejected |
| Deletion permission | Existing current selection + Telegram per-message permission requests |
| Delete for me/everyone | Existing repository revalidation; mixed local/server targets stay separate; partial removal/error retained in the outcome |
| Reactions | Existing asynchronous toggle; Accepted means queued, with later failures on the existing error stream and provider error observation |
| Open/close / older/newer/latest history | Existing repository lifecycle/paging; Accepted means queued, not history successfully fetched |
| Visibility-based mark read | Existing per-message filtering/request; retained copies excluded; Accepted is not a confirmed read receipt |
| Forward | Explicit UnsupportedOperation; no fake implementation or duplicate TDLib request path |
| Media, stickers, custom-emoji expression sends, voice, calls, stories, pinning | Existing app paths remain; no new generic implementation/capability claim |

The production `ChatRepository` binding is the compatibility bridge over the same singleton session repository. Main Chats consumes the engine's shared stream. Conversation messages and the listed commands route through the engine, while original rows, gestures, selections, animation, composer and rich rendering stay intact. Rich/other methods delegate to the source repository. During initial identity handoff, void conversation lifecycle operations retain their original fallback rather than silently dropping UI intent. Signed-out data remains the existing explicitly separate demo path.

The bridge intentionally exposes only the current Telegram account to the legacy Long-ID UI. Future multi-account UI must carry qualified IDs before displaying multiple accounts with potentially colliding remote IDs. Core aggregation itself already supports multiple real account IDs; no account-switching UI was added.

## Capabilities, permissions and errors

The capability vocabulary includes text/media/stickers/custom emoji/animations/reactions/editing/forwarding/deletion/revocation/voice/calls/video/stories/pinning/history/read receipts. Telegram advertises only the **implemented core operations**, not every feature available through older app integrations. Account authorization is checked separately. Chat permission flags update with existing permission updates; message candidates either deny an operation or require provider validation. Deletion obtains actual per-message Telegram permissions at action time. Provider-wide support never authorizes a particular message operation.

Core errors include network, authentication, permission, unsupported operation, missing message/chat/account/provider, rate limit, invalid identity/selection, provider failure, text validation and uncertain outcome. Existing lower-layer SendResult/deletion results sometimes collapse Telegram errors; the adapter preserves available distinctions and uses ProviderFailure when a finer classification is unavailable. RateLimited is contract vocabulary, not a claim that every existing Telegram path exposes that detail. Sanitized legacy deletion explanations are retained; raw Telegram payloads/errors/credentials are never logged. A send with uncertain outcome remains OutcomeUnknown and is not automatically retried.

Deferred history/reaction failures remain visible through the original UI flows and provider `errors`; `MessagingEngine.observeErrors(account)` exposes sanitized categories. Cancellation is rethrown, not converted to failure.

## State and performance design

- One authoritative TDLib update consumer/reducer; no second synchronization implementation, global polling loop or service.
- Shared provider projections and the shared engine chat StateFlow avoid repeated source collectors. Session binding is shared and keyed by real identity plus repository session, not visibility or transient network state.
- Core accounts remain lightweight process observations. Chat/message projection subscriptions stop when unused, while the existing process-owned Telegram and notification infrastructure continues.
- Immutable unchanged source entries retain the same mapped core objects. Projection caches retain only the current source chat list/window; no additional full conversation history is accumulated. The existing message window remains bounded by SessionChatRepository (400 entries).
- Projection captures and publication validate the existing reducer session. Mapping runs on Dispatchers.Default; after mapping, stale source versions/account transitions are rejected. A canceled logout projection cannot publish signed-out demonstration rows as Telegram data.
- For one account, the engine preserves provider list order exactly. Across multiple accounts, it deduplicates qualified IDs and orders by archive/pin/last activity with deterministic source-order ties. It reuses ordering when ordering keys are unchanged; unrelated account metadata/connection updates do not restart chat subscriptions.
- No media decoding, invisible-media processing, redundant native work or reconnection policy was introduced.

These are implementation properties, not measured device speedups. Device frame-time, recomposition, battery, memory and background delivery validation remain necessary.

## Diagnostics

`MessagingEngine.diagnosticSnapshot()` reports registered-provider count, authorized-account count, connection-state enums, active core forwarding subscriptions, projection count/last projection latency, routing-error count and last typed routing error. Counters are constant-size atomics; account events are bounded and nonpersistent. Projection latency measures local mapping/dispatch, not end-to-end TDLib update delivery.

Existing debug `SessionDiagnostics` records these aggregate fields at selected lifecycle/readiness markers under `DefaultCore`. There is no timer, content/credential log, private account/message ID log or release log collector. Normal runtime work does not emit per-message telemetry.

## Verification

Focused tests cover identity codec isolation/malformed inputs, duplicate registration, account/provider routing, unsupported commands, cancellation/errors, shared subscriptions, same-remote-ID multi-account aggregation, offline authorization, local-retention guards, Telegram conversion/content mapping, compatibility command/stream use, existing single update consumer and logout during projection. Final result: **20 tests passed** (11 core and 9 Telegram adapter fixtures), no failures/skips. Focused test build succeeded in 34s; the one final `:app:assembleDebug` succeeded in 27s (49 actionable tasks, 10 executed and 39 up-to-date). Logs: ignored `defaultcore-focused-tests.log` and `defaultcore-foundation-build.log`. Kotlin daemon temporary-file access was restricted; Gradle used its successful fallback compiler during focused verification.

The standard app unit-test source set has older SettingsViewModel fixtures with obsolete constructors. The explicit `scripts/defaultcore-tests.init.gradle` compiles only the new adapter fixture without modifying production/default test source sets or repairing unrelated tests:

```powershell
.\gradlew.bat -I scripts/defaultcore-tests.init.gradle :core:test --tests com.vector.core.DefaultCoreFoundationTest :app:testDebugUnitTest --tests com.vector.messenger.DefaultCoreTelegramTest
.\gradlew.bat :app:assembleDebug
```

No unrelated test suite or native calling rebuild is required. Runtime/device checks remain unverified: actual logged-in account restoration, live chat/history updates, real send/edit/delete/reaction requests, duplicate avoidance across reconnects, native calls, FCM/background delivery, animations/selections/Anti-Delete behavior and scrolling performance. Source reuse and fixture tests do not establish those runtime results.

## Files changed in this pass

- Consolidated/removed the earlier `defaultcore/build.gradle.kts` and `com/defaultcore` sources; removed the module registration/app dependency. Existing `:core` build dependencies are unchanged.
- Added `core/.../{identity,account,provider,model}/` and `messaging/{MessagingEngine,CoreDiagnostics}.kt`.
- Replaced the earlier app `defaultcore/` adapter package with `telegram/provider/{TelegramIds,TelegramCoreMapper,TelegramProvider,CoreChatRepository}.kt`.
- Updated `RepositoryModule.kt` for the registry/account-manager/diagnostics/engine graph, preserving existing singleton ownership.
- Updated `Models.kt`, `TelegramMessaging.kt`, `SessionChatRepository.kt`, `TdlibMessagingMapping.kt` and the manager's update-type allowlist to retain activity/content/edit/forward metadata through the same reducer.
- Connected aggregate diagnostics in `DefaultApplication.kt` and `SessionDiagnostics.kt`.
- Added `DefaultCoreFoundationTest.kt`, the isolated `src/defaultCoreTest/.../DefaultCoreTelegramTest.kt` and `scripts/defaultcore-tests.init.gradle`.
- Updated this guide, README, ARCHITECTURE, DEVELOPMENT, CHANGELOG and the historical repository audit's supersession note.

Pre-existing Anti-Delete, application/session lifecycle, test, Gradle-property and repository-maintenance edits were preserved. Existing encrypted stores, credentials, database directories, native binaries/build recipes, notification logic and calling implementation were not migrated or replaced.

## Remaining work toward 1.0

Add focused forwarding/media/expression/voice capability adapters only with real operations and permission tests. Extend formatted text/forwarding detail upstream without changing rendering semantics. Add a provider-neutral history completion/error model before promising synchronous page completion. Preserve more typed Telegram errors at their original request boundaries. Add multi-account UI only after separate real session ownership is implemented. Review any durable storage migration independently. Validate actual accounts/devices and profile weaker devices before claiming production readiness or performance gains. New networks require independent supported-API research; none is implemented here.
