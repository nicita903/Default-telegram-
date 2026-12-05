# Module architecture

The maintained overview is [ARCHITECTURE.md](../ARCHITECTURE.md). The current physical extraction and its limits are in [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md).

```text
:app ──┬──> :default ───────────────> :defaultcore
       ├──> :providers:telegram ────> :defaultcore
       └───────────────────────────> :defaultcore
```

The UI library and provider library have no project dependency on each other or the app. The provider library currently contains pure adapters, not the Android TDLib owner. Larger screens, native calling, notifications, transport and app resources remain in the app until their platform/presentation boundaries can be extracted safely.
