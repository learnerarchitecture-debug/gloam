# Gloam Browser — Full Product Specification (v1.0 draft)

**Name:** Gloam  
**Tagline:** *The quiet browser.*  
**Positioning:** *Built for architecture.*  
**Credit:** Developed by Ayush Gupta · © 2026 Ayush Gupta  
**Scope:** Full-feature edition — Windows + Android

---

## 1. Brand & Theme

- **Name:** Gloam (archaic word for twilight/dusk; short, soft, ownable)
- **Mascot/motif:** glow along the horizon; crescent/slash "G"
- **Logo:** crescent "G" formed by a horizon glow; works as 16px favicon and monochrome mark
- **Voice:** calm, understated, premium, direct. No hype, no ads, no dark patterns.
- **Custom theme — "Blue Hour" (default, dark-first):**

| Token | Value | Use |
|---|---|---|
| `bg.base` | `#070A0F` | window background |
| `bg.surface` | `#0F1620` | toolbar, panels |
| `bg.elevated` | `#151F2C` | menus, popovers |
| `bg.overlay` | `#0B1119` | dialogs, private chrome |
| `border` | `#243041` | hairlines |
| `text.primary` | `#E8EDF3` | primary text |
| `text.muted` | `#7D8A99` | secondary text |
| `accent.violet` | `#7C5CFF` | primary action (gradient start) |
| `accent.dusk` | `#FF5C7A` | primary action (gradient end, 135°) |
| `accent.signal` | `#3DDC97` | success, active protections |
| `warning` | `#FFB454` | warnings |
| `danger` | `#FF4D6D` | blocks, errors |
| `private` | `#9CA3FF` | private-mode indicator |

- **Typography:** Sora (headings/UI), Inter (body), JetBrains Mono (URL bar/status); WOFF2 subsets.
- **Geometry/motion:** 10px radii, 1px borders, subtle horizon glow, 140ms transitions, no heavy shadows.
- **Identity assets:** icon set, onboarding illustrations, empty states, store screenshots, private-mode mask icon, sound-free by default.
- **Theme family (all dark; no light theme):** Blue Hour (default), Blueprint, Nocturne, and Aurora — a coloured theme that derives the full palette from the selected accent colour (surfaces, chrome, lines, text tint, private hue and complementary secondary accent).

---

## 2. Browser Engine & Architecture (locked)

- **Browser engine:** full **Chromium** fork on Windows and Android.
  - Blink + V8 + Chromium Network Service + sandbox/site isolation.
  - Windows: Chromium Views UI + WebUI settings, custom Gloam resources/theme.
  - Android: Chromium Android UI (Java/Kotlin) + custom Gloam resources.
  - Enables Google/YouTube sign-in, Widevine/DRM (subject to licensing + verification), native private profiles, per-profile proxy, request interception, document-start injection.
- **Ad-block engine:** **`adblock-rust`** (Brave's open-source Rust engine, MPL-2.0) hosted in `gloam_adblock` inside the browser process.
- **Core language:** Rust shared core; C++ Chromium integration layer; Java/Kotlin Android shell; minimal maintained Chromium patch stack.
- **Repo layout:**
  - `gloam-chromium/` — pinned Chromium fork + `src/gloam/` components + brand resources
  - `gloam-core/` — Rust workspace (adblock bridge, URL cleaner, DNS/router, tunnel, store, vault, automation, updater)
  - `gloam-lists/` — maintained filter lists, scriptlets, YouTube rules
  - `gloam-canary/` — scheduled ad/YouTube/leak canary harness
- **Chromium components:**
  - `components/gloam_adblock` — adblock-rust service in browser process
  - `components/gloam_lists` — signed filter/scriptlet/recipe bundle loader
  - `components/gloam_net` — DNS, local router, kill switch, leak prevention
  - `components/gloam_location` — location profiles, proxy config, spoof script generation
  - `components/gloam_private` — private/OTR profile hardening and wipe
  - `renderer/gloam_scripts` — document-start scriptlet/cosmetic/spoof injection
  - `components/gloam_update` — signed component/update pipeline
  - `components/gloam_automation` — rules engine bridge
- **Network flow:** page request → URL cleaner/redirect guard → per-site policy → adblock-rust network match → local router/DNS (DoH + blocklists + optional tunnel) → allow/block → document-start scripts (spoof, cosmetic, YouTube) → DOM cleanup.
- **Platforms:** Windows 10/11 64-bit (arm64 later); Android 10+ (per-ABI splits).
- **Distribution:** signed installer + auto-update (Windows); APK/AAB, Play where allowed + direct APK/F-Droid fallback (Android).
- **Footprint (honest full-engine targets):** Windows install ~180–300 MB; Android ~90–150 MB per ABI; RAM comparable to Chromium/Brave. (A future lightweight WebView "Gloam Air" edition is optional and separate.)

---

## 3. Core Browsing Features

- Tabs: create/close/reorder/pin/mute/duplicate/close-others, tab search, tab groups, workspaces/session groups, vertical tab option.
- Tab lifecycle: lazy tab restore, **tab hibernation/freezing** on idle or memory pressure, restore scroll/form state, crash recovery.
- Navigation: address bar with privacy-respecting suggestions, back/forward/reload/stop, reader mode, find-in-page, zoom, print, fullscreen, download manager.
- History, bookmarks, sessions, import from Chrome/Edge/Firefox/HTML bookmarks.
- Custom new-tab page: minimal, customizable, no news feed, no sponsored content, no third-party calls by default.
- Search: user-chosen engines, custom bangs (`!g`, `!w`, user-defined), no search redirect/forwarding; queries go directly to chosen engine.
- Command palette (`Ctrl/Cmd + K`) with navigation, tab, automation, privacy, and location actions.
- Keyboard shortcuts + Android gesture navigation; context menus with element blocker, copy-clean-link, "open in private", "use location".
- Accessibility: screen-reader labels, full keyboard nav, scalable text, high contrast, RTL/i18n foundation.
- Media: picture-in-picture, background audio, hardware-accelerated decode via Chromium.
- Extensions policy: internal blocking extension + internal capabilities built in; arbitrary third-party extensions not part of v1 (curated support later only if safe).
- Sync: not in v1 (future optional end-to-end encrypted sync only).

---

## 4. Ad Blocking, DNS & Network Protection

### Ad / tracker blocking
- `adblock-rust` network filters (ABP/uBO syntax): URL, domain, regex, header, exception rules.
- Cosmetic + procedural filtering with MutationObserver cleanup; cosmetic picker (Zap) + custom rules.
- Scriptlet injection at document-start; bundled signed scriptlet/resource registry.
- List set: EasyList, EasyPrivacy, uBlock Origin filters, regional lists, URLhaus/PhishTank-class malicious lists, Gloam-specific lists.
- **Interim Windows v1.1 implementation (WebView2):** the bundled **Gloam Shield** suite ships EasyList, EasyPrivacy, uBlock Origin filters + privacy list, Peter Lowe's list, Gloam Base and Brave's scriptlet/redirect resources on `adblock-rust 0.14.0` (154,537 rule lines, 216 resources). Implemented: network blocking with local 403 responses; `$redirect` stub resources; `$removeparam` 307 rewrites for navigations, XHR and fetch requests (fetch maps to the XHR filter type); a document-start cosmetic agent with URL-specific hiding, `:style()` actions, on-demand generic class/id hiding (`MutationObserver`) and scriptlet injection; user custom filter rules in Settings → Privacy (up to 20,000 characters, appended as an extra list with a live rebuild); and a YouTube document-start script that tags InnerTube playback requests with the `eafg`/`eAFgAQ` ad-free preview marker, prunes ad metadata from page globals and responses, hides ad slots and patches SABR backoff, with auto-skip as a backstop. Still roadmap: signed list component updates (the suite is a bundled snapshot), per-site Shields levels, element picker, cookie-banner auto-deny, DNS/DoH resolver, and diverging the runtime from WebView2 to the Chromium fork.
- Filter subscriptions: add/remove custom lists; signed list updates; versioned; staged rollout + rollback; validation checks.
- Per-site Shields levels: Standard / Aggressive / Custom; allowlist; temporary pause 10 min (confirmed); element picker; script/image blocking toggles.
- Popup blocker, `window.open` abuse control, click-hijack/overlay protection, anti-redirect rules.
- Block trackers, analytics beacons, tracking pixels, telemetry, affiliate injectors, fingerprinting scripts (list-driven).
- Local-only blocking statistics dashboard (per-site/total; never uploaded).
- Cookie-banner auto-deny / auto-dismiss heuristics + manual cookie policy per site.

### "No redirects / no URL forwarding"
- URL cleaner (ClearURLs-style rules): strip `utm_*`, `fbclid`, `gclid`, affiliate/tracking params; keep functional params.
- Redirect guard: known ad/tracker redirect domains blocked; opaque redirect wrappers (`?url=`, `redirect?to=`) show interstitial with destination preview; allowlist for OAuth/payment/shorteners.
- External protocol guard: `intent://`, `market://`, custom schemes require confirmation; never auto-launch apps.
- No search-engine redirect/forwarding; no affiliate link rewriting; address bar shows final destination.
- Allowlist discipline so logins, payments, and auth flows never break.

### "No embedded apps"
- No bundled app store, feeds, mini-apps, news widgets, or partner content.
- Third-party iframes / video embeds / social widgets blocked by default with **click-to-load** placeholder.
- Block sandboxless/unsafe embeds; per-site allow + "remember for this site"; feed embeds do not execute until requested.

### YouTube ad blocking
- Network rules block ad endpoints (`googleads`, `doubleclick`, `/pagead/`, `/api/stats/ads`, `get_midroll_info`, etc.).
- Document-start script (`apps/windows/shell/src/youtube.rs` in the Windows v1.1 interim shell) tags outgoing InnerTube playback requests with the `eafg` client marker (`; eafg` user agent, `params: "eAFgAQ"` on watch `/player` requests that carry `attestationRequest`, `#reloadxhr` in embed playback contexts) so YouTube returns its ad-free preview response with no server-side ad slots or fake-buffering backoff. It also strips `adPlacements`, `adSlots`, `playerAds` and `adBreakHeartbeatParams` from `ytInitialPlayerResponse`, page globals and `/youtubei/v1` `JSON.parse`/fetch/XHR responses before player code reads them, patches SABR backoff, and auto-skips/mutes residual ad playback as a last-resort backstop.
- Cosmetic filters remove in-feed/masthead ad slots and hide the anti-adblock dialog.
- Optional community sponsor-segment skipping (user toggle).
- Maintenance: dedicated canary real devices (Windows + Android) run scheduled YouTube checks; alerts on ad playback/anti-adblock walls; signed emergency "YouTube fix" component updates; target hours-to-days fix turnaround.
- Honest limits: arms race with YouTube; server-side inserted ads (SSAI) cannot be blocked client-side; published compatibility notes. The Windows v1.1 implementation is a best-effort script against YouTube's current web client, validated with VOD, SPA navigation and live playback, but it has no canary or signed component-update pipeline yet.

### DNS & resolver
- All browser traffic routed through Gloam's local resolver/router:
  - DNS-over-HTTPS / DNS-over-TLS (`hickory-dns`), user-selectable providers + custom endpoint.
  - Domain blocklists with wildcard/ABP semantics; sinkhole/block response; cache with TTL + manual flush.
  - DNSSEC validation where available; ECH where supported.
  - No plaintext DNS fallback when secure DNS is on; fail closed option.
- DNS leak protection; cache flush on private exit and data clear; DNS rebinding/loopback/local-network protections.
- Optional Android `VpnService` for device-wide DNS filtering/tunnel (explicit user consent, foreground notification).
- Built-in leak test dashboard (IP, DNS, WebRTC, timezone, geolocation, headers) and compatibility check for location profiles.

---

## 5. Location Shifting

- **Location profiles:** country/city, coordinates, timezone, locale/languages, Accept-Language, user-agent/client-hint preset aligned to exit region.
- **Per-site / per-profile routing:** site A → exit JP, site B → exit US, everything else direct; switch from toolbar/command palette; remembered rules.
- **Transport:**
  - Built-in WireGuard (`boringtun`, Rust) + SOCKS5/HTTP proxy support; import WireGuard `.conf`.
  - Optional signed on-demand `sing-box` component for VLESS/Shadowsocks/Hysteria etc. (kept out of base binary).
  - Local router enforces per-site routing; Windows uses Chromium network proxy config; Android uses `VpnService` (browser-only or device-wide).
- **Browser-level spoof bundle (document-start, per profile/tab):**
  - Geolocation API override with configured coordinates (only after permission grant).
  - `Intl.DateTimeFormat` / `Date` / timezone offset override.
  - `navigator.language(s)` + `Accept-Language` header alignment.
  - WebRTC IP leak protection (proxy-only or disabled); QUIC handled/tunneled or disabled to prevent leaks.
  - Client hints and optional fingerprint normalization consistent with declared location/profile.
- **Kill switch:** if tunnel drops, profile traffic fails closed; no real-IP fallback.
- **Leak & compatibility checks:** one-click test page verifying IP, DNS, WebRTC, timezone, geolocation, and header consistency; per-site preview check before saving.
- **Exit supply:** bring-your-own WireGuard/SOCKS configs; paid managed "Location Plans" via licensed residential/static exit partner for reliability (not included free).
- **Caveats shown in UI:** DRM streaming services (Netflix etc.) enforce location at license servers and detect VPN/datacenter IPs; captchas/anti-bot and ToS/legal risks are real; no guarantee for streaming unblocking. No shipping free proxy lists.

---

## 6. Private Browsing

- Native Chromium Off-The-Record/private tabs and windows; private and normal tabs coexist.
- Distinct Blue Hour "private" theme (`#9CA3FF` accent + mask icon) so state is unmistakable.
- **Auto-wipe on exit (last private tab/window closed):**
  - history (never written; memory-only), cookies, localStorage/IndexedDB, cache, service workers, form/autofill data, thumbnails/tab previews, session-restore snapshots, DNS cache, download list.
  - Downloads go to temp and are deleted unless user explicitly keeps; password saving disabled in private.
- Crash-residue cleanup sweep at next launch.
- One-tap **Panic Wipe** (clears active private session immediately).
- Capture protection: Windows window excluded from screen capture APIs; Android `FLAG_SECURE` (no recents preview/screenshots).
- Private tabs excluded from suggestions, tab search history, and session restore.
- No password manager autofill/password generation inside private mode.

---

## 7. Security Features

- **Transport:** HTTPS-First mode + HSTS preload, mixed-content blocking, TLS downgrade warnings, optional Certificate Transparency check, secure DNS, ECH where supported, HTTPS upgrade on typed URLs.
- **Safe browsing:** local phishing/malware lists (URLhaus/PhishTank class) + optional privacy-preserving hash-prefix lookup (opt-in); interstitial warnings; homograph/punycode IDN detection and display; typosquat/suspicious-domain hints; long-press/right-click link inspector.
- **Permissions & UX safety:** prompt-first permissions, temporary grants, auto-deny dark-pattern prompts, camera/mic in-use indicators, notification/location/clipboard protection, popup/redirect guards, gesture/click-jacking protection.
- **Anti-tracking / anti-fingerprint:** tracker lists, partitioned cookies/storage, referrer trimming, Global Privacy Control, cookie-banner auto-deny, bounce-tracking protection, canvas/WebGL/audio noise consistent per profile/session, client-hints reduction, font/WebRTC leak reduction, optional strict fingerprint mode.
- **Downloads:** dangerous file-type warnings (exe/apk/msi/scr/js), quarantine folder, optional reputation/hash lookup, no auto-open.
- **Vault & secrets:** encrypted local vault (AES-256-GCM / `age`), keys held in Windows DPAPI/CNG and Android Keystore (StrongBox when available); encrypted profile database; saved passwords optional and local-only; zero telemetry by default.
- **Hardening:** Chromium sandbox + site isolation, internal-page CSP, remote debugging disabled in release, stripping of debug symbols from release artifacts, tamper-resistant signed updates.
- **Supply chain:** signed builds + signed component updates (Ed25519/minisign), staged rollout, rollback; `cargo-fuzz` on parsers/URL cleaner, `cargo-audit`/`cargo-deny`, SBOM, dependency review, third-party security audit before 1.0.

---

## 8. Automation

- **Rule engine (TOML/JSON recipes):** `trigger → conditions → actions`, editable via UI or file, export/import, signed shareable recipe packs (data only, no remote code; sandboxed WASM recipes later).
- **Triggers:** startup, navigate, site match, schedule, idle, download, tunnel/proxy state change, network change, private-session exit.
- **Conditions:** host/URL patterns, site category, profile, time window, tunnel state, network type.
- **Actions:** open in private, apply site policy bundle, set filters/shields level, switch location profile, temporary allowlist/pause, block resource, clear site data, hibernate/close tab, move download, notify, run another recipe.
- **Built-in recipes:**
  - Focus schedule (block distracting categories during work hours)
  - Finance/Health auto-private + strict blocking
  - Public Wi-Fi strict mode (HTTPS-first, strict filters, force location/kill switch)
  - Travel preset (location + timezone + locale + filter region)
  - Weekly cache/private cleanup schedule
  - Auto-hibernate background tabs / auto-close idle private tabs
  - Shopping/reading: strip trackers, click-to-load embeds
- Composite per-site policy: `{private, location, shields level, JS/images, cookie policy, embed policy}`.
- Automation UX: command palette actions, bangs, custom search shortcuts, temporary "allow for 10 minutes" confirmed, session workspaces.

---

## 9. Performance & Resource Engineering

- Chromium build tuned for size (`is_official_build`, LTO, strip, minimal components); no bundled runtime extras.
- Native Gloam UI layer/minimal toolbar overhead; compact WOFF2 fonts; SVG icons.
- Aggressive tab lifecycle: freeze/hibernate background tabs, discard on memory pressure, restore state.
- Filter lists compiled, compressed, memory-mapped; shared filter engine in browser process; p95 filter decision < 1 ms.
- Disk caps: cache/site-data quotas, scheduled vacuum, filter-list size monitoring, no unbounded logs.
- Startup targets: Windows < 1.5 s / Android < 1.2 s on mid-range devices; track memory regressions in CI.
- Realistic budget published: full Chromium cannot be 10–15 MB; optional "Gloam Air" WebView edition remains future/separate.

---

## 10. Updates & Maintenance Operations

- Chromium security merges every ~4 weeks from upstream; minimal patch stack; emergency security patch lane.
- Signed **Gloam Block** component updater: filter lists, scriptlets, YouTube fixes, location spoof rules, automation packs — updated independently of app releases; staged rollout (1%→10%→100%) + instant rollback.
- Adblock operations: `gloam-lists` repo + community reports, canary real devices, automated alerts, emergency fix lane (hours-scale target).
- Crash reporting opt-in only, scrubbed; zero telemetry/analytics by default; privacy policy + clear data handling.
- Licensing/legal gates: Chromium BSD; `adblock-rust` MPL-2.0; filter-list licenses; Widevine agreement; location/DRM/ToS disclosures.

---

## 11. Delivery Phases (team 6–8, ~12–15 months to 1.0)

| Phase | Weeks | Deliverables |
|---|---|---|
| 0. Build spike | 1–6 | Chromium builds for Windows + Android in CI; `adblock-rust` block + injection proof; YouTube strip proof; signed component loader; private profile; proxy routing; Google/YouTube sign-in + DRM gates |
| 1. Fork plumbing | 5–14 | `src/gloam` components, branding/theme resources, signed updater, filter loader, telemetry-free crash handling, release signing |
| 2. Core browser | 12–24 | Windows then Android: tabs, omnibox, history/bookmarks/downloads, settings, private mode, workspaces, hibernation, theme, command palette |
| 3. Adblock + DNS | 18–30 | adblock-rust live, lists, cosmetics/scriptlets, YouTube module + canary devices, URL cleaner/redirect/embed guards, DoH resolver + DNS blocklists, per-site controls |
| 4. Location + security | 26–38 | WireGuard/tunnel, per-site location profiles, spoof injection, leak dashboard, kill switch, Android VpnService; HTTPS-first/HSTS, safe-browsing lists, permissions, anti-fingerprint, vault |
| 5. Automation + hardening | 34–46 | Recipe engine + packs, download guard, fuzzing, audit, packaging (signed EXE/MSIX, APK/AAB), 1.0 |

**Ongoing after launch:** 2–3 FTE Chromium security/release merges + 0.5–1 FTE adblock/canary ops.  
**Monetization:** free core + BYOE location; paid managed exits / automation packs / optional subscription for managed location + support.

---

## 12. Acceptance Criteria

- Ad blocking passes uBO/community filter test pages; no popup/redirect/embed leakage in test corpus; YouTube canary green at release (best-effort — arms race accepted).
- Leak tests show zero DNS/WebRTC/IP/timezone/geolocation leaks for active location profiles; kill switch fails closed.
- Private-mode forensics confirms no cookies/history/cache/thumbnails/previews/session data remain after exit and after crash recovery.
- Performance budgets verified on low-end Android + mid-range Windows CI benchmarks.
- Security: signed updates tamper-tested, fuzzing clean at 1.0, third-party audit passed, zero telemetry verified.
- Known limits documented in-app and on website: YouTube arms race, SSAI, DRM geo, storage/RAM expectations, store policy caveats.

---

## 13. Expanded Security Features (Additions)

### Identity, secrets & app lock
- Local encrypted password manager: Argon2id key derivation, vault sealed by OS keystore/TPM/StrongBox, Windows Hello / Android biometric unlock.
- Domain-bound autofill only (never cross-origin); no autofill in private tabs by default; password generator; local weak/reused-password warnings; opt-in breach check using k-anonymity (no plaintext passwords leave device).
- Passkey support via platform authenticators (Windows Hello, Android Credential Manager).
- Profile lock + auto-lock after idle; re-auth required for saved passwords, vault export, location exit changes, and clearing data.
- Encrypted backup/export (`age`), panic lock, clipboard auto-clear after N seconds, block background clipboard reads, block clipboard reads without user gesture.
- Sensitive-field screen protection: suppress previews/capture in private mode; clear clipboard on exit.

### Permissions & browser isolation
- Deny-by-default for high-risk APIs: WebUSB, WebSerial, WebHID, WebBluetooth, WebNFC, File System Access, Idle Detection, Window Management, Local Font Access; allow only via user gesture + per-site remember.
- Notification prompts muted/blocked by default; background camera/mic blocked; in-use indicators; permissions auto-revoke after configurable unused period.
- One-time permission grants; per-session permissions; blocked permission prompts auto-deny after timeout.
- Third-party cookie blocking + storage partitioning by default; isolated service workers; container profiles (work/personal/shopping) with separate cookie jars and optional separate location profiles.
- Fullscreen/pointer-lock only after explicit user gesture; block deceptive install prompts, beforeunload abuse, and download-bomb loops.
- Optional **Maximum Security Mode** per site: JITless rendering, WebGL/WebGPU/WebRTC disabled, strict CSP, no background timers.

### Anti-phishing, scam & malicious content
- On-device lookalike-domain detection, mixed-script/punycode IDN warnings, suspicious TLD/typosquat hints, URL entropy checks; full destination preview on hover/long-press.
- Local phishing/malware lists + opt-in privacy-preserving hash-prefix lookup; interstitial warnings; "back to safety" action.
- Paste protection: warn before pasting into credential fields on mismatched domains; wallet-address highlighting + clipboard hijack detection (warn on changed address).
- QR link preview with URL inspection before opening.
- Scam-page heuristics (fake "virus/call support" fullscreen traps) with safe exit/close guard.
- Download Guard v2: quarantine, dangerous file-type blocklist, double-extension/MIME mismatch detection, macro/executable warnings, archive size limits, Mark-of-the-Web zone tracking, optional OS antivirus handoff, optional hash reputation lookup.

### Network, DNS & transport hardening
- HTTPS-First + HSTS preload, hard-fail certificate errors (no bypass click-through for invalid certs), block mixed content and insecure downloads, TLS 1.2+ minimum, ECH where available, optional Certificate Transparency check.
- DNS: DoH/DoT + DNSSEC validation, no plaintext fallback, fail-closed option, DNS rebinding/private-IP block (with LAN allowlist for user-approved devices), proxy-enforced DNS.
- Port/protocol policy: block non-web ports unless user-allowed; disable QUIC/HTTP3 bypass while a tunnel is active; WebRTC forced proxy-only/disabled.
- Kill switch on tunnel drop; automatic leak test after network change or location switch; fail closed until verified.
- Disable prefetch/preconnect/DNS-prefetch and hyperlink `ping` auditing; referrer trimming; block `window.name` cross-site leakage.

### Fingerprint & tracking hardening (extended)
- Strict fingerprint profile per site: uniform UA/client hints, reduced font/device enumeration, canvas/WebGL/audio noise, blocked battery/network/media-device APIs.
- Global Privacy Control, partitioned storage, bounce-tracking protection, cookie-banner auto-deny.
- Local "why was this blocked?" explanation log and per-site privacy report; no telemetry.

### Update, supply-chain & component security
- All updates (app, filters, scriptlets, YouTube fixes, recipes, location rules) verified with embedded Ed25519 public key + SHA-256 + size checks and monotonic version/anti-downgrade counters.
- Revocation list/kill switch for bad components; crash-loop watchdog rolls back to previous app version; safe-mode boot with all downloadable components disabled.
- Reproducible builds, SBOM, build provenance, code-signing certificates, no secrets in public artifacts.
- Update feed fetched over HTTPS with host certificate validation + optional domain pinning; optional route via active tunnel; no device identifiers or update telemetry sent (staged rollout computed locally).
- Sandboxed downloadable recipes/scripts (WASM with fuel/memory limits and explicit capability grants); signed recipe packs.

### Monitoring & response
- Unified security dashboard: TLS status, DNS mode, blocked requests, permissions granted, tunnel/leak status, update signature status, component versions.
- Local security event log (no upload); optional scrub-and-send crash reports (URLs/paths redacted); telemetry off by default.
- Startup code-signature verification (Windows), APK signature/integrity check (Android), tamper detection.
- Security.txt, coordinated disclosure process, third-party audit + bug bounty before/after 1.0.

---

## 14. Expanded Automation Features + v1.1 Roadmap

### v1.0 (baseline recipe engine)
- TOML/JSON recipes: trigger → conditions → actions, priority/conflict resolution, enable/disable, import/export.
- Triggers: startup, navigate, site match, schedule, idle, download complete, tunnel/proxy state change, network change, private-session exit.
- Actions: open private, apply per-site policy bundle, switch shields level, switch location profile, temporary allowlist, block resource, clear site data, hibernate/close tab, move download, notify, run sub-recipe.
- Built-in recipes: Focus schedule, Finance/Health auto-private, Public Wi-Fi strict mode, Travel preset, weekly cleanup, auto-hibernate background tabs, auto-close idle private tabs, tracker-strip shopping/reading, custom bangs, per-site composite policies.
- Search automation v1: custom engines, bangs, keyword shortcuts, per-context default engine, local Gloam Find queries.

### v1.1 automation additions
- **Visual Recipe Builder** (no-code blocks) + **Dry-run/Simulator** + "Explain this action" event log.
- **Sandboxed WASM recipes**: fuel/memory limits, declared capabilities (tabs, downloads, local files, localhost, tunnel), no network by default; signed recipe packs.
- **New triggers:**
  - Network type change (Wi-Fi/metered), battery level, screen lock/unlock, active idle.
  - Clipboard-on-paste content type (URL / wallet address / password-like).
  - Watch-folder events (Downloads/folder changes), page-change watcher for user-selected URLs (local diff).
  - Gloam Find saved-search match, tab idle/duplicate, update available/installed, leak-test failure.
- **Location automation pack:** failover to backup exit when health check fails, scheduled profile rotation (time-boxed "travel mode"), auto leak-test after every switch with rollback on failure, per-site location rules driven by login/workspace, split-tunnel rules.
- **Data lifecycle automation:** per-site retention rules ("clear on close except allowlist"), auto-clear history older than N days, auto-vacuum cache at quota, auto-prune saved-page snapshots/Gloam Find index, auto-delete temp/private downloads, auto-empty quarantine after N days.
- **Download routing recipes:** routes by MIME/domain/size to folders or vault, rename templates (`{date}-{domain}-{name}`), auto-quarantine executables, archive-size caps, scan hooks.
- **Smart tabs/workspaces:** session recipes ("Morning", "Deep Work", "Travel"), auto-group/dedupe tabs, archive+close stale tabs to read-later, battery/memory-aware hibernation.
- **Clipboard/selection recipes:** copied URL → clean tracking params/open private; wallet-address copy warning + clipboard clear; selected text → save to Gloam Find with tag; right-click pipeline actions.
- **Search & research recipes:** query transform → selected engine/SearXNG pipeline, per-context search routing, saved-search dashboards + scheduled summaries, auto-tag saved pages.
- **Watch & notify recipes:** monitor chosen pages/RSS for changes (local diff, notification only), "remind me when X changes", daily/weekly local privacy & security digest (blocked counts, permissions, cleared data, update/leak status) exportable.
- **Update & security policy recipes:** update window schedule, channel selection (Stable/Beta/Canary), hold updates on metered/battery, install-on-restart policy, auto-freeze component version on anomaly, auto-lock after idle, notify on leak-test failure.
- **Local integrations (opt-in, capability-gated):** localhost webhook actions (e.g., personal automation servers), CLI trigger (`gloam-cli`), Android share-sheet "send to recipe"; recipe import/export via file; no cloud account required.
- **Governance:** per-recipe permission review on install/update, test harness, rollback last-applied recipe, conflict inspector, audit log.

### v1.2+ ideas
- E2E encrypted recipe/profile/location sync between user's devices; sandboxed community recipe hub; local semantic search recipes; on-device LLM query-to-recipe assist (offline, opt-in).

---

## 15. Public Release Feed — Auto-Update Without Host Branding

**Concept:** updates come from a **Gloam Public Release Feed** — a generic, host-agnostic public repository release channel (repo-backed release assets + manifests). No hosting-provider name appears in UI, onboarding, release notes, or marketing copy; in the app it is simply "Public Release Feed" under *Settings → Updates*.

**Feed layout (public, content-addressed):**
```
<feed>/stable/manifest.json
<feed>/stable/gloam-<version>-win-x64.exe
<feed>/beta/manifest.json
<feed>/components/<id>/<version>/bundle.zip
<feed>/revocations.json
```

**Manifest:** channel, version, minimum supported version, monotonic sequence, publish date, rollout %, mandatory flag, revoked versions, per-asset OS/arch/URL/size/SHA-256/Ed25519 signature, component entries (filters, scriptlets, YouTube fixes, spoof rules, recipes), notes.

**Behavior:**
- Background checks on a schedule + "Check now"; channels Stable / Beta / Canary; configurable feed URL (advanced/self-hosted).
- Pull-only: no install IDs, no telemetry, no callback server. Rollout bucket computed locally from a random per-install salt so staged rollout (1% → 10% → 100%) works anonymously; manifest can pause/revoke instantly.
- Every artifact verified before install: signature with embedded Ed25519 key, SHA-256, size, anti-downgrade sequence, OS code-signing; invalid/expired → refuse and keep current version.
- Windows: background download to staging, verify, atomic swap by updater helper, keep previous version for crash-loop rollback, apply on restart (no admin).
- Android: background download + signature verification, hand to system package installer (OS confirmation) for direct APK channel; Play/store track when installed from store.
- Components update independently and faster than app releases; safe-mode boot disables components if boot fails.
- Optional: route update checks through active tunnel; offline signed update package import/export; multiple feed mirrors with automatic fallback.
- Public repo holds only public build artifacts and manifests — never signing keys or secrets; builds/signing happen in CI with protected keys; reproducible builds + checksums published.
- Transparency: UI says "Updates are signed and verified" and "Source: Public Release Feed"; docs/third-party notices still disclose actual hosting provider where legally required — the UI simply doesn't brand it.
- Hosting note: do not claim the feed is self-hosted; network requests reveal the provider host. Feature naming stays host-neutral.

---

## 16. Revised Delivery Notes for Additions

- Most expanded security items fit Phases 2–4 (permissions, DNS hardening, download guard, vault, dashboard) and Phase 5 (hardening/audit, component signing, safe mode, sandboxed recipes).
- v1.0 includes baseline recipes + search automation + Public Release Feed signing/staged rollout/rollback.
- v1.1 (≈6–8 weeks after 1.0) delivers visual builder, simulator/explain log, WASM recipe sandbox, new triggers, location/data-lifecycle/download/tab/clipboard/research/update recipes, local integrations, governance.
- Delivery gate for v1.1: recipe sandbox fuzzing, capability permissions verified, feed signature/anti-downgrade/rollback tested end-to-end on both platforms.

---

## 17. Final Branding & Attribution (Locked)

- **Name:** Gloam
- **Primary tagline:** *The quiet browser.*
- **Positioning line:** *Built for architecture.*
- **Attribution (required):** **Developed by Ayush Gupta** — shown in About/Settings, first-run onboarding, installer metadata, README, store listing, and splash.
- **Copyright:** © 2026 Ayush Gupta.
- **Visual identity:** Blue Hour palette + **Drafting Grid** motif — subtle blueprint grid, compass arcs, sheet lines, titleblock-style metadata, blueprint blue `#5BA8FF`, grid line `#1B2A3D`.
- **Logo:** crescent "G" drawn as a drafting arc with a violet-dusk horizon glow; horizon underline acts as "ground line"; works as 16px icon.
- **Typography:** Sora (headings/UI), Inter (body), JetBrains Mono (URL bar, measurements, coordinates, status).
- **Onboarding copy:**
  - Welcome — "Welcome to Gloam. The quiet browser, built for architecture."
  - Privacy — "No ads. No trackers. No noise."
  - Architecture — "Drawings, references, and visual search in one calm workspace."
  - Closing credit — "Developed by Ayush Gupta."
- **Brand kit location:** `gloam/brand/` (logo SVGs, banner, tokens JSON/CSS, brand guidelines).

---

## 18. Image Search — "Search with Image" (Visual Search)

### Entry points
- Right-click / long-press any image on a page → **Search with image**.
- Toolbar camera button, paste image, drag-and-drop (Windows), Android share sheet / camera capture.
- Screenshot-region capture (global hotkey Windows; share/capture Android) with crop & annotate before search.

### Flow
1. Select image or drag crop region (zoom/pan; optional markup/crop).
2. Privacy preview: destination, EXIF/GPS metadata stripping, automatic upload OFF by default.
3. Choose destination:
   - **Local (default, offline):** Gloam Find similar-image search across saved references, boards, page snapshots, and indexed folders (embeddings, no upload).
   - **External visual search engine** (explicit confirm): Google Lens, Bing Visual Search, Yandex Images, TinEye, custom user-defined reverse-image engine URLs.
4. Optional architecture mode appends editable topic terms to the external query.
5. Results open in a normal or private tab per user choice; may be saved to a board with source citation.

### Architecture Visual Search
- On-device classifier tags image region: building, facade, plan, section, elevation, sketch, material, interior, landscape, furniture, structure, detail, diagram.
- OCR extracts text/titleblock/drawing notes and suggests search terms.
- Sketch/photo/diagram can query local precedent library first, then external engines.
- Color palette extraction + eyedropper (hex/RGB); optional approximate nearest RAL/NCS-style names with clear "approximate" labeling (no proprietary color-library claims).
- One tap "find similar local precedents", "find products/materials", "find details on this topic".

### Privacy & safety
- No image leaves the device automatically; every external search requires explicit user action.
- EXIF/GPS/device metadata stripped before external upload; preview shown before send.
- Private tabs: images never indexed; remote image search allowed only after confirmation, not remembered by default.
- Per-engine privacy note ("image will be sent to <engine>"); custom engines user-controlled.
- Rate-limited, no background upload, no telemetry.

### Technical
- Local embedding pipeline (Rust + ONNX Runtime `ort`, quantized CLIP/SigLIP-style model, on-demand component download; optional OCR via Tesseract or Android ML Kit).
- Embedding cache in Gloam Find index; thumbnail store (AVIF/WebP, size caps); memory limits for large images.
- External search via engine adapters packaged in signed component updates; adapters handle upload/crop flows and are independently updatable.
- **v1:** right-click/long-press external image search, crop, EXIF stripping, engine manager, local similar-image within boards.
- **v1.1:** full Gloam Find CLIP index across history/files/boards, on-device classifier tags + OCR query assist, Android share-sheet/camera and Windows screenshot-region capture, architecture keyword augmentation.

---

## 19. Architecture-Field Focus — *Built for architecture*

### Architecture Desk (opt-in start page / workspace)
- User-managed source library: architecture press, practices, product/material catalogs, codes/standards lookups, competition portals, BIM/CAD web tools.
- Optional RSS/deadline feed with no algorithm, no ads, no endless scroll; saved-search watchers.
- Quick bangs: `!arch`, `!dezeen`, `!divisare`, `!archdaily`, `!detail`, `!bimobject`, `!speckle`, `!codes` + user-defined architecture engines.

### Project Workspaces
- One container per project: grouped tabs, bookmarks, boards, notes, scoped Gloam Find search, project files, optional location profile.
- Encrypted local storage; open/restore project; export project bundle (boards/notes/bookmarks) later.
- Client/private project separation via container profiles; strict tracking protection by default for project work.

### Reference Boards (moodboards / precedent boards)
- Pin images, pages, cleaned page snapshots, color swatches, material notes, spec-table captures; source URL + date citation.
- Tags (project, material, typology, phase), notes, side-by-side comparison, drag layout, offline availability.
- Export board as self-contained HTML/PDF with citations (v1.1).

### Drawing & PDF Studio
- First-class PDF/drawing-set viewer: multi-page sheets, sheet thumbnails, titleblock OCR index, full-text search inside drawings.
- Scale calibration + distance/area measurement (mm/cm/m/ft/in), count/markup annotations, revision compare with overlay/diff, layers where PDFs provide them.
- Lazy tile rendering for very large sheets, presentation mode (hide chrome), dual-window support (plan + reference side by side on Windows; split view on Android tablets).
- Save markup reports/exports (v1.1).

### CAD / BIM safe workflow
- Downloaded CAD/BIM/archive files quarantined with warnings; no auto-open.
- "Open in" user-chosen external/web tools (e.g., Speckle, Autodesk Viewer, BIMcollab) via user action — not default embedded apps.
- Gloam Find indexes metadata and extractable text from IFC/DXF/DWG/RVT/PDF where feasible; thumbnails where possible.

### Materials, specs & research
- Capture manufacturer/product spec tables to boards (source + date + notes); compare captured specs side-by-side.
- Reader mode for long articles with offline snapshot to project/board; read-later architecture queue.
- Competition/deadline tracker from saved pages/RSS or manual entries (v1.1).
- Color eyedropper + image palette extraction; generic finish/material tags from on-device classifier.

### Performance & presentation
- Large PDF/image optimizations; memory caps per document; background indexing throttled on battery/metered.
- Presentation mode, clean window capture, keyboard-first shortcuts for drafting/measure workflows.

### Delivery split
- **v1:** Architecture Desk (customizable shortcuts/optional feeds), Workspaces, Boards v1, PDF viewer with search/zoom/measure basics, CAD-safe download flow + external handoff, architecture bangs, right-click image search, board-local similar-image search.
- **v1.1:** titleblock OCR + drawing full-text index, revision compare, markup export, board export, local CLIP index for architecture references, classifier tags/OCR-assisted image search, deadline tracker, spec compare.
