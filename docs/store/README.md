# Store preparation (drafts — nothing has been uploaded)

| Store | Min targetSdk (new apps) | Status |
|---|---|---|
| Myket | 34 (since 2026-10-23) | see docs/store/targetsdk-findings.md |
| Cafe Bazaar | 32 | same |
| Google Play | 36 | same; policy risks below |

Files:
- `description-fa.md` — Persian title, short + full description, keywords, permission justifications.
- `privacy-policy-fa.md` — Persian privacy policy (needs a support email and a public URL before submission).
- `icon-512.png` — 512×512 store icon rendered from the adaptive launcher icon.

Google Play risks (not blockers for Myket/Bazaar): QUERY_ALL_PACKAGES needs a declaration;
FOREGROUND_SERVICE_SPECIAL_USE needs a justification; apps that run other apps in a virtual
environment are reviewed under the Device and Network Abuse policy; non-SDK API use.
