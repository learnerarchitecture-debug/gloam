<div align="center">

<img src="brand/logo/exports/gloam-icon-128.png" alt="Gloam" width="104" height="104">

# Gloam

**The quiet browser. Built for architecture.**

[![Windows 10/11](https://img.shields.io/badge/Windows-10%2F11-5BA8FF?style=for-the-badge&logo=windows&logoColor=white)](#-windows-v12)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC97?style=for-the-badge&logo=android&logoColor=white)](#-android-v12)
[![Privacy first](https://img.shields.io/badge/Privacy-first-7C5CFF?style=for-the-badge)](#-why-gloam)
[![No ads](https://img.shields.io/badge/No_ads-No_telemetry-FF5C7A?style=for-the-badge)](#-why-gloam)

### ⬇️ Get Gloam v1.5.0

[![Download Gloam v1.5.0](https://img.shields.io/badge/Gloam_v1.5.0-Download_now-7C5CFF?style=for-the-badge&logo=github&logoColor=white)](https://github.com/learnerarchitecture-debug/gloam/releases/tag/v1.5.0)

[![Windows installer](https://img.shields.io/badge/Windows-GloamSetup--1.5.0.exe-5BA8FF?style=for-the-badge&logo=windows&logoColor=white)](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/GloamSetup-1.5.0.exe)
[![Android APK](https://img.shields.io/badge/Android-Gloam--1.5.0.apk-3DDC97?style=for-the-badge&logo=android&logoColor=white)](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/Gloam-1.5.0.apk)

**Developed by Ayush Gupta** · © 2026 Ayush Gupta

</div>

---

Gloam is a privacy-first, ad-free browser for **Windows** and **Android**, focused on the architecture field. Its long-term engine direction is a full **Chromium** fork with `adblock-rust`; the current Windows release is a native Rust/Win32 shell hosting the **Microsoft Edge WebView2** runtime (Chromium), so it is honest to call it a WebView2-based browser shell rather than a full Chromium fork.

> **Status:** v1.5.0 released for Windows + Android ? passwords & Windows Hello autofill, bi-directional encrypted vault sync, clipboard + share sync, true streaming fullscreen, typing suggestions, Download Guard on both platforms, built-in updates with the source hidden, privacy-first, local-first, no telemetry  
> 📘 Full specification: [`docs/GLOAM_SPEC.md`](docs/GLOAM_SPEC.md) · 🧭 Build status: [`docs/V1.1_ROADMAP.md`](docs/V1.1_ROADMAP.md)

## What's new in v1.5.0

**Windows**

- **Passwords & autofill:** a DPAPI-protected local vault (Settings ? Passwords & autofill) with import from Chrome, Edge, Brave, Firefox and spreadsheet CSV/TSV/JSON/XLSX exports. Login forms show a quiet Gloam chip; tapping it verifies you with **Windows Hello** (PIN, face or fingerprint) before the matching site's username and password are filled. The page never sees the vault, prompts are rate-limited and private tabs are never autofilled.
- **Sync protocol v3:** the encrypted vault exchange is now **bi-directional** ? Windows decrypts the phone's envelope with the paired device token, merges logins into the local vault and sends the merged vault back, so passwords move both ways automatically. Two opt-in mirrors join it: **clipboard sync** (latest copied text, newer wins) and **share sync** (links/text shared between devices).
- **True fullscreen for streaming sites:** HTML5 fullscreen on YouTube/Netflix hides every piece of Gloam chrome and the window frame; leaving restores the toolbar exactly.
- **History-backed suggestions** while you type in the omnibox and on the start page, including a continue-as-search row (off in private tabs).
- **A calmer new tab:** the branding header is gone.

**Android**

- **Vault sync v3:** logins and contact details exchange with Gloam on Windows both ways and merge automatically.
- **Share target:** text/plain shares from any app land in Gloam's share inbox and can be synced to your PC (with a quiet confirmation sheet).
- **Clipboard sync** with echo protection ? copy on the phone, paste on the PC, and back.
- **XLSX vault import** joins the existing CSV/TSV/JSON/HTML importers.
- **Biometric-gated autofill hardening**, history-backed suggestions with a continue row, keyboard auto-dismiss after search, chrome-free fullscreen video, and a cleaner new tab.

## ✨ What's new in v1.4.2 (carried over)

**🪟 Windows**

- 🛡️ **Download Guard** — every download is classified locally (offline; nothing leaves the PC): executables, scripts, installers, disk images and the classic double-extension trick (`invoice.pdf.exe`) ask for an explicit confirmation before downloading, and risky files stay flagged with a ⚠ badge and warning in the Downloads hub. Declining downloads nothing and records nothing.
- 📋 **Guard in the Downloads hub** — dangerous/caution badges and plain-language warnings sit right on each file row, next to progress and source.

**🤖 Android**

- 🛡️ **Download Guard** — the same local type check protects normal-tab downloads and media-sniffer downloads: a confirmation sheet appears before risky file types are fetched, and the Downloads panel keeps ⚠ warnings on dangerous (and caution) files.
- ⚠ **Caution tier** — archives and macro-enabled Office documents download without friction but stay visibly flagged ("can carry anything — scan before opening").

## ✨ What's new in v1.4.1

**🪟 Windows**

- ⬇️ **Downloads hub** (`gloam://downloads`, menu → Downloads, `Ctrl+J`) — which file, live progress (bytes of total, percent, speed, ETA), connection count and the page it came from; pause, resume, cancel, open, show in folder, remove, clear finished.
- ⚡ **Full-capacity downloads** — up to six parallel HTTP Range connections for large files, merged automatically; interrupted downloads resume per segment. Files save to `Downloads\Gloam`, tasks survive restarts (running items come back paused).

**🤖 Android**

- ⬇️ **Downloads panel upgrades** — live speed/ETA/percent/connection count plus the source page and file host for every file, with a live progress bar.
- ⚡ **Segmented parallel downloads** — up to six Range connections merged on completion, per-segment resume, and a size-change guard that restarts cleanly if a server's file changed.

Both releases keep downloads **private and local**: stored only on the device, never synced, and private-tab downloads are never recorded on either platform. Earlier highlights (v1.4.0: per-site shields + element picker, reading list, tab groups/workspaces, notes & vault sync, permission manager; v1.3: full Android Shield engine, widgets, private windows) live in the [v1.4.0 Release notes](https://github.com/learnerarchitecture-debug/gloam/releases/tag/v1.4.0).

## 🚀 Download

| Platform | Download | Notes |
|---|---|---|
| 🪟 **Windows 10/11** (1809+, 64-bit) | [![Windows installer](https://img.shields.io/badge/Windows-GloamSetup--1.5.0.exe-5BA8FF?style=flat-square&logo=windows&logoColor=white)](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/GloamSetup-1.5.0.exe) | Release `v1.5.0` · per-user install by default, no admin prompt, Start Menu shortcut, optional desktop shortcut and uninstaller. Requires the Microsoft Edge WebView2 Runtime (included with current Windows). Self-signed code-signing certificate (see [Signing & trust](#-signing--trust)). |
| 🤖 **Android 10+** (minSdk 29 / target 36) | [![Android APK](https://img.shields.io/badge/Android-Gloam--1.5.0.apk-3DDC97?style=flat-square&logo=android&logoColor=white)](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/Gloam-1.5.0.apk) | Release `v1.5.0` · release-signed APK (`versionCode 11`, `versionName 1.5.0`), sideload on Android 10+. The Android App Bundle (`app-release.aab`) is produced by the same build for Play distribution. |

## Windows v1.5

- **Installer:** [`GloamSetup-1.5.0.exe`](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/GloamSetup-1.5.0.exe) (GitHub Release `v1.5.0`) — built locally by [`apps/windows/build-installer.ps1`](apps/windows/build-installer.ps1) into `apps/windows/installer/out/` (not committed).
- **Executable:** `target/release/Gloam.exe` — embedded icon and version metadata (Product `Gloam`, Company `Ayush Gupta`, Copyright `© 2026 Ayush Gupta`, Comments `Developed by Ayush Gupta`).
- **Details:** [`apps/windows/README.md`](apps/windows/README.md)
- **Scope of 1.5.0:** adds the password vault with Windows Hello autofill and browser-export import, bi-directional encrypted vault sync plus opt-in clipboard/share sync, true streaming fullscreen, typing suggestions and a cleaner new tab; Download Guard carries over. 1.4.2 added **Download Guard** — a local, offline file-type check on every download. Executables, scripts, installers, disk images and double-extension names (`invoice.pdf.exe`) ask for confirmation before downloading; archives and macro documents download freely but stay flagged as caution. Risky files keep a ⚠ badge in the Downloads hub. Nothing about the check leaves the PC, and declining a download records nothing. 1.4.1's Downloads hub and parallel multi-connection downloads carry over. Both platforms are version-bumped in lockstep so earlier installs auto-update.

### What is in Windows v1.2

- 🧭 **Native browser chrome:** tabs, omnibox, back/forward/reload/home, shield badge, private tab button, bookmark star, Settings gear, menu with History, Settings (`Ctrl+,`), New tab (`Ctrl+T`), New private tab (`Ctrl+Shift+N`), Bookmarks, Recipes log, **Check for updates**, About and Exit.
- ⚡ **Instant tab switching:** opening a new tab immediately hides all other tab WebViews, applies the active tab's theme and updates the omnibox/title — no wait for the new WebView2 controller.
- 🕶️ **Private tabs & private home:** a dedicated WebView2 InPrivate profile, private-tinted chrome and tab strip, lock glyph and a **separate private home screen** (violet palette, privacy explainer, private search, no bookmarks/widgets/notes/update card). Private tabs never enter history, session restore or sync.
- 🎨 **Themes — all dark, no light theme:** **Blue Hour** (default), **Blueprint**, **Nocturne**, and **Aurora** (derives the whole palette from the selected accent). Accent presets: theme default, violet, coral, electric blue, signal green, amber.
- 🛡️ **Gloam Shield:** see [Gloam Shield & privacy](#-gloam-shield--privacy) for the full technical detail.
- 🌐 **URL cleaning and bangs:** `gloam-url` strips tracking parameters and resolves architecture bangs; cleaning can be toggled in Settings.
- 🌙 **Full dark mode for web pages:** WebView2 preferred dark colour scheme plus a scoped document-start auto-dark script for light sites that do not ship dark styles (images and video stay un-inverted). Toggle live in Settings.
- 🏠 **Start page & widgets:** Blue Hour start page with search, architecture bangs (including custom bangs), widgets (clock, shields, project note, read-only **Phone notes** synced from Android, search engine, calculator, unit converter), bookmark arrangement, session stats and the update card on normal tabs — replaced by the private home on private tabs.
- ⚙️ **Complete Settings page** at `gloam://settings`:
  - **Appearance:** themes, accent colour, widgets, full dark mode, 24-hour clock.
  - **Launch & home:** continue where you left off (session restore), homepage, default zoom.
  - **Search:** **Google (default)**, DuckDuckGo, Brave Search, Bing, Startpage, Wikipedia; architecture bangs (`!archdaily`, `!dezeen`, `!divisare`, `!codes`, `!bimobject`, `!speckle`, `!sketchup`, `!revit`, `!autocad` and more); editable **custom bangs** with `{q}` / `%s` query templates; open searches in the current tab or in a new tab.
  - **History:** filter, reopen, open in new tab, remove entries, clear all.
  - **Privacy:** Shields, custom filter rules (your own EasyList / uBlock Origin syntax rules layered on the bundled suite), URL cleaning, history recording, pop-up blocking, Global Privacy Control / Do Not Track headers, full dark mode.
  - **Device sync:** one-time pairing between the Gloam Android app and this PC over the local network, with synced phone notes, the bi-directional encrypted vault exchange and the opt-in clipboard/share mirror (see [Android → Windows sync](#-android--windows-sync)).
  - **Updates:** automatic update check on startup (on by default) against Gloam's built-in update source; available releases and release history; downloads the Windows installer over HTTPS, verifies it against the published SHA-256 digest, installs silently and relaunches Gloam. The downloaded installer removes itself after a successful install (cancelled installs keep it for retry). The new-tab page shows an update card with **What's new**, **Download & install** and **Later**. The update source is never shown or linked in the app.
  - **Data:** clear browsing data (WebView2 profile + history + session), reset preferences, restore default bookmarks, clear history, reset everything.
  - **Shortcuts** and **About** pages.
- ✍️ **Code signing:** `Gloam.exe`, `GloamSetup-1.5.0.exe` and the uninstaller are signed with the **Gloam Code Signing** certificate (see [Signing & trust](#-signing--trust)).
- 💾 **Local-first storage:** `%LOCALAPPDATA%\Gloam\settings.json`, `history.json`, `session.json` and the WebView2 profile. No telemetry.

## 🤖 Android v1.2

- **APK:** [`Gloam-1.5.0.apk`](https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.5.0/Gloam-1.5.0.apk) (GitHub Release `v1.5.0`, signed release build) — sideload on Android 10+ (minSdk 29 / target 36, `versionCode 11`, `versionName 1.5.0`, only third-party dependencies: official `androidx.core:core:1.13.1` for `FileProvider` and `androidx.webkit:webkit:1.17.1` for document-start script injection).
- **v1.4 additions:** per-site Shield controls and an element picker/zapper; scriptlet (`##+js(...)`) execution from the bundled resources and `$removeparam` rewrites in the on-device engine; a reading list that keeps offline article copies; tab groups and named workspaces; a quick-notes pinboard; per-site permissions (JavaScript, images, cookies, third-party cookies, pop-ups, location); an opt-in encrypted vault sync envelope; a resumable download manager with a media sniffer; reader upgrades (font, size, theme, text-to-speech with highlighting and article archive); configurable gestures and one-hand controls; home customization with an offline sun/blue-hour strip, widget ordering and quick actions; private-tab extras (`FLAG_SECURE` toggle, in-memory private history, private download confirmation); and the expanded architecture bangs with editable custom bangs. A downloaded update APK is removed automatically once the installed version starts, and stale update files are cleared before a new download.
- **Features:**
  - 📐 **Edge-to-edge, screen-fit UI:** the root applies real status-bar, display-cutout, navigation-bar and IME insets on Android 11+ (`setDecorFitsSystemWindows(false)` + `WindowInsets` listener) and requests insets again on rotation/config changes; the toolbar is a floating Blue Hour card with vector icons (back, forward, reload, menu) and a flexible weighted omnibox; tabs live in a full-screen **card switcher** (adaptive 1-4 column grid of rounded tab cards with tinted site previews, monograms, titles, hosts, active outline, private chips and per-card close) opened from a floating tab dock over the page, so the header carries no tab strip; dialogs use dp spacing, scroll containers and keyboard resize; local home pages use `viewport-fit=cover`, clamped typography, wrapping top bars/buttons, a responsive auto-fit bookmarks grid and narrow-screen media queries down to small split-screen widths.
  - 📥 **Import from browsers:** reachable from the menu, Home and Settings. The import hub lists installed browsers via Android package visibility (`<queries>` for http/https browsers) with per-browser guidance and a shared-provider check, plus an all-browsers check and the system file picker. Supported files: Netscape bookmarks HTML (Chrome/Edge/Firefox/Samsung Internet/Brave), Chrome/Firefox bookmarks JSON, Chrome/Edge/Brave password CSV, generic history/bookmark/password/contact CSV and JSON (including Firefox logins and Google Takeout-style history JSON/CSV). Bookmarks and history merge locally (deduped, capped); passwords and contact/autofill details go into the encrypted vault. Android does not allow reading other apps' private storage, and the UI says so plainly.
  - 🔐 **Passwords, autofill details & vault:** `Vault.kt` stores logins (site, username, password, title) and contact profiles (name, email, phone, address, city/state/ZIP, country, company) in a single AES-256-GCM encrypted blob under app-private files, with the AES key in Android Keystore and randomized IVs. Manage entries from **Passwords & autofill details** (add, view, reveal, remove). `Autofill.kt` injects a closed-Shadow-DOM Gloam suggestion bar on matching normal pages when a login matches the site host or a saved contact profile matches visible form fields; tapping fills fields and fires input/change events — forms are never submitted automatically. Private windows never autofill; imported secrets are never synced and no telemetry collects them. A shortcut opens Android's system autofill settings.
  - 🪟 **Separate private window:** **New private window** launches `PrivateWindowActivity` in its own task (`FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK`, private task affinity), so it appears as its own window in Recents instead of as a tab in the normal window. Private windows keep the violet chrome and private-only home screen, never record history, never sync, never autofill, and close with **Close private window**. Inside a private window, extra private tabs stay inside that private window.
  - ⚡ **Instant new tabs & local home:** new tabs switch immediately and load Gloam's local home screen via `loadDataWithBaseURL` — no server round-trip. Normal tabs get the Blue Hour home with search, architecture bangs, quick actions, recent bookmarks, shield status and the **calculator + unit converter** widgets (20dp elevated cards, bundled Sora / Inter / JetBrains Mono type, gradient keys, pill category tabs, metric ↔ imperial defaults, hardware-keyboard calculator input).
  - 🌐 **Browser shell:** Blue Hour chrome, floating toolbar card, card-based tab switcher (each open tab as a card with preview, title and host; active card scrolled into view; no header tab strip), omnibox with Google-default search + architecture bangs + URL cleaning, back/forward/reload/home, bookmarks, history, Settings and About.
  - 🛡️ **Full Gloam Shield (on-device):** `ShieldEngine.kt` parses the same bundled filter suite as Windows (Gloam Base, EasyList, EasyPrivacy, uBlock Origin filters + privacy list, Peter Lowe's list) in the background at startup and enforces it on every tab, **including private tabs**. Network blocking covers host/path/wildcard/regex rules with resource types, first/third-party, `$domain=`, `$important`/`$badfilter` and `@@` exceptions; element hiding applies generic and per-site selectors with `#@#`, `$elemhide`, `$generichide` and `$specifichide` exceptions via a document-start script (with fallback), and the bundled YouTube script runs at document start on YouTube origins. Top-level navigations are only ever blocked by explicit `$document` rules (never by ordinary ad rules), so pages are not blanked; the Shields toggle in Settings pauses both network and cosmetic blocking, and per-site overrides plus the element picker refine it per host. Scriptlets (`##+js(...)`) from the bundled Brave resources and `$removeparam` query rewrites now run in the Android engine; `$redirect` stubs are not executed there. Tracking-parameter URL cleaning uses the same list as Windows (`gloam-url`).
  - 🔄 **Built-in auto-updater:** startup check plus **Check for updates** in the menu and Settings; downloads and verifies updates, then hands them to the system package installer. A manual check always shows the prompt even after **Later**. The update source is never shown. After the update is installed, the new version removes the downloaded APK automatically (the `MY_PACKAGE_REPLACED` receiver and a version check at startup both cover it); cancelling the installer keeps the file. See [Auto-update](#-auto-update).
  - 📱 **Local-network sync client:** one-time pairing with Gloam for Windows; bookmarks, history, quick notes (phone-owned), the bi-directional encrypted vault exchange and the opt-in clipboard/share mirror over protocol v3. See [Android → Windows sync](#-android--windows-sync).
- **Signing:** signed with the **Gloam Android release key** (`CN=Gloam, O=Ayush Gupta, C=IN`, RSA 3072, SHA-384; certificate SHA-256 `25:C6:B1:A8:FF:85:5F:6E:A6:4F:A7:CB:04:C7:90:D6:75:EA:14:4A:A1:EA:28:F9:20:1A:E6:B5:3E:89:88:44`). The keystore lives **outside the repository** at `%LOCALAPPDATA%\GloamSigning\gloam-release.jks`; `apps/android/keystore.properties` (gitignored) points to it. Every future update **must be signed with the same key** or Android will reject the upgrade. Without `keystore.properties` (e.g. a fresh clone), `assembleRelease` falls back to debug signing with a warning.
- **Build:** `cd apps\android` then `.\gradlew.bat :app:assembleRelease :app:bundleRelease` → `app/build/outputs/apk/release/app-release.apk` (R8-minified + resource-shrunk, signed) and `app/build/outputs/bundle/release/app-release.aab` (for Play). `:app:assembleDebug` builds the debug APK.

## 🛡️ Gloam Shield & privacy

- **Windows — full ad, tracker & scriptlet blocking:** `gloam-filter` wraps `adblock-rust` (`adblock 0.14.0`) with the bundled suite — Gloam Base plus **EasyList, EasyPrivacy, uBlock Origin filters and privacy list and Peter Lowe's list** (154,537 rule lines), and **216 Brave scriptlet/redirect resources**. Every HTTP(S)/WS(S) request is checked before it leaves the engine (local `403 Blocked by Gloam` response); `$redirect` rules serve bundled stub resources (`200 OK`) instead of breaking the page; `$removeparam` rules return local `307` rewrites that strip tracking parameters from navigations, XHR and fetch requests (fetch shares the XHR filter type, as in uBlock Origin). A document-start agent applies URL-specific cosmetic hiding, generic class/id hiding via `MutationObserver`, `:style()` actions and scriptlet injection on every website; your own rules can be layered on top under **Settings → Privacy → Custom filter rules** (up to 20,000 characters, live rebuild).
- **YouTube:** a dedicated script asks YouTube for its ad-free preview response by tagging InnerTube playback requests with the `eafg` client marker (`params: "eAFgAQ"`, the uBlock Origin quick-fixes technique), prunes any remaining ad metadata (`adPlacements`/`adSlots`/`playerAds`) from page globals and `/youtubei/v1` responses, hides ad slots and the anti-adblock dialog, handles SABR backoff, and auto-skips/mutes residual ads as a last-resort backstop. Live-verified on ArchDaily, The Verge, CNN, Crunchyroll, Twitch and YouTube (cold/reload VOD, SPA navigation and live). Lists and licences: [`lists/README.md`](lists/README.md).
- **Android — bundled Shield engine:** pure-Kotlin `ShieldEngine.kt` over the same bundled lists as Windows (Gloam Base, EasyList, EasyPrivacy, uBlock Origin filters + privacy, Peter Lowe's; ~154,700 rules) with network blocking, `$document`-only top-level blocking, exceptions, generic + per-site element hiding and the YouTube document-start script. Cosmetic CSS is served per page by a read-only JavaScript bridge and injected before page scripts via `WebViewCompat.addDocumentStartJavaScript` (with an `evaluateJavascript` fallback on older WebViews). Scriptlets (`##+js(...)`) from the bundled Brave resources run through the document-start agent, `$removeparam` rewrites clean query strings on navigations and requests, and per-site Shield overrides plus an element picker/zapper live in the Shield sheet. Lists, fonts and scripts are bundled in the APK — nothing is fetched at runtime. `$redirect` stubs are not executed on Android; those remain part of the native `adblock-rust` engine direction.
- **Private by default:** no ads, no sponsored tiles, no feeds, no telemetry, no accounts. History, bookmarks and settings stay local; imported passwords/autofill details are encrypted on device with Android Keystore and never leave the phone.

## 🔄 Auto-update

| | Windows | Android |
|---|---|---|
| **Where to check** | Automatically at startup; manually via **menu → Check for updates** (opens Settings → Updates and checks immediately), the **Check for updates** button in Settings → Updates, or the new-tab update card | Automatically at startup (toggle in Settings); manually via **menu → Check for updates** and the **Check for updates** button in Settings |
| **What it checks** | Public releases for a higher semantic version than the installed `1.5.0`; drafts and prereleases ignored | Published releases for a higher semantic version than the installed `versionName` (`1.5.0`); drafts/prereleases skipped; prefers an HTTPS `Gloam-*.apk` asset |
| **Verification** | File size, `MZ` executable header, and the published `sha256:` asset digest when provided | File size, `PK` package header, and the published `sha256:` asset digest when provided |
| **Install** | Silent Inno Setup install (`/AUTOLAUNCH=1`) and relaunch; the downloaded installer deletes itself after a successful install | System package installer via `FileProvider` content URI; the downloaded APK is deleted once the new version starts |
| **Source visibility** | Built-in constant; repository, release and download URLs are never displayed or linked anywhere in the app | Built-in constant; repository, release and download URLs are never displayed, linked or configurable in the app |

**Windows details:** Gloam checks the Releases API once at startup (and whenever you choose **Check for updates**) using native Rust/WinHTTP, not page JavaScript; the only network traffic is the releases API request and the release-asset download. When a newer stable release exists, the **new-tab page** shows an update card with the version, release date, **What's new** release notes, **Download & install** and **Later**. **Later** hides the card for that release tag only (stored in `settings.json`); a newer release appears again. **Download & install** downloads the release's `GloamSetup-*.exe` asset to `%LOCALAPPDATA%\Gloam\updates\`, streams progress to the new-tab page and Settings, verifies size, `MZ` header and the published `sha256:` digest, then runs the installer silently and relaunches Gloam. Settings → Updates shows the same native state with extra actions: **Download only**, **Install update**, **Cancel**, **Show update on new tab**, the **Check for updates automatically** toggle and recent releases. Errors (no releases, rate limit, network failure, missing installer asset, digest mismatch) are shown in place without exposing the update source.

**Cleanup after install:** only a *successful* install removes the downloaded update artifact. On Windows the installer receives `/DELETEINSTALLER=1` and deletes the downloaded setup only after its post-install step finishes; cancelling the installer or closing it before install keeps the file. On Android `UpdateCleanup.kt` records the downloaded APK before launching the system installer, clears it when the new version starts (via `MY_PACKAGE_REPLACED` and a version check in `MainActivity.onCreate`), and clears stale update files before a fresh download; cancelling the system installer or leaving the unknown-sources permission prompt keeps the APK so the install can be retried from **Install update**.

**Android details:** `UpdateClient.kt` runs the same protocol against the built-in source: at startup (when enabled) it looks for a newer published release with a `Gloam-*.apk` asset and shows a minimal **Update available** prompt with the **What's new** notes; **Later** stores the dismissed release tag (hidden from automatic startup checks) while a **manual** check always shows the prompt again. The APK downloads over HTTPS (verifying size, `PK` header and the published SHA-256 digest) and is handed to the system installer via `FileProvider`. Errors never expose the update source.

**Publishing a later release:** the public repository `learnerarchitecture-debug/gloam` carries the `v1.4.2` Release with the signed `GloamSetup-1.5.0.exe` and `Gloam-1.5.0.apk` assets. Publishing a later Release with a higher tag and matching `GloamSetup-*.exe` / `Gloam-*.apk` assets (plus their `sha256:` asset digests) is all that is needed for installed copies to detect and install it. Android updates must keep the same release signing key.

## 📱 Android → Windows sync

Sync is **local-network only**: the PC hosts a private HTTP endpoint while *Settings → Device sync → Local sync server* is on (off by default, default port `47823`). There is no account, no cloud relay and no outbound sync connection.

1. On Windows, enable **Local sync server** in Settings. A 12-character **one-time pairing code** (for example `ABCD-EFGH-JKLM`) is shown with the server address (`http://<PC-LAN-IP>:47823`, or `http://127.0.0.1:47823` over USB with `adb reverse tcp:47823 tcp:47823`).
2. On Android, open the browser menu (⋮) → **Sync with Windows**, enter the Windows address (and port if not `47823`) plus the pairing code, and tap **Pair**. The phone calls `POST /api/v1/pair`; Windows consumes the code immediately and returns a 32-character per-device token, which the phone stores in its private app storage, then pulls the existing bookmarks/history once. **Sync now** re-runs the two-way merge; **Forget this device** revokes the token.
3. Later syncs (`POST /api/v1/sync`) authenticate with that device token (`X-Gloam-Device-Token` or `Authorization: Bearer ...`) and merge **bookmarks and browsing history** both ways without deleting existing local items. The pairing code is never needed again.
4. Re-pairing the same phone rotates its token; **New code** lets you add another device without disturbing existing ones; **Forget all paired devices** revokes every device token and issues a fresh pairing code.

**Endpoints:** `GET /api/v1/ping` (unauthenticated status/protocol check), `POST /api/v1/pair` (one-time code → device token), `GET /api/v1/snapshot` (pull), `POST /api/v1/sync` (push + pull). Incoming URLs are normalized/rejected like local bookmarks, private tabs and private windows are never recorded or synced, and request bodies are capped at 6 MiB. Protocol v2 (Android v1.4) added the phone's quick notes ? phone-authoritative, so each sync replaces the PC's copy (newest wins, capped at 300) and deletions propagate; Windows shows them read-only in the **Phone notes** widget and in Settings ? Device sync ? and the first encrypted vault envelope. **Protocol v3 (Android/Windows v1.5)** makes the vault exchange bi-directional: the phone pushes an AES-256-GCM envelope (up to 2 MiB) keyed with the paired device token, Windows decrypts it in memory, merges the logins into its DPAPI-protected vault and answers with a fresh envelope containing the merged vault, so logins move both ways automatically. Envelopes are never stored in the clear. Two opt-in v3 mirrors round it out: **clipboard sync** (latest copied text exchanged newer-wins, echoed back with self-write guards) and **share sync** (links/text shared between devices, merged additively by id and capped newest-first). Both are off by default and never involve private windows. Autofill details are never synced in plaintext. Older v1 clients keep working: their syncs leave stored notes and vault untouched. Sync speaks plain HTTP on the local network only and is intended for trusted home/office Wi-Fi or the USB `adb reverse` path.

## 🎨 Themes & design

Gloam's brand and UI use the **Blue Hour** palette (source of truth: `brand/tokens/blue-hour.json`), with architecture drafting-grid motifs and a local-first, quiet aesthetic.

| Token | Hex | Used for |
|---|---|---|
| 🌑 Background | `#070A0F` | Blue Hour base / dark surfaces |
| 🟦 Blueprint | `#5BA8FF` | Links, blueprint accents, labels |
| 🟪 Violet | `#7C5CFF` | Primary accent, Aurora/theme highlights |
| 🟣 Private | `#9CA3FF` | Private windows/tabs, private home, private badges |
| 💗 Dusk | `#FF5C7A` | Secondary accent, warnings/errors |
| 💚 Signal | `#3DDC97` | Shields/status on, positive states |
| 🟧 Warning | `#FFB454` | Update/attention accents |

**Windows themes:** Blue Hour (default), Blueprint, Nocturne, and Aurora (coloured theme derived from the selected accent), plus accent presets (theme default, violet, coral, electric blue, signal green, amber). **Android** uses the Blue Hour palette with a distinct violet private palette for private windows and the private home screen.

## 🔐 Signing & trust

- **Windows:** `Gloam.exe`, `GloamSetup-1.5.0.exe` and the uninstaller are signed with the **Gloam Code Signing** certificate (`CN=Gloam Code Signing, O=Ayush Gupta, C=IN`, RSA 3072, SHA-256). It is a **self-signed** certificate (public `.cer` in [`apps/windows/signing/`](apps/windows/signing/README.md)), not a public CA certificate: it validates locally once trusted, but does not establish SmartScreen reputation on other PCs. A CA-issued certificate is on the roadmap.
- **Android:** the APK/AAB are signed with the **Gloam Android release key** (`CN=Gloam, O=Ayush Gupta, C=IN`, RSA 3072, SHA-384, certificate SHA-256 `25:C6:B1:A8:FF:85:5F:6E:A6:4F:A7:CB:04:C7:90:D6:75:EA:14:4A:A1:EA:28:F9:20:1A:E6:B5:3E:89:88:44`). The private keystore is kept outside the repository (`%LOCALAPPDATA%\GloamSigning\gloam-release.jks`) and is never committed; `apps/android/keystore.properties` is gitignored. Keep the key safe — **every future update must use the same signing key** so Android accepts the upgrade.
- **No secrets in the repository:** keystore passwords, PFX passwords and `keystore.properties` stay local; `.gitignore` protects them.
- **No telemetry, no accounts, no ads.** Update checks and downloads are the only automatic network traffic outside normal browsing (and sync only runs when you enable it).

## 🧭 Not yet in v1.2

- Full Chromium fork integration (current runtime: Edge WebView2; Android: Android System WebView).
- Maintained DNS / DoH / DoT and router, location shifting/tunnel, image search, drawing/PDF and reference-board tools, signed Public Release Feed updater.
- CA-issued code-signing certificate and SmartScreen reputation (the current Windows certificate is self-signed); cloud sync relay/accounts (sync is local-network only).
- Native `adblock-rust` engine adapter on Android (the bundled pure-Kotlin engine covers network blocking, element hiding, scriptlets, `$removeparam` rewrites and the YouTube script), `$redirect` stub execution and recipe events on Android.
- Direct automatic reading of other Android browsers' private databases (the OS sandbox blocks it; import uses shared providers where exposed plus user-chosen export files) and a standalone Android `AutofillService` provider (Gloam's vault fills via its in-page suggestion and leaves system autofill available).

## 🛠️ Build, test & release

Run from the `gloam/` directory:

```powershell
cargo test --offline
powershell -ExecutionPolicy Bypass -File apps\windows\build-installer.ps1
```

The Windows installer script syncs `brand/logo/exports/gloam.ico`, builds `Gloam.exe` in release mode with `-p gloam-windows --offline`, code-signs `Gloam.exe`, Setup and the uninstaller with the Gloam code-signing certificate (creating a self-signed one in `Cert:\CurrentUser\My` if none exists; `-TrustCertificate` also trusts it locally, `-CertThumbprint` selects a CA-issued certificate, `-SkipSign` builds unsigned), and compiles `apps/windows/installer/gloam.iss` with Inno Setup 6 to `apps/windows/installer/out/GloamSetup-1.5.0.exe`. See [`apps/windows/signing/README.md`](apps/windows/signing/README.md).

Android release build (requires JDK 21+ and the Android SDK; signing config from the local `apps/android/keystore.properties`):

```powershell
cd apps\android
.\gradlew.bat :app:assembleRelease :app:bundleRelease
```

Outputs: `app\build\outputs\apk\release\app-release.apk` and `app\build\outputs\bundle\release\app-release.aab`. The updater download is verified against the asset's published `sha256:` digest, so uploading the new APK/installer with matching release metadata keeps installed copies updating cleanly.

## 🎯 Why Gloam

- **Quiet:** no ads, no sponsored tiles, no feeds, no telemetry.
- **Private:** private tabs (Windows) and separate private windows (Android) with their own distinct home, ad/tracker/scriptlet blocking across all sites (Gloam Shield: EasyList, EasyPrivacy, uBlock Origin, Peter Lowe, Gloam Base + custom rules), YouTube ad blocking (ad-free request shaping, response pruning and backstops), URL tracking-parameter cleaning, GPC/DNT headers, local-only history and settings, and an on-device encrypted vault for imported passwords and autofill details.
- **Fits your phone:** Android edge-to-edge layout respects bars, cutouts and keyboards, with responsive local pages and dialogs that work on small screens and large font settings.
- **Architecture-first:** architecture bangs today; reference boards, project workspaces, drawing/PDF studio and visual precedent search are on the roadmap.
- **Yours:** host-neutral UI, hidden update plumbing, and a planned signed, host-neutral release feed.

## 🧱 Locked technical direction

| Area | Choice |
|---|---|
| Browser engine | Full **Chromium** fork (Windows + Android) |
| Ad-block engine | **`adblock-rust`** + signed filter/scriptlet/YouTube component updates |
| Core language | **Rust** shared core + C++ Chromium integration + Kotlin/Java Android UI |
| Platforms | Windows 10/11 64-bit · Android 10+ |
| Location shifting | WireGuard/SOCKS5 + optional signed on-demand component, per-site profiles, leak-tested spoof bundle |
| Updates | Built-in updater today → signed **Gloam Public Release Feed** (host-neutral; staged rollout + rollback) |
| Credit | **Developed by Ayush Gupta** |

## 🗂️ Repository layout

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
    installer/                # Inno Setup 6 script + release notice -> GloamSetup-1.5.0.exe
    signing/                  # Gloam Code Signing public certificate + trust notes
    build-installer.ps1       # one-command build + code-sign + installer
  apps/android/               # Android WebView browser shell: edge-to-edge UI, import hub, encrypted vault, separate private window, sync client, built-in APK auto-updater (release-signed)
  chromium/                   # planned pinned Chromium fork + src/gloam integration
  canary/                     # planned scheduled ad/YouTube/leak canary harness
```

## 🗺️ Build plan (next milestones)

1. **Foundation:** Rust workspace (`gloam-core`), engine adapter contracts, build checks, feed manifest schema.
2. **Core crates:** DNS/router, adblock bridge, URL cleaner, filter component loader, vault/store.
3. **Windows:** full Chromium host + retained UI/theme/settings/private mode, updater client, code signing.
4. **v1.0 features:** DNS/DoH/DoT, location profiles, security baseline, search engines, image search, architecture tools.
5. **v1.1:** visual recipe builder, WASM recipes, expanded automation, signed feed integration, Android.

## 🙏 Attribution

<div align="center">

**Developed by Ayush Gupta**  
© 2026 Ayush Gupta. All rights reserved.

[![Back to top](https://img.shields.io/badge/↑_Back_to_top-7C5CFF?style=flat-square)](#gloam)

</div>
