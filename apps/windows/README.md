# Gloam for Windows — v1.2 Shell & Installer

> **v1.5.0** adds a **password vault with Windows Hello autofill** (DPAPI-protected,
> with CSV/TSV/JSON/XLSX import from Chrome, Edge, Brave, Firefox and spreadsheets),
> **bi-directional encrypted vault sync** with the Android app plus opt-in clipboard
> and share sync, **true fullscreen** for streaming sites, **history-backed typing
> suggestions** and a cleaner new tab (no branding header). v1.5.0's **Download
> Guard** (local, offline file-type risk check with confirmation prompts and
> Downloads hub risk badges) carries over; Android is version-bumped in lockstep
> (see the root README) so existing installs on both platforms auto-update.

**Gloam — The quiet browser. Built for architecture.**  
**Developed by Ayush Gupta** · © 2026 Ayush Gupta

Gloam for Windows is a privacy-first, ad-free browser shell written in Rust
(native Win32 chrome, GDI painting, WebView2 content) and powered by the
Microsoft Edge WebView2 runtime (Chromium). It is **not yet a full Chromium
fork**; the locked long-term direction is a full Chromium fork with
`adblock-rust`. `Gloam.exe`, the installer and the uninstaller are signed with
the **Gloam Code Signing** certificate — a **self-signed** certificate, not a
public CA certificate — so signatures validate on this PC once trusted, but
Windows SmartScreen may still warn on other PCs (see
[Code signing](#code-signing)).

## Installer

| Item | Path |
|---|---|
| Installer (v1.5.0) | [GitHub Release asset](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/GloamSetup-1.5.0.exe) · built locally to `installer/out/GloamSetup-1.5.0.exe` |
| Shell executable | `target/release/Gloam.exe` (local build output) |
| Inno Setup script | [`installer/gloam.iss`](installer/gloam.iss) |
| Release notice (shown before install) | [`installer/RELEASE.txt`](installer/RELEASE.txt) |
| Code-signing public certificate + notes | [`signing/`](signing/README.md) |
| Build script | [`build-installer.ps1`](build-installer.ps1) |

**Installing:** run `GloamSetup-1.5.0.exe`. It installs per-user by default (no
administrator prompt) into `%LOCALAPPDATA%\Programs\Gloam`; you can opt into an
all-users install from the dialog. It creates a Start Menu shortcut, offers an
unchecked desktop shortcut, and registers an uninstaller under
**Settings → Apps → Installed apps → Gloam**.

Silent install / uninstall:

```powershell
.\GloamSetup-1.5.0.exe /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /DIR="C:\Temp\GloamTest"
& "C:\Temp\GloamTest\unins000.exe" /VERYSILENT /SUPPRESSMSGBOXES /NORESTART
```

**Packaged metadata:** ProductName `Gloam` · FileDescription
`Gloam - The quiet browser. Built for architecture.` · Company `Ayush Gupta` ·
Copyright `© 2026 Ayush Gupta` · Version `1.5.0` · Comments
`Developed by Ayush Gupta`. The installer uses the stable AppId
`{AE9A8AD4-B263-4C69-8FBC-7749C0C1972D}` so future versions upgrade in place.

**Requirement:** Microsoft Edge WebView2 Runtime (bundled with current Windows
10/11; otherwise install the Evergreen WebView2 Runtime from Microsoft).

## What is in v1.2

- **Browser chrome:** tabs (closable, activate by click), new-tab button,
  omnibox with Enter-to-navigate/resolve, back / forward / reload / home,
  Shields badge, Private tab button, bookmark star, Settings gear, menu with
  New tab / New private tab / Bookmarks / History / **Downloads (`Ctrl+J`)** /
  Settings (`Ctrl+,`) / Toggle shields / Recipes log / **Check for updates** /
  About Gloam / Exit.
  Opening a new tab switches to it immediately: existing tab WebViews are
  hidden and the chrome retinted before the new WebView2 controller finishes
  creating.
- **Tabs & private tabs:** each tab owns a WebView2 controller. Private tabs use
  a separate WebView2 InPrivate profile (no shared cookies/cache with normal
  tabs), tint the whole chrome toward the private hue, and open a **dedicated
  private home page** instead of the normal start page — violet private palette,
  lock hero, privacy explainer, private search and architecture bangs, with no
  bookmarks, widgets, notes, history or update card. Private tabs are excluded
  from history recording and session restore and are never written to
  `session.json`.
- **Download Guard (v1.4.2, carried over):** `downloads.rs::classify_risk` classifies every
  download locally (offline; no reputation services, nothing leaves the PC):
  executables, scripts, installers, disk images and the double-extension
  trick (`invoice.pdf.exe`) are **dangerous** and trigger a confirmation
  dialog (`MB_YESNO`, default **No**) before the fetch starts — declining
  records nothing; archives and macro-enabled Office documents are **caution**
  and download without friction. Risky files keep a ⚠ badge and warning note
  in the Downloads hub (`risk` / `doubleExtension` fields persist with the
  task). Private-tab downloads keep WebView2's untouched flow and are never
  recorded or guarded-listed.
- **Downloads hub (`gloam://downloads`, v1.4.1):** normal-tab downloads are
  intercepted from WebView2 (`DownloadStarting`) and fetched by Gloam's own
  WinHTTP manager (`downloads.rs`): files land in `Downloads\Gloam` with unique
  names, and the page shows each file's name, live progress (bytes of total,
  percent, smoothed speed, ETA), the parallel connection count and the source
  page (title + URL) and file host. Actions: pause, resume (HTTP Range),
  cancel, open, show in folder, remove and clear finished. Large files that the
  server exposes with HTTP Range are split across **up to six parallel
  connections** (`.partN` segment files, resumable per segment, merged into the
  final file on completion); smaller files and Range-less servers use a single
  resumable stream. Tasks persist in `downloads.json` (running items come back
  paused), progress events flow through the same `WM_GLOAM_EVENT` inbox as
  updates, and the page refreshes a few times per second at most. Private-tab
  downloads keep WebView2's untouched flow and are never recorded; non-HTTP(S)
  targets (e.g. `blob:`) are left to WebView2. Shields keep blocking ads and
  trackers on the source page while the download runs.
- **Full ad, tracker & scriptlet blocking (Gloam Shield):** every HTTP(S)/WS(S)
  request is checked by `gloam-filter` (real `adblock-rust 0.14.0`) against the
  bundled suite: Gloam Base plus EasyList, EasyPrivacy, uBlock Origin filters
  and privacy list, and Peter Lowe's list (**154,537 rule lines**), with
  **216 Brave scriptlet/redirect resources** (`lists/`). Blocked requests get a
  local `403 Blocked by Gloam` response; `$redirect` / `$redirect-rule` matches
  get a `200 OK` bundled stub (noop script, 1x1 GIF, silent MP4, frozen IMA SDK,
  …); `$removeparam` rewrites become local `307 Temporary Redirect` responses
  that strip tracking parameters from navigations, XHR and fetch requests
  (fetch maps to the XHR filter type, as in uBlock Origin). Counters are
  per-tab, per-session and total. Shields can be toggled from the toolbar, the
  start page or Settings. Custom filter rules typed in Settings → Privacy are
  appended to the same engine (up to 20,000 characters, stored in
  `settings.json`); network rules apply immediately and cosmetic rules or
  scriptlets apply on the next page load.
- **Cosmetic filtering & scriptlets on every site:** a document-start agent
  (`shields.rs`, top frame, http/https) asks the host for the URL-specific plan
  (`url_cosmetic_resources`): hide selectors and `:style()` actions are applied
  as an injected `<style>`, and `injected_script` scriptlets (from EasyPrivacy,
  uBlock Origin filters/privacy, etc.) are executed in the page. A bounded
  `MutationObserver` reports new class names and ids so generic rules are
  resolved on demand (`hidden_class_id_selectors`), honouring unhide exceptions
  and `$generichide`. The stylesheet is re-asserted once a second if page
  scripts remove it. Script registration follows the Shields toggle like the
  dark-mode script.
- **YouTube ad blocking:** `youtube.rs` runs at document start on YouTube
  (non-YouTube hosts return immediately). It wraps `JSON.stringify` so outgoing
  InnerTube playback requests carry the `eafg` client marker — the client user
  agent gains `; eafg`, watch `/player` requests (those with
  `attestationRequest`) send `params: "eAFgAQ"`, and embed playback contexts
  get `#reloadxhr` on their referer — which asks YouTube for its ad-free
  preview response with no server-side ad slots and no fake-buffering backoff
  (the uBlock Origin quick-fixes technique). It also strips ad metadata
  (`adPlacements`, `adSlots`, `playerAds`, `adBreakHeartbeatParams`) from
  `ytInitialPlayerResponse`, page globals and `/youtubei/v1` JSON.parse, fetch
  and XHR responses, hides masthead/feed/companion ad slots and the
  anti-adblock dialog, patches SABR backoff with one fresh session, and
  auto-skips/mutes any residual ad as a last-resort backstop. This is
  best-effort: YouTube changes frequently and server-side inserted ads cannot
  be removed client-side.
- **URL cleaning & architecture bangs:** `gloam-url` resolves omnibox input,
  strips tracking parameters (e.g. `utm_*`) when URL cleaning is on, and expands
  architecture bangs (`!archdaily`, `!dezeen`, `!divisare`, `!detail`,
  `!codes`, `!bimobject`, `!speckle`, `!sketchup`, `!revit`, `!autocad` and
  more) plus user-defined `!keyword` custom bangs configured in Settings →
  Search (`{q}` or `%s` query placeholder, HTTP(S) only, up to 40; built-ins
  win on conflicts). The cleaning toggle is respected in the omnibox, input
  resolution and document navigation.
- **Full dark mode (visited pages too):** when enabled, WebView2 is set to the
  dark preferred colour scheme and a scoped script (`dark.rs`) is registered for
  every document; light pages that do not declare a dark scheme get a
  `invert(1) hue-rotate(180deg)` filter with media/embedded content
  counter-inverted. Toggling is live on open tabs (installs/removes the script
  via `AddScriptToExecuteOnDocumentCreated` / `ExecuteScript`) and persists.
- **Themes (all dark, no light theme):**
  - **Blue Hour** — default; dusk blue, violet and coral.
  - **Blueprint** — deep navy drafting room with sky blue and amber.
  - **Nocturne** — near-black graphite with warm amber.
  - **Aurora** — coloured theme: every surface (background, chrome, toolbar,
    panels, lines, text tint, private hue) is derived from the selected accent
    colour, with a complementary secondary accent via hue rotation.
  - Accent presets: theme default, violet `#7C5CFF`, coral `#FF5C7A`, electric
    blue `#5BA8FF`, signal green `#3DDC97`, amber `#FFB454`.
- **Settings page** at `gloam://settings` (single scrollable page with sidebar
  navigation and jump links):
  - *Appearance:* theme cards, accent presets, widget toggles, full dark mode,
    24-hour clock (with live stats).
  - *Launch & home:* Continue where you left off (session restore), editable
    homepage (validated http/https URL), default page zoom (50–200%).
  - *Search:* six engines with **Google as the default** (DuckDuckGo, Brave
    Search, Bing, Startpage, Wikipedia also selectable); search-tab option —
    continue in the current tab or open every search/bang result in a new tab
    of the same privacy mode; custom bangs editor (add/remove `!keyword` →
    URL templates, shown as chips on the start and private home pages).
    Omnibox text is selected on click/focus.
  - *Widgets:* Start page widgets (clock, shields, project note, read-only
    Phone notes from Android sync, engine, calculator, unit converter,
    drafting grid) with live toggling.
  - *History:* newest-first grouped list, text filter, reopen, open in new tab,
    delete one, clear all.
  - *Privacy:* Shields, URL tracking-parameter cleaning, history recording,
    pop-up blocking, Global Privacy Control (`Sec-GPC: 1`) and Do Not Track
    (`DNT: 1`) request headers, custom filter rules (an editor for your own
    EasyList / uBlock Origin syntax rules layered on the bundled suite),
    full dark mode.
  - *Passwords & autofill:* the DPAPI-protected vault (add/remove logins), browser
    and spreadsheet import (CSV/TSV/JSON/XLSX), the Windows Hello autofill toggle
    with live Hello status, and saved-login summaries (never passwords).
  - *Device sync:* **one-time pairing** for the Gloam Android app, bi-directional
    encrypted vault exchange, and the opt-in clipboard/share mirror (see below).
  - *Updates:* see below.
  - *Data:* clear browsing data (WebView2 profile/cache/localStorage via
    `ClearBrowsingDataAll`, history, session), reset preferences, restore
    default bookmarks, clear history, reset everything, with click-again arming
    on destructive actions.
  - *Shortcuts* and *About Gloam* with attribution.
- **Android → Windows sync (one-time pairing, local network only):**
  Settings → Device sync runs an opt-in HTTP listener (`0.0.0.0:47823` by
  default, `syncPort` in `settings.json`, off unless toggled on) implemented in
  `sync.rs` on a worker thread. The Settings page shows a 12-character
  **one-time pairing code** and the server addresses (LAN IPv4 + loopback for
  `adb reverse`). The Gloam Android app posts the code once to
  `POST /api/v1/pair`; Windows consumes the code immediately and returns a
  long-lived 32-character per-device token that the phone stores privately.
  Later `POST /api/v1/sync` / `GET /api/v1/snapshot` calls authenticate with
  `X-Gloam-Device-Token` or `Authorization: Bearer <token>` and merge
  bookmarks and HTTP(S) history both ways without deleting existing items
  (dedupe by canonical URL, newest visit wins, invalid URLs rejected, private
  tabs never sync). Protocol v2 (Android v1.4) added the phone's quick notes — phone-authoritative,
  so each sync replaces the PC's stored list (newest wins, capped at 300) and
  deletions propagate; they are shown read-only in the new-tab Phone notes widget
  and counted in Settings ‘ Device sync — plus the first encrypted vault
  envelope. **Protocol v3 (v1.5)** makes the vault exchange bi-directional: the
  phone pushes an AES-256-GCM envelope (up to 2 MiB) keyed with the paired device
  token, Windows decrypts it in memory, merges the logins into its DPAPI-protected
  local vault (`vault.dat`) and answers with a fresh envelope containing the
  merged vault, so passwords move both ways automatically; envelopes are never
  stored in the clear. Two opt-in v3 mirrors join it: **clipboard sync** (latest
  copied text exchanged newer-wins via a Win32 clipboard listener, with echo
  guards) and **share sync** (links/text shared between devices, merged
  additively by id and capped newest-first). Both are off by default and never
  involve private windows. Protocol v1/v2 peers still work: v1 syncs leave
  stored notes and vault untouched, and a v2 envelope this build cannot open is
  stored and echoed as before. **New code**
  mints a fresh one-time code without breaking existing paired devices;
  **Forget all paired devices** revokes every token and issues a new code.
  The pairing code itself never works as a device token. No account, no cloud
  relay, no outbound connection; request bodies are capped at 6 MiB.
- **Updates through GitHub (native auto-update):** `update.rs` checks the public
  repository slug (built-in default `learnerarchitecture-debug/gloam`; the
  source is never shown or linked in the app) once at startup and on demand —
  menu → **Check for updates** opens Settings → Updates and starts a manual
  check immediately — over WinHTTP:
  `GET https://api.github.com/repos/{owner}/{repo}/releases?per_page=20`.
  Drafts/prereleases are ignored, releases are ordered by semantic version and
  compared with the installed version (`1.5.0`). When a newer release has a
  `GloamSetup-*.exe` asset, the new-tab page shows an update card with the
  version, date, **What’s new** release notes, **Download & install** and
  **Later** (dismisses that release tag until a newer one appears). No
  repository, release or download URL is shown or linked in the app. Clicking
  **Download & install** streams the asset over HTTPS to
  `%LOCALAPPDATA%\Gloam\updates\` with live progress (and Cancel), verifies
  size, `MZ` header and GitHub's `sha256:` asset digest when provided, then
  launches the Inno Setup installer with `/VERYSILENT /SUPPRESSMSGBOXES
  /NORESTART /CLOSEAPPLICATIONS /AUTOLAUNCH=1 /DELETEINSTALLER=1`; the
  installer deletes the downloaded setup file after a successful install
  (cancelling before install keeps it for retry). Gloam closes and the
  installer's `[Run]` entry relaunches it. Settings also offers **Download
  only**, **Install update**, **Cancel**, **Show update on new tab**, the
  automatic-check toggle and recent releases. 404/no releases, rate limits,
  network errors, a missing Windows installer asset and digest mismatches are
  reported clearly. The `v1.5.0` Release is published at
  `learnerarchitecture-debug/gloam`.
- **Local data:** `%LOCALAPPDATA%\Gloam\settings.json`, `history.json`,
  `session.json` (normal tabs only, max 32), and the WebView2 user-data folder.
  No telemetry.

### Code signing

`Gloam.exe`, `GloamSetup-1.5.0.exe` and the generated uninstaller are signed
with the Gloam Code Signing certificate (`CN=Gloam Code Signing, O=Ayush Gupta,
C=IN`, thumbprint `142CE0B601B147BE22404E4A30DA667C424270B7`, RSA 3072,
SHA-256). It is **self-signed**: the public certificate is committed at
[`signing/gloam-codesign.cer`](signing/gloam-codesign.cer), while the private
key stays in the build machine's `Cert:\CurrentUser\My` store and a
password-protected PFX backup under `%LOCALAPPDATA%\GloamSigning\` (never in
the repo). See [`signing/README.md`](signing/README.md) for trust steps and how
to pass a CA-issued certificate with `-CertThumbprint`. A self-signed
certificate does not build SmartScreen reputation, so SmartScreen may still
warn on other PCs.

### Not yet

- Full Chromium fork integration (interim runtime: WebView2).
- Maintained DNS / DoH / DoT, location shifting/tunnel, image search,
  architecture drawing/PDF tools, signed Public Release Feed updater.
- CA-issued code-signing certificate and SmartScreen reputation (the current
  certificate is self-signed); cloud sync relay / accounts (sync is over the
  local network only).
- YouTube ad blocking is best-effort against YouTube's current web client and
  has no canary or signed component-update pipeline yet; server-side inserted
  ads cannot be blocked client-side.

## Build

Prerequisites: Rust (MSVC toolchain), Windows SDK (`rc.exe`), Inno Setup 6,
and the offline cargo registry/vendor cache used by this workspace.

```powershell
# from the gloam/ repository root
cargo build --release --offline -p gloam-windows
powershell -ExecutionPolicy Bypass -File apps\windows\build-installer.ps1 -SkipBuild
```

The build script syncs `brand/logo/exports/gloam.ico` into
`shell/resources/gloam.ico`, builds `Gloam.exe` in release mode (icon + version
metadata via `shell/build.rs` + `shell/resources/gloam.rc`) unless `-SkipBuild`
is passed, signs `Gloam.exe` with `signtool`, and compiles the Inno Setup
script to `installer/out/GloamSetup-1.5.0.exe`, signing Setup and the
uninstaller through Inno Setup's Sign Tool. It looks for `signtool.exe` in the
Windows Kits installation (override with `SIGNTOOL_EXE` if needed).

The certificate is selected by thumbprint (`-CertThumbprint` or
`GLOAM_SIGN_THUMBPRINT`) or by the Gloam subject in `Cert:\CurrentUser\My`;
when missing, a self-signed code-signing certificate is generated (exported to
`%LOCALAPPDATA%\GloamSigning\`). Pass `-TrustCertificate` to trust that
self-signed certificate for the current user (`CurrentUser\Root` +
`TrustedPublisher`) so `Get-AuthenticodeSignature` reports `Valid` locally.

Optional overrides:

```powershell
.\build-installer.ps1 -Version 1.5.0 -Build 0 -SkipBuild
.\build-installer.ps1 -TrustCertificate
.\build-installer.ps1 -CertThumbprint <THUMBPRINT>   # CA-issued certificate
.\build-installer.ps1 -SkipSign                      # unsigned build
```

If Inno Setup is not on `PATH`, set `ISCC_EXE` to your `ISCC.exe`.

## Source layout

```
apps/windows/
  build-installer.ps1          # one-command release + installer build
  README.md                    # this file
  installer/
    gloam.iss                  # Inno Setup 6 script (v1.5.0)
    RELEASE.txt                # pre-install release notice
    out/GloamSetup-1.5.0.exe   # built, signed installer
  signing/
    gloam-codesign.cer         # public self-signed code-signing certificate
    README.md                  # certificate details, trust steps, CA override
  shell/
    Cargo.toml                 # package gloam-windows, bin "Gloam"
    build.rs                   # compiles + links the Win32 resource
    resources/
      gloam.rc                 # icon + VERSIONINFO (Company: Ayush Gupta), 1.5.0
      gloam.ico                # synced from brand/logo/exports/gloam.ico
    src/
      main.rs                  # entry point
      app.rs                   # app state, WebView2 wiring, actions, shortcuts
      ui.rs                    # native Win32 chrome layout, paint, hit-test, menu
      theme.rs                 # themes (Blue Hour/Blueprint/Nocturne/Aurora), settings
      pages.rs                 # shared page CSS + Recipes / About pages
      start_page.rs            # gloam://start page (normal + dedicated private home)
      settings_page.rs         # gloam://settings page
      dark.rs                  # full-dark content script
      shields.rs               # document-start cosmetic-filtering agent (+ YouTube script)
      youtube.rs               # YouTube in-player ad-blocking script
      history.rs               # local history store (+ merge for sync)
      session.rs               # session restore store
      sync.rs                  # LAN sync server, one-time pairing, device tokens
      update.rs                # hidden-source release check, download, SHA-256 verify, silent install
      web/
        settings.js            # Settings page logic
        settings.css           # Settings page styles
```

## Filter lists

The Windows shell compiles in the lists from `gloam/lists/` — Gloam Base,
EasyList, EasyPrivacy, uBlock Origin filters/privacy, Peter Lowe's list and
Brave's scriptlet/redirect resources — and appends any user rules saved under
Settings → Privacy → Custom filter rules. See
[`../../lists/README.md`](../../lists/README.md) for sources, snapshot dates,
rule counts and licences. The suite is a bundled snapshot (no runtime list
fetch); refreshing it means replacing the files and rebuilding.

## Publishing an update (GitHub Releases)

1. The public repository is `learnerarchitecture-debug/gloam` (built-in default;
   the source is intentionally not shown or editable in the app).
2. Bump the workspace version (for example to `1.5.0`), build and sign
   `GloamSetup-1.5.0.exe` with `build-installer.ps1`, and create a GitHub
   Release with tag `v1.5.0` (not a draft/prerelease) and attach
   `GloamSetup-1.5.0.exe`.
3. Installed copies on older versions detect `v1.5.0` at the next startup (or via
   **Check for updates**), show the new-tab update card with the release notes,
   and can download, verify and install it in place. GitHub's release API
   supplies the asset `digest` (`sha256:…`) automatically for uploaded assets.

The check is an unauthenticated GitHub API call (60 requests/hour per IP);
rate limiting is reported with a clear message. The updater is fail-closed:
if the asset size, `MZ` header or SHA-256 digest does not match, the file is
deleted and installation is refused.
