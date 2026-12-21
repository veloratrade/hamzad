# Hamzad logo v2 (همزاد) — owner's framed gold tile, chosen 2026-12-22

The owner chose the **framed** version (gold frame kept), which overrides the earlier
"logo without frame" rule for this logo. Source: `hamzad-logo-v2-source.png` (owner's art, unchanged).

Refinement (keep the design, no redesign) — scripts in `tools/`:
- `rrfit.py` fits the tile's outer gold edge (rounded rectangle, per-corner radius; RMS 0.9 px).
- `tilefinal.py` repairs the dark fringe on the outer edge, de-speckles the frame band, gives the
  frame one gold hue (keeps its lighting), normalises the tile to a square (side 2016 on 2048,
  corner radius 24.3 % of the side) with an exact anti-aliased transparent outside →
  `hamzad-logo-v2-framed-2048.png` / `-1024.png`.
- `export.py` writes every size: `sizes/` (16…512, transparent outside the tile; below 160 px a
  small-size cut thickens the frame to ≥ 1.35 px so it stays visible, ≤ 192 px get a light unsharp
  mask), Android `mipmap-*` (adaptive foreground: tile 53/108 dp so its corners stay inside the
  66 dp safe circle on the black background; legacy = tile 44/48; round = tile on a black circle),
  in-app `hz_logo.png` (640 px), `hamzad-v2-playstore-512.png` (black, tile 430/512).
- `mono.py` builds the one-colour silhouette (two squares + orbit, evenodd) used for the themed
  (monochrome) launcher icon: `hamzad-v2-silhouette.svg` (108 viewport) and
  `hamzad-v2-symbol-mono.svg` (256 master).
- `sheet.py` → `launcher-sheet-light.png` / `-dark.png`: adaptive icon under circle / squircle /
  rounded masks at 48/72/96/192 px, legacy + round, and the tile from 16 to 192 px.

logo-design skill (veloratrade/dastyar `skills/design/logo-design`):
- `svg_audit.py`: mono symbol 91/100 (only near-miss-angle warnings from the curve polylines on a
  rotated design — expected); the framed tile is a raster (owner's photo-real art), so the audit
  reports `raster-image` by design.
- `export_variants.py` on the mono symbol → `variants/` (black, white, gold #D9B566, square,
  favicon, app-icon SVG + 192/512 PNG).
- `preview_sheet.py` → `preview-sheet.html` (both marks: size ladder, backgrounds, one-colour,
  squint, contexts). CI renders it to PNG (artifact `logo-preview-sheet`).
- `skills/tools/orb_normalize` is Velora's orb centring tool; not applicable to this tile.

The 0.2.4 kit (`../hamzad-*`, `../android`, `../svg`, `../small`) is kept, not deleted.
