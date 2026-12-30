# Gloam

**The quiet browser. Built for architecture.**  
**Developed by Ayush Gupta** · © 2026 Ayush Gupta

Gloam is a privacy-first, ad-free browser for **Windows** and **Android**, focused on the architecture field. Its long-term engine direction is a full **Chromium** fork with `adblock-rust`; the current Windows v1.1 release is a native Rust/Win32 shell hosting the **Microsoft Edge WebView2** runtime (Chromium), so it is honest to call it a WebView2-based browser shell rather than a full Chromium fork.

> Status: **v1.1 Windows release published on GitHub, built and code-signed (self-signed)** · GitHub auto-update (check → download → install) · Android WebView browser + one-time-pairing sync client + built-in APK auto-update (**signed release APK**) · Rust core crates built and tested  
> Full specification: [`docs/GLOAM_SPEC.md`](docs/GLOAM_SPEC.md) · Build status: [`docs/V1.1_ROADMAP.md`](docs/V1.1_ROADMAP.md)

---

## Windows v1.1

- **Installer:** [GloamSetup-1.1.0.exe](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.1.0/GloamSetup-1.1.0.exe) (GitHub Release `v1.1.0`) — per-user install by default, no admin prompt, Start Menu shortcut, optional desktop shortcut, uninstaller. Built locally by `apps/windows/build-installer.ps1` into `apps/windows/installer/out/` (not committed).
- **Executable:** `target/release/Gloam.exe` — embedded icon and version metadata (Product `Gloam`, Company `Ayush Gupta`, Copyright `© 2026 Ayush Gupta`, Comments `Developed by Ayush Gupta`).
- **Details:** [`apps/windows/README.md`](apps/windows/README.md)

## Android v1.1

- **APK:** [Gloam-1.1.0.apk](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.1.0/Gloam-1.1.0.apk) (GitHub Release `v1.1.0`, signed release build) — sideload on Android 10+ (minSdk 29 / target 36, `versionCode 2`, `versionName 1.1.0`).
- **Features:** WebView browser shell with Blue Hour chrome, tab strip, omnibox (Google-default search + architecture bangs), interim Gloam Shield (request-level tracker blocking + tracking-parameter cleaning), local bookmarks/history, private tabs (never recorded or synced), Settings, one-time-pairing **local-network sync** with Windows, and a built-in **auto-updater** that offers newer releases through the system package installer. The update source is never shown in the app.
- **Signing:** the APK is signed with the **Gloam Android release key** (`CN=Gloam, O=Ayush Gupta, C=IN`, RSA 3072, SHA-384; certificate SHA-256 `25:C6:B1:A8:FF:85:5F:6E:A6:4F:A7:CB:04:C7:90:D6:75:EA:14:4A:A1:EA:28:F9:20:1A:E6:B5:3E:89:88:44`). The keystore lives **outside the repository** at `%LOCALAPPDATA%\GloamSigning\gloam-release.jks`; `apps/android/keystore.properties` (gitignored) points to it. Every future update **must be signed with the same key** or Android will reject the upgrade. Without `keystore.properties` (e.g. a fresh clone), `assembleRelease` falls back to debug signing with a warning.
- **Build:** `cd apps\android` then `.\gradlew.bat :app:assembleRelease :app:bundleRelease` → `app/build/outputs/apk/release/app-release.apk` (R8-minified + resource-shrunk, signed) and `app/build/outputs/bundle/release/app-release.aab` (for Play). `:app:assembleDebug` builds the debug APK.

### What is in v1.1

- **Native browser chrome:** tabs, omnibox, back/forward/reload/home, shield badge, private tab button, bookmark star, Settings gear, menu with History and Settings (`Ctrl+,`).
- **Full ad & tracker blocking (Gloam Shield):** `gloam-filter` wraps `adblock-rust` (`adblock 0.14.0`) with the bundled suite — Gloam Base plus **EasyList, EasyPrivacy, uBlock Origin filters and privacy list and Peter Lowe's list** (154,537 rule lines), and **216 Brave scriptlet/redirect resources**. Every HTTP(S)/WS(S) request is checked before it leaves the engine (local `403 Blocked by Gloam` response); `$redirect` rules serve bundled stub resources (`200 OK`) instead of breaking the page; `$removeparam` rules return local `307` rewrites that strip tracking parameters from navigations, XHR and fetch requests (fetch shares the XHR filter type, as in uBlock Origin). A document-start agent applies URL-specific cosmetic hiding, generic class/id hiding via `MutationObserver`, `:style()` actions and scriptlet injection on every website; your own rules can be layered on top under **Settings → Privacy → Custom filter rules**. A dedicated YouTube script asks YouTube for its ad-free preview response by tagging InnerTube playback requests with the `eafg` client marker (`params: "eAFgAQ"`, the uBlock Origin quick-fixes technique), prunes any remaining ad metadata (`adPlacements`/`adSlots`/`playerAds`) from page globals and `/youtubei/v1` responses, hides ad slots and the anti-adblock dialog, handles SABR backoff, and auto-skips/mutes residual ads as a last-resort backstop. Toggle Shields and see per-tab, session and total blocked counts. Lists and licences: [`lists/README.md`](lists/README.md).
- **URL cleaning and bangs:** `gloam-url` strips tracking parameters and resolves architecture bangs; cleaning can be toggled in Settings.
- **Private tabs:** separate WebView2 InPrivate profile, visibly tinted chrome with a Private badge, lock glyph and private tab accent. Private tabs never enter history or session restore.
- **Full dark mode for web pages:** sets the WebView2 preferred colour scheme to dark and injects a scoped auto-dark script into light sites that do not ship dark styles (images and video are kept un-inverted). Can be toggled live in Settings.
- **Themes — all dark, no light theme:** Blue Hour (default), Blueprint, Nocturne, and **Aurora**, a coloured theme that derives the whole palette from the selected accent. Accent presets: theme default, violet, coral, electric blue, signal green, amber.
- **Complete Settings page** at `gloam://settings`:
  - Appearance: themes, accent colour, widgets, full dark mode, 24-hour clock.
  - Launch & home: continue where you left off (session restore), homepage, default zoom.
  - Search: **Google (default)**, DuckDuckGo, Brave Search, Bing, Startpage, Wikipedia; open searches in the current tab or in a new tab.
  - History: filter, reopen, open in new tab, remove entries, clear all.
  - Privacy: Shields, custom filter rules (your own EasyList / uBlock Origin syntax rules layered on the bundled suite), URL cleaning, history recording, pop-up blocking, Global Privacy Control / Do Not Track headers, full dark mode.
  - Device sync: **one-time pairing** between the Gloam Android app and this PC over the local network (see [Android → Windows sync](#android--windows-sync)).
  - Updates: **automatic update check** on startup (on by default) against Gloam's built-in update source; shows available releases and release history, downloads the Windows installer over HTTPS, verifies it against the published SHA-256 digest, installs silently and relaunches Gloam. The new-tab page shows an update card with **What’s new**, **Download & install** and **Later**. The update source is never shown or linked in the app.
  - Data: clear browsing data (WebView2 profile + history + session), reset preferences, restore default bookmarks, clear history, reset everything.
  - Shortcuts and About pages.
- **Code signing:** `Gloam.exe`, `GloamSetup-1.1.0.exe` and the uninstaller are signed with the **Gloam Code Signing** certificate (`CN=Gloam Code Signing, O=Ayush Gupta, C=IN`, RSA 3072, SHA-256). It is a **self-signed** certificate (public `.cer` in [`apps/windows/signing/`](apps/windows/signing/README.md)), not a public CA certificate: it validates locally once trusted, but does not establish SmartScreen reputation on other PCs.
- **Local-first storage:** `%LOCALAPPDATA%\Gloam\settings.json`, `history.json`, `session.json` and the WebView2 profile. No telemetry.

### Auto-update through GitHub

Gloam checks `https://api.github.com/repos/learnerarchitecture-debug/gloam/releases` once at startup (and whenever you press **Check for updates** in Settings). Drafts and prereleases are ignored and versions are compared as semantic `major.minor.patch` triples against the installed `1.1.0`. The check is native Rust/WinHTTP, not page JavaScript, and the only network traffic is the GitHub Releases API request and the release-asset download.

- When a newer stable release exists, the **new-tab page** shows an update card with the version, release date, **What’s new** release notes, **Download & install** and **Later**. **Later** hides the card for that release tag only (stored in `settings.json`); a newer release appears again. The update source (repository, release or download URL) is never displayed or linked anywhere in the app.
- **Download & install** downloads the release's `GloamSetup-*.exe` asset to `%LOCALAPPDATA%\Gloam\updates\`, streams progress to the new-tab page and Settings, and verifies the file size, `MZ` executable header and the published `sha256:` asset digest when provided. It then runs the Inno Setup installer silently and relaunches Gloam via `/AUTOLAUNCH=1`.
- Settings → Updates shows the same native state with extra actions: **Download only**, **Install update**, **Cancel**, **Show update on new tab**, the **Check for updates automatically** toggle and recent releases. Errors (no releases, rate limit, network failure, missing installer asset, digest mismatch) are shown in place without exposing the update source.
- The public repository `learnerarchitecture-debug/gloam` carries the `v1.1.0` Release with the signed `GloamSetup-1.1.0.exe` and `Gloam-1.1.0.apk` assets; publishing a later Release with a higher tag and the matching `GloamSetup-*.exe` / `Gloam-*.apk` assets is all that is needed for installed copies to detect and install it.
- **Android** uses the same repository through a built-in updater (`UpdateClient.kt`): at startup it looks for a newer published release with a `Gloam-*.apk` asset, shows a minimal "Update available" prompt with the **What's new** notes, then downloads the APK over HTTPS (verifying size and the `PK` package header) and hands it to the system installer via a `FileProvider` content URI. The update source is never shown, linked or configurable in the app, and **Later** dismisses a release tag until a newer one appears. The attached `Gloam-1.1.0.apk` is the **release-signed** build; updates must keep the same signing key.

### Android → Windows sync

Sync is **local-network only**: the PC hosts a private HTTP endpoint while *Settings → Device sync → Local sync server* is on (off by default, default port `47823`). There is no account, no cloud relay and no outbound sync connection.

1. On Windows, enable **Local sync server** in Settings. A 12-character **one-time pairing code** (for example `ABCD-EFGH-JKLM`) is shown with the server address (`http://<PC-LAN-IP>:47823`, or `http://127.0.0.1:47823` over USB with `adb reverse tcp:47823 tcp:47823`).
2. On Android, open the browser menu (⋮) → **Sync with Windows**, enter the Windows address (and port if not `47823`) plus the pairing code, and tap **Pair**. The phone calls `POST /api/v1/pair`; Windows consumes the code immediately and returns a 32-character per-device token, which the phone stores in its private app storage, then pulls the existing bookmarks/history once. **Sync now** re-runs the two-way merge; **Forget this device** revokes the token.
3. Later syncs (`POST /api/v1/sync`) authenticate with that device token (`X-Gloam-Device-Token` or `Authorization: Bearer ...`) and merge **bookmarks and browsing history** both ways without deleting existing local items. The pairing code is never needed again.
4. Re-pairing the same phone rotates its token; **New code** lets you add another device without disturbing existing ones; **Forget all paired devices** revokes every device token and issues a fresh pairing code.

Endpoints: `GET /api/v1/ping` (unauthenticated status/protocol check), `POST /api/v1/pair` (one-time code → device token), `GET /api/v1/snapshot` (pull), `POST /api/v1/sync` (push + pull). Incoming URLs are normalized/rejected like local bookmarks, private tabs are never recorded or synced, and request bodies are capped at 512 KB. Sync speaks plain HTTP on the local network only and is intended for trusted home/office Wi-Fi or the USB `adb reverse` path.

### Not yet in v1.1

- Full Chromium fork integration (current runtime: Edge WebView2).
- Maintained DNS / DoH / DoT and router, location shifting/tunnel, image search, drawing/PDF and reference-board tools, signed Public Release Feed updater.
- CA-issued code-signing certificate and SmartScreen reputation (the current certificate is self-signed); cloud sync relay/accounts (sync is local-network only).

### Requirements

Windows 10 (1809+) or Windows 11, 64-bit, and the Microsoft Edge WebView2 Runtime (included with current Windows; otherwise install the Evergreen WebView2 Runtime from Microsoft).

### Build and test

Run from the `gloam/` directory:

```powershell
cargo test --offline
powershell -ExecutionPolicy Bypass -File apps\windows\build-installer.ps1
```

The installer script syncs `brand/logo/exports/gloam.ico`, builds `Gloam.exe` in release mode with `-p gloam-windows --offline`, code-signs `Gloam.exe`, Setup and the uninstaller with the Gloam code-signing certificate (creating a self-signed one in `Cert:\CurrentUser\My` if none exists; `-TrustCertificate` also trusts it locally, `-CertThumbprint` selects a CA-issued certificate, `-SkipSign` builds unsigned), and compiles `apps/windows/installer/gloam.iss` with Inno Setup 6 to `apps/windows/installer/out/GloamSetup-1.1.0.exe`. See [`apps/windows/signing/README.md`](apps/windows/signing/README.md).

---

## Why Gloam

- **Quiet:** no ads, no sponsored tiles, no feeds, no telemetry.
- **Private:** private tabs on an isolated profile, ad/tracker/scriptlet blocking across all sites (Gloam Shield: EasyList, EasyPrivacy, uBlock Origin, Peter Lowe, Gloam Base + custom rules), YouTube ad blocking (ad-free request shaping, response pruning and backstops), URL tracking-parameter cleaning, GPC/DNT headers, local-only history and settings.
- **Architecture-first:** architecture bangs today; reference boards, project workspaces, drawing/PDF studio and visual precedent search are on the roadmap.
- **Yours:** host-neutral UI and a planned signed, host-neutral release feed.

## Locked technical direction

| Area | Choice |
|---|---|
| Browser engine | Full **Chromium** fork (Windows + Android) |
| Ad-block engine | **`adblock-rust`** + signed filter/scriptlet/YouTube component updates |
| Core language | **Rust** shared core + C++ Chromium integration + Kotlin/Java Android UI |
| Platforms | Windows 10/11 64-bit · Android 10+ |
| Location shifting | WireGuard/SOCKS5 + optional signed on-demand component, per-site profiles, leak-tested spoof bundle |
| Updates | Signed **Gloam Public Release Feed** (host-neutral; staged rollout + rollback) |
| Credit | **Developed by Ayush Gupta** |

## Repository layout

```
gloam/
  Cargo.toml                  # Rust workspace root
  brand/                      # guidelines, logo SVGs/exports, Blue Hour tokens, social banner
  docs/GLOAM_SPEC.md          # complete feature & architecture specification
  docs/V1.1_ROADMAP.md        # v1.1 build status & milestones
  core/crates/
    gloam-recipes/            # automation recipe engine (schema, capabilities, simulator, CLI)
    gloam-feed/               # signed Public Release Feed (manifests, rollout, verification)
    gloam-filter/             # adblock-rust wrapper + Gloam Shield suite (network, redirects, cosmetics, scriptlets)
    gloam-url/                # URL resolution, tracking-parameter cleaner, architecture bangs
  core/recipes/examples/      # example automation recipes
  lists/                      # bundled filter lists + Brave scriptlet resources (see lists/README.md)
    gloam-base.txt            # curated Gloam filter layer (ABP syntax)
    easylist.txt easyprivacy.txt ublock-filters.txt ublock-privacy.txt peter-lowe.txt
    brave-resources.json      # scriptlet/redirect resource bundle (MPL-2.0)
  apps/windows/
    shell/                    # Rust Win32 + WebView2 shell (package gloam-windows, bin Gloam.exe)
    installer/                # Inno Setup 6 script + release notice -> GloamSetup-1.1.0.exe
    signing/                  # Gloam Code Signing public certificate + trust notes
    build-installer.ps1       # one-command build + code-sign + installer
  apps/android/               # Android WebView browser shell + sync client + built-in APK auto-updater (release-signed)
  chromium/                   # planned pinned Chromium fork + src/gloam integration
  canary/                     # planned scheduled ad/YouTube/leak canary harness
```

## Build plan (next milestones)

1. **Foundation:** Rust workspace (`gloam-core`), engine adapter contracts, build checks, feed manifest schema.
2. **Core crates:** DNS/router, adblock bridge, URL cleaner, filter component loader, vault/store.
3. **Windows:** full Chromium host + retained UI/theme/settings/private mode, updater client, code signing.
4. **v1.0 features:** DNS/DoH/DoT, location profiles, security baseline, search engines, image search, architecture tools.
5. **v1.1:** visual recipe builder, WASM recipes, expanded automation, signed feed integration, Android.

## Attribution

**Developed by Ayush Gupta**  
© 2026 Ayush Gupta. All rights reserved.
