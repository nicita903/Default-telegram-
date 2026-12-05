# Project structure refactor

This is a partial, safe extraction into four principal modules. It does not claim that all screens or Android Telegram infrastructure have migrated.

## 1.2 follow-up

The same four modules remain. `:default` now additionally owns appearance models/composition state, `VectorMotionSpec`, `InteractiveOffset`, `MessageSelection` state and the finite `MessagePressureHold` clock. `AppearanceStore`, selection rendering/toolbar, pressure drawing/gesture dispatch and haptics remain app-owned. Package names are preserved; formerly internal state types are public for existing app callers. The moved motion tests and focused pressure/selection tests live alongside these components. Shared code has no reverse app/provider dependency. The original relocation/verification below records the earlier structural pass; current hardening is described in [DEFAULTCORE.md](DEFAULTCORE.md).

## Original and resulting graph

Previously, `:app` depended on the existing Kotlin/JVM `:core`. All provider adapters, presentation and Android infrastructure lived in the app.

```text
:app (application; com.vector.messenger)
  ├── :default (Android library; com.vector.defaultui)
  │      └── :defaultcore (existing Kotlin/JVM core, renamed)
  ├── :providers:telegram (Kotlin/JVM adapter library)
  │      └── :defaultcore
  └── :defaultcore
```

The `:providers` node is Gradle's container for the nested Telegram project, not another runtime implementation. No module depends on the app. Neither extracted library depends on the other. The package names and public signatures of relocated code are unchanged.

## Relocations

- Entire tracked `core/` implementation/build/test tree (41 files) moved to `defaultcore/`. `com.vector.core` packages, identifier codec, account registry, engine, capability contracts, legacy compatibility models/session reducers and tests were preserved. All 41 files were compared against Git HEAD with line endings normalized; no content changes were found.
- `TelegramIds.kt`, `TelegramCoreMapper.kt`, `TelegramProvider.kt` and `CoreChatRepository.kt` moved from `app/src/main/java/com/vector/messenger/telegram/provider/` to `providers/telegram/src/main/kotlin/com/vector/messenger/telegram/provider/`.
- `DefaultCoreTelegramTest.kt` and `DefaultCoreRichTelegramTest.kt` moved from the app's custom `defaultCoreTest` tree into `providers/telegram/src/test/kotlin/com/vector/messenger/`. They now run as ordinary JVM tests; the app-only `scripts/defaultcore-tests.init.gradle` was removed.
- `VectorIcons.kt`, `DesignIcon.kt` and `MessageGrouping.kt` moved from the app design package into `default/src/main/kotlin/com/vector/messenger/design/`. Existing screens consume these classes directly from the library; they are not unused placeholders. A focused grouping-boundary test was added to the library.

The seven extracted production files were also compared against Git HEAD with line endings normalized and were unchanged. There are no forwarding classes, duplicated implementations or added conversion layers.

## Gradle and dependency boundaries

`settings.gradle.kts` registers `:app`, `:default`, `:defaultcore` and `:providers:telegram`. The root declares the Android library plugin at the existing AGP version 8.13.2. Kotlin 2.3.20, JVM 17 bytecode, the JDK 21 daemon criteria, SDK 36, minimum SDK 29, Compose BOM and coroutines versions remain unchanged.

The UI library applies Android/Kotlin/Compose plugins and uses only its existing Compose UI/foundation/material dependencies plus DefaultCore. It has a component-free manifest, no app resource references and no Hilt module. The provider library uses Kotlin/JVM and coroutines plus DefaultCore. Its constructor receives the existing repository/state flows; it owns no Android service, native loading, authentication or TDLib client. Hilt still constructs the same singleton graph in the app; the moved types need no separate processor/plugin.

The renamed core is independent of Android UI and TDLib binaries. Some historical Telegram-oriented compatibility models/reducers remain there to preserve current APIs. Separating those contracts/reducers further is future work, not an assertion that the entire module is semantically provider-neutral today.

## App-owned infrastructure preserved

`DefaultApplication`, `MainActivity`, `RepositoryModule`, `TelegramModule`, the manifest and all component registrations remain in the app. `applicationId` stays `com.vector.messenger`. Source/package names for JNI classes are unchanged.

`TdlibClientManager`, secure key/configuration handling, `TdlibMessagingClient`, native JSON mappings and the official JNI bridge remain app-owned. The manager interacts with account-bound retention, notification dispatch, calling, avatars, diagnostics and Android connectivity; moving it now would create reverse dependencies or require a broader interface extraction. The extracted provider borrows this same singleton manager's flows through unchanged Hilt wiring and the same session repository. No new instance/subscription/startup policy was introduced.

Calls/Telecom, FCM receivers/services/workers, encrypted Anti-Delete storage, media recording/rendering/Media3 and generated app resources remain where they were. Their persistence paths, package identity, database/key files and retention behavior were not changed.

Most screens, ViewModels, navigation, theme/appearance and overlays remain in the app. They currently reference app-owned platform services, permission/persistence code, resources or concrete feature dependencies. The theme/motion code reads app-owned appearance composition state; media/music UI uses existing player/storage lifecycles. Moving these blindly would create cycles. Further extraction should first supply focused presentation/platform interfaces and move their matching resources and tests together. No empty media/music/ui directories were created to imply completion.

## Native/configuration packaging

No native file, recipe, ABI, source pin or manifest moved. `app/build.gradle.kts` still owns:

- `.native/telegram-x-calls` Java source references anchored through `rootProject.file`.
- App-local `src/main/jniLibs` and generated calling/sticker JNI directories.
- Telegram/Firebase configuration generation and generated resource/assets directories.
- Existing TDLib, calling and sticker checksum/provenance checks.
- Existing native license assets and `libtdjsonjava.so` packaging rule.

New libraries declare no native source directories, generated credential assets or Android services. Native binaries are packaged once by the app. Existing native scripts continue writing to the same app/root paths. No native calling rebuild or credential output is required by this refactor.

## Verification

**Gradle project configuration and 56 focused tests passed** (34 DefaultCore/session, 20 moved Telegram adapter, 2 presentation grouping tests), with no failures or skips. Module checks succeeded in 1m 12s. The single final `:app:assembleDebug` succeeded in **1m 52s** (72 actionable tasks: 32 executed and 40 up-to-date). Kotlin daemon temporary-file access was restricted; Gradle completed using its fallback compiler. Logs are ignored `structure-refactor-checks.log` and `structure-refactor-build.log`. Packaging comparison found **all 67 native-library/non-credential asset entries identical** to the pre-refactor APK: no additions, removals or changed hashes. This includes the packaged TDLib, calling and sticker libraries. The application manifest source, three native provenance manifests and three native build recipes were also verified unchanged. The final packaged manifest retains `com.vector.messenger`, its application startup class and all app-declared Android component registrations/ownership attributes. Credential asset contents were excluded from the packaging audit and never printed.

Compilation/Hilt/manifest merging and fixture checks do not prove device startup, actual chat synchronization/sends/deletion, Anti-Delete, stickers/GIFs, emoji, calls, notifications, navigation or theme behavior. Those runtime/device checks remain unverified. No runtime performance gain is claimed; the boundaries themselves add no new work.
