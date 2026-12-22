# همزاد 0.2.9 (versionCode 12) — رفع کرش bind سرویس/JobService

From main 633bab9 (0.2.8 / vc 11 + PR #10). No UI change. applicationId (`com.velora.multiclone`),
signing key (cert SHA-256 `89b0f117…0318fb`) and data paths are unchanged, so it installs over
0.2.8 and every earlier version without uninstalling; copies' data is kept.

## What changed (PR #10, d327121)
- Phone report (SM-A266B, API 37): "Unable to bind to service ProxyService$P2/$P6", NPE on
  `AppBindData.info` when a copy's service or JobService was bound while the engine server was
  restarting (`bindApplication()` returned with `mBoundApplication` null).
- `BActivityThread.createService` / `createJobService` now check `BindReadiness` first; a component
  that cannot be bound is refused instead of crashing the copy, and logged as
  `MultiCloneProc COMPONENT_REFUSED ...` (visible in «گزارش خطا»).
- Unit test: `BindReadinessTest`.

## Version number
0.2.9 / versionCode 12 is the next pair after 0.2.8 / 11.
