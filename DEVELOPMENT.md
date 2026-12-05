# Development

## Toolchain

Use the checked-in wrapper. Current project pins: Gradle 8.13, AGP 8.13.2, Kotlin/Compose compiler 2.3.20, Compose BOM 2025.10.01, KSP 2.3.6 and Hilt 2.58. Java/Kotlin output targets JVM 17. `gradle/gradle-daemon-jvm.properties` selects **Adoptium JDK 21** for Gradle; install it before building to avoid toolchain downloads. Do not upgrade one component independently.

Use Android Studio with support for this AGP, select JDK 21 for Gradle, and install Android SDK Platform 36, Build Tools 35.0.0, Platform Tools and command-line tools. Minimum device API is 29. Native packages currently target arm64-v8a.

## Windows

1. Install Git, JDK 21, Android Studio/SDK and Python 3 (the calling Java preparation helper uses only the standard library).
2. Clone this repository and open its root in Android Studio.
3. Configure `ANDROID_HOME` or ignored `local.properties` with `sdk.dir=C:/path/to/Android/Sdk`.
4. Install SDK packages and accept the SDK licenses:

   ```powershell
   & "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" "platforms;android-36" "build-tools;35.0.0" "platform-tools"
   & "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" --licenses
   py -3 scripts/Prepare-CallingJava.py
   ```

The helper validates existing checkouts and refuses mismatched source pins. It downloads only pinned Java source directories in a fresh checkout, never rebuilds native code, resets an existing checkout or starts TDLib.

## Linux

Install Git, JDK 21, Python 3 and the Android SDK/Studio. Set `JAVA_HOME` and `ANDROID_HOME` to their actual locations, then:

```bash
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" 'platforms;android-36' 'build-tools;35.0.0' 'platform-tools'
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
python3 scripts/Prepare-CallingJava.py
bash ./gradlew :app:compileDebugJavaWithJavac -x :app:verifyStickerNative --console=plain
```

Use `bash ./gradlew` because the wrapper currently has mode 100644. `.gitattributes` preserves LF for shell scripts across Windows checkouts. Linux Android source compilation is the CI target; the supplied full native bootstrap recipes are Windows/MSYS2 scripts and have not been ported or validated end-to-end on Linux.

## Compilation versus a runnable APK

Fresh clones intentionally exclude native binaries and `.native/`. The calling Java sources are nevertheless needed at compile time. After running the helper, the source-only command is:

```powershell
.\gradlew.bat :app:compileDebugJavaWithJavac -x :app:verifyStickerNative --console=plain
```

This compiles the app's Kotlin/Java and the existing core JVM dependency, including Hilt-generated bindings. The explicit exclusion is appropriate **only for this compilation check**, since the isolated sticker binary is absent. It does not produce or validate a runnable native-enabled APK. No native verification task is disabled in the application build file.

Full assembly requires the reviewed native prerequisites:

| Component | Input/output and preparation |
| --- | --- |
| TDLib | `scripts/Build-TdlibAndroid.ps1`; reviewed binaries in `app/src/main/jniLibs/`, manifest `native/tdlib-manifest.json` |
| Calling | `scripts/Build-CallingAndroid.ps1`; pinned WebRTC Java/native sources, `app/build/generated/callingJni/arm64-v8a/libdefault_calls.so`, source/license assets and manifest |
| Stickers | `scripts/Build-StickerAndroid.ps1`; requires the existing pinned libvpx source/archive from calling, produces `app/build/generated/stickerJni/arm64-v8a/libdefault_stickers.so` and license assets |

Native Windows setup requires CMake >=3.22.1, Ninja, reviewed NDK r28c (28.2.13676358), MSYS2/POSIX tools and the TDLib/OpenSSL prerequisites. Read the actual recipes and [TDLib setup](docs/TDLIB_AUTH.md) / [calling reproduction](docs/TELEGRAM_CALLING_STATUS.md) before invoking them. Preparation order:

```powershell
.\scripts\Build-TdlibAndroid.ps1 -MsysRoot C:\msys64 -Jobs 1
.\scripts\Build-CallingAndroid.ps1 -MsysRoot C:\msys64 -Jobs 4
.\scripts\Build-StickerAndroid.ps1 -Jobs 4
.\gradlew.bat :app:assembleDebug
```

Missing TDLib/calling binaries may still permit compilation but cannot provide working Telegram/calls. Stickers are required by the normal `preBuild` verification. Never substitute unreviewed binaries or edit manifest hashes merely to pass a build. `clean` removes generated calling/sticker libraries and license assets; regenerate them before full assembly. Keep native manifests, source pins, notices and wrapper JAR tracked.

## Account and installation

Copy `telegram.properties.example` to ignored `telegram.properties` and fill your developer API ID/hash from Telegram. Environment variables `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` are also supported. No developer credentials are needed for source CI. Login happens on-device using the existing authorization UI. API configuration is extractable from an APK and must not be uploaded in unreviewed build artifacts.

FCM is optional for compilation and requires real developer/provider setup for delivery. See [notifications](docs/NOTIFICATIONS.md); service-account private keys never belong in the app.

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. With an authorized arm64 device:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

An existing installation must use the same signing key. Do not uninstall or clear app data to resolve a signature mismatch without intentionally accepting loss of local sessions/retained data. Debug installation is for development; release signing and publishing require a separate explicit decision.

## Checks and CI

The original `:core` project is now `:defaultcore`; package names remain unchanged. Adapter tests moved from the app-only custom test source set into `providers/telegram/src/test/kotlin` and run with `:providers:telegram:test`, without an init script. Shared presentation code is in the `:default` Android library. All native/configuration generation remains in `:app`, so the documented native preparation paths and final APK path are unchanged. See [module structure](docs/PROJECT_STRUCTURE.md).

Run checks appropriate to a change; common optional commands are `:defaultcore:test`, `:providers:telegram:test`, `:default:testDebugUnitTest`, `:app:testDebugUnitTest`, `:app:lintDebug` and `:app:connectedDebugAndroidTest`. Device tests need a suitable device and native prerequisites. Do not run broad or destructive account tests casually against a daily-use installation.

`.github/workflows/android.yml` triggers on PRs and pushes to `main`, uses the wrapper/JDK 21/SDK packages above, prepares pinned Java sources and runs the compilation command. Gradle cache writes are disabled on PRs. It needs no secrets, native toolchain rebuild, signing key or upload step. It does **not** certify native ABI/linking, APK assembly or runtime behavior. The first remote run remains necessary to validate the hosted-runner environment.

Action configuration references: [checkout](https://github.com/actions/checkout/tree/v4), [setup-java](https://github.com/actions/setup-java/tree/v4), [Gradle setup](https://github.com/gradle/actions/tree/v4/setup-gradle), [Android SDK setup](https://github.com/android-actions/setup-android/tree/v3).
