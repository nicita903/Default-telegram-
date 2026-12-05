# Repository maintenance audit — 2026-12-05

Historical maintenance snapshot. The subsequent [DefaultCore foundation pass](DEFAULTCORE.md) consolidated the earlier separate module into `:core` and expanded routing. Its current structure and verification supersede the DefaultCore-specific observations below.

## Inspection and improvement plan

Inspected the root layout, tracked files/history, Gradle module/plugin/dependency declarations, app packages, TDLib ownership, DefaultCore integration, native recipes/manifests, documentation and Git configuration before changing files. The repository has three modules (`app`, `core`, `defaultcore`); no extra modules, feature moves or runtime rewrites are warranted.

| Finding | Incremental action |
| --- | --- |
| README mixed older implementation snapshots with current features; it still described two modules, missing notifications and deferred libraries already in use | Replace with current overview and link historical reports as evidence with limits |
| No root architecture/setup/performance/contribution/release guides or GitHub templates | Add short entry-point documents and reusable review/report structure |
| No GitHub workflow | Add Android Kotlin/Java compilation on PRs and main pushes |
| Fresh clone lacks compile-time calling Java sources and mandatory APK-time sticker library | Add a pinned, cross-platform Java preparation helper; document compilation-only CI and complete native APK prerequisites separately |
| Native output and source dependencies are intentionally ignored | Preserve that policy and all provenance/source/license files; do not download replacement binaries or rebuild the native stack in CI |
| Existing ignore rules omitted artifact packages, several secret-file conventions and trace output | Extend `.gitignore`; retain samples, wrapper JAR, reviewed manifests, screenshots and measurements |
| POSIX wrapper is tracked as mode 100644 and no explicit line-ending policy existed | Use `bash ./gradlew` on Linux and add `.gitattributes`; do not bulk-renormalize history/files |
| No root project license found | Leave licensing decisions to the owner; retain third-party notices and recommend review before distribution |

## DefaultCore review

`defaultcore` contains Kotlin/JVM provider-neutral models/contracts and coroutines only. Telegram conversion and typed legacy payloads live in the app adapter package. Hilt provides one authoritative `SessionChatRepository` and the existing `TdlibClientManager`; the compatibility bridge adds no independent messaging synchronization or TDLib client. Existing UI consumers retain their repository interface, with richer Telegram operations on their existing paths. The current UI is not fully provider-neutral; further migration belongs in focused future work. No architecture/code change was needed for this audit.

## Build and performance review

Gradle pins are centrally declared; Hilt/KSP/Compose plugins are used. No obvious duplicate direct dependency declarations or safe plugin removals were identified. The JDK daemon criteria select Adoptium 21 while bytecode targets JVM 17; documentation now distinguishes these. Sensitive configuration-generation tasks deliberately avoid caching. Native verification tasks deliberately check reviewed binaries before packaging. Removing those checks, globally enabling configuration/build caching or moving generated native outputs would need separate evidence and review, so no such change was made.

CI uses Gradle's setup action for dependency caching, makes PR caches read-only, cancels superseded runs and limits the job to 30 minutes. It fetches the reviewed Telegram X and WebRTC revisions for Java source compilation only. It runs `:app:compileDebugJavaWithJavac -x :app:verifyStickerNative` with SDK 36/Build Tools 35.0.0/JDK 21. The explicit exclusion belongs only to a compilation command where no native-enabled APK is produced. Normal `assembleDebug` keeps every integrity check. CI requires no developer API/Firebase/signing secrets and performs no upload or release.

The new source helper was executed against the existing checkouts and verified both pins and required directories without mutation. Its fresh network/bootstrap path and Linux hosted-runner execution remain unverified until the first GitHub run. Workflow triggers/permissions/steps were reviewed; no remote CI result is claimed.

## Git and security findings

- Scanned 37 commits reachable from locally available refs and 942 historical blobs below 2 MB, skipping binary content. Checked common private-key, Telegram API-hash, GitHub-token, AWS-access-key, Google-API-key and service-account patterns without printing contents. No matches were found. No historical paths matching the inspected sensitive local-configuration/signing-file names were found.
- Current tracked-file inventory contained no native `.so`, APK/AAB, generated build directory, `.native/` directory, `artifacts/` directory or inspected sensitive configuration/signing paths. Checked-in binary assets are screenshots/design references, icons/audio, sticker test fixtures and the required wrapper JAR; these were preserved.
- Largest tracked file was the roughly 1.3 MB design-preview composite. No large generated archive or packaged dependency needed removal.
- `telegram.properties` and `local.properties` remain local and ignored. Their contents were not printed. Ignore probes also covered `.env.local`, generated build files and artifact APKs; the credential example, wrapper, native source manifest and screenshots remained eligible for tracking.
- This pattern scan is not an exhaustive secret/security audit. It excludes unfetched refs, unreachable objects, content at/above the size limit and unrecognized secret formats. If any credential is later found in history, rotate/revoke it with its issuer and coordinate remediation; do not merely delete the newest copy or automatically rewrite history.

## Verification

- One local `./gradlew.bat :app:assembleDebug` invocation: **BUILD SUCCESSFUL in 18s**, 51 actionable tasks (12 executed, 39 up-to-date). Log: ignored `repository-improvement-build.log`.
- Root documentation local-link targets checked: no missing files.
- `git diff --check`: passed; line-ending notices reflect the existing checkout and new policy, not whitespace failures.
- Tracked deletions: none. Existing application sources, authentication data, native dependencies and all prior working-tree changes were preserved.
- No unrelated test suite, native rebuild, Git reset/history rewrite, commit, tag, repository-setting change, release or APK upload was performed.

## File inventory for this maintenance task

Modified: `README.md`, `.gitignore`.

Added:

- `.gitattributes`
- `ARCHITECTURE.md`, `DEVELOPMENT.md`, `PERFORMANCE.md`
- `CONTRIBUTING.md`, `RELEASING.md`, `CHANGELOG.md`
- `.github/workflows/android.yml`
- `.github/pull_request_template.md`
- `.github/ISSUE_TEMPLATE/bug_report.md`, `.github/ISSUE_TEMPLATE/feature_request.md`
- `scripts/Prepare-CallingJava.py`
- `docs/REPOSITORY_AUDIT.md`

The existing uncommitted DefaultCore/Anti-Delete changes visible in Git status predate this maintenance task and were preserved. No existing Gradle file or runtime source was changed in this task.

## Remaining work

Observe the first hosted CI run and then enable the appropriate required-check/branch protection settings deliberately. Consider immutable action commit pins with an update process. Decide the root project's license and approved native/source distribution route. A future trusted native-packaging job needs reviewed artifact provenance and availability; it must not pretend compilation-only CI proves a runnable APK. Porting the full native bootstrap to Linux remains separate work. Future performance or build-speed changes require measurements, and further DefaultCore migration should stay incremental.
