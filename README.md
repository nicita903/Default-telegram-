# Default

Default is a Kotlin / Jetpack Compose Android messenger with Telegram TDLib and experimental native Signal primary registration and linked-device support.

Android application ID: `com.vector.messenger`. Minimum Android 10 / API 29; compile and target API 36. Native packages currently target arm64-v8a.

## Features and status

The standard APK includes Signal. Open navigation → **Add account** → **Signal** → **Show QR code**.
On a separate primary phone, open Signal → Settings → Linked devices and scan the code.
For a new primary registration choose **Use phone number** instead. This can unregister your
existing primary Signal application and disconnect linked devices. It does not import history.
Return to the same entry to log out locally or unlink a secondary device. Telegram keeps its existing single
session. Use `-Pdefault.enableSignal=false` for a Telegram-only build.
See [Signal validation and limitations](docs/SIGNAL_VALIDATION.md) before using history transfer.

- One existing TDLib session for authentication, chats, history, text sending and incoming updates.
- Chat search, unread indicators, pinned/archive actions, message selection, replies, reactions and permission-aware actions.
- Aurora glass appearance, AMOLED options, custom message controls and gesture/module navigation.
- Telegram media, stickers, custom emoji, GIFs, voice messages, downloads and Media3 playback; offline music uses local media permissions.
- Source-built Telegram voice calling. Video calling is disabled.
- Background notification and FCM integration; reliable delivery requires real Firebase/Telegram developer configuration and device verification.
- Account-scoped local Anti-Delete and privacy controls with their existing storage/permission limitations.
- Signed-out demonstration data stays separate from authenticated chats and is not presented as a connected account.

Implementation reports document limitations and past validation. A feature's presence in source does not establish current live-service/device verification. Start with [architecture](ARCHITECTURE.md), [DefaultCore](docs/DEFAULTCORE.md), [messaging](docs/TELEGRAM_MESSAGING.md), [media](docs/TELEGRAM_MEDIA.md), [calling](docs/TELEGRAM_CALLING_STATUS.md) and [notifications](docs/NOTIFICATIONS.md).

## Screenshots

These checked-in screenshots are historical design references, not proof of the current UI or supported networks. The current appearance is documented in [Aurora](docs/AURORA.md).

| Chats | Conversation | Module menu |
| --- | --- | --- |
| ![Chats reference](docs/screenshots/chats.png) | ![Conversation reference](docs/screenshots/conversation.png) | ![Module menu reference](docs/screenshots/module-menu.png) |

## Project layout

```text
app/             Android UI, Hilt, Telegram integration, calls, notifications, storage
default/         Android presentation library: shared icons/grouping, appearance, motion and pressure/selection state
defaultcore/     Existing Kotlin/JVM core, renamed without API changes
providers/telegram/  Pure Kotlin Telegram adapters and adapter tests
native/          JNI/CMake sources, reviewed source pins, build manifests and notices
scripts/         Native build recipes and source-preparation tools
docs/            Feature reports, screenshots and performance evidence
.github/         Android compilation workflow and contribution templates
```

The existing session repository remains authoritative. See [module boundaries and remaining extraction](docs/PROJECT_STRUCTURE.md); most screens and platform services intentionally still live in `:app`. DefaultCore lives inside `:defaultcore` and routes the unified chat stream, loaded message window, text/reply sending, editing, deletion, reaction submission, visibility reads and conversation paging through a Telegram adapter over that repository. Existing Compose rendering is preserved. DefaultCore 1.1 also routes native Telegram forwarding, photos/albums/original files, stickers/GIFs/inline results, formatted/custom-emoji text, voice, video notes and upload cancellation. History results await the existing page job. Regular video-file sending and cross-provider forwarding remain unsupported. Next steps are device validation and focused capability extensions; future providers require separate research and implementation.

## Build and install

Use the supplied Gradle 8.13 wrapper, **Adoptium JDK 21** (selected by the daemon criteria), Android SDK Platform 36, Build Tools 35.0.0 and Platform Tools. Java/Kotlin bytecode targets JVM 17. AGP is 8.13.2; Kotlin/Compose compiler is 2.3.20. Use Android Studio with support for this toolchain.

A fresh checkout needs pinned calling Java sources even for compilation. With Python 3 and Git installed:

```powershell
py -3 scripts/Prepare-CallingJava.py
.\gradlew.bat :app:compileDebugJavaWithJavac -x :app:verifyStickerNative
```

On Linux use `python3` and `bash ./gradlew` with the same arguments. This is a compilation check, not a runnable APK build. CI uses this path without credentials or native compilation.

For a complete APK, prepare the reviewed TDLib, calling and sticker libraries as described in [DEVELOPMENT.md](DEVELOPMENT.md), then run:

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Do not skip native verification for APK assembly. Do not uninstall/clear an existing installation merely to resolve signing errors: that can lose local session and retained data. The installation must use a compatible signing key.

For Telegram login, copy `telegram.properties.example` to ignored `telegram.properties` and supply your own developer API credentials. Login happens on the device. CI requires no login, Firebase or signing secrets. See [TDLib setup](docs/TDLIB_AUTH.md) for storage protection, native provenance and configuration limits. Native prerequisites are not committed; generated calling/sticker outputs are removed by Gradle clean and must be regenerated.

## Development and releases

Read [CONTRIBUTING.md](CONTRIBUTING.md), [DEVELOPMENT.md](DEVELOPMENT.md), [PERFORMANCE.md](PERFORMANCE.md), [CHANGELOG.md](CHANGELOG.md) and [RELEASING.md](RELEASING.md). CI checks Android Kotlin/Java compilation on PRs and pushes to `main`; native-enabled APK and device validation remain separate.

Keep credentials, session databases, private messages and signing material out of Git and public reports. Cloud-chat encryption and Secret Chat encryption have different properties; DefaultCore does not change Telegram encryption behavior. No independent security audit or broad performance improvement is claimed.

Third-party license texts are preserved under `native/` and app assets. Review applicable dependency/source-distribution obligations before redistribution; this task does not choose a new project license or authorize publishing.
