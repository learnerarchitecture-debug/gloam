//! Internal Gloam pages rendered with `NavigateToString`.
//!
//! Shared page config, styling and the Recipes and About pages live here.
//! `gloam://start` is built in `start_page.rs` and the Settings hub in
//! `settings_page.rs` (with its JS/CSS in `src/web/`).
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use serde::Serialize;

use crate::downloads::DownloadView;
use crate::history::HistoryEntry;
use crate::recipes::{RecipeCard, RecipeLogEntry};
use crate::sync::{SyncInfo, SyncNote};
use crate::theme::{Bookmark, CustomBang, ThemeInfo, WidgetPrefs};
use crate::update::UpdateInfo;

pub use crate::start_page::{private_start_page, start_page};

/// Maximum number of history rows embedded in the Settings page config.
pub const HISTORY_PAGE_LIMIT: usize = 500;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AccentInfo {
    pub id: &'static str,
    pub name: &'static str,
    pub hex: &'static str,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct EngineInfo {
    pub id: &'static str,
    pub name: &'static str,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PageConfig {
    pub version: String,
    /// Effective theme (respects full dark mode).
    pub theme: ThemeInfo,
    pub theme_id: String,
    /// Theme selected in Settings (may be overridden by full dark mode).
    pub selected_theme: String,
    pub dark_override: bool,
    pub force_dark: bool,
    pub accent: String,
    pub accent_effective: String,
    pub engine: String,
    pub shields: bool,
    pub private: bool,
    pub widgets: WidgetPrefs,
    pub note: String,
    pub bookmarks: Vec<Bookmark>,
    pub clock_24h: bool,
    pub clean_urls: bool,
    pub custom_filters: String,
    /// User-defined `!keyword` bangs (Settings → Search).
    pub custom_bangs: Vec<CustomBang>,
    /// Quick notes synced from the paired Android phone (read-only here).
    pub sync_notes: Vec<SyncNote>,
    pub history_enabled: bool,
    pub restore_tabs: bool,
    pub block_popups: bool,
    pub send_gpc: bool,
    pub search_new_tab: bool,
    pub default_zoom: u32,
    pub homepage: String,
    pub update_repo: String,
    pub auto_check_updates: bool,
    /// Update check, download and install state.
    pub update: UpdateInfo,
    /// Local-network Android ↔ Windows sync state (settings page).
    pub sync: SyncInfo,
    /// Password autofill toggle + Windows Hello status (settings page).
    pub autofill_enabled: bool,
    pub autofill_hello: String,
    /// Vault login summaries for Settings (index/url/title/username only).
    pub vault_logins: Vec<crate::vault::VaultLoginSummary>,
    pub vault_profiles: usize,
    /// One-shot notice shown by the Settings vault section.
    pub vault_notice: String,
    /// Most recent history entries, newest first (settings page only).
    pub history: Vec<HistoryEntry>,
    pub history_total: usize,
    /// Local download tasks, newest first (downloads page only).
    pub downloads: Vec<DownloadView>,
    pub blocked_total: u64,
    pub blocked_session: u64,
    pub cleaned_total: u64,
    pub filter_rules: usize,
    pub recipe_count: usize,
    pub recipe_logs: usize,
    pub themes: Vec<ThemeInfo>,
    pub accents: Vec<AccentInfo>,
    pub engines: Vec<EngineInfo>,
    pub focus: String,
}

pub(crate) fn json_for_script<T: Serialize>(value: &T) -> String {
    serde_json::to_string(value)
        .unwrap_or_else(|_| "{}".into())
        .replace('<', "\\u003c")
        .replace('>', "\\u003e")
        .replace('&', "\\u0026")
}

pub(crate) fn html_escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(c),
        }
    }
    out
}

pub(crate) fn base_styles() -> &'static str {
    r##"
    :root { color-scheme: dark; }
    * { box-sizing: border-box; }
    html, body { min-height: 100%; }
    body {
      margin: 0;
      background: var(--bg, #070A0F);
      color: var(--text, #E8EDF3);
      font-family: "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif;
      -webkit-font-smoothing: antialiased;
      overflow-x: hidden;
    }
    button, input, select, textarea { font: inherit; }
    .grid-bg {
      position: fixed; inset: 0; pointer-events: none; z-index: 0;
      background-image:
        linear-gradient(var(--grid, rgba(91,168,255,.07)) 1px, transparent 1px),
        linear-gradient(90deg, var(--grid, rgba(91,168,255,.07)) 1px, transparent 1px);
      background-size: 64px 64px;
      mask-image: radial-gradient(120% 90% at 50% 0%, #000 45%, transparent 100%);
    }
    body.no-grid .grid-bg { display: none; }
    .glow {
      position: fixed; inset: -10% -10% auto -10%; height: 62%; pointer-events: none; z-index: 0;
      background:
        radial-gradient(58% 62% at 28% 8%, color-mix(in srgb, var(--accent, #7C5CFF) 26%, transparent), transparent 72%),
        radial-gradient(48% 58% at 78% 4%, color-mix(in srgb, var(--accent2, #FF5C7A) 16%, transparent), transparent 70%);
      filter: blur(2px);
      opacity: .95;
    }
    body.light .glow { opacity: .55; }
    main {
      position: relative; z-index: 1;
      width: min(1120px, 100%);
      margin: 0 auto;
      padding: 28px 32px 40px;
      min-height: 100vh;
      display: flex; flex-direction: column; gap: 24px;
    }
    .topbar { display: flex; justify-content: space-between; align-items: center; gap: 16px; }
    .brand { display: flex; flex-direction: column; gap: 2px; }
    .brand-mark {
      font-size: 26px; line-height: 1; font-weight: 700; letter-spacing: -.05em;
      background: linear-gradient(120deg, var(--accent, #7C5CFF), var(--accent2, #FF5C7A));
      -webkit-background-clip: text; background-clip: text; color: transparent;
    }
    .tagline { color: var(--muted, #7D8A99); font-size: 12.5px; }
    .top-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
    .pill {
      border: 1px solid var(--line, #243041); background: color-mix(in srgb, var(--surface, #0F1620) 88%, transparent);
      color: var(--muted, #7D8A99); padding: 7px 11px; border-radius: 999px; font-size: 12px; cursor: default;
    }
    button.pill { cursor: pointer; }
    button.pill:hover { color: var(--text, #E8EDF3); border-color: color-mix(in srgb, var(--accent, #7C5CFF) 55%, var(--line, #243041)); }
    .private-pill { color: var(--private, #9CA3FF); border-color: color-mix(in srgb, var(--private, #9CA3FF) 48%, var(--line, #243041)); }
    .eyebrow { color: var(--blueprint, #5BA8FF); letter-spacing: .16em; text-transform: uppercase; font-size: 11px; font-weight: 700; }
    h1 { margin: 8px 0 18px; font-size: clamp(30px, 4.2vw, 46px); line-height: 1.04; letter-spacing: -.045em; }
    .searchbar {
      display: flex; align-items: center; gap: 10px;
      border: 1px solid var(--line, #243041); background: var(--surface, #0F1620);
      border-radius: 18px; padding: 10px 12px 10px 16px;
      box-shadow: 0 18px 52px color-mix(in srgb, var(--accent, #7C5CFF) 12%, transparent);
    }
    .searchbar:focus-within { border-color: var(--accent, #7C5CFF); }
    .search-glyph { color: var(--muted, #7D8A99); font-size: 17px; line-height: 1; }
    .searchbar input { flex: 1; min-width: 40px; border: 0; outline: 0; background: transparent; color: var(--text, #E8EDF3); font-size: 16px; }
    .searchbar input::placeholder { color: var(--muted, #7D8A99); opacity: .9; }
    .searchbar button {
      border: 0; border-radius: 12px; background: var(--accent, #7C5CFF); color: var(--accent-ink, #FFFFFF);
      padding: 10px 16px; font-weight: 700; cursor: pointer;
    }
    .searchbar button:hover { filter: brightness(1.08); }
    .bangs { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
    .bang {
      border: 1px solid var(--line, #243041); background: transparent; color: var(--muted, #7D8A99);
      border-radius: 999px; padding: 7px 11px; font-size: 12.5px; cursor: pointer;
      font-family: "Cascadia Mono", "Consolas", monospace;
    }
    .bang:hover { color: var(--text, #E8EDF3); border-color: var(--accent, #7C5CFF); }
    .widgets { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 14px; }
    .card {
      border: 1px solid var(--line, #243041); background: var(--surface, #0F1620);
      border-radius: 18px; padding: 16px; min-height: 148px;
      display: flex; flex-direction: column; gap: 10px;
    }
    .card h2 { margin: 0; font-size: 12px; letter-spacing: .12em; text-transform: uppercase; color: var(--muted, #7D8A99); font-weight: 700; }
    .card-row { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; }
    .big { font-size: 32px; font-weight: 700; letter-spacing: -.03em; line-height: 1; }
    .time { font-family: "Cascadia Mono", "Consolas", monospace; letter-spacing: -.02em; }
    .small { color: var(--muted, #7D8A99); font-size: 12.5px; line-height: 1.45; }
    .status-on { color: var(--signal, #3DDC97); }
    .status-off { color: var(--muted, #7D8A99); }
    .mini-btn {
      align-self: flex-start; border: 1px solid var(--line, #243041); background: var(--panel, #151F2C);
      color: var(--text, #E8EDF3); border-radius: 11px; padding: 8px 11px; font-size: 12.5px; cursor: pointer;
    }
    .mini-btn:hover { border-color: var(--accent, #7C5CFF); }
    .note-input {
      resize: none; width: 100%; min-height: 84px; border: 1px solid var(--line, #243041);
      background: var(--panel, #151F2C); color: var(--text, #E8EDF3); border-radius: 12px; padding: 10px;
    }
    .note-input:focus, .engine-select:focus, .add-bookmark input:focus { outline: 1px solid var(--accent, #7C5CFF); border-color: var(--accent, #7C5CFF); }
    .engine-select {
      width: 100%; border: 1px solid var(--line, #243041); background: var(--panel, #151F2C);
      color: var(--text, #E8EDF3); border-radius: 12px; padding: 9px 10px;
    }
    .section { display: flex; flex-direction: column; gap: 12px; }
    .section-head { display: flex; justify-content: space-between; align-items: end; gap: 16px; }
    .section-head h2 { margin: 0 0 4px; font-size: 20px; letter-spacing: -.02em; }
    .section-head p { margin: 0; color: var(--muted, #7D8A99); font-size: 12.5px; }
    .customize-grid { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(260px, .8fr); gap: 14px; }
    .theme-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 10px; }
    .theme-card {
      text-align: left; border: 1px solid var(--line, #243041); background: var(--surface, #0F1620);
      color: var(--text, #E8EDF3); border-radius: 16px; padding: 12px; cursor: pointer;
      display: grid; grid-template-columns: auto 1fr; gap: 11px; align-items: center;
    }
    .theme-card:hover { border-color: color-mix(in srgb, var(--accent, #7C5CFF) 55%, var(--line, #243041)); }
    .theme-card.active { border-color: var(--accent, #7C5CFF); box-shadow: inset 0 0 0 1px var(--accent, #7C5CFF); }
    .swatch { width: 34px; height: 34px; border-radius: 11px; overflow: hidden; display: grid; grid-template-columns: 1fr 1fr; grid-template-rows: 1fr 1fr; border: 1px solid var(--line, #243041); }
    .swatch i { display: block; }
    .theme-name { font-weight: 700; font-size: 13.5px; }
    .theme-blurb { color: var(--muted, #7D8A99); font-size: 11.5px; line-height: 1.35; }
    .side-panel { border: 1px solid var(--line, #243041); background: var(--surface, #0F1620); border-radius: 18px; padding: 14px; display: flex; flex-direction: column; gap: 12px; }
    .side-panel h3 { margin: 0; font-size: 13px; letter-spacing: .08em; text-transform: uppercase; color: var(--muted, #7D8A99); }
    .accent-row { display: flex; flex-wrap: wrap; gap: 8px; }
    .accent-dot { width: 27px; height: 27px; border-radius: 50%; border: 2px solid var(--line, #243041); cursor: pointer; background: var(--dot, var(--accent, #7C5CFF)); }
    .accent-dot.default-dot { background: conic-gradient(from 210deg, var(--accent, #7C5CFF), var(--accent2, #FF5C7A), var(--blueprint, #5BA8FF), var(--accent, #7C5CFF)); }
    .accent-dot.active { border-color: var(--text, #E8EDF3); box-shadow: 0 0 0 2px var(--bg, #070A0F), 0 0 0 4px var(--accent, #7C5CFF); }
    .widget-toggles { display: flex; flex-wrap: wrap; gap: 8px; }
    .toggle {
      border: 1px solid var(--line, #243041); background: var(--panel, #151F2C); color: var(--muted, #7D8A99);
      border-radius: 999px; padding: 7px 10px; font-size: 12px; cursor: pointer;
    }
    .toggle.on { color: var(--text, #E8EDF3); border-color: color-mix(in srgb, var(--accent, #7C5CFF) 58%, var(--line, #243041)); }
    .bookmark-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 12px; }
    .bookmark-card {
      border: 1px solid var(--line, #243041); background: var(--surface, #0F1620); border-radius: 16px;
      padding: 13px; display: flex; flex-direction: column; gap: 8px; cursor: pointer; min-height: 128px;
    }
    .bookmark-card:hover { border-color: color-mix(in srgb, var(--accent, #7C5CFF) 55%, var(--line, #243041)); }
    .bookmark-card.dragging { opacity: .55; }
    .bookmark-card.drag-over { border-color: var(--accent, #7C5CFF); box-shadow: inset 0 0 0 1px var(--accent, #7C5CFF); }
    .bookmark-index { color: var(--blueprint, #5BA8FF); font-family: "Cascadia Mono", "Consolas", monospace; font-size: 11px; }
    .bookmark-title { font-weight: 700; font-size: 14px; line-height: 1.25; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
    .bookmark-host { color: var(--muted, #7D8A99); font-size: 12px; }
    .bookmark-actions { display: flex; gap: 6px; margin-top: auto; }
    .icon-btn {
      border: 1px solid var(--line, #243041); background: var(--panel, #151F2C); color: var(--muted, #7D8A99);
      border-radius: 9px; width: 30px; height: 27px; cursor: pointer; line-height: 1;
    }
    .icon-btn:hover { color: var(--text, #E8EDF3); border-color: var(--accent, #7C5CFF); }
    .icon-btn.remove:hover { color: var(--accent2, #FF5C7A); border-color: var(--accent2, #FF5C7A); }
    .add-bookmark { display: grid; grid-template-columns: 1fr 1.4fr auto; gap: 8px; margin-top: 2px; }
    .add-bookmark input {
      min-width: 0; border: 1px solid var(--line, #243041); background: var(--panel, #151F2C);
      color: var(--text, #E8EDF3); border-radius: 12px; padding: 9px 10px;
    }
    .add-bookmark button {
      border: 0; border-radius: 12px; background: var(--accent, #7C5CFF); color: var(--accent-ink, #FFFFFF);
      padding: 9px 14px; font-weight: 700; cursor: pointer;
    }
    .empty-state {
      border: 1px dashed var(--line, #243041); border-radius: 16px; padding: 18px;
      color: var(--muted, #7D8A99); font-size: 13px;
    }
    footer {
      margin-top: auto; padding-top: 18px; border-top: 1px solid var(--line, #243041);
      color: var(--muted, #7D8A99); font-size: 12px;
      display: flex; justify-content: space-between; gap: 12px; flex-wrap: wrap;
    }
    .toast {
      position: fixed; right: 24px; bottom: 24px; z-index: 4;
      background: var(--panel, #151F2C); color: var(--text, #E8EDF3); border: 1px solid var(--line, #243041);
      border-radius: 12px; padding: 10px 14px; opacity: 0; transform: translateY(8px);
      transition: opacity .18s ease, transform .18s ease; pointer-events: none; font-size: 13px;
    }
    .toast.show { opacity: 1; transform: translateY(0); }
    @media (max-width: 860px) {
      main { padding: 22px 18px 32px; }
      .customize-grid { grid-template-columns: 1fr; }
      .add-bookmark { grid-template-columns: 1fr; }
    }
    "##
}

pub struct RecipesPageData<'a> {
    pub config: &'a PageConfig,
    pub recipes: &'a [RecipeCard],
    pub log: &'a [RecipeLogEntry],
}

pub fn recipes_page(data: &RecipesPageData<'_>) -> String {
    let mut out = String::with_capacity(24_000);
    let c = &data.config.theme.colors;
    let cfg = json_for_script(data.config);
    let recipes = json_for_script(&data.recipes);
    let log = json_for_script(&data.log);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>Recipes log · Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(".page { display: grid; grid-template-columns: minmax(0, 1.05fr) minmax(300px, .95fr); gap: 18px; }\n");
    out.push_str(".list { display: flex; flex-direction: column; gap: 12px; }\n");
    out.push_str(".entry { border: 1px solid var(--line, #243041); background: var(--surface, #0F1620); border-radius: 16px; padding: 14px; }\n");
    out.push_str(".entry-head { display: flex; justify-content: space-between; gap: 10px; align-items: baseline; margin-bottom: 6px; }\n");
    out.push_str(".entry-title { font-weight: 700; }\n");
    out.push_str(".entry-time { color: var(--muted, #7D8A99); font-family: \"Cascadia Mono\", \"Consolas\", monospace; font-size: 11px; }\n");
    out.push_str(".code { font-family: \"Cascadia Mono\", \"Consolas\", monospace; font-size: 12px; color: var(--blueprint, #5BA8FF); overflow-wrap: anywhere; }\n");
    out.push_str(".match { margin-top: 10px; padding: 10px; border-radius: 12px; background: var(--panel, #151F2C); }\n");
    out.push_str(".action { color: var(--signal, #3DDC97); font-size: 12.5px; }\n");
    out.push_str(".action.pending { color: var(--muted, #7D8A99); }\n");
    out.push_str(".recipe { border: 1px solid var(--line, #243041); background: var(--surface, #0F1620); border-radius: 16px; padding: 14px; }\n");
    out.push_str(".recipe h3 { margin: 0 0 4px; font-size: 15px; }\n");
    out.push_str(".recipe p { margin: 0 0 8px; color: var(--muted, #7D8A99); font-size: 12.5px; line-height: 1.45; }\n");
    out.push_str(".tag { display: inline-block; margin: 2px 4px 2px 0; padding: 4px 8px; border-radius: 999px; border: 1px solid var(--line, #243041); color: var(--muted, #7D8A99); font-size: 11.5px; font-family: \"Cascadia Mono\", \"Consolas\", monospace; }\n");
    out.push_str("@media (max-width: 920px) { .page { grid-template-columns: 1fr; } }\n");
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!("<body style=\"background:{};color:{}\">\n", html_escape(&c.bg), html_escape(&c.text)));
    out.push_str("<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main>\n");
    out.push_str("<header class=\"topbar\">\n  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">Recipes log · live automation engine</span></div>\n");
    out.push_str("  <div class=\"top-actions\"><button class=\"pill\" type=\"button\" data-open-page=\"start\">New tab</button><button class=\"pill\" type=\"button\" data-open-page=\"about\">About</button></div>\n</header>\n");
    out.push_str("<section class=\"section-head\"><div><h2>Recipes</h2><p>Browser events are evaluated through the shared Gloam recipe engine. Matched actions are applied or listed honestly.</p></div></section>\n");
    out.push_str("<div class=\"page\">\n  <section class=\"list\" id=\"log\"></section>\n  <section class=\"list\" id=\"catalog\"></section>\n</div>\n");
    out.push_str("<footer><span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span><span>Gloam v");
    out.push_str(&format!("{}", html_escape(&data.config.version)));
    out.push_str(" · recipes are local; automatic updates are built in, signed-feed updates are on the roadmap</span></footer>\n</main>\n");
    out.push_str("<div class=\"toast\" id=\"toast\" role=\"status\" aria-live=\"polite\"></div>\n");
    out.push_str("<script>window.GLOAM = ");
    out.push_str(&cfg);
    out.push_str(";</script>\n<script>\n(function(){\n");
    out.push_str("const S = window.GLOAM;\n");
    out.push_str("const RECIPES = ");
    out.push_str(&recipes);
    out.push_str(";\nconst LOG = ");
    out.push_str(&log);
    out.push_str(";\n");
    out.push_str("function esc(v){return String(v==null?'':v).replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));}\n");
    out.push_str("function post(msg){try{if(window.chrome&&window.chrome.webview)window.chrome.webview.postMessage(JSON.stringify(msg));}catch(_){}}\n");
    out.push_str("document.querySelectorAll('[data-open-page]').forEach(btn=>btn.addEventListener('click',()=>post({action:'open-page',value:btn.dataset.openPage})));\n");
    out.push_str("const log=document.getElementById('log');\n");
    out.push_str("if(!LOG.length){log.innerHTML='<div class=\"empty-state\">No recipe events logged yet.</div>';}else{\n");
    out.push_str("log.innerHTML = LOG.slice().reverse().map(e=>{\n");
    out.push_str("const matched = e.matched.length ? e.matched.map(m=>'<div class=\"match\"><strong>'+esc(m.name)+'</strong><br>'+m.actions.map(a=>'<div class=\"action'+(a.applied?'':' pending')+'\">→ '+esc(a.describe)+(a.applied?'':' · not wired in this build')+'</div>').join('')+'</div>').join('') : '<div class=\"small\" style=\"margin-top:8px\">No recipe matched.</div>';\n");
    out.push_str("return '<article class=\"entry\"><div class=\"entry-head\"><span class=\"entry-title\">'+esc(e.event)+'</span><span class=\"entry-time\">#'+e.seq+' · '+esc(e.time)+'</span></div><div class=\"code\">'+esc(e.context)+'</div>'+matched+(e.note?'<div class=\"small\" style=\"margin-top:8px\">'+esc(e.note)+'</div>':'')+'</article>';\n");
    out.push_str("}).join('');\n}\n");
    out.push_str("const catalog=document.getElementById('catalog');\n");
    out.push_str("catalog.innerHTML = RECIPES.map(r=>'<article class=\"recipe\"><h3>'+esc(r.name)+(r.enabled?'':' · disabled')+'</h3><p>'+esc(r.description||'No description')+'</p><div><span class=\"tag\">priority '+r.priority+'</span>'+r.triggers.map(t=>'<span class=\"tag\">'+esc(t)+'</span>').join('')+r.actions.map(a=>'<span class=\"tag\">→ '+esc(a)+'</span>').join('')+'</div></article>').join('');\n");
    out.push_str("})();\n</script>\n</body>\n</html>\n");
    out
}

const DOWNLOADS_CSS: &str = include_str!("web/downloads.css");
const DOWNLOADS_JS: &str = include_str!("web/downloads.js");

/// `gloam://downloads`: local download manager with filename, live progress,
/// speed, ETA, parallel connection count and the page the file came from.
pub fn downloads_page(config: &PageConfig) -> String {
    let mut out = String::with_capacity(24_000);
    let c = &config.theme.colors;
    let cfg = json_for_script(config);
    let version = html_escape(&config.version);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>Downloads · Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(DOWNLOADS_CSS);
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!(
        "<body style=\"background:{};color:{}\">\n",
        html_escape(&c.bg),
        html_escape(&c.text)
    ));
    out.push_str("<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main>\n");
    out.push_str("<header class=\"topbar\">\n");
    out.push_str("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">Downloads · local, multi-connection transfer</span></div>\n");
    out.push_str("  <div class=\"top-actions\"><span class=\"pill\" title=\"Gloam for Windows\">v");
    out.push_str(&version);
    out.push_str("</span><button class=\"pill\" type=\"button\" data-open-page=\"start\">New tab</button><button class=\"pill\" type=\"button\" data-open-page=\"settings\">Settings</button><button class=\"pill\" type=\"button\" data-open-page=\"about\">About</button></div>\n");
    out.push_str("</header>\n");

    out.push_str("<section class=\"hero\">\n");
    out.push_str("  <div class=\"eyebrow\">Downloads</div>\n");
    out.push_str("  <h1>Files, progress and where they came from.</h1>\n");
    out.push_str("  <p class=\"small\" style=\"max-width:820px;font-size:14px\">Normal-tab downloads are fetched locally with WinHTTP. When a server supports HTTP Range, large files are split across up to six parallel connections and merged when complete; otherwise Gloam uses one resumable stream. Ads and trackers stay blocked on the page you downloaded from. Private-tab downloads are never recorded or listed here, and nothing is synced or uploaded anywhere.</p>\n");
    out.push_str("</section>\n");

    out.push_str("<div class=\"dl-toolbar\">\n");
    out.push_str("  <div class=\"dl-summary\" id=\"dl-summary\">No active downloads</div>\n");
    out.push_str("  <div class=\"dl-tools\"><button class=\"pill\" type=\"button\" id=\"dl-open-folder\">Open Downloads folder</button><button class=\"pill\" type=\"button\" id=\"dl-clear-finished\">Clear finished</button></div>\n");
    out.push_str("</div>\n");
    out.push_str("<section class=\"dl-list\" id=\"dl-list\" aria-live=\"polite\"></section>\n");
    out.push_str("<div class=\"dl-footnote\">Files are saved in <code>Downloads\\Gloam</code> unless another profile folder is configured. Pause keeps partial data so Resume can continue with Range requests. Cancel deletes the partial download. Open and Show in folder use Windows Explorer. Download Guard classifies each file locally by type — executables, scripts, installers and double-extension names ask for confirmation before downloading, and risky files stay flagged in the list. The check never leaves your PC.</div>\n");

    out.push_str("<footer><span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span><span>Gloam v");
    out.push_str(&version);
    out.push_str(" · downloads are local and never leave this PC</span></footer>\n</main>\n");
    out.push_str("<div class=\"toast\" id=\"toast\" role=\"status\" aria-live=\"polite\"></div>\n");
    out.push_str("<script>window.GLOAM = ");
    out.push_str(&cfg);
    out.push_str(";</script>\n<script>\n");
    out.push_str(DOWNLOADS_JS);
    out.push_str("</script>\n</body>\n</html>\n");
    out
}

pub fn about_page(config: &PageConfig) -> String {
    let mut out = String::with_capacity(16_000);
    let c = &config.theme.colors;
    let cfg = json_for_script(config);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>About Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(".about-grid { display: grid; grid-template-columns: minmax(0, 1.2fr) minmax(260px, .8fr); gap: 16px; }\n");
    out.push_str(".about-card { border: 1px solid var(--line, #243041); background: var(--surface, #0F1620); border-radius: 18px; padding: 18px; }\n");
    out.push_str(".about-card h2 { margin: 0 0 8px; font-size: 18px; }\n");
    out.push_str(".about-card p, .about-card li { color: var(--muted, #7D8A99); font-size: 13.5px; line-height: 1.55; }\n");
    out.push_str(".about-card ul { margin: 8px 0 0; padding-left: 18px; }\n");
    out.push_str(".version { font-family: \"Cascadia Mono\", \"Consolas\", monospace; color: var(--blueprint, #5BA8FF); }\n");
    out.push_str("@media (max-width: 860px) { .about-grid { grid-template-columns: 1fr; } }\n");
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!("<body style=\"background:{};color:{}\">\n", html_escape(&c.bg), html_escape(&c.text)));
    out.push_str("<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main>\n");
    out.push_str("<header class=\"topbar\">\n  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">The quiet browser. Built for architecture.</span></div>\n");
    out.push_str("  <div class=\"top-actions\"><button class=\"pill\" type=\"button\" data-open-page=\"start\">New tab</button><button class=\"pill\" type=\"button\" data-open-page=\"settings\">Settings</button><button class=\"pill\" type=\"button\" data-open-page=\"recipes\">Recipes</button></div>\n</header>\n");
    out.push_str("<section class=\"hero\">\n  <div class=\"eyebrow\">About Gloam</div>\n  <h1>A quiet, privacy-first browser for architecture.</h1>\n");
    out.push_str("  <p class=\"small\" style=\"max-width:760px;font-size:14px\">Gloam is developed by Ayush Gupta. This early Windows desktop release runs on the Chromium WebView2 runtime and uses Brave’s open-source <strong>adblock-rust</strong> engine with the bundled Gloam Shield suite: EasyList, EasyPrivacy, uBlock Origin filters, Peter Lowe's list, Gloam Base rules and Brave's scriptlet resources. It is not yet a full Chromium fork; the fork, encrypted DNS, location shifting and architecture studio remain on the roadmap. The installer and app are signed with a self-signed Gloam code-signing certificate (not a public CA), so Windows SmartScreen may still warn on first run until the certificate is trusted or a CA-issued certificate is used.</p>\n</section>\n");
    out.push_str("<div class=\"about-grid\">\n");
    out.push_str("  <section class=\"about-card\"><h2>What works in v1.5.0</h2><ul>");
    out.push_str("<li>Download Guard: every download is classified locally and offline by file type — executables, scripts, installers, disk images and double-extension names ask for confirmation before downloading, archives and macro documents download freely but stay flagged as caution, and risky files keep a warning badge in the Downloads hub. Nothing about the check leaves your PC, and declining records nothing.</li>");
    out.push_str("<li>Downloads page (gloam://downloads or Ctrl+J): see every file being downloaded with its name, live progress, bytes, speed, ETA, connection count and the page it came from; pause, resume, cancel, open, reveal in folder, remove and clear finished. Large files download over up to six parallel connections when the server supports ranges, then merge automatically; everything stays local and private-tab downloads are never recorded.</li>");
    out.push_str("<li>Chromium-powered tabs, omnibox, history-aware back/forward, reload and home, plus its own tab strip with drag-free arrangement.</li>");
    out.push_str("<li>Ad and tracker blocking across every website with adblock-rust (EasyList, EasyPrivacy, uBlock Origin filters, Peter Lowe's list, Gloam Base), cosmetic element hiding, scriptlet injection, redirect stubs, tracking-parameter stripping, custom filter rules in Settings, and a dedicated YouTube ad blocker (ad-free request shaping, response pruning and backstops).</li>");
    out.push_str("<li>Tracking-parameter cleaning, architecture bangs such as !archdaily, !dezeen, !codes, !sketchup, !revit and !autocad, editable custom bangs in Settings, and a per-engine search-tab option.</li>");
    out.push_str("<li>Private tabs using a separate WebView2 InPrivate profile, tinted chrome, a private badge and no history or session persistence.</li>");
    out.push_str("<li>A full Settings hub (gloam://settings): themes, accents, full dark mode (including web pages), startup, widgets, search engine, history manager, privacy toggles, custom filter rules, updates, resets and shortcuts.</li>");
    out.push_str("<li>Local browsing history you can filter, reopen or delete, with optional GPC/DNT request headers and pop-up blocking.</li>");
    out.push_str("<li>Passwords & autofill: a DPAPI-protected local vault (Settings &rsaquo; Passwords & autofill) with import from Chrome, Edge, Brave, Firefox and spreadsheet CSV/TSV/JSON/XLSX exports. Login forms show a quiet Gloam chip; tapping it verifies you with Windows Hello before the matching site's username and password are filled ? the page never sees the vault, and private tabs are never autofilled.</li>
<li>Local-network Android sync v3: an opt-in pairing-code-protected endpoint that two-way merges bookmarks, history and quick notes, exchanges the encrypted password vault (decrypted and merged with the paired device token, never stored in the clear) so logins move both ways automatically, and can opt-in mirror the clipboard and shared links over your LAN (no account or cloud).</li>
<li>True fullscreen for streaming sites: entering HTML5 fullscreen on YouTube, Netflix and friends hides every piece of Gloam chrome and the window frame, and leaving fullscreen restores the toolbar, tabs and omnibox exactly as they were.</li>
<li>History-backed suggestions while you type in the omnibox and on the start page, including a continue-as-search row; private windows never see history suggestions.</li>
<li>A calmer new tab: the branding header is gone, leaving the clock, quick links and widgets to do the talking.</li>");
    out.push_str("<li>Automatic updates: checks Gloam's built-in update source at startup, shows What’s new on the new-tab page, downloads the installer over HTTPS with progress, verifies its SHA-256 digest, installs silently and relaunches. The downloaded installer removes itself after a successful install.</li>");
    out.push_str("<li>Live recipe engine with the shipped example automation recipes and an explain log.</li>");
    out.push_str("</ul></section>\n");
    out.push_str("  <section class=\"about-card\"><h2>On the roadmap</h2><ul>");
    out.push_str("<li>Full Chromium fork with deeper engine-level controls.</li>");
    out.push_str("<li>Maintained encrypted DNS / DoH / DoT resolution.</li>");
    out.push_str("<li>Location shifting, per-site profiles and leak testing.</li>");
    out.push_str("<li>Image search and architecture reference tools.</li>");
    out.push_str("<li>CA-issued code-signing certificate and signed Gloam Public Release Feed component updates (automatic app updates are already built in).</li>");
    out.push_str("<li>Cloud sync relay / multi-device accounts (current sync is local-network only) and deeper Android browser engine integration.</li>");
    out.push_str("</ul></section>\n");
    out.push_str("</div>\n");
    out.push_str("<div class=\"about-grid\">\n");
    out.push_str("  <section class=\"about-card\"><h2>Credits</h2><p>Developed by Ayush Gupta · © 2026 Ayush Gupta.</p><p>Filtering by adblock-rust (MPL-2.0) with EasyList and EasyPrivacy (easylist.to, GPL-3.0 / CC BY-SA 3.0), uBlock Origin filter lists (GPL-3.0), Peter Lowe's list (pgl.yoyo.org) and Brave's scriptlet and redirect resources (MPL-2.0). Browser engine host: Microsoft Edge WebView2 / Chromium. Automation recipes: Gloam recipe engine. Installer: Inno Setup.</p></section>\n");
    out.push_str("  <section class=\"about-card\"><h2>Local state</h2><p class=\"version\">Version ");
    out.push_str(&format!("{}", html_escape(&config.version)));
    out.push_str("</p><p>");
    out.push_str(&format!("{} requests blocked · {} tracking parameters cleaned · {} filter rules loaded.", config.blocked_total, config.cleaned_total, config.filter_rules));
    out.push_str("</p></section>\n</div>\n");
    out.push_str("<footer><span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span><span>Gloam v");
    out.push_str(&format!("{}", html_escape(&config.version)));
    out.push_str("</span></footer>\n</main>\n");
    out.push_str("<div class=\"toast\" id=\"toast\" role=\"status\" aria-live=\"polite\"></div>\n");
    out.push_str("<script>window.GLOAM = ");
    out.push_str(&cfg);
    out.push_str(";</script>\n<script>\n(function(){\n");
    out.push_str("function post(msg){try{if(window.chrome&&window.chrome.webview)window.chrome.webview.postMessage(JSON.stringify(msg));}catch(_){}}\n");
    out.push_str("document.querySelectorAll('[data-open-page]').forEach(btn=>btn.addEventListener('click',()=>post({action:'open-page',value:btn.dataset.openPage})));\n");
    out.push_str("})();\n</script>\n</body>\n</html>\n");
    out
}