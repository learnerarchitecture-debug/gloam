//! The `gloam://settings` hub: appearance, full dark mode, startup, search,
//! widgets, history, privacy, Android device sync, automatic updates, resets,
//! shortcuts and about.
//!
//! The page logic lives in `src/web/settings.js` and its styles in
//! `src/web/settings.css`, embedded at compile time.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use crate::pages::{base_styles, html_escape, json_for_script, PageConfig};

const SETTINGS_CSS: &str = include_str!("web/settings.css");
const SETTINGS_JS: &str = include_str!("web/settings.js");

pub fn settings_page(config: &PageConfig) -> String {
    let cfg = json_for_script(config);
    let bg = html_escape(&config.theme.colors.bg);
    let text = html_escape(&config.theme.colors.text);
    let version = html_escape(&config.version);
    let mut out = String::with_capacity(48_000);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>Settings · Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(SETTINGS_CSS);
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!(
        "<body style=\"background:{bg};color:{text}\">\n<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main class=\"settings-main\">\n"
    ));

    // Header
    out.push_str("<header class=\"topbar\">\n");
    out.push_str("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">Settings · The quiet browser. Built for architecture.</span></div>\n");
    out.push_str(&format!(
        "  <div class=\"top-actions\"><span class=\"pill\" title=\"Gloam for Windows\">v{version}</span><button class=\"pill\" type=\"button\" data-open-page=\"start\">New tab</button><button class=\"pill\" type=\"button\" data-open-page=\"recipes\">Recipes</button><button class=\"pill\" type=\"button\" data-open-page=\"about\">About</button></div>\n"
    ));
    out.push_str("</header>\n");

    out.push_str("<div class=\"settings-layout\">\n");

    // Left navigation
    out.push_str("<nav class=\"settings-nav\" id=\"settings-nav\" aria-label=\"Settings sections\">\n");
    for (id, label) in [
        ("appearance", "Appearance"),
        ("startup", "On startup"),
        ("search", "Search engine"),
        ("widgets", "Widgets & note"),
        ("history", "History"),
        ("privacy", "Privacy & security"),
        ("passwords", "Passwords & autofill"),
        ("sync", "Device sync"),
        ("updates", "Updates"),
        ("data", "Reset & data"),
        ("shortcuts", "Shortcuts"),
    ] {
        out.push_str(&format!(
            "  <button type=\"button\" class=\"nav-item\" data-jump=\"{id}\">{label}</button>\n"
        ));
    }
    out.push_str("  <button type=\"button\" class=\"nav-item nav-about\" data-open-page=\"about\">About Gloam</button>\n");
    out.push_str("</nav>\n");

    out.push_str("<div class=\"settings-content\">\n");

    // ------------------------------------------------------------ Appearance
    out.push_str(r##"<section class="panel" id="appearance" data-section="appearance">
  <div class="panel-head"><div class="eyebrow">Appearance</div><h2>Theme &amp; colour</h2><p>Four hand-tuned palettes with a Blue Hour default. Everything is stored locally in settings.json.</p></div>
  <div class="theme-row" id="themes"></div>
  <div class="row">
    <div><div class="row-title">Accent</div><div class="row-desc">Override the theme accent across chrome and pages.</div></div>
    <div class="accent-row" id="accents"></div>
  </div>
  <div class="row">
    <div>
      <div class="row-title">Full dark mode</div>
      <div class="row-desc">Asks sites for a dark colour scheme (native dark-aware sites switch) and auto-darkens light web pages you visit.</div>
      <div class="hint" id="dark-override-note" hidden></div>
    </div>
    <button class="switch" type="button" role="switch" aria-label="Full dark mode" data-toggle="forceDark"></button>
  </div>
</section>

"##);

    // --------------------------------------------------------------- Startup
    out.push_str(r##"<section class="panel" id="startup" data-section="startup">
  <div class="panel-head"><div class="eyebrow">On startup</div><h2>Launch &amp; home</h2><p>Chromium-style startup behaviour: restore your normal tabs, choose a home target and set a default zoom.</p></div>
  <div class="row">
    <div>
      <div class="row-title">Continue where you left off</div>
      <div class="row-desc">Reopens your normal tabs on the next launch. Private tabs are never written to disk and are never restored.</div>
    </div>
    <button class="switch" type="button" role="switch" aria-label="Continue where you left off" data-toggle="restoreTabs"></button>
  </div>
  <div class="block">
    <div class="row-title">Home button</div>
    <div class="row-desc">The Home button opens the start page by default. Enter any address to make it your homepage; tracking parameters are removed when saved.</div>
    <div class="field-row">
      <input class="field" id="homepage-input" type="text" placeholder="Start page (gloam://start)" spellcheck="false" aria-label="Homepage">
      <button class="btn" id="homepage-save" type="button">Save</button>
      <button class="btn ghost" id="homepage-clear" type="button">Use start page</button>
    </div>
  </div>
  <div class="block">
    <div class="row-title">Default page zoom</div>
    <div class="row-desc">Applied to every tab. Override a single tab with Ctrl +, Ctrl - and Ctrl 0.</div>
    <div class="field-row">
      <select class="field narrow" id="zoom-select" aria-label="Default page zoom">
        <option value="75">75%</option>
        <option value="80">80%</option>
        <option value="90">90%</option>
        <option value="100">100%</option>
        <option value="110">110%</option>
        <option value="125">125%</option>
        <option value="150">150%</option>
        <option value="175">175%</option>
        <option value="200">200%</option>
      </select>
    </div>
  </div>
</section>

"##);

    // ---------------------------------------------------------------- Search
    out.push_str(r##"<section class="panel" id="search" data-section="search">
  <div class="panel-head"><div class="eyebrow">Search engine</div><h2>Omnibox search</h2><p>Used by the omnibox, the start-page search bar and bangs without a fixed destination.</p></div>
  <div class="engine-grid" id="engine-grid"></div>
  <div class="block">
    <div class="row-title">Tab option for searches</div>
    <div class="row-desc">Choose whether a search continues in the current tab or opens in a new tab. Typed addresses and bookmarks always open in the current tab.</div>
    <div class="seg" id="search-tab-seg" role="group" aria-label="Search tab option">
      <button type="button" data-search-tab="current">Continue in this tab</button>
      <button type="button" data-search-tab="new">Open in a new tab</button>
    </div>
    <div class="hint">Architecture bangs such as <code>!archdaily brutalism</code>, <code>!sketchup</code>, <code>!revit</code> and <code>!autocad</code> follow this option too.</div>
  </div>
  <div class="block">
    <div class="row-title">Custom bangs</div>
    <div class="row-desc">Add your own <code>!keyword</code> shortcuts. Use <code>{q}</code> (or <code>%s</code>) where the query goes, for example <code>https://example.com/search?q={q}</code>. Custom bangs appear as chips on the start page and work in the omnibox immediately.</div>
    <div class="bang-list" id="custom-bangs"></div>
    <div class="bang-form">
      <input class="field narrow" id="bang-keyword" maxlength="32" placeholder="!keyword" spellcheck="false" aria-label="Bang keyword">
      <input class="field" id="bang-label" maxlength="40" placeholder="Label (optional)" spellcheck="false" aria-label="Bang label">
      <input class="field wide" id="bang-search" maxlength="600" placeholder="https://example.com/search?q={q}" spellcheck="false" aria-label="Bang search URL">
      <button class="btn primary" id="bang-add" type="button">Add bang</button>
    </div>
    <div class="hint" id="bang-hint">0 custom bangs</div>
  </div>
</section>

"##);

    // --------------------------------------------------------------- Widgets
    out.push_str(r##"<section class="panel" id="widgets" data-section="widgets">
  <div class="panel-head"><div class="eyebrow">New tab</div><h2>Widgets &amp; note</h2><p>Pick what appears on the start page. Changes apply to every open start-page tab immediately.</p></div>
  <div class="widget-toggles" id="widget-toggles"></div>
  <div class="hint">Phone notes is a read-only pinboard of quick notes synced from your paired Android phone (Device sync).</div>
  <div class="row">
    <div><div class="row-title">24-hour clock</div><div class="row-desc">Use a 24-hour clock in the local time widget instead of AM/PM.</div></div>
    <button class="switch" type="button" role="switch" aria-label="24-hour clock" data-toggle="clock24h"></button>
  </div>
  <div class="block">
    <div class="row-title">Project note</div>
    <div class="row-desc">Pinned in the note widget on the start page and saved on this device only.</div>
    <textarea class="field note-area" id="note-input" maxlength="600" placeholder="Pin a project thought, client note, or reference..."></textarea>
    <div class="field-row"><button class="btn" id="note-save" type="button">Save note</button><span class="hint" id="note-count"></span></div>
  </div>
  <div class="row">
    <div><div class="row-title">Bookmarks</div><div class="row-desc">Arrange, add, remove and jump to bookmarks on the start page.</div></div>
    <button class="btn" type="button" data-open-page="bookmarks">Open arrangement</button>
  </div>
</section>

"##);

    // --------------------------------------------------------------- History
    out.push_str(r##"<section class="panel" id="history" data-section="history">
  <div class="panel-head"><div class="eyebrow">History</div><h2>Browsing history <span class="count-badge" id="history-count">0</span></h2><p>Stored only in history.json on this device. Private tabs are never recorded. Click an entry to reopen it.</p></div>
  <div class="field-row">
    <input class="field" id="history-filter" type="search" placeholder="Filter history by title or address" aria-label="Filter history" spellcheck="false">
    <button class="btn danger" id="history-clear" type="button">Clear all history</button>
  </div>
  <div class="history-list" id="history-list"></div>
</section>

"##);

    // --------------------------------------------------------------- Privacy
    out.push_str(r##"<section class="panel" id="privacy" data-section="privacy">
  <div class="panel-head"><div class="eyebrow">Privacy &amp; security</div><h2>Shields &amp; data</h2><p>Gloam blocks ads, trackers and scriptlets across every site with adblock-rust and keeps everything local. Toggle the protections below.</p></div>
  <div class="row">
    <div><div class="row-title">Shields</div><div class="row-desc">Blocks ads, trackers and scriptlets on every website using EasyList, EasyPrivacy, uBlock Origin filters, Peter Lowe's list, Gloam Base rules and Brave's scriptlet resources, plus a dedicated YouTube blocker (ad-free request shaping, response pruning and backstops).</div></div>
    <button class="switch" type="button" role="switch" aria-label="Shields" data-toggle="shields"></button>
  </div>
  <div class="row">
    <div><div class="row-title">Clean tracking parameters</div><div class="row-desc">Strip utm_*, fbclid, gclid and other tracking parameters from navigations.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Clean tracking parameters" data-toggle="cleanUrls"></button>
  </div>
  <div class="row">
    <div><div class="row-title">Record browsing history</div><div class="row-desc">Save visited pages locally so you can find, reopen or delete them. Never applies to private tabs.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Record browsing history" data-toggle="historyEnabled"></button>
  </div>
  <div class="row">
    <div><div class="row-title">Block pop-ups</div><div class="row-desc">Blocks new windows that were not triggered by a click; click-opened links still open in a tab.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Block pop-ups" data-toggle="blockPopups"></button>
  </div>
  <div class="row">
    <div><div class="row-title">Send Global Privacy Control &amp; Do Not Track</div><div class="row-desc">Adds <code>Sec-GPC: 1</code> and <code>DNT: 1</code> request headers to web requests.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Send Global Privacy Control and Do Not Track" data-toggle="sendGpc"></button>
  </div>
  <div class="stats" aria-label="Privacy counters">
    <div class="stat"><div class="stat-value" id="stat-blocked-total">0</div><div class="stat-label">requests blocked</div></div>
    <div class="stat"><div class="stat-value" id="stat-blocked-session">0</div><div class="stat-label">blocked this session</div></div>
    <div class="stat"><div class="stat-value" id="stat-cleaned">0</div><div class="stat-label">tracking parameters cleaned</div></div>
    <div class="stat"><div class="stat-value" id="stat-rules">0</div><div class="stat-label">Gloam Shield filter rules</div></div>
  </div>
  <div class="block">
    <div class="row-title">Custom filter rules</div>
    <div class="row-desc">Add your own EasyList / uBlock Origin syntax rules on top of the bundled Gloam Shield lists — for example <code>example.com##.sponsored</code> or <code>||ads.example.com^$script</code>. One rule per line, stored only in this profile. Network rules apply immediately; cosmetic rules and scriptlets apply on the next page load.</div>
    <textarea class="field note-area filters-area" id="custom-filters" maxlength="20000" spellcheck="false" placeholder="example.com##.sponsored-card&#10;||ads.example.com^$script" aria-label="Custom filter rules"></textarea>
    <div class="field-row">
      <button class="btn" id="custom-filters-save" type="button">Save rules</button>
      <button class="btn ghost" id="custom-filters-clear" type="button">Clear</button>
      <span class="hint" id="custom-filters-hint">0 rules</span>
    </div>
  </div>
  <div class="block">
    <div class="row-title">Clear browsing data</div>
    <div class="row-desc">Deletes local history, the saved tab session and WebView2 browsing data (cookies, cache, site storage) for this profile. Private tabs keep nothing between sessions.</div>
    <div class="field-row"><button class="btn danger" id="clear-browsing" type="button">Clear browsing data</button></div>
  </div>
</section>

"##);

    // ------------------------------------------------------------ Passwords
    out.push_str(r##"<section class="panel" id="passwords" data-section="passwords">
  <div class="panel-head"><div class="eyebrow">Passwords &amp; autofill</div><h2>Encrypted vault</h2><p>Saved logins and contact details are sealed with Windows DPAPI (only your Windows account can read them) and never leave this PC except through the opt-in encrypted sync envelope. Every autofill is gated by Windows Hello, and private tabs never autofill.</p></div>
  <div class="row">
    <div>
      <div class="row-title">Password autofill</div>
      <div class="row-desc">Shows a quiet Gloam chip on password forms when this PC has a login saved for the site. Tap it, verify with Windows Hello, and Gloam fills the username and password ? the page never sees the vault.</div>
      <div class="hint" id="hello-status"></div>
    </div>
    <button class="switch" type="button" role="switch" aria-label="Password autofill" data-toggle="autofillEnabled"></button>
  </div>
  <div class="block">
    <div class="row-title">Add a login</div>
    <div class="field-row">
      <input class="field" id="vault-url" type="text" placeholder="Site or URL (example.com)" spellcheck="false" aria-label="Site or URL">
      <input class="field" id="vault-username" type="text" placeholder="Username or email" spellcheck="false" aria-label="Username">
      <input class="field" id="vault-password" type="password" placeholder="Password" aria-label="Password">
      <button class="btn primary" id="vault-add" type="button">Save login</button>
    </div>
  </div>
  <div class="block">
    <div class="row-title">Import</div>
    <div class="row-desc">Import logins and contact details from Chrome, Edge, Brave, Firefox or any spreadsheet: CSV, TSV, JSON or XLSX exports (name, url, username, password). Files are parsed locally and never uploaded.</div>
    <div class="field-row">
      <button class="btn" id="vault-import" type="button">Import from file?</button>
      <span class="hint" id="vault-counts"></span>
    </div>
  </div>
  <div class="block">
    <div class="row-title">Saved logins</div>
    <div class="vault-list" id="vault-logins"></div>
    <div class="hint">Passwords are only revealed inside the autofill flow after Windows Hello verification. Removing a login here also removes it from your synced devices.</div>
  </div>
  <div class="hint" id="vault-notice" hidden></div>
</section>

"##);

    // ---------------------------------------------------------------- Sync
    out.push_str(r##"<section class="panel" id="sync" data-section="sync">
  <div class="panel-head"><div class="eyebrow">Device sync</div><h2>Android → Windows sync</h2><p>Pair your Android phone once with a one-time code, then bookmarks, browsing history, quick notes, the encrypted password vault and (opt-in) the clipboard and shared links stay in step over your local Wi-Fi. No account, no cloud relay and no telemetry.</p></div>
  <div class="row">
    <div><div class="row-title">Local sync server</div><div class="row-desc">Lets the Gloam Android app pair and sync bookmarks, history, notes (shown read-only on the start page), the encrypted vault and the opt-in clipboard/share mirror. Off by default. A paired device authenticates with its own private token, so you never re-enter the pairing code on later syncs.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Local sync server" id="sync-toggle"></button>
  </div>
  <div class="sync-grid">
    <div class="sync-card">
      <div class="sync-label">Status</div>
      <div class="sync-value" id="sync-status">Off</div>
      <div class="hint" id="sync-device"></div>
      <div class="hint warn" id="sync-error" hidden></div>
    </div>
    <div class="sync-card">
      <div class="sync-label">One-time pairing code</div>
      <div class="sync-code" id="sync-code">Off</div>
      <div class="hint" id="sync-code-hint">Enable sync to create a code.</div>
      <div class="field-row">
        <button class="btn ghost" id="sync-copy-code" type="button">Copy code</button>
        <button class="btn ghost" id="sync-regenerate" type="button">New code</button>
      </div>
    </div>
  </div>
  <div class="block">
    <div class="row-title">Server address</div>
    <div class="row-desc">In Gloam on Android, open <strong>Settings → Sync to Windows</strong>, enter one of these addresses and pair once with the code above. After pairing, the phone syncs with its saved device token and the code is never needed again. Wi-Fi works when both devices are on the same network; the localhost address works over USB with <code>adb reverse tcp:47823 tcp:47823</code>.</div>
    <div class="sync-addresses" id="sync-addresses"></div>
  </div>
  <div class="block">
    <div class="row-title">Paired devices</div>
    <div class="sync-paired" id="sync-paired"></div>
    <div class="field-row"><button class="btn danger" id="sync-forget" type="button">Forget all paired devices</button></div>
  </div>
  <div class="block">
    <div class="row-title">Notes &amp; encrypted vault</div>
    <div class="row-desc">The phone owns its quick notes, so each sync replaces this PC's copy (deletions on the phone propagate) and the newest ones appear on the new-tab page. Vault sync is opt-in on the phone and bi-directional: Gloam on Windows decrypts the phone's envelope with the paired device token, merges the logins into this PC's DPAPI-protected vault and sends the merged vault back, so passwords move both ways automatically.</div>
    <div class="sync-extra-grid">
      <div class="sync-card">
        <div class="sync-label">Phone notes</div>
        <div class="sync-value" id="sync-notes-status">None synced</div>
      </div>
      <div class="sync-card">
        <div class="sync-label">Encrypted vault</div>
        <div class="sync-value" id="sync-vault-status">Not received</div>
      </div>
    </div>
    <div class="hint">The vault envelope is AES-256-GCM data keyed with the paired device token. It is decrypted only in memory during a sync and is never stored or displayed in the clear.</div>
  </div>
  <div class="block">
    <div class="row-title">Clipboard &amp; sharing (opt-in)</div>
    <div class="row-desc">Mirror the latest copied text and share links/text between this PC and your phone over the local sync link. Both start off; private windows are never involved and nothing leaves your LAN.</div>
    <div class="row">
      <div><div class="row-title">Clipboard sync</div><div class="row-desc">Copy on one device, paste on the other at the next sync.</div><div class="hint" id="clipboard-preview"></div></div>
      <button class="switch" type="button" role="switch" aria-label="Clipboard sync" id="sync-clipboard-toggle"></button>
    </div>
    <div class="field-row" id="clipboard-actions" hidden>
      <button class="btn ghost" id="clipboard-copy" type="button">Copy shared text to this PC</button>
    </div>
    <div class="row">
      <div><div class="row-title">Share sync</div><div class="row-desc">Send links and text between devices (also from the Android share sheet).</div></div>
      <button class="switch" type="button" role="switch" aria-label="Share sync" id="sync-shares-toggle"></button>
    </div>
    <div class="field-row">
      <input class="field" id="share-text" type="text" placeholder="Share text or a link with your phone?" spellcheck="false" aria-label="Share text">
      <button class="btn" id="share-send" type="button">Send</button>
      <button class="btn ghost" id="share-current" type="button">Share current tab</button>
    </div>
    <div class="share-list" id="share-list"></div>
  </div>
  <div class="block">
    <div class="row-title">Sync activity</div>
    <div class="row-desc" id="sync-last">No device has synced yet.</div>
    <div class="hint">Bookmarks and history merge both ways without deleting existing local items. Notes are phone-authoritative and private tabs are never synced. Each pairing code works once and is consumed at pairing; a paired phone keeps syncing with its device token until you forget it here.</div>
  </div>
</section>

"##);

    // --------------------------------------------------------------- Updates
    out.push_str(r##"<section class="panel" id="updates" data-section="updates">
  <div class="panel-head"><div class="eyebrow">Updates</div><h2>Automatic updates</h2><p>Gloam checks for newer releases, shows what’s new on the new-tab page, and can download and install the update in place. No account and no telemetry.</p></div>
  <div class="row">
    <div><div class="row-title">Installed version</div><div class="row-desc">Gloam for Windows · Chromium WebView2 runtime build.</div></div>
    <span class="version-tag" id="update-version"></span>
  </div>
  <div class="row">
    <div><div class="row-title">Check for updates automatically</div><div class="row-desc">Checks for a newer release when Gloam starts. If one is available, the new-tab page shows an update card with what’s new and download/install buttons.</div></div>
    <button class="switch" type="button" role="switch" aria-label="Check for updates automatically" data-toggle="autoCheckUpdates"></button>
  </div>
  <div class="field-row">
    <button class="btn primary" id="update-check" type="button">Check for updates</button>
    <span class="hint">The Windows installer is downloaded over HTTPS and verified before it runs (SHA-256 digest when provided, file size and executable header).</span>
  </div>
  <div class="update-card idle" id="update-status" role="status" aria-live="polite">Checking for updates…</div>
  <div id="update-release"></div>
  <div class="block" id="update-history-block" hidden>
    <div class="row-title">Recent releases</div>
    <div class="release-list" id="update-history"></div>
  </div>
</section>

"##);

    // ------------------------------------------------------------------ Data
    out.push_str(r##"<section class="panel" id="data" data-section="data">
  <div class="panel-head"><div class="eyebrow">Reset &amp; data</div><h2>Start fresh</h2><p>Reset actions ask for a second click before anything is deleted. Preferences reset keeps bookmarks, note, history and counters.</p></div>
  <div class="row">
    <div><div class="row-title">Reset preferences</div><div class="row-desc">Restore Blue Hour, theme-default accent, Google, all widgets on, default privacy and startup options. Keeps bookmarks, note, history and counters.</div></div>
    <button class="btn" type="button" data-reset="preferences">Reset preferences</button>
  </div>
  <div class="row">
    <div><div class="row-title">Restore default bookmarks</div><div class="row-desc">Replace the bookmark list with Gloam’s six architecture starters: ArchDaily, Dezeen, Divisare, Detail, UpCodes and BIMobject.</div></div>
    <button class="btn" type="button" data-reset="bookmarks">Restore bookmarks</button>
  </div>
  <div class="row">
    <div><div class="row-title">Clear history</div><div class="row-desc">Delete all local browsing history. Private tabs were never recorded.</div></div>
    <button class="btn danger" type="button" data-reset="history">Clear history</button>
  </div>
  <div class="row">
    <div><div class="row-title">Reset everything</div><div class="row-desc">Preferences, bookmarks, history, project note, counters, saved session and WebView2 browsing data. Gloam returns to a first-run state.</div></div>
    <button class="btn danger" type="button" data-reset="all">Reset everything</button>
  </div>
</section>

"##);

    // ------------------------------------------------------------- Shortcuts
    out.push_str(r##"<section class="panel" id="shortcuts" data-section="shortcuts">
  <div class="panel-head"><div class="eyebrow">Shortcuts</div><h2>Keyboard shortcuts</h2><p>Native shortcuts work from both the toolbar and web content.</p></div>
  <div class="shortcut-grid">
    <div class="shortcut"><span>New tab</span><kbd>Ctrl</kbd><kbd>T</kbd></div>
    <div class="shortcut"><span>New private tab</span><kbd>Ctrl</kbd><kbd>Shift</kbd><kbd>N</kbd></div>
    <div class="shortcut"><span>Close tab</span><kbd>Ctrl</kbd><kbd>W</kbd></div>
    <div class="shortcut"><span>Next / previous tab</span><kbd>Ctrl</kbd><kbd>Tab</kbd><kbd>Shift</kbd></div>
    <div class="shortcut"><span>Focus omnibox</span><kbd>Ctrl</kbd><kbd>L</kbd><span class="or">or</span><kbd>F6</kbd></div>
    <div class="shortcut"><span>Reload / stop</span><kbd>Ctrl</kbd><kbd>R</kbd><span class="or">or</span><kbd>F5</kbd></div>
    <div class="shortcut"><span>Back / forward</span><kbd>Alt</kbd><kbd>←</kbd><span class="or">/</span><kbd>→</kbd></div>
    <div class="shortcut"><span>Zoom in / out / reset</span><kbd>Ctrl</kbd><kbd>+</kbd><kbd>-</kbd><kbd>0</kbd></div>
    <div class="shortcut"><span>Open Settings</span><kbd>Ctrl</kbd><kbd>,</kbd></div>
    <div class="shortcut"><span>Open Downloads</span><kbd>Ctrl</kbd><kbd>J</kbd></div>
    <div class="shortcut"><span>Restore address / leave omnibox</span><kbd>Esc</kbd></div>
  </div>
</section>

"##);

    // ------------------------------------------------------------- About card
    out.push_str(&format!(
        r##"<section class="panel about-panel" id="about-gloam">
  <div>
    <div class="eyebrow">About</div>
    <h2>Gloam v{version}</h2>
    <p>Developed by Ayush Gupta · © 2026 Ayush Gupta. A privacy-first, ad-free browser built for architecture. This Windows build runs on the Chromium WebView2 runtime with adblock-rust and the Gloam Shield filter suite, a DPAPI-protected password vault with Windows Hello autofill, browser-export import, automatic updates, and local-network Android sync (bookmarks, history, notes, the encrypted vault and an opt-in clipboard/share mirror); a full Chromium fork remains on the roadmap. The installer and app are signed with a self-signed Gloam certificate (not a public CA), so SmartScreen may still warn.</p>
  </div>
  <button class="btn" type="button" data-open-page="about">Open About Gloam</button>
</section>
"##
    ));

    out.push_str("</div>\n</div>\n"); // settings-content, settings-layout

    out.push_str("<footer>\n");
    out.push_str("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n");
    out.push_str(&format!(
        "  <span>Gloam v{version} · settings stored locally in %LOCALAPPDATA%\\Gloam</span>\n"
    ));
    out.push_str("</footer>\n</main>\n");
    out.push_str("<div class=\"toast\" id=\"toast\" role=\"status\" aria-live=\"polite\"></div>\n");
    out.push_str("<script>window.GLOAM = ");
    out.push_str(&cfg);
    out.push_str(";</script>\n<script>");
    out.push_str(SETTINGS_JS);
    out.push_str("</script>\n</body>\n</html>\n");
    out
}
