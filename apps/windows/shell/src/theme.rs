//! Gloam themes, appearance settings and local persistence.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::path::PathBuf;

use serde::{Deserialize, Serialize};
use windows::Win32::Foundation::COLORREF;

pub const DEFAULT_ENGINE: &str = "google";
pub const MAX_BOOKMARKS: usize = 64;
pub const MAX_NOTE_CHARS: usize = 600;
/// Upper bound for user-supplied Shield filter rules ("My filters").
pub const MAX_CUSTOM_FILTER_CHARS: usize = 20000;
/// Public GitHub repository used by Settings → Updates. It can be changed in
/// the Settings page so the release feed can live under any public repo.
pub const DEFAULT_UPDATE_REPO: &str = "learnerarchitecture-debug/gloam";

/// A static appearance. All colour fields are `0xRRGGBB`.
#[derive(Debug, Clone, Copy)]
pub struct Theme {
    pub id: &'static str,
    pub name: &'static str,
    pub blurb: &'static str,
    pub is_dark: bool,
    /// Tinted themes derive their whole palette from the selected accent.
    pub tinted: bool,
    pub bg: u32,
    pub chrome: u32,
    pub toolbar: u32,
    pub surface: u32,
    pub panel: u32,
    pub line: u32,
    pub text: u32,
    pub muted: u32,
    pub accent: u32,
    pub accent2: u32,
    pub signal: u32,
    pub blueprint: u32,
    pub private: u32,
    pub tab_inactive: u32,
}

pub const THEMES: &[Theme] = &[
    Theme {
        id: "blue-hour",
        name: "Blue Hour",
        blurb: "Gloam default · dusk blue, violet and coral.",
        is_dark: true,
        tinted: false,
        bg: 0x070A0F,
        chrome: 0x0B1119,
        toolbar: 0x0B121C,
        surface: 0x0F1620,
        panel: 0x151F2C,
        line: 0x243041,
        text: 0xE8EDF3,
        muted: 0x7D8A99,
        accent: 0x7C5CFF,
        accent2: 0xFF5C7A,
        signal: 0x3DDC97,
        blueprint: 0x5BA8FF,
        private: 0x9CA3FF,
        tab_inactive: 0x121B27,
    },
    Theme {
        id: "blueprint",
        name: "Blueprint",
        blurb: "Deep navy drafting room with sky and amber.",
        is_dark: true,
        tinted: false,
        bg: 0x06111F,
        chrome: 0x081728,
        toolbar: 0x0A1B2E,
        surface: 0x0D2237,
        panel: 0x12304A,
        line: 0x1E4568,
        text: 0xE6F0FA,
        muted: 0x86A2BD,
        accent: 0x5BA8FF,
        accent2: 0xFFB454,
        signal: 0x3DDC97,
        blueprint: 0x8CC8FF,
        private: 0xB6A6FF,
        tab_inactive: 0x0E243A,
    },
    Theme {
        id: "nocturne",
        name: "Nocturne",
        blurb: "Near-black graphite with warm amber.",
        is_dark: true,
        tinted: false,
        bg: 0x090807,
        chrome: 0x0D0B0A,
        toolbar: 0x110F0D,
        surface: 0x151210,
        panel: 0x1D1916,
        line: 0x302922,
        text: 0xF2ECE4,
        muted: 0xA1988C,
        accent: 0xFFB454,
        accent2: 0xFF6F7D,
        signal: 0x4ADEA0,
        blueprint: 0xE8C98A,
        private: 0xB7A6FF,
        tab_inactive: 0x161310,
    },
    Theme {
        id: "aurora",
        name: "Aurora",
        blurb: "Coloured twilight · the whole chrome takes your accent colour.",
        is_dark: true,
        tinted: true,
        // Defaults derived from the violet accent; the live palette is
        // recomputed from whichever accent is selected.
        bg: 0x171531,
        chrome: 0x241E48,
        toolbar: 0x28214F,
        surface: 0x2D2658,
        panel: 0x342C64,
        line: 0x4D4191,
        text: 0xEFEDFA,
        muted: 0xB4B8CC,
        accent: 0x7C5CFF,
        accent2: 0xFFCE5C,
        signal: 0x46C9A7,
        blueprint: 0x8AA1FF,
        private: 0x85FBFF,
        tab_inactive: 0x252243,
    },
];

pub const ACCENT_PRESETS: &[(&str, &str, &str)] = &[
    ("default", "Theme default", ""),
    ("violet", "Violet", "#7C5CFF"),
    ("coral", "Coral", "#FF5C7A"),
    ("electric", "Electric blue", "#5BA8FF"),
    ("signal", "Signal green", "#3DDC97"),
    ("amber", "Amber", "#FFB454"),
];

pub const SEARCH_ENGINES: &[(&str, &str)] = &[
    ("google", "Google"),
    ("duckduckgo", "DuckDuckGo"),
    ("brave", "Brave Search"),
    ("bing", "Bing"),
    ("startpage", "Startpage"),
    ("wikipedia", "Wikipedia"),
];

pub fn theme_by_id(id: &str) -> &'static Theme {
    THEMES.iter().find(|t| t.id == id).unwrap_or(&THEMES[0])
}

pub fn is_known_engine(id: &str) -> bool {
    SEARCH_ENGINES.iter().any(|(v, _)| *v == id)
}

pub fn engine_label(id: &str) -> &'static str {
    SEARCH_ENGINES
        .iter()
        .find(|(v, _)| *v == id)
        .map(|(_, label)| *label)
        .unwrap_or("Google")
}

pub fn parse_hex_rgb(text: &str) -> Option<u32> {
    let t = text.trim();
    if !t.starts_with('#') || t.len() != 7 {
        return None;
    }
    let bytes = t.as_bytes();
    let mut out = 0u32;
    for &b in &bytes[1..] {
        let v = match b {
            b'0'..=b'9' => (b - b'0') as u32,
            b'a'..=b'f' => (b - b'a' + 10) as u32,
            b'A'..=b'F' => (b - b'A' + 10) as u32,
            _ => return None,
        };
        out = (out << 4) | v;
    }
    Some(out)
}

pub fn hex_u32(value: u32) -> String {
    format!("#{:06X}", value & 0xFF_FFFF)
}

fn colorref(rgb: u32) -> COLORREF {
    COLORREF(((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF))
}

/// GDI-ready colours for the active theme and accent override.
#[derive(Debug, Clone, Copy)]
pub struct Palette {
    pub bg: COLORREF,
    pub chrome: COLORREF,
    pub toolbar: COLORREF,
    pub surface: COLORREF,
    pub panel: COLORREF,
    pub line: COLORREF,
    pub text: COLORREF,
    pub muted: COLORREF,
    pub accent: COLORREF,
    pub accent2: COLORREF,
    pub signal: COLORREF,
    pub blueprint: COLORREF,
    pub private: COLORREF,
    pub tab_inactive: COLORREF,
}

impl Theme {
    /// Resolve the accent override and, for tinted themes (Aurora), derive a
    /// concrete palette from that accent. The result is always a plain theme
    /// (`tinted == false`) so it can be post-processed (private variant) or
    /// converted to a palette without re-deriving.
    pub fn effective(self, accent_override: &str) -> Theme {
        let accent = parse_hex_rgb(accent_override).unwrap_or(self.accent);
        if self.tinted {
            tinted_theme(self, accent)
        } else {
            Theme { accent, ..self }
        }
    }

    fn to_palette(self) -> Palette {
        Palette {
            bg: colorref(self.bg),
            chrome: colorref(self.chrome),
            toolbar: colorref(self.toolbar),
            surface: colorref(self.surface),
            panel: colorref(self.panel),
            line: colorref(self.line),
            text: colorref(self.text),
            muted: colorref(self.muted),
            accent: colorref(self.accent),
            accent2: colorref(self.accent2),
            signal: colorref(self.signal),
            blueprint: colorref(self.blueprint),
            private: colorref(self.private),
            tab_inactive: colorref(self.tab_inactive),
        }
    }

    pub fn palette(self, accent_override: &str) -> Palette {
        self.effective(accent_override).to_palette()
    }

    /// Caption colour for `DwmSetWindowAttribute(DWMWA_CAPTION_COLOR)`;
    /// this is `0x00BBGGRR`, not a GDI `COLORREF`.
    pub fn caption_dword(self) -> u32 {
        let chrome = self.chrome;
        ((chrome & 0xFF) << 16) | (chrome & 0xFF00) | ((chrome >> 16) & 0xFF)
    }

    pub fn info(self, accent_override: &str) -> ThemeInfo {
        let t = self.effective(accent_override);
        ThemeInfo {
            id: self.id,
            name: self.name,
            blurb: self.blurb,
            is_dark: self.is_dark,
            colors: ThemeColors {
                bg: hex_u32(t.bg),
                chrome: hex_u32(t.chrome),
                toolbar: hex_u32(t.toolbar),
                surface: hex_u32(t.surface),
                panel: hex_u32(t.panel),
                line: hex_u32(t.line),
                text: hex_u32(t.text),
                muted: hex_u32(t.muted),
                accent: hex_u32(t.accent),
                accent2: hex_u32(t.accent2),
                signal: hex_u32(t.signal),
                blueprint: hex_u32(t.blueprint),
                private: hex_u32(t.private),
                tab_inactive: hex_u32(t.tab_inactive),
            },
        }
    }

    /// Theme variant tinted toward the private colour so a window whose active
    /// tab is private looks clearly different from a normal window.
    pub fn private_variant(self) -> Theme {
        Theme {
            chrome: mix_rgb(self.chrome, self.private, 0.20),
            toolbar: mix_rgb(self.toolbar, self.private, 0.16),
            bg: mix_rgb(self.bg, self.private, 0.07),
            surface: mix_rgb(self.surface, self.private, 0.08),
            panel: mix_rgb(self.panel, self.private, 0.10),
            tab_inactive: mix_rgb(self.tab_inactive, self.private, 0.12),
            line: mix_rgb(self.line, self.private, 0.30),
            ..self
        }
    }
}

/// Build the concrete Aurora palette for a given accent. Every surface is a
/// dark neutral washed toward the accent, the secondary accent is a hue
/// rotation of it, and the private hue rotates the other way so private
/// windows stay distinguishable in every colour.
fn tinted_theme(base: Theme, accent: u32) -> Theme {
    Theme {
        tinted: false,
        accent,
        accent2: rotate_hue(accent, 150.0),
        bg: mix_rgb(0x07090F, accent, 0.14),
        chrome: mix_rgb(0x0B0D15, accent, 0.22),
        toolbar: mix_rgb(0x0D0F18, accent, 0.24),
        surface: mix_rgb(0x11131D, accent, 0.26),
        panel: mix_rgb(0x181A28, accent, 0.28),
        line: mix_rgb(0x2B2E42, accent, 0.42),
        text: mix_rgb(0xF4F4FA, accent, 0.045),
        muted: mix_rgb(0xB4B8CC, accent, 0.18),
        signal: mix_rgb(0x3DDC97, accent, 0.15),
        blueprint: mix_rgb(0x8FB8FF, accent, 0.25),
        private: mix_rgb(rotate_hue(accent, -70.0), 0xFFFFFF, 0.25),
        tab_inactive: mix_rgb(0x15171F, accent, 0.16),
        ..base
    }
}

/// Rotate a `0xRRGGBB` colour's hue by `degrees` in HSL space, keeping
/// saturation and lightness. Achromatic colours are returned unchanged.
pub fn rotate_hue(rgb: u32, degrees: f32) -> u32 {
    let r = ((rgb >> 16) & 0xFF) as f32 / 255.0;
    let g = ((rgb >> 8) & 0xFF) as f32 / 255.0;
    let b = (rgb & 0xFF) as f32 / 255.0;
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let delta = max - min;
    if delta <= 1e-6 {
        return rgb & 0xFF_FFFF;
    }
    let l = (max + min) / 2.0;
    let s = if l > 0.5 {
        delta / (2.0 - max - min)
    } else {
        delta / (max + min)
    };
    let hue = if max == r {
        (g - b) / delta
    } else if max == g {
        (b - r) / delta + 2.0
    } else {
        (r - g) / delta + 4.0
    };
    let h = ((hue * 60.0 + degrees).rem_euclid(360.0)) / 360.0;
    let q = if l < 0.5 { l * (1.0 + s) } else { l + s - l * s };
    let p = 2.0 * l - q;
    let channel = |mut t: f32| {
        t = t.rem_euclid(1.0);
        let v = if t < 1.0 / 6.0 {
            p + (q - p) * 6.0 * t
        } else if t < 0.5 {
            q
        } else if t < 2.0 / 3.0 {
            p + (q - p) * (2.0 / 3.0 - t) * 6.0
        } else {
            p
        };
        (v.clamp(0.0, 1.0) * 255.0).round() as u32
    };
    (channel(h + 1.0 / 3.0) << 16) | (channel(h) << 8) | channel(h - 1.0 / 3.0)
}

/// Blend two `0xRRGGBB` colours; `t` is clamped to `0.0..=1.0`.
pub fn mix_rgb(a: u32, b: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let mix = |shift: u32| {
        let ca = ((a >> shift) & 0xFF) as f32;
        let cb = ((b >> shift) & 0xFF) as f32;
        ((ca + (cb - ca) * t).round() as u32).clamp(0, 255) << shift
    };
    mix(16) | mix(8) | mix(0)
}

/// Blend two GDI `COLORREF`s (`0x00BBGGRR`); each byte is mixed independently.
pub fn mix_colorref(a: COLORREF, b: COLORREF, t: f32) -> COLORREF {
    COLORREF(mix_rgb(a.0 & 0xFF_FFFF, b.0 & 0xFF_FFFF, t))
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ThemeInfo {
    pub id: &'static str,
    pub name: &'static str,
    pub blurb: &'static str,
    pub is_dark: bool,
    pub colors: ThemeColors,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ThemeColors {
    pub bg: String,
    pub chrome: String,
    pub toolbar: String,
    pub surface: String,
    pub panel: String,
    pub line: String,
    pub text: String,
    pub muted: String,
    pub accent: String,
    pub accent2: String,
    pub signal: String,
    pub blueprint: String,
    pub private: String,
    pub tab_inactive: String,
}

// ---------------------------------------------------------------------------
// Settings / persistence
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct WidgetPrefs {
    pub clock: bool,
    pub shields: bool,
    pub note: bool,
    pub engine: bool,
    pub calc: bool,
    pub convert: bool,
    pub grid: bool,
    /// Quick notes synced from the paired Android phone (read-only on Windows).
    pub phone_notes: bool,
}

impl Default for WidgetPrefs {
    fn default() -> Self {
        Self {
            clock: true,
            shields: true,
            note: true,
            engine: true,
            calc: true,
            convert: true,
            grid: true,
            phone_notes: true,
        }
    }
}

/// A user-defined `!keyword` bang configured in Settings. The template is an
/// HTTP(S) URL with `{q}` (or `%s`) where the query is inserted.
pub const MAX_CUSTOM_BANGS: usize = 40;
pub const MAX_BANG_KEYWORD_CHARS: usize = 32;
pub const MAX_BANG_LABEL_CHARS: usize = 40;
pub const MAX_BANG_TEMPLATE_CHARS: usize = 600;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct CustomBang {
    pub keyword: String,
    pub label: String,
    pub search: String,
    pub home: String,
}

/// Normalise a bang keyword: trim, lower-case, drop a leading `!`, keep only
/// letters, digits, `-` and `_`, capped at 32 characters.
pub fn normalize_bang_keyword(raw: &str) -> String {
    raw.trim()
        .trim_start_matches('!')
        .to_lowercase()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(MAX_BANG_KEYWORD_CHARS)
        .collect()
}

/// Validate and normalise a custom bang search template. Accepts `{q}` or
/// `%s` as the query placeholder and only HTTP(S) URLs.
pub fn normalize_bang_template(raw: &str) -> Option<String> {
    let mut t = raw.trim().to_string();
    if t.is_empty() || t.chars().count() > MAX_BANG_TEMPLATE_CHARS {
        return None;
    }
    let lower = t.to_ascii_lowercase();
    if !(lower.starts_with("http://") || lower.starts_with("https://")) {
        return None;
    }
    t = t.replace("%s", "{q}");
    if !t.contains("{q}") {
        return None;
    }
    Some(t)
}

impl CustomBang {
    /// Return a cleaned bang, or `None` when the keyword or template is invalid.
    pub fn normalized(self) -> Option<CustomBang> {
        let keyword = normalize_bang_keyword(&self.keyword);
        if keyword.is_empty() {
            return None;
        }
        let search = normalize_bang_template(&self.search)?;
        let mut label: String = self.label.trim().chars().take(MAX_BANG_LABEL_CHARS).collect();
        if label.is_empty() {
            label = keyword.clone();
        }
        let mut home = self.home.trim().chars().take(MAX_BANG_TEMPLATE_CHARS).collect::<String>();
        if home.is_empty() {
            home = search.replace("{q}", "");
        }
        let lower = home.to_ascii_lowercase();
        if !(lower.starts_with("http://") || lower.starts_with("https://")) {
            home.clear();
        }
        Some(CustomBang { keyword, label, search, home })
    }
}

/// Clean, de-duplicate and cap the custom bang list. First entry wins for
/// duplicate keywords.
pub fn normalize_custom_bangs(list: &mut Vec<CustomBang>) {
    let mut seen = std::collections::HashSet::new();
    let mut out = Vec::new();
    for raw in list.drain(..) {
        if out.len() >= MAX_CUSTOM_BANGS {
            break;
        }
        let Some(bang) = raw.normalized() else {
            continue;
        };
        if seen.insert(bang.keyword.clone()) {
            out.push(bang);
        }
    }
    *list = out;
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Bookmark {
    pub title: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    pub theme: String,
    /// Empty means "use the theme default"; otherwise a `#RRGGBB` override.
    pub accent: String,
    pub engine: String,
    pub widgets: WidgetPrefs,
    pub shields_enabled: bool,
    /// Full dark mode: forces a dark colour scheme on every site (native
    /// dark-aware sites switch and light pages are auto-darkened).
    pub force_dark: bool,
    /// 24-hour clock in the start-page clock widget.
    pub clock_24h: bool,
    /// Strip tracking parameters from navigations.
    pub clean_urls: bool,
    /// Show history-backed suggestions and a continue/search row while typing.
    pub suggestions_enabled: bool,
    /// Offer Gloam's password autofill button on login forms (normal tabs
    /// only; every fill is gated by Windows Hello and private tabs never
    /// autofill).
    pub autofill_enabled: bool,
    /// Extra user-written filter rules (EasyList / uBlock Origin syntax)
    /// layered on top of the bundled Gloam Shield lists.
    pub custom_filters: String,
    /// User-defined `!keyword` search bangs, editable in Settings.
    #[serde(default)]
    pub custom_bangs: Vec<CustomBang>,
    /// Record visited pages in local history (never applies to private tabs).
    pub history_enabled: bool,
    /// Chromium-style "Continue where you left off": reopen normal tabs on
    /// the next launch. Private tabs are never persisted.
    pub restore_tabs: bool,
    /// Block pop-ups that were not triggered by a click.
    pub block_popups: bool,
    /// Send `Sec-GPC: 1` and `DNT: 1` request headers.
    pub send_gpc: bool,
    /// Default page zoom in percent (75–200).
    pub default_zoom: u32,
    /// Empty means the start page; otherwise an http(s) URL.
    pub homepage: String,
    /// Search-engine tab option: `false` continues in the current tab,
    /// `true` opens every search in a new tab.
    pub search_new_tab: bool,
    /// `owner/repo` of the public GitHub repository that publishes releases.
    pub update_repo: String,
    /// Check GitHub for a newer release automatically when Gloam starts.
    pub auto_check_updates: bool,
    /// Release tag the user dismissed from the new-tab update banner.
    pub update_dismissed_tag: String,
    /// Local-network sync server for the Gloam Android app (off by default).
    pub sync_enabled: bool,
    /// TCP port for the local sync endpoint (1024-65535).
    pub sync_port: u16,
    /// One-time pairing code shown in Settings until a device uses it.
    pub sync_token: String,
    /// Devices paired once with a code; they authenticate with long-lived
    /// per-device tokens (never displayed in the UI).
    pub sync_paired_devices: Vec<crate::sync::PairedDevice>,
    /// Friendly name shown to the paired Android device.
    pub sync_device_name: String,
    /// Last device that pushed a sync, and when (Unix seconds).
    pub sync_last_device: String,
    pub sync_last_at: u64,
    pub sync_last_bookmarks: u32,
    pub sync_last_history: u32,
    /// Quick notes synced from the paired Android phone (protocol v2). The
    /// phone owns this list: each v2 push replaces it, so deletions on the
    /// phone propagate too. The Windows start page shows them read-only.
    #[serde(default)]
    pub sync_notes: Vec<crate::sync::SyncNote>,
    /// Legacy opaque vault envelope fallback (v2 peers whose envelope this
    /// build could not open). Protocol v3 decrypts, merges into the local
    /// DPAPI vault and returns a fresh envelope instead.
    #[serde(default)]
    pub sync_vault_blob: String,
    pub sync_last_notes: u32,
    /// Protocol v3: exchange the latest clipboard text with the paired phone.
    pub sync_clipboard: bool,
    /// Local copy of the last clipboard text shared over sync (used to avoid
    /// echo loops and to answer the phone).
    #[serde(default)]
    pub sync_clipboard_text: String,
    /// Epoch milliseconds when the shared clipboard text last changed.
    #[serde(default)]
    pub sync_clipboard_at: u64,
    /// Protocol v3: exchange shared links/text with the paired phone.
    pub sync_shares_enabled: bool,
    /// Shares received from / sent to paired devices (additive by id).
    #[serde(default)]
    pub sync_shares: Vec<crate::sync::SyncShare>,
    pub sync_last_shares: u32,
    pub note: String,
    pub bookmarks: Vec<Bookmark>,
    #[serde(default)]
    pub total_blocked: u64,
    #[serde(default)]
    pub total_cleaned: u64,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            theme: "blue-hour".into(),
            accent: String::new(),
            engine: DEFAULT_ENGINE.into(),
            widgets: WidgetPrefs::default(),
            shields_enabled: true,
            force_dark: false,
            clock_24h: false,
            clean_urls: true,
            suggestions_enabled: true,
            autofill_enabled: true,
            custom_filters: String::new(),
            custom_bangs: Vec::new(),
            history_enabled: true,
            restore_tabs: false,
            block_popups: true,
            send_gpc: true,
            default_zoom: 100,
            homepage: String::new(),
            search_new_tab: false,
            update_repo: DEFAULT_UPDATE_REPO.into(),
            auto_check_updates: true,
            update_dismissed_tag: String::new(),
            sync_enabled: false,
            sync_port: crate::sync::DEFAULT_SYNC_PORT,
            sync_token: String::new(),
            sync_paired_devices: Vec::new(),
            sync_device_name: String::new(),
            sync_last_device: String::new(),
            sync_last_at: 0,
            sync_last_bookmarks: 0,
            sync_last_history: 0,
            sync_notes: Vec::new(),
            sync_vault_blob: String::new(),
            sync_last_notes: 0,
            sync_clipboard: false,
            sync_clipboard_text: String::new(),
            sync_clipboard_at: 0,
            sync_shares_enabled: true,
            sync_shares: Vec::new(),
            sync_last_shares: 0,
            note: String::new(),
            bookmarks: vec![
                Bookmark { title: "ArchDaily".into(), url: "https://www.archdaily.com/".into() },
                Bookmark { title: "Dezeen".into(), url: "https://www.dezeen.com/".into() },
                Bookmark { title: "Divisare".into(), url: "https://divisare.com/".into() },
                Bookmark { title: "Detail".into(), url: "https://www.detail.de/en/".into() },
                Bookmark { title: "UpCodes".into(), url: "https://up.codes/".into() },
                Bookmark { title: "BIMobject".into(), url: "https://www.bimobject.com/en/".into() },
            ],
            total_blocked: 0,
            total_cleaned: 0,
        }
    }
}

impl Settings {
    pub fn data_dir() -> PathBuf {
        let base = std::env::var_os("LOCALAPPDATA")
            .or_else(|| std::env::var_os("APPDATA"))
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("."));
        base.join("Gloam")
    }

    pub fn path() -> PathBuf {
        Self::data_dir().join("settings.json")
    }

    pub fn webview_user_data_folder() -> PathBuf {
        Self::data_dir().join("WebView2")
    }

    pub fn load() -> Self {
        let path = Self::path();
        let Ok(text) = std::fs::read_to_string(&path) else {
            return Self::default();
        };
        let mut settings: Settings = serde_json::from_str(&text).unwrap_or_default();
        settings.normalize();
        settings
    }

    pub fn save(&self) -> std::io::Result<()> {
        let path = Self::path();
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let text = serde_json::to_string_pretty(self)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
        std::fs::write(path, text)
    }

    pub fn normalize(&mut self) {
        if THEMES.iter().all(|t| t.id != self.theme) {
            self.theme = "blue-hour".into();
        }
        if !self.accent.is_empty() && parse_hex_rgb(&self.accent).is_none() {
            self.accent = String::new();
        }
        if !is_known_engine(&self.engine) {
            self.engine = DEFAULT_ENGINE.into();
        }
        self.update_repo = normalize_update_repo(&self.update_repo)
            .unwrap_or_else(|| DEFAULT_UPDATE_REPO.to_string());
        self.update_dismissed_tag = self
            .update_dismissed_tag
            .trim()
            .chars()
            .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
            .take(48)
            .collect();
        if self.sync_port < 1024 {
            self.sync_port = crate::sync::DEFAULT_SYNC_PORT;
        }
        self.sync_token = crate::sync::normalize_token(&self.sync_token);
        if self.sync_token.len() != crate::sync::TOKEN_LEN {
            // An empty code means pairing is closed (already used, or none
            // generated yet). The UI explicitly generates a new code.
            self.sync_token.clear();
        }
        for device in &mut self.sync_paired_devices {
            device.id = crate::sync::clean_device_id(&device.id);
            device.token = crate::sync::normalize_token(&device.token);
            device.name = if device.name.trim().is_empty() {
                "Android device".to_string()
            } else {
                crate::sync::clean_device_name(&device.name)
            };
        }
        self.sync_paired_devices.retain(|device| {
            !device.id.is_empty() && device.token.len() == crate::sync::DEVICE_TOKEN_LEN
        });
        let mut paired_ids = std::collections::HashSet::new();
        self.sync_paired_devices
            .retain(|device| paired_ids.insert(device.id.clone()));
        self.sync_paired_devices
            .truncate(crate::sync::MAX_PAIRED_DEVICES);
        self.sync_device_name = if self.sync_device_name.trim().is_empty() {
            crate::sync::default_device_name()
        } else {
            crate::sync::clean_device_name(&self.sync_device_name)
        };
        if !self.sync_last_device.is_empty() {
            self.sync_last_device = crate::sync::clean_device_name(&self.sync_last_device);
        }
        crate::sync::clean_notes(&mut self.sync_notes);
        if self.sync_vault_blob.len() > crate::sync::MAX_VAULT_BLOB_BYTES {
            self.sync_vault_blob.clear();
        }
        if self.sync_clipboard_text.chars().count() > crate::sync::MAX_CLIPBOARD_CHARS {
            self.sync_clipboard_text = self
                .sync_clipboard_text
                .chars()
                .take(crate::sync::MAX_CLIPBOARD_CHARS)
                .collect();
        }
        let mut shares = Vec::new();
        crate::sync::merge_shares(&mut shares, &self.sync_shares);
        self.sync_shares = shares;
        if !(75..=200).contains(&self.default_zoom) {
            self.default_zoom = 100;
        }
        self.homepage = match normalize_homepage(&self.homepage) {
            Some(url) => url,
            None => String::new(),
        };
        if self.note.chars().count() > MAX_NOTE_CHARS {
            self.note = self.note.chars().take(MAX_NOTE_CHARS).collect();
        }
        let custom_trimmed = self.custom_filters.trim();
        if custom_trimmed.chars().count() > MAX_CUSTOM_FILTER_CHARS {
            self.custom_filters = custom_trimmed.chars().take(MAX_CUSTOM_FILTER_CHARS).collect();
        } else if self.custom_filters.len() != custom_trimmed.len() {
            self.custom_filters = custom_trimmed.to_string();
        }
        normalize_custom_bangs(&mut self.custom_bangs);
        self.bookmarks.truncate(MAX_BOOKMARKS);
        self.bookmarks.retain(|b| !b.url.is_empty());
        for bookmark in &mut self.bookmarks {
            bookmark.title = sanitize_bookmark_title(&bookmark.title, &bookmark.url);
        }
    }

    pub fn theme(&self) -> &'static Theme {
        theme_by_id(&self.theme)
    }

    /// Theme used for rendering. Gloam's themes are all dark, so this is the
    /// selected theme; full dark mode adds page darkening on top of it.
    pub fn active_theme(&self) -> &'static Theme {
        self.theme()
    }

    /// Kept for the settings page contract: no theme is light any more, so
    /// full dark mode never swaps the selected theme for another palette.
    pub fn dark_override_active(&self) -> bool {
        false
    }

    /// Whether pages should be told to prefer a dark colour scheme (native
    /// `prefers-color-scheme` dark sites). Full dark mode always asks for dark;
    /// otherwise dark Gloam themes request dark as well.
    pub fn prefers_dark_scheme(&self) -> bool {
        self.force_dark || self.active_theme().is_dark
    }

    /// Reset appearance / behaviour preferences. Bookmarks, history, project
    /// note and blocked counters are intentionally preserved.
    pub fn reset_preferences(&mut self) {
        let defaults = Settings::default();
        self.theme = defaults.theme;
        self.accent = defaults.accent;
        self.engine = defaults.engine;
        self.widgets = defaults.widgets;
        self.shields_enabled = defaults.shields_enabled;
        self.force_dark = defaults.force_dark;
        self.clock_24h = defaults.clock_24h;
        self.clean_urls = defaults.clean_urls;
        self.suggestions_enabled = defaults.suggestions_enabled;
        self.autofill_enabled = defaults.autofill_enabled;
        self.custom_filters = defaults.custom_filters;
        self.custom_bangs = defaults.custom_bangs;
        self.history_enabled = defaults.history_enabled;
        self.restore_tabs = defaults.restore_tabs;
        self.block_popups = defaults.block_popups;
        self.send_gpc = defaults.send_gpc;
        self.default_zoom = defaults.default_zoom;
        self.homepage = defaults.homepage;
        self.search_new_tab = defaults.search_new_tab;
        self.update_repo = defaults.update_repo;
        self.auto_check_updates = defaults.auto_check_updates;
        self.update_dismissed_tag = defaults.update_dismissed_tag;
        self.sync_enabled = defaults.sync_enabled;
        self.sync_port = defaults.sync_port;
        self.sync_token = defaults.sync_token;
        self.sync_paired_devices = defaults.sync_paired_devices;
        self.sync_device_name = crate::sync::default_device_name();
        self.sync_last_device = defaults.sync_last_device;
        self.sync_last_at = defaults.sync_last_at;
        self.sync_last_bookmarks = defaults.sync_last_bookmarks;
        self.sync_last_history = defaults.sync_last_history;
        self.sync_last_notes = defaults.sync_last_notes;
        self.sync_clipboard = defaults.sync_clipboard;
        self.sync_clipboard_text = defaults.sync_clipboard_text;
        self.sync_clipboard_at = defaults.sync_clipboard_at;
        self.sync_shares_enabled = defaults.sync_shares_enabled;
        self.sync_shares = defaults.sync_shares;
        self.sync_last_shares = defaults.sync_last_shares;
    }

    /// Active-page bookmark toggle helper. Returns `true` when the URL is present.
    pub fn contains_url(&self, url: &str) -> bool {
        self.bookmarks.iter().any(|b| b.url == url)
    }
}

pub fn sanitize_bookmark_title(title: &str, url: &str) -> String {
    let mut t = title.trim().to_string();
    if t.is_empty() {
        t = host_of(url);
    }
    if t.is_empty() {
        t = url.trim().to_string();
    }
    if t.chars().count() > 80 {
        t = t.chars().take(77).collect();
        t.push('…');
    }
    t
}

pub fn host_of(url: &str) -> String {
    let rest = match url.split_once("://") {
        Some((_, rest)) => rest,
        None => url,
    };
    let authority = rest
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("");
    let host = authority.rsplit('@').next().unwrap_or(authority);
    host.split(':').next().unwrap_or("").to_ascii_lowercase()
}

/// Home button target: `Some("")` means the start page; `None` means the
/// input was not a valid HTTP(S) address.
pub fn normalize_homepage(input: &str) -> Option<String> {
    let text = input.trim();
    if text.is_empty() || text.eq_ignore_ascii_case("gloam://start") || text == "about:blank" {
        return Some(String::new());
    }
    Some(normalize_bookmark_url(text)?)
}

/// Accept `owner/repo`, `https://github.com/owner/repo`, or `owner/repo.git`
/// and return the canonical `owner/repo` slug. Only public GitHub repositories
/// are valid update sources.
pub fn normalize_update_repo(input: &str) -> Option<String> {
    let mut text = input.trim();
    for prefix in ["https://github.com/", "http://github.com/", "github.com/", "www.github.com/"] {
        if text.len() >= prefix.len() && text[..prefix.len()].eq_ignore_ascii_case(prefix) {
            text = &text[prefix.len()..];
            break;
        }
    }
    let text = text.trim_matches('/');
    let text = text.strip_suffix(".git").unwrap_or(text);
    let (owner, repo) = text.split_once('/')?;
    if repo.contains('/') || owner.is_empty() || repo.is_empty() {
        return None;
    }
    let valid_owner = owner.len() <= 39
        && owner
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-')
        && !owner.starts_with('-')
        && !owner.ends_with('-');
    let valid_repo = repo.len() <= 100
        && repo
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.'));
    if !valid_owner || !valid_repo || repo == "." || repo == ".." {
        return None;
    }
    Some(format!("{owner}/{repo}"))
}

/// Accept only HTTP(S) bookmark URLs; add `https://` when the scheme is missing.
pub fn normalize_bookmark_url(input: &str) -> Option<String> {
    let text = input.trim();
    if text.is_empty() || text.chars().any(char::is_whitespace) {
        return None;
    }
    let lower = text.to_ascii_lowercase();
    let candidate = if lower.starts_with("http://") || lower.starts_with("https://") {
        text.to_string()
    } else if lower.starts_with("localhost") || lower.starts_with("127.0.0.1") {
        format!("http://{text}")
    } else if has_uri_scheme(text) {
        // javascript:, data:, file:, gloam: … are never bookmarks.
        return None;
    } else {
        format!("https://{text}")
    };
    let candidate = ensure_root_slash(&gloam_url::clean_url(&candidate));
    let rest = candidate.split_once("://").map(|(_, rest)| rest).unwrap_or("");
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit('@').next().unwrap_or(authority);
    let host = if let Some(inner) = host_port.strip_prefix('[') {
        inner.split(']').next().unwrap_or("")
    } else {
        host_port.split(':').next().unwrap_or("")
    };
    let valid_host = !host.is_empty()
        && (host.eq_ignore_ascii_case("localhost")
            || host.parse::<std::net::Ipv4Addr>().is_ok()
            || host.contains('.'));
    if !(candidate.starts_with("http://") || candidate.starts_with("https://")) || !valid_host {
        return None;
    }
    Some(candidate)
}

/// True when the text starts with a URI scheme such as `javascript:` or
/// `mailto:` (RFC 3986: ALPHA *( ALPHA / DIGIT / "+" / "-" / "." ) ":").
fn has_uri_scheme(text: &str) -> bool {
    let Some(colon) = text.find(':') else {
        return false;
    };
    let scheme = &text[..colon];
    if !scheme.starts_with(|c: char| c.is_ascii_alphabetic()) {
        return false;
    }
    scheme
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'))
}

/// Canonicalise the empty path of a root URL (`https://example.com` →
/// `https://example.com/`) so bookmarks, history and duplicate checks all
/// agree on one spelling.
fn ensure_root_slash(url: &str) -> String {
    let Some(scheme_end) = url.find("://") else {
        return url.to_string();
    };
    let rest = &url[scheme_end + 3..];
    let cut = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let (authority, tail) = rest.split_at(cut);
    if authority.is_empty() || tail.starts_with('/') {
        return url.to_string();
    }
    format!("{}://{}/{}", &url[..scheme_end], authority, tail)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_are_sensible() {
        let settings = Settings::default();
        assert_eq!(settings.theme, "blue-hour");
        assert_eq!(settings.engine, "google");
        assert!(settings.shields_enabled);
        assert!(settings.clean_urls);
        assert!(settings.history_enabled);
        assert!(!settings.force_dark);
        assert!(!settings.clock_24h);
        assert!(!settings.restore_tabs);
        assert!(settings.block_popups);
        assert!(settings.send_gpc);
        assert_eq!(settings.default_zoom, 100);
        assert!(settings.homepage.is_empty());
        assert!(!settings.search_new_tab);
        assert_eq!(settings.update_repo, DEFAULT_UPDATE_REPO);
        assert_eq!(settings.update_repo, "learnerarchitecture-debug/gloam");
        assert!(!settings.sync_enabled);
        assert_eq!(settings.sync_port, crate::sync::DEFAULT_SYNC_PORT);
        assert!(settings.sync_token.is_empty());
        assert_eq!(settings.bookmarks.len(), 6);
    }

    #[test]
    fn sync_settings_normalize_token_and_port() {
        let mut settings = Settings {
            sync_enabled: true,
            sync_port: 80,
            sync_token: "bad".into(),
            sync_paired_devices: vec![
                crate::sync::PairedDevice {
                    id: "phone-1".into(),
                    name: "Pixel".into(),
                    token: crate::sync::generate_device_token(),
                    paired_at: 1,
                    last_sync_at: 2,
                },
                crate::sync::PairedDevice {
                    id: "broken".into(),
                    name: "Old".into(),
                    token: "short".into(),
                    paired_at: 0,
                    last_sync_at: 0,
                },
            ],
            ..Settings::default()
        };
        settings.normalize();
        assert_eq!(settings.sync_port, crate::sync::DEFAULT_SYNC_PORT);
        assert!(settings.sync_token.is_empty(), "invalid pairing codes are cleared, not regenerated");
        assert_eq!(settings.sync_paired_devices.len(), 1);
        assert_eq!(settings.sync_paired_devices[0].name, "Pixel");
        assert!(!settings.sync_device_name.is_empty());

        let mut code = Settings {
            sync_enabled: true,
            sync_token: "abcd-efgh-jklm".into(),
            ..Settings::default()
        };
        code.normalize();
        assert_eq!(code.sync_token, "ABCDEFGHJKLM");
    }

    #[test]
    fn legacy_settings_json_gets_new_field_defaults() {
        let legacy = r##"{
            "theme": "blueprint",
            "accent": "#5BA8FF",
            "engine": "brave",
            "widgets": {"clock": true, "shields": false, "note": true, "engine": true, "grid": false},
            "shieldsEnabled": true,
            "note": "Site visit notes",
            "bookmarks": [{"title": "ArchDaily", "url": "https://www.archdaily.com/"}],
            "totalBlocked": 12,
            "totalCleaned": 3
        }"##;
        let mut settings: Settings = serde_json::from_str(legacy).unwrap();
        settings.normalize();
        assert_eq!(settings.theme, "blueprint");
        assert_eq!(settings.engine, "brave");
        assert!(!settings.widgets.shields);
        assert!(settings.widgets.calc);
        assert!(settings.widgets.convert);
        assert!(settings.clean_urls);
        assert!(settings.history_enabled);
        assert!(!settings.force_dark);
        assert!(!settings.clock_24h);
        assert_eq!(settings.update_repo, DEFAULT_UPDATE_REPO);
        assert_eq!(settings.update_repo, "learnerarchitecture-debug/gloam");
        assert!(!settings.sync_enabled);
        assert_eq!(settings.sync_last_at, 0);
        assert_eq!(settings.total_blocked, 12);
    }

    #[test]
    fn normalize_fixes_invalid_values() {
        let mut settings = Settings {
            theme: "neon".into(),
            accent: "#12".into(),
            engine: "altavista".into(),
            update_repo: "not a repo".into(),
            ..Settings::default()
        };
        settings.normalize();
        assert_eq!(settings.theme, "blue-hour");
        assert!(settings.accent.is_empty());
        assert_eq!(settings.engine, "google");
        assert_eq!(settings.update_repo, DEFAULT_UPDATE_REPO);
    }

    #[test]
    fn update_repo_normalization() {
        assert_eq!(
            normalize_update_repo("  learnerarchitecture-debug/gloam  "),
            Some("learnerarchitecture-debug/gloam".into())
        );
        assert_eq!(
            normalize_update_repo("https://github.com/learnerarchitecture-debug/gloam/"),
            Some("learnerarchitecture-debug/gloam".into())
        );
        assert_eq!(
            normalize_update_repo("https://github.com/learnerarchitecture-debug/gloam.git"),
            Some("learnerarchitecture-debug/gloam".into())
        );
        assert_eq!(
            normalize_update_repo("github.com/Ayush-Gupta/Gloam.git"),
            Some("Ayush-Gupta/Gloam".into())
        );
        assert_eq!(normalize_update_repo("owner"), None);
        assert_eq!(normalize_update_repo("owner/repo/extra"), None);
        assert_eq!(normalize_update_repo("own er/repo"), None);
        assert_eq!(normalize_update_repo("-bad/repo"), None);
        assert_eq!(normalize_update_repo("owner/.."), None);
        assert_eq!(normalize_update_repo(""), None);
    }

    #[test]
    fn themes_are_all_dark_and_no_light_theme_remains() {
        assert!(THEMES.iter().all(|t| t.is_dark));
        assert!(THEMES.iter().all(|t| t.id != "vellum"));
        assert!(THEMES.iter().any(|t| t.id == "aurora" && t.tinted));
        let mut settings = Settings {
            theme: "vellum".into(),
            ..Settings::default()
        };
        settings.normalize();
        assert_eq!(settings.theme, "blue-hour");
    }

    #[test]
    fn tinted_theme_follows_the_accent() {
        let aurora = theme_by_id("aurora");
        let violet = aurora.effective("");
        let coral = aurora.effective("#FF5C7A");
        let amber = aurora.effective("#FFB454");
        assert!(aurora.tinted);
        assert_eq!(violet.accent, 0x7C5CFF);
        assert_eq!(violet.bg, mix_rgb(0x07090F, 0x7C5CFF, 0.14));
        assert_eq!(coral.accent, 0xFF5C7A);
        assert_eq!(coral.bg, mix_rgb(0x07090F, 0xFF5C7A, 0.14));
        assert_ne!(coral.bg, violet.bg);
        assert_ne!(coral.chrome, violet.chrome);
        assert_ne!(coral.panel, violet.panel);
        assert_ne!(amber.bg, coral.bg);
        assert_ne!(coral.accent2, coral.accent);
        assert_eq!(coral.accent2, rotate_hue(0xFF5C7A, 150.0));
        // Effective themes are plain so the private variant stays intact.
        assert!(!coral.tinted);
        let private = coral.private_variant();
        assert_ne!(private.chrome, coral.chrome);
        assert_eq!(private.palette("").chrome, colorref(private.chrome));
        // Non-tinted themes keep their surfaces and only swap the accent.
        let blueprint = theme_by_id("blueprint").effective("#FFB454");
        assert_eq!(blueprint.bg, theme_by_id("blueprint").bg);
        assert_eq!(blueprint.accent, 0xFFB454);
        // Settings-page info carries the derived colours.
        let info = aurora.info("#FF5C7A");
        assert_eq!(info.colors.bg, hex_u32(mix_rgb(0x07090F, 0xFF5C7A, 0.14)));
        assert_eq!(info.colors.accent, "#FF5C7A");
        assert_eq!(aurora.info("").colors.accent, "#7C5CFF");
        // Full dark mode no longer swaps themes (there are no light ones).
        let mut settings = Settings {
            theme: "aurora".into(),
            force_dark: true,
            ..Settings::default()
        };
        assert_eq!(settings.active_theme().id, "aurora");
        assert!(!settings.dark_override_active());
        settings.theme = "blueprint".into();
        settings.force_dark = false;
        assert_eq!(settings.active_theme().id, "blueprint");
    }

    #[test]
    fn hue_rotation_keeps_lightness_and_gray() {
        assert_eq!(rotate_hue(0xFF0000, 120.0), 0x00FF00);
        assert_eq!(rotate_hue(0xFF0000, 240.0), 0x0000FF);
        assert_eq!(rotate_hue(0x808080, 90.0), 0x808080);
    }

    #[test]
    fn reset_preferences_keeps_content() {
        let mut settings = Settings::default();
        settings.theme = "aurora".into();
        settings.accent = "#FF5C7A".into();
        settings.engine = "brave".into();
        settings.widgets.clock = false;
        settings.force_dark = true;
        settings.clean_urls = false;
        settings.note = "Keep me".into();
        settings.bookmarks.clear();
        settings.total_blocked = 99;
        settings.reset_preferences();
        assert_eq!(settings.theme, "blue-hour");
        assert!(settings.accent.is_empty());
        assert_eq!(settings.engine, "google");
        assert!(settings.widgets.clock);
        assert!(!settings.force_dark);
        assert!(settings.clean_urls);
        assert_eq!(settings.note, "Keep me");
        assert!(settings.bookmarks.is_empty());
        assert_eq!(settings.total_blocked, 99);
    }

    #[test]
    fn search_tab_option_resets_with_preferences() {
        let mut settings = Settings::default();
        settings.search_new_tab = true;
        settings.reset_preferences();
        assert!(!settings.search_new_tab);
    }

    #[test]
    fn custom_bangs_normalize_and_reset_with_preferences() {
        assert_eq!(normalize_bang_keyword("  !Eigen-2 "), "eigen-2");
        assert_eq!(normalize_bang_template("https://example.com/?s=%s").as_deref(), Some("https://example.com/?s={q}"));
        assert!(normalize_bang_template("javascript:alert({q})").is_none());
        assert!(normalize_bang_template("https://example.com/").is_none());
        let mut settings = Settings::default();
        settings.custom_bangs = vec![
            CustomBang { keyword: "!Eigen".into(), label: "".into(), search: "https://example.com/s?q=%s".into(), home: "".into() },
            CustomBang { keyword: "eigen".into(), label: "Duplicate".into(), search: "https://other.example/?q={q}".into(), home: "".into() },
            CustomBang { keyword: "bad".into(), label: "Bad".into(), search: "ftp://example.com/?q={q}".into(), home: "".into() },
            CustomBang { keyword: "noquery".into(), label: "No query".into(), search: "https://example.com/".into(), home: "".into() },
        ];
        settings.normalize();
        assert_eq!(settings.custom_bangs.len(), 1);
        assert_eq!(settings.custom_bangs[0].keyword, "eigen");
        assert_eq!(settings.custom_bangs[0].label, "eigen");
        assert_eq!(settings.custom_bangs[0].search, "https://example.com/s?q={q}");
        assert_eq!(settings.custom_bangs[0].home, "https://example.com/s?q=");
        settings.reset_preferences();
        assert!(settings.custom_bangs.is_empty());
        assert!(Settings::default().widgets.phone_notes);
    }

    #[test]
    fn legacy_settings_enable_phone_notes_widget() {
        let legacy = r##"{"widgets":{"clock":true,"shields":true,"note":true,"engine":true,"grid":true}}"##;
        let settings: Settings = serde_json::from_str(legacy).unwrap();
        assert!(settings.widgets.phone_notes);
        assert!(settings.custom_bangs.is_empty());
    }

    #[test]
    fn private_variant_is_distinct_but_keeps_text_legible() {
        let base = theme_by_id("blue-hour");
        let private = base.private_variant();
        assert_ne!(private.chrome, base.chrome);
        assert_ne!(private.toolbar, base.toolbar);
        assert_eq!(private.text, base.text);
        assert_eq!(mix_rgb(0x000000, 0xFFFFFF, 0.5), 0x808080);
        assert_eq!(mix_rgb(0x102030, 0x102030, 0.8), 0x102030);
        assert_eq!(mix_rgb(0x000000, 0xFFFFFF, 2.0), 0xFFFFFF);
    }

    #[test]
    fn chromium_style_settings_normalize() {
        assert_eq!(normalize_homepage(""), Some(String::new()));
        assert_eq!(normalize_homepage("gloam://start"), Some(String::new()));
        assert_eq!(
            normalize_homepage("archdaily.com"),
            Some("https://archdaily.com/".into())
        );
        assert_eq!(normalize_homepage("javascript:alert(1)"), None);
        let mut settings = Settings {
            default_zoom: 500,
            homepage: "https://www.dezeen.com/?utm_source=newsletter".into(),
            ..Settings::default()
        };
        settings.normalize();
        assert_eq!(settings.default_zoom, 100);
        assert_eq!(settings.homepage, "https://www.dezeen.com/");
        settings.default_zoom = 125;
        settings.normalize();
        assert_eq!(settings.default_zoom, 125);
    }

    #[test]
    fn bookmark_normalization() {
        assert_eq!(
            normalize_bookmark_url("archdaily.com"),
            Some("https://archdaily.com/".into())
        );
        assert_eq!(
            normalize_bookmark_url("https://dezeen.com/?utm_source=x"),
            Some("https://dezeen.com/".into())
        );
        assert_eq!(normalize_bookmark_url("javascript:alert(1)"), None);
        assert_eq!(normalize_bookmark_url("   "), None);
    }
}