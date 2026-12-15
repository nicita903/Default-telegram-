# Native Signal feasibility in DEFAULT

Historical Phase 1 snapshot. See [Phase 2](SIGNAL_PHASE_2.md) for the current flag, dependencies and validation limits.

## Build boundary

Run `./gradlew -Pdefault.enableSignal=true :providers:signal:test` (Windows PowerShell uses
`.\gradlew.bat "-Pdefault.enableSignal=true" :providers:signal:test`). Only the exact value
`true` includes the Kotlin/JVM module. The app has no dependency on it in either configuration.
No Hilt binding, login choice, worker, database, network call or native library is added.
Even in a test registry the provider is unavailable and has zero capabilities and accounts.

## Existing architecture and limits

- Hilt's RepositoryModule builds SessionChatRepository over TdlibMessagingClient and the
  existing demo fallback. TelegramProvider borrows this session. TelegramModule wires
  DefaultAuthenticationRepository to TdlibClientManager. TDLib owns its local database,
  TdlibKeyVault protects its key, and AntiDeleteStore is a separate local SQLite store.
  Keep all of these paths exclusive to Telegram. Never route a failed link to demo data.
- Reuse MessagingProvider, ProviderRegistry, AccountManager and MessagingEngine.
  Use AccountId(ProviderId("signal"), opaqueLocalAccountKey), CoreChatId(account, conversationKey)
  and CoreMessageId(chat, messageKey). Allocate durable random local keys and keep the mapping
  to service identities, devices, groups and message references encrypted within the account.
  CoreIdentityCodec is reversible. Never use phone numbers or credentials as route keys.
- CoreChatRepository projects TelegramChatData and TelegramMessageData. ChatsViewModel,
  DefaultApp navigation and several actions still expect numeric IDs. ProviderError.description
  also contains Telegram wording. Before exposing a second provider, use scoped routes and
  neutral presentation models and errors for its screens. Never cast Signal rows to Telegram
  payloads or reuse Telegram media, notifications, search, retention or account state.
- Recompute MessagingEngine.supports on registry/account changes and combine it with
  chat permissions and message-specific checks. It is a snapshot of implemented engine actions,
  not a delivery guarantee. Existing Telegram-only UI remains unchanged. Keep actions hidden
  until implemented, including history sync, calls and rich media.

## Dependencies and distribution

Reviewed upstream main branches on 2026-12-15. Recheck and pin immutable revisions before use.

- [libsignal](https://github.com/signalapp/libsignal#readme) explicitly disclaims support
  outside Signal. Android needs matching org.signal:libsignal-client and libsignal-android
  from https://build-artifacts.signal.org/libraries/maven/ for current releases.
  DEFAULT currently uses Google and Maven Central. Scope a future repository to required
  artifacts, verify checksums, exclude desktop binaries and inspect packaged JNI libraries.
  The four published Android ABIs include arm64-v8a. Verify actual ABI overlap, 16 KB page
  compatibility, R8, transitive versions, APK size and device loading before enabling.
- The [Android library build](https://github.com/signalapp/libsignal/blob/main/java/android/build.gradle)
  declares min SDK 23. DEFAULT uses min 29, compile/target 36, JVM 17, AGP 8.13.2 and Gradle 8.13.
  Upstream supports JDK 21 for building libsignal from source. Check published bytecode and
  Kotlin metadata separately. [Signal Android's catalog](https://github.com/signalapp/Signal-Android/blob/main/gradle/libs.versions.toml)
  lists compile SDK 37, min 23 and libsignal-client 0.109.2 at review time.
  Its [service module](https://github.com/signalapp/Signal-Android/blob/main/lib/libsignal-service/build.gradle.kts)
  depends on internal utility and serialization projects. Adding the crypto artifacts alone
  does not implement linked-device provisioning, synchronization or session management.
- [libsignal](https://github.com/signalapp/libsignal/blob/main/LICENSE) and
  [Signal Android](https://github.com/signalapp/Signal-Android/blob/main/LICENSE) use AGPLv3.
  DEFAULT's README leaves project licensing open. Before importing or distributing code,
  review combined-work licensing, notices, corresponding source, applicable network-use
  obligations and third-party rights with counsel. Verify service access terms independently.
  No upstream code or artifacts are included here.

## Proposed storage and linking sequence

This is a design only. Phase 1 never creates secrets or persists sessions.

1. Validate direct service compatibility against the pinned official Android client and
   [provisioning schema](https://github.com/signalapp/Signal-Desktop/blob/main/protos/DeviceMessages.proto).
   Open a short-lived provisioning socket to Signal, generate ephemeral keys with reviewed
   upstream primitives and show a native QR containing the provisioning address and public key.
   Require [primary-device approval](https://support.signal.org/hc/en-us/articles/360007320551-Linked-Devices).
   Cancel on timeout, discard transient state on process death and reject replay or version mismatch.
2. Authenticate and decrypt the provisioning envelope using upstream code. Validate identity
   material and the one-time code. Complete device registration and required prekey exchange
   directly with Signal. Never mark an account authorized on QR scan alone.
3. Before accepting secrets, provision a unique non-exportable AES wrapping key per local
   account in [Android Keystore](https://developer.android.com/privacy-and-security/keystore).
   Wrap a random 256-bit database key with [AES-GCM](https://developer.android.com/privacy-and-security/cryptography),
   a fresh IV per wrap and authenticated provider, account and schema context. Atomically
   persist only version, IV, ciphertext and tag under noBackupFilesDir/signal/<random-id>/.
   Keep the account database there too. Exclude all state from backups and device transfer.
4. Use a reviewed, authenticated encrypted transactional store covering journals and temporary
   data. Protect device credentials, ACI/PNI identity keys, prekeys, trusted identities,
   sessions, sender keys and mappings. Commit ratchet changes with inbox/outbox updates
   before acknowledgement. Serialize per-account writes. Keep plaintext in memory briefly,
   clear mutable buffers where possible and exclude secrets and QR data from logs, analytics,
   saved UI state, preferences and notifications.
5. Publish authorization only after a durable commit and verified service response.
   Test interrupted registration, orphaned devices, tampering, key invalidation, restart,
   offline recovery, revocation and isolation across accounts. Fail closed on missing keys
   or authentication errors. Never silently replace a key. On unlink, stop account work,
   revoke remotely where possible, close storage and delete the alias and encrypted files.
   Require explicit relinking for recovery. Verify Telegram regression tests independently.
