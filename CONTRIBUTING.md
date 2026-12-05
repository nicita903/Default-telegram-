# Contributing

Start with [development setup](DEVELOPMENT.md) and [architecture](ARCHITECTURE.md). Default currently connects to Telegram only; future providers require separate feasibility and supported-API work.

Use focused branches: `feature/<topic>`, `fix/<topic>`, `refactor/<topic>` or `docs/<topic>`. Tool-created branches may retain their mandated prefix, such as `codex/<topic>`. Keep one reviewable purpose per pull request and preserve unrelated working-tree changes.

Before opening a PR:

- Explain the concrete problem, resulting behavior and material limitations.
- Run the appropriate compilation/build checks and report exact results. Explain missing native prerequisites or unverified device behavior. Use focused tests for meaningful behavior changes.
- Preserve the single TDLib owner, authorization/storage lifecycle, message permission checks and existing feature data. DefaultCore migration must be incremental.
- Keep native source pins, manifests, license notices and build scripts reviewable. Do not commit generated packages, downloaded sources or binaries.
- Include sanitized screenshots for UI changes and comparable measurements for performance claims.
- Update the relevant current documentation and `CHANGELOG.md` for user-visible changes. Older implementation reports remain historical evidence.

Never include API hashes, account/session databases, signing keys, push tokens, login codes or private message content in commits, issues or logs. Review `git diff --cached` and staged filenames before committing. Ignoring a file does not remove a historical disclosure. If a secret was committed, rotate/revoke it with its issuer and tell maintainers privately; do not rewrite history automatically. Follow any private vulnerability-reporting channel configured on the repository; do not post exploit details or credentials in a public issue.

CI checks Android Kotlin/Java compilation from a fresh source checkout. It is not a native-enabled APK build or device test. Maintainers should require the check for merges through GitHub branch settings after its first successful remote run; those settings are not changed by this patch.

Release procedure and tag conventions are in [RELEASING.md](RELEASING.md). Publication, signing changes and APK uploads require explicit authorization.
