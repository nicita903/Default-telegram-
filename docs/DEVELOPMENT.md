# Module development

See [DEVELOPMENT.md](../DEVELOPMENT.md) for Windows/Linux setup, JDK/SDK versions, native prerequisites and installation. The existing wrapper and dependency versions are unchanged.

```powershell
.\gradlew.bat :defaultcore:test --tests 'com.vector.core.DefaultCore*' --tests com.vector.core.MessagingRepositoryTest :providers:telegram:test :default:testDebugUnitTest --tests com.vector.messenger.design.MessageGroupingTest
.\gradlew.bat :app:assembleDebug
```

On Linux use `bash ./gradlew` with the same arguments. Adapter tests are normal JVM tests in `:providers:telegram`; no app test init script is needed. The removed `:core` task paths must be updated to `:defaultcore` in local commands.

Native preparation still writes to `.native/`, `app/src/main/jniLibs/` and `app/build/generated/`. Generated Telegram/Firebase configuration, credentials, checksum verification and APK packaging remain in `:app`. The output is still `app/build/outputs/apk/debug/app-debug.apk`. Avoid `clean` unless ready to regenerate the app's native outputs as described in the main development guide.
