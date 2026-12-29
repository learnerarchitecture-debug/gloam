# Gloam — Brand Guidelines

**Name:** Gloam *(archaic word for twilight / dusk)*  
**Primary tagline:** *The quiet browser.*  
**Positioning:** *Built for architecture.*  
**Attribution:** **Developed by Ayush Gupta**  
**Copyright:** © 2026 Ayush Gupta

---

## 1. Brand idea

Gloam is the calm, private, ad-free browser made for people who design and build — architects, students, engineers, and makers. The identity combines:

- **The horizon glow** — a single violet-to-dusk line: quiet, calm, end of a working day.
- **Drafting tools** — arcs, grids, titleblock metadata, precise geometry: the architecture DNA.
- **Blueprint blue** — a cool technical accent used sparingly against deep blue-black.

The name is soft; the UI is precise. No hype, no clutter, no ads.

---

## 2. Voice

- Calm, precise, direct. Short sentences.
- Never shouts, never uses dark patterns, never sells.
- Architecture-aware without jargon overload.
- Examples:
  - "No ads. No trackers. No noise."
  - "Drawings, references, and visual search in one calm workspace."
  - "Private tabs leave no trace."
  - "Developed by Ayush Gupta." (footer/About)

---

## 3. Logo system

Files in `brand/logo/`:

| File | Use |
|---|---|
| `gloam-mark.svg` | Glyph + horizon on transparent dark surfaces |
| `gloam-icon.svg` | App icon — rounded square, drafting grid, glyph, horizon |
| `gloam-wordmark.svg` | Wordmark on dark |
| `gloam-lockup-horizontal.svg` | Icon + wordmark + positioning + credit |
| `gloam-banner.svg` | 1280×640 banner (README, store, site hero) |

**Construction:** the "G" is a drafting arc with a right stem and inward bar (compass-drawn "G"); horizon underline = "ground line". Dashed compass arc + faint drafting grid tie it to architecture.

**Clear space:** at least the width of the icon's rounded corner radius (≈18% of icon size) on all sides.  
**Minimum sizes:** icon 16px (favicon), mark 24px, lockup 180px wide.  
**Do not:** recolor the glyph outside the palette, stretch, add drop shadows, place on busy photos without a dark scrim, rotate, outline, or re-typeset the wordmark.  
**Production note:** convert wordmark text to outlines and export PNG/ICO/adaptive-icon assets before store submission.

---

## 4. Color — "Blue Hour"

| Token | Hex | Role |
|---|---|---|
| `bg.base` | `#070A0F` | app background |
| `bg.surface` | `#0F1620` | toolbar, panels |
| `bg.elevated` | `#151F2C` | menus, popovers |
| `bg.overlay` | `#0B1119` | private chrome, dialogs |
| `border` | `#243041` | hairlines |
| `text.primary` | `#E8EDF3` | primary text |
| `text.secondary` | `#A9B6C5` | secondary text |
| `text.muted` | `#7D8A99` | labels, metadata |
| `accent.violet` | `#7C5CFF` | primary action start |
| `accent.dusk` | `#FF5C7A` | primary action end |
| `accent.signal` | `#3DDC97` | active protection / success |
| `accent.blueprint` | `#5BA8FF` | drafting accents, links, drawings |
| `accent.private` | `#9CA3FF` | private mode |
| `grid.line` | `#1B2A3D` | grid lines |
| `warning` | `#FFB454` | warnings |
| `danger` | `#FF4D6D` | errors / blocks |

Accent gradient: `linear-gradient(135deg, #7C5CFF 0%, #FF5C7A 100%)`.  
Use gradient only for primary actions, horizon lines, and logo; everything else uses flat blueprint blue/signal green.

Machine-readable tokens: `brand/tokens/blue-hour.json` (source of truth) and `brand/tokens/blue-hour.css` (CSS variables + helpers).

**Windows theme family (all dark, no light theme):** Blue Hour (default), Blueprint, Nocturne, and Aurora — a coloured theme whose entire palette (surfaces, chrome, lines, text tint, private hue and complementary secondary accent) follows the selected accent colour. Accent presets: theme default, violet `#7C5CFF`, coral `#FF5C7A`, electric blue `#5BA8FF`, signal green `#3DDC97`, amber `#FFB454`.

---

## 5. Typography

- **Display / UI headings:** Sora (SemiBold) — open, geometric, technical warmth.
- **Body:** Inter (Regular/Medium) — highly legible at small sizes.
- **Measurements, URLs, titleblocks, coordinates, status:** JetBrains Mono (Regular/Medium).
- Subset WOFF2 only; bundle 2 weights max per family to keep Gloam light.
- Titleblock micro-labels: 11px mono, uppercase, 0.08em tracking, muted color.

---

## 6. Layout & architectural motifs

- **Drafting grid:** 64px grid, blueprint blue at 6–8% opacity, only on empty states, new tab, boards, drawing surfaces, and onboarding — never under dense text.
- **Compass arcs:** dashed circles (`3 10` dash) at 12–14% opacity as background geometry.
- **Titleblock strips:** bottom/side metadata strips with thin rules and mono labels (e.g., `PROJECT · SCALE · UNITS · REV`).
- **Horizon glow:** one gradient line as a signature; not repeated everywhere.
- **Geometry:** 10px radius default, 1px borders, no heavy shadows; 140ms transitions; focus ring `#7C5CFF`.

---

## 7. Credits & naming rules

- Always credit as **"Developed by Ayush Gupta"** in: About/Settings, first-run onboarding end card, installer/publisher metadata, README, and store listing.
- Copyright line: **"© 2026 Ayush Gupta"**.
- Do not shorten to initials or rebrand; do not use "Gloam" as a generic lowercase class prefix outside code (`gloam-` prefix in code is fine).
- Update feed is branded **"Public Release Feed"** (host-neutral).

---

## 8. Asset export checklist (for Android & Windows shell)

- [x] PNG exports: icon 16/20/24/32/40/48/64/128/256/512/1024 → `logo/exports/` (generated by `tools/export_raster.py`)
- [x] Windows: `logo/exports/gloam.ico` (16–256, 9 sizes) — embedded in `Gloam.exe` and `GloamSetup-1.1.0.exe`
- [ ] Windows: installer wizard images, MSIX tile assets
- [x] Android: adaptive icon foreground/background (108dp) + monochrome themed icon (vector resources), Play listing icon (use `logo/exports/gloam-icon-512.png`)
- [ ] Outlined wordmark/lockup (WOFF2/Sora→paths)
- [ ] UI icons: 24px stroke set, 1.75px stroke, rounded joins
- [ ] Store screenshots & onboarding illustrations (drafting-grid motif)
