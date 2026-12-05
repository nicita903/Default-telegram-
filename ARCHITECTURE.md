# Architecture

Default is an Android Telegram client with an incremental provider-neutral foundation. Kotlin, Jetpack Compose, Hilt and coroutines/Flow form the application stack. There is no central message-routing server and no second messaging network.

## Modules and boundaries

| Directory | Responsibility |
| --- | --- |
| `app/` | Android entry/startup/Hilt, platform TDLib transport, calls, notifications, storage, media and screens still awaiting extraction |
| `default/` | Android library containing shared icons/grouping, appearance models, motion, and per-message pressure/selection state |
| `defaultcore/` | Renamed existing Kotlin/JVM core: identities, accounts, engine/contracts, legacy compatibility models/reducers and existing tests |
| `providers/telegram/` | Kotlin/JVM Telegram adapter, qualified-ID conversion, mapper, compatibility repository and adapter tests |
| `native/` | Reviewed source pins, build manifests, JNI bridges and CMake recipes |
| `scripts/` | Explicit source-preparation and native build tools; no automatic native rebuild on Gradle invocation |
| `docs/` | Feature implementation reports, screenshots, historical audits and measurement evidence |

`app` depends on `:default`, `:defaultcore` and `:providers:telegram`. Both extracted libraries depend only on `:defaultcore` as a project dependency; neither depends on `:app` or on each other. The provider module is currently Kotlin/JVM because the extracted adapters need only borrowed flows/contracts. The core retains existing `com.vector.core` packages and legacy compatibility types; it has no Android/TDLib binary dependency. No class/package rename, new runtime instance or conversion layer was introduced. See [the structure report](docs/PROJECT_STRUCTURE.md) for what remains in the app and why.

## Application and TDLib lifecycle

The manager, native Java sources/JNI libraries, app resources and generated assets remain app-owned. Only the pure Telegram provider adapters moved; this extraction does not claim that all Telegram integration or presentation has migrated.

`DefaultApplication` initializes authentication, calls and notifications. `MainActivity` hosts Compose. Hilt's `TelegramModule` provides one process-owned `TdlibClientManager` and a Main-immediate coroutine scope. The manager owns the official JSON JNI client, a blocking receive loop off Main, request correlation and ordered update dispatch. `DefaultAuthenticationRepository` consumes authorization state. Existing session files and the Keystore-wrapped database key stay in application-private storage.

`SessionChatRepository` is the authoritative chat/message reducer and sole consumer of the manager's messaging channel. It maintains source ordering, cached row projections, bounded conversation windows, send/update reconciliation and Telegram permission checks. Do not collect that single-consumer transport channel from a second repository or tie synchronization to a visible screen.

## DefaultCore migration

```text
Compose / existing ChatRepository consumers
  -> CoreChatRepository compatibility bridge
    -> MessagingEngine -> ProviderRegistry -> TelegramProvider
      -> existing singleton SessionChatRepository
        -> TdlibMessagingClient -> existing TdlibClientManager
```

The unified chat stream, loaded message window, plain-text sends/replies, editing, permission-aware deletion, reaction submission, visibility reads and conversation open/close/paging use this route. The bridge returns original typed Telegram chat/message objects, preserving rich UI data. DefaultCore 1.1 also routes photos/files, expressions/formatted text, voice, video notes, upload cancellation and native Telegram forwarding through that repository. Awaited history results reuse its existing page jobs. Calls and other unmigrated methods remain on their existing paths. Regular video files and cross-provider forwarding are not implemented. Rendering has not been rewritten.

IDs qualify provider, actual account identity, chat and message remote IDs. Core retains structured text/custom emoji and attachment metadata; typed provider data preserves legacy details. Capabilities describe integrated core operations, while per-chat/message authorization still comes from Telegram. Local-retention origin is explicit. No existing local data is migrated. See [DefaultCore](docs/DEFAULTCORE.md) for precise limitations and extension points.

## Features

- `feature/` contains existing screens/ViewModels and subfeatures; `ChatsViewModel` owns selection/viewport coordination through repository contracts.
- `telegram/` contains transport mappings, request adapters, account setup, file/expression/profile integrations and session diagnostics.
- `calling/` connects TDLib signaling to the source-built native voice engine. Video calling is disabled.
- `notifications/` integrates TDLib notification groups, Firebase delivery and background processing; actual push delivery depends on developer/provider setup.
- Media3 playback, sampled images and visibility-aware sticker/GIF handling retain their existing lifecycles.
- Local Anti-Delete and privacy preferences keep their existing account scoping and encrypted storage; this task changes no behavior.

Existing screens still use Telegram-oriented models and adapters where appropriate. Future migration should narrow dependencies one functional path at a time; the UI is not yet fully provider-neutral.

## Further reading

[Development](DEVELOPMENT.md), [performance](PERFORMANCE.md), [TDLib lifecycle](docs/TDLIB_SESSION_LIFECYCLE.md), [messaging](docs/TELEGRAM_MESSAGING.md), [calling](docs/TELEGRAM_CALLING_STATUS.md), [notifications](docs/NOTIFICATIONS.md).

The 1.2 hardening pass makes UI projections consumer-scoped without stopping the authoritative session reducer. Latest-snapshot mapping cancels obsolete projection work; reconnects retain source caches, while logout still isolates sessions. Preferences, haptics, media/rendering lifecycles, calls and notifications remain app-owned. See [development workflow](docs/DEVELOPMENT_WORKFLOW.md); no device performance or production-readiness claim follows from compilation.
