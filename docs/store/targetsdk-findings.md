# Raising targetSdk from 28 (findings, 2026-12-21)

## Why upstream used 28
Blacks-BlackBox ships targetSdk 28 so ART's hidden-API policy for that target lets the host
process reach greylisted (max-target-p) framework internals with only warnings.

## What v0.2.0 changes to target 34
| Area | Risk at target 34 | Change |
|---|---|---|
| Hidden APIs | greylist-max-p/q/r blocked | `HiddenApiBypass.addHiddenApiExemptions("")` first thing in every process (Unsafe-based, target-independent); engine's own native `setHiddenApiExemptions` + FreeReflection still run |
| Foreground services | Android 14 rejects type 0 / undeclared types for target ≥ 34 | 50 proxy service stubs declare `foregroundServiceType="specialUse"` + subtype property; `setServiceForeground` hook reports SPECIAL_USE |
| Notifications | target ≥ 33 needs runtime POST_NOTIFICATIONS | requested once on first open |
| Receivers | target ≥ 34 needs RECEIVER_(NOT_)EXPORTED | upstream engine already adds the flag |
| PendingIntent mutability, zip path, DCL read-only | per-process compat | engine sets VMRuntime/Compatibility target to the copy's own target in copy processes; system-installed copies load read-only host APKs |
| Exported components | target ≥ 31 | manifest merge passes (built at 34 and 36 in CI) |

## Not verified
- No run on a device at target 34. GitHub-hosted arm64 runners have no `/dev/kvm` and the SDK has
  no linux-arm64 emulator package (3 attempts, 2026-12-21: no SDK on arm image → `tools` package
  missing → no KVM/emulator). x86_64 emulators would run the ARM-only engine under binary
  translation, which does not exercise its native hooks, so that was not used.
- Scoped storage (target ≥ 30): copies that write to shared /sdcard paths may behave differently.
- targetSdk 35/36: also compile; 35 adds forced edge-to-edge and 36 more large-screen rules.
  Play needs 36; not attempted until 34 is device-confirmed.

## Options if 34 breaks on device
1. Keep two builds: target-34 for Myket/Bazaar, 0.1.x (target 28) for direct download.
2. Two-process "plugin" split like commercial cloners (a 32/64-bit helper APK with its own target).
3. Ship only on Bazaar (needs ≥ 32) with target 32 — fewer behaviour changes than 34.
