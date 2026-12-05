# Release preparation

Use version tags such as `v0.1.0`, matching `versionName` in `app/build.gradle.kts`. Increase `versionCode` for installable Android updates. Existing values are `versionName = "0.1.0"` and `versionCode = 1`; this task does not bump them or assert that a release has shipped.

1. Select the reviewed commit and ensure CI passed. Verify the complete native prerequisites and provenance, license notices, merged release manifest and source-distribution obligations. The compilation-only job cannot validate native packaging.
2. Complete device checks for login/session restoration, chats/history, text/media, local retention, calls and background notifications. Record limitations. Review security-sensitive changes and dependency/native pin changes.
3. Move appropriate `CHANGELOG.md` entries from Unreleased into a version/date entry. Check versionName/versionCode and release notes together.
4. Prepare signing only through an explicitly approved local/secure process. Keep keys/passwords out of Git, workflow logs, caches and artifacts. No production signing configuration is provided here.
5. After explicit authorization, create a reviewed tag, for example `git tag -a v0.1.0 <reviewed-commit>`, and push that tag deliberately. Do not move a published tag to another commit.
6. Publish a GitHub release or upload an APK only after separate explicit authorization. Include supported ABI/API, tested commit, checksums, relevant notices, installation/signature caveats and known limitations.

No release workflow auto-publishes, and CI uploads no APKs. Tags, releases and repository settings were not changed during this maintenance task.
