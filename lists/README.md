# Gloam Shield filter suite

These files are compiled into `gloam-filter` at build time (`include_str!`) and
loaded by Brave's open-source **adblock-rust** engine (`adblock 0.14.0`,
MPL-2.0) inside the Windows shell. Nothing is downloaded at runtime and no
network fetch happens in the background; this is a bundled snapshot.

**Developed by Ayush Gupta · © 2026 Ayush Gupta**

## What is bundled

| File | Source | Lines loaded | Role |
|---|---|---:|---|
| `gloam-base.txt` | Gloam (Developed by Ayush Gupta) | 206 | Curated first-party-safe layer: major ad networks, analytics/tracking beacons, YouTube ad endpoints. Written for Gloam; not copied from other lists. |
| `easylist.txt` | [EasyList](https://easylist.to/) (snapshot 2026-12-27, commit `77936e1`) | 85,812 | General ad blocking across websites, including video/streaming players and YouTube. |
| `easyprivacy.txt` | [EasyPrivacy](https://easylist.to/) (snapshot 2026-12-27, commit `77936e1`) | 57,249 | Tracking, analytics, telemetry and fingerprinting endpoints. |
| `ublock-filters.txt` | [uBlock Origin filters](https://github.com/uBlockOrigin/uAssets) (`uAssets/filters`) | 5,884 | uBlock Origin's optimised general filters: site fixes, anti-adblock handling, scriptlets, streaming player rules. |
| `ublock-privacy.txt` | [uBlock Origin filters – Privacy](https://github.com/uBlockOrigin/uAssets) (`uAssets/filters/privacy`) | 1,815 | Extra privacy/tracking rules, `$removeparam` stripping and scriptlets. |
| `peter-lowe.txt` | [Peter Lowe's Ad and tracking server list](https://pgl.yoyo.org/adservers/) (2026-12-18) | 3,571 | Host-level ad/tracking server blocklist. |
| `brave-resources.json` | Brave's `adblock-rust` / `adblock-resources` scriptlet and redirect bundle (MPL-2.0) | 216 resources | Bodies for `##+js(...)` scriptlets (e.g. `set-constant`, `prevent-fetch`, `json-prune`, `nowoif`) and `$redirect` stubs (noop JS, 1x1 GIF, silent MP4, frozen IMA SDK, …). |

Totals: **154,537 filter rule lines** and **216 scriptlet/redirect resources**
(`Gloam Shield` in the UI). `gloam-filter`'s unit tests assert the loaded rule
count and that generic/specific cosmetic rules and scriptlets resolve.

## How the suite is used

- **Network blocking** — every HTTP(S)/WS(S) request is checked against the
  combined lists in `gloam-filter` before it leaves the engine; blocked
  requests are answered locally with a `403 Blocked by Gloam` response.
- **`$redirect` / `$redirect-rule`** — when a blocking rule also names a
  redirect stub, the shell serves the bundled stub body (`application/javascript`,
  `image/gif`, `video/mp4`, …) with `200 OK` instead of a hard error, so sites
  that expect an ad SDK to exist keep working without the real ad code.
- **`$removeparam`** — rewritten URLs are returned to Chromium as local
  `307 Temporary Redirect` responses, stripping tracking parameters from
  navigations, XHR and fetch requests (`fetch()` maps to the XHR filter type,
  matching uBlock Origin; without that, adblock-rust would treat it as
  `other` and skip `$xhr`/`$removeparam` rules).
- **Cosmetic hiding** — at document start the `shields.rs` agent asks the host
  for the URL-specific plan (`url_cosmetic_resources`): hide selectors,
  `:style()` actions, scriptlets and `generichide`/unhide exceptions.
  URL-specific CSS is applied immediately; generic class/id rules are resolved
  on demand as the page mutates via `MutationObserver` and
  `hidden_class_id_selectors`.
- **Scriptlets** — `injected_script` bodies assembled from the bundled
  resources are executed in the page by the host (`ExecuteScript`).
- **Custom rules** — rules saved in Settings → Privacy → Custom filter rules
  (EasyList / uBlock Origin syntax, up to 20,000 characters) are appended as an
  extra list and the engine is rebuilt; network rules apply immediately and
  cosmetic rules/scriptlets on the next page load.
- **YouTube** — `apps/windows/shell/src/youtube.rs` adds a dedicated
  document-start script on top of the list rules: outgoing InnerTube playback
  requests are tagged with the uBlock Origin `eafg` client marker
  (`params: "eAFgAQ"`, `#reloadxhr`) so YouTube returns its ad-free preview
  response; remaining ad metadata (`adPlacements`, `adSlots`, `playerAds`,
  `adBreakHeartbeatParams`) is pruned from page globals and `/youtubei/v1`
  responses; ad slots and the anti-adblock dialog are hidden; SABR backoff is
  patched; auto-skip/mute is the final backstop. Best-effort against YouTube's
  current web client.

## Licences and attribution

- **adblock-rust / Brave scriptlet resources** — MPL-2.0
  (<https://github.com/brave/adblock-rust>).
- **EasyList and EasyPrivacy** — © EasyList authors, dual-licensed GPL-3.0 /
  CC BY-SA 3.0 (<https://easylist.to/pages/licence.html>).
- **uBlock Origin filter lists** — GPL-3.0
  (<https://github.com/uBlockOrigin/uAssets/blob/master/LICENSE>), © Raymond
  Hill and uAssets contributors.
- **Peter Lowe's list** — © Peter Lowe, free to use with attribution
  (<https://pgl.yoyo.org/adservers/policy.php>).
- **Gloam Base** — © 2026 Ayush Gupta, written for Gloam.

These lists remain the work of their respective authors; Gloam bundles an
unmodified snapshot of each community list. See the header comments in each
file for original titles, versions and homepage URLs.

## Refreshing the snapshot

Replace the corresponding file in this directory with a fresh copy from the
source above (keep the original licence/header comments intact), then rebuild
and run the workspace tests:

```powershell
cargo test --offline -p gloam-filter
cargo build --release --offline -p gloam-windows
```

`brave-resources.json` is the JSON array schema of adblock-rust `Resource`
entries (`name`, `aliases`, `kind`, `content` base64, `dependencies`).
Automatic signed component updates for lists are a roadmap item
(`docs/GLOAM_SPEC.md` §4, §15); until then list refreshes ship with releases.
