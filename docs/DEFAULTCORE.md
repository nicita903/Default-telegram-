# DefaultCore 1.2 — hardening

The existing Kotlin/JVM core module has been renamed from `:core` to **`:defaultcore`**, preserving its implementation, tests and `com.vector.core` APIs. Pure Telegram adapters now live in `:providers:telegram`. The app still owns TDLib transport/authentication startup, native packaging and Android services. See [the structure refactor](PROJECT_STRUCTURE.md) for the partial presentation/provider extraction. Default currently connects to Telegram only.

## 1.2 changes and limits

- Compatibility chat/message projections now run only while collected and discard their replay on stop. The authoritative session reducer remains process-owned, maintaining cached state, synchronization and notification support. Resubscription reads its current cache; transient connection changes do not clear it.
- Provider projections use cancellation-aware latest-snapshot mapping, checking cancellation every 64 rows. Obsolete mappings cannot publish or update the validated identity cache. Correctness still comes from the ordered source reducer; this does not drop raw TDLib updates.
- Single-account chat aggregation avoids intermediate combined/flattened lists. Provider filters return the existing list when every row is already qualified correctly. Message lookup compares parsed numeric chat IDs rather than formatting a string per candidate.
- Appearance models/contracts, central motion code, per-message selection state and the finite pressure clock moved into `:default`. Preference persistence, rendering tied to app-owned services, gesture dispatch and haptics retain their existing owners.
- Debug update-queue timing uses the existing dispatch-delay diagnostic, throttled to one delay log per five seconds with aggregate count/max wait. Core diagnostics include canceled projection counts. No payload, account/chat ID, credential or session content is logged.

**1.2 verification:** 67 focused tests passed (34 core/session, 22 provider, 11 presentation). The single final `:app:assembleDebug` succeeded in 1m 52s; all 67 native-library/non-credential asset entries matched the pre-pass APK. App identity/components and the encrypted retention store source were unchanged. Logs: ignored `defaultcore-12-tests.log`, `defaultcore-12-targeted-tests.log`, `defaultcore-12-build.log`.

These are source-level and focused-test improvements, not measured frame-time, battery or reconnection claims. Retention remains serial to preserve capture/deletion ordering; blocking storage/metadata work there still needs device profiling before a safe redesign. Calls, notifications, media decoders, database paths and retention rules were not rewritten. See [DEVELOPMENT_WORKFLOW.md](DEVELOPMENT_WORKFLOW.md).

## Messaging completion follow-up

- The attachment panel's Files action opens Android's document picker. Composer documents are streamed unchanged into the existing private upload directory, then sent through the existing DefaultCore photo/document route as `document=true`, preserving caption entities and reply targets. No second uploader/client was added. File copying uses the existing semaphore, a 64 KiB buffer, cancellation checks and the existing 2 GB bound; sources must be nonempty content URIs.
- Duplicate composer submissions remain guarded. Rejected document sources are discarded, accepted/uncertain sources remain available to TDLib, and old-session completions cannot clear a new-session draft.
- Anti-Delete invalidates cached policy when protection is removed. Capture resumes only after fresh chat metadata confirms eligibility; Secret Chat, protected and ephemeral exclusions and encrypted opt-in retention remain intact.
- Isolated device regressions use fake transport/content grants and separate archive databases/preferences. They do not prove delivery to Telegram, notification/call behavior or frame-time improvements. Regular videos can be attached as unchanged documents; native video-message sending remains unfinished.

Follow-up verification: 22 provider tests passed; the 11 Android regression fixtures compiled, but zero device tests executed because installation failed with a signing mismatch. The corrected isolated-package harness passed local Gradle configuration validation only. The final normal-package `:app:assembleDebug` succeeded in 10s. Device/live-service checks remain outstanding. Logs are the ignored `messaging-completion-*.log` files.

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
| `defaultcore/.../identity/CoreIdentity.kt` | ProviderId, AccountId, CoreChatId, CoreMessageId, CoreUserId and typed persistence codec |
| `defaultcore/.../account/` | Account/authentication/connection state, AccountManager aggregation and account lifecycle events |
| `defaultcore/.../provider/` | Provider registry, capability vocabulary, small optional command interfaces, results and error categories |
| `defaultcore/.../model/CoreModels.kt` | Provider-neutral chat/message/content/permission/retention models and typed provider extension marker |
| `defaultcore/.../messaging/MessagingEngine.kt` | Account-aware routing, shared multi-account-ready chat aggregation, command validation and diagnostics snapshot |
| `defaultcore/.../messaging/CoreDiagnostics.kt` | Bounded aggregate counters and projection timings, no payload logging |
| `providers/telegram/src/main/kotlin/com/vector/messenger/telegram/provider/` | Telegram ID conversion, chat/message mapping, real provider and compatibility repository |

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

`TelegramChatData` and `TelegramMessageData` reference the original rich objects, including existing media metadata; the bridge returns those exact objects to the existing UI. No bitmap/frame/file decoding occurs here and media payloads are not deeply copied. The model now retains complete formatted text/entity metadata, including provider extensions for unknown native entity fields. Full forwarding-origin details still remain a future extension. Existing rendering is not replaced; spoiler-masked display text remains masked, with the original formatted payload available in the typed Telegram extension.

Origins distinguish Provider, LocalOnly and AntiDelete. Status independently distinguishes pending, failed, received, sent, read and local-only messages. A retained copy is never a live Telegram target for editing, reactions or read receipts. Local deletion refs are checked against the actual repository window; spoofing their origin fails.

## Working command contracts and UI integration

The provider contract contains identity/accounts/connection/capabilities/observations and deferred error observation. Commands are split into optional TextMessaging, MessageEditing, MessageDeletion, MessageReactions, ConversationCommands, MessageForwarding, PhotoMessaging, ExpressionMessaging, VoiceMessaging, VideoNoteMessaging, UploadOperations and HistoryOperations interfaces. The engine resolves the provider and actual account, checks integrated account/provider capability, validates identity/selection, preserves cancellation and returns typed failures for normal unsupported or unavailable cases.

| Operation | Current Telegram implementation and receipt |
| --- | --- |
| Chat observation | Shared engine stream, source ordering preserved for the real Telegram account |
| Message observation | Existing loaded, bounded conversation window; does not open/fetch a chat by observation alone |
| Send text / reply | Existing repository send once; Submitted means TDLib accepted the submission, not recipient delivery |
| Edit text | Existing repository validation and request; local copies rejected |
| Deletion permission | Existing current selection + Telegram per-message permission requests |
| Delete for me/everyone | Existing repository revalidation; mixed local/server targets stay separate; partial removal/error retained in the outcome |
| Reactions | Existing asynchronous toggle; Accepted means queued, with later failures on the existing error stream and provider error observation |
| Open/close / older/newer/latest history | UI uses loadHistory events that await the existing page job; the older history() receipt API remains queued-only for compatibility |
| Visibility-based mark read | Existing per-message filtering/request; retained copies excluded; Accepted is not a confirmed read receipt |
| Forward / selection eligibility | Native Telegram forwardMessages through the session repository, ordered single-source-chat batches up to 100; real message properties and destination permissions rechecked |
| Photos/albums/original files | Existing prepared photo/document uploader; Standard/HD preparation remains outside core; caption entities and partial submission counts preserved |
| Stickers / GIFs / inline results / formatted text | Existing ExpressionMessage and TDLib types, now routed through the engine; includes static/TGS/WEBM stickers and actual custom emoji permission checks |
| Voice / video notes | Existing prepared voice/video-note senders, preserving reply, duration, waveform and temporary message/file identity |
| Upload cancellation / observation | Existing cancellation request path; active loaded-window transfer observation borrows existing media file progress lazily |
| Regular video files, calls, stories, pinning | No new generic sender/capability claim; existing separate app functionality remains |

The production `ChatRepository` binding is the compatibility bridge over the same singleton session repository. Main Chats consumes the engine's shared stream. Conversation messages and the listed commands route through the engine, while original rows, gestures, selections, animation, composer and rich rendering stay intact. Photos, expression sends, voice, video notes and upload cancellation now also route through the engine; remaining methods delegate to the source repository. During initial identity handoff, void conversation lifecycle operations retain their original fallback rather than silently dropping UI intent. Signed-out data remains the existing explicitly separate demo path.

The bridge intentionally exposes only the current Telegram account to the legacy Long-ID UI. Future multi-account UI must carry qualified IDs before displaying multiple accounts with potentially colliding remote IDs. Core aggregation itself already supports multiple real account IDs; no account-switching UI was added.

## Capabilities, permissions and errors

The capability vocabulary includes text/media/stickers/custom emoji/animations/reactions/editing/forwarding/deletion/revocation/voice/calls/video/stories/pinning/history/read receipts. Telegram advertises only the **implemented core operations**, not every feature available through older app integrations. Account authorization is checked separately. Chat permission flags update with existing permission updates; message candidates either deny an operation or require provider validation. Deletion obtains actual per-message Telegram permissions at action time. Provider-wide support never authorizes a particular message operation.

Core errors include network, authentication, permission, unsupported operation, missing message/chat/account/provider, rate limit, invalid identity/selection, provider failure, text validation and uncertain outcome. The TDLib messaging boundary now preserves identifiable rate limits, authentication, permission, missing chat/message/file, unsupported-media, upload and network errors through typed SendResult.Rejected values. Explicit error responses are distinct from timed-out requests. Some legacy paths can still collapse information into ProviderFailure; no finer category is invented. Sanitized legacy deletion explanations are retained; raw Telegram payloads/errors/credentials are never logged. A send with uncertain outcome remains OutcomeUnknown and is not automatically retried.

Deferred history/reaction failures remain visible through the original UI flows and provider `errors`; `MessagingEngine.observeErrors(account)` exposes sanitized categories. Cancellation is rethrown, not converted to failure.

## State and performance design

- One authoritative TDLib update consumer/reducer; no second synchronization implementation, global polling loop or service.
- Shared provider projections and the shared engine chat StateFlow avoid repeated source collectors. Session binding is shared and keyed by real identity plus repository session, not visibility or transient network state.
- Core accounts remain lightweight process observations. Chat/message projection subscriptions stop when unused, while the existing process-owned Telegram and notification infrastructure continues.
- Immutable unchanged source entries retain the same mapped core objects. Projection caches retain only the current source chat list/window; no additional full conversation history is accumulated. The existing message window remains bounded by SessionChatRepository (400 entries).
- Projection captures and publication validate the existing reducer session. Mapping runs on Dispatchers.Default; after mapping, stale source versions/account transitions are rejected. A canceled logout projection cannot publish signed-out demonstration rows as Telegram data.
- For one account, the engine preserves provider list order exactly. Across multiple accounts, it deduplicates qualified IDs and orders by archive/pin/last activity with deterministic source-order ties. It reuses ordering when ordering keys are unchanged; unrelated account metadata/connection updates do not restart chat subscriptions.
- No media decoding, invisible-media processing, redundant native work or reconnection policy was introduced. The media repository is borrowed through a lazy provider and is not initialized merely by registering DefaultCore.

These are implementation properties, not measured device speedups. Device frame-time, recomposition, battery, memory and background delivery validation remain necessary.

## Diagnostics

`MessagingEngine.diagnosticSnapshot()` reports registered-provider count, authorized-account count, connection-state enums, active core forwarding subscriptions, projection count/last projection latency/cancellation count, routing-error count and last typed routing error. Counters are constant-size atomics; account events are bounded and nonpersistent. Projection latency measures local mapping/dispatch, not end-to-end TDLib update delivery.

Existing debug `SessionDiagnostics` records these aggregate fields at selected lifecycle/readiness markers under `DefaultCore`. There is no timer, content/credential log, private account/message ID log or release log collector. Normal runtime work does not emit per-message telemetry.

## Verification

Focused verification passed **54 tests**: 11 core identity/routing foundation tests, 9 rich repository tests, 14 existing session regression tests, 9 Telegram foundation adapter tests and 11 rich adapter tests. Coverage includes single/batch forwarding, protected and archived selections, ordering, prepared photo/file routing, stickers/GIFs/inline types, voice/video-note descriptors, UTF-16 formatting, unsupported capabilities, account/reply validation, typed errors, uncertain outcomes, completion/boundary/cancellation of history, lazy progress subscriptions and single sends per UI action.

The existing session tests exposed opening-history edge cases: unread fixtures with no known last message could stay incorrectly out of the latest window, and updates received during initial loading could be discarded. The reducer now retains update overlays in the same bounded window and excludes distant live arrivals when publishing an older opening page. This preserves stale-page conflict handling without adding a cache. The existing logout-after-issued-send assertion was updated to expect Uncertain, since rejection cannot be guaranteed once the request is issued.

Following the structure refactor, adapter tests use the provider module's normal JVM test source set. The former app-only test init script is removed; unrelated app test fixtures are not part of this focused check:

```powershell
.\gradlew.bat :defaultcore:test --tests 'com.vector.core.DefaultCore*' --tests com.vector.core.MessagingRepositoryTest :providers:telegram:test :default:testDebugUnitTest --tests com.vector.messenger.design.MessageGroupingTest
.\gradlew.bat :app:assembleDebug
```

Historical 1.1 validation before the structure refactor (current refactor results are in [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md)): ignored `defaultcore-11-tests.log` and `defaultcore-11-build.log`. **Final APK build: `:app:assembleDebug` succeeded in 26s** (49 actionable tasks: 11 executed, 38 up-to-date). The focused test command succeeded in 1m 14s; all 54 tests passed with no failures, errors or skips. No unrelated test suite or native calling rebuild ran. Kotlin daemon temporary-file access was restricted; Gradle's fallback compiler completed the focused verification.

These are repository/adapter fixtures, not live Telegram or serialized JNI interoperability tests. Request types were checked against the locally pinned TDLib schema (`.native/td/td/generate/scheme/td_api.tl`), including `forwardMessages`, `getMessageProperties` and formatted-text entities. Device/live-service checks remain unverified: actual forwarding/media delivery, chat-specific permissions across real accounts, background notifications, calls, scroll/animation performance and retained-content behavior. No device performance gain or production readiness is inferred from compilation.

## Files changed in the 1.1 pass (historical; current relocation inventory is in PROJECT_STRUCTURE.md)

- `defaultcore/.../provider/RichMessaging.kt` (new), `ProviderContracts.kt`, `model/CoreModels.kt`, `messaging/MessagingEngine.kt`: optional rich operations, typed history/transfer results, formatting validation and account-aware routing.
- `defaultcore/.../Repositories.kt`, `Models.kt`, `messaging/{TelegramMessaging,SessionChatRepository}.kt`, `media/{PhotoUpload,TelegramExpressions}.kt`: source forwarding, awaited history jobs, entity metadata, typed rejection propagation and prepared-descriptor compatibility.
- `app/.../telegram/TelegramFormattedText.kt` (new), `TdlibMessagingMapping.kt`, `TdlibMessagingClient.kt`, `TdlibClientManager.kt`: entity preservation/serialization, native forwarding, error categories and account affinity across suspended request preparation.
- `app/.../telegram/provider/{TelegramProvider,CoreChatRepository,TelegramCoreMapper}.kt`, `di/RepositoryModule.kt`: actual optional capability adapters, lazy file progress and existing UI routing.
- `app/.../feature/{ChatsViewModel,ConversationScreen,SelectionForwardDialog,MessageContextMenu}.kt`, `telegram/MessageContextActions.kt`: forwarding callbacks now use the repository/engine, old duplicate direct-forward helpers removed; layout preserved.
- `defaultcore/.../audio/VoiceRecordingController.kt`, `app/.../feature/video/VideoNoteViewModel.kt`: display fixed typed-error descriptions; recording, encoding, playback and ownership unchanged.
- Added `DefaultCoreRichRepositoryTest.kt` and `DefaultCoreRichTelegramTest.kt`; extended existing adapter fixtures and the relevant issued-send/logout assertion.
- Updated this guide, README and ARCHITECTURE messaging status.

No Gradle dependency/toolchain upgrade, extra module, TDLib client, authentication flow, native rebuild, notification rewrite or Anti-Delete storage migration was introduced.

## Remaining work toward production readiness

Validate the actual operations on authorized test accounts/devices. Native video-message sending is not implemented; video notes and unchanged document attachments use their existing separate routes. Forwarding is native Telegram-to-Telegram, one source chat and account per batch; copy/remove-caption/topic/scheduling options are intentionally not exposed. Cross-provider forwarding/content transfer is unsupported. Upload progress covers messages in the existing loaded window and available existing file metadata, not a new persistent global upload queue. Cancellation is an accepted request with later source updates/errors, not guaranteed server cancellation.

Core full entities are preserved, but the existing composer/rendering exposes its prior formatting controls; no new formatting editor is claimed. Provider-specific unknown entity payloads can round-trip only in the Telegram adapter; unsupported new entities without usable data fail explicitly. Full forwarding-origin modeling remains future work. Some legacy operational errors still lack a finer native category. Additional sessions, account-switching UI, durable storage migrations and future networks require separate implementations and validation.
