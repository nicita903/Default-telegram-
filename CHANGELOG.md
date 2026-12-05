# Changelog

## Unreleased

### Added

- DefaultCore 1.1 routing for native Telegram forwarding, prepared photo/file uploads, expressions/formatted text, voice, video notes and upload cancellation/progress, plus awaited history results and typed messaging errors. Existing UI rendering and the single TDLib session are retained; live-device validation remains separate.

- DefaultCore foundation inside the existing `:core` module with qualified identities, multi-account-ready routing, a real Telegram adapter, shared streams and incremental message commands; the earlier separate `:defaultcore` module has been consolidated.
- Architecture, development, performance, contribution and release documentation; GitHub issue/PR templates and Android source-compilation CI.
- Cross-platform preparation helper for pinned calling Java sources.

### Changed

- DefaultCore 1.2 hardening: consumer-scoped UI projections, cancellation of superseded mappings, fewer single-account list copies, and rate-limited queue diagnostics. Shared appearance/motion/pressure/selection state now lives in `:default`; app-owned persistence and gesture behavior remain. Device performance remains unmeasured.

- Renamed the existing core module to `:defaultcore`; extracted pure Telegram adapters/tests to `:providers:telegram` and shared presentation primitives to `:default`. Platform services and most screens remain app-owned for incremental migration.

- Updated repository overview and Git exclusions for local credentials, build packages and profiler output.
- Added explicit cross-platform text-file line-ending rules.

These entries describe the current working tree and are not a published release. Earlier feature history remains in Git and the existing implementation reports under `docs/`; no release dates or historical versions are inferred here.
