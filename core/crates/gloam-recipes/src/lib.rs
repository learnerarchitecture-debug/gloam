//! Gloam automation recipes — v1.0 schema + v1.1 foundations
//! (capability manifests, dry-run simulator and explain log).
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashSet};
use std::fmt;
use thiserror::Error;

pub const RECIPE_SCHEMA_VERSION: u32 = 1;
pub const MAX_PRIORITY: i32 = 1000;

// ---------------------------------------------------------------------------
// Capability model
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Capability {
    ReadTabs,
    ManageTabs,
    ReadDownloads,
    WriteDownloads,
    ReadLocalFiles,
    WatchFolders,
    ReadClipboardOnPaste,
    WriteClipboard,
    FindIndexRead,
    FindIndexWrite,
    TunnelControl,
    LocationControl,
    SiteSettingsWrite,
    DataClear,
    Notifications,
    LocalWebhook,
    Scheduler,
    UpdatePolicy,
    VaultLock,
    SettingsWrite,
}

impl Capability {
    pub fn as_str(self) -> &'static str {
        match self {
            Capability::ReadTabs => "read_tabs",
            Capability::ManageTabs => "manage_tabs",
            Capability::ReadDownloads => "read_downloads",
            Capability::WriteDownloads => "write_downloads",
            Capability::ReadLocalFiles => "read_local_files",
            Capability::WatchFolders => "watch_folders",
            Capability::ReadClipboardOnPaste => "read_clipboard_on_paste",
            Capability::WriteClipboard => "write_clipboard",
            Capability::FindIndexRead => "find_index_read",
            Capability::FindIndexWrite => "find_index_write",
            Capability::TunnelControl => "tunnel_control",
            Capability::LocationControl => "location_control",
            Capability::SiteSettingsWrite => "site_settings_write",
            Capability::DataClear => "data_clear",
            Capability::Notifications => "notifications",
            Capability::LocalWebhook => "local_webhook",
            Capability::Scheduler => "scheduler",
            Capability::UpdatePolicy => "update_policy",
            Capability::VaultLock => "vault_lock",
            Capability::SettingsWrite => "settings_write",
        }
    }
}

impl fmt::Display for Capability {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

// ---------------------------------------------------------------------------
// Trigger / Condition / Action types
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Weekday {
    Mon,
    Tue,
    Wed,
    Thu,
    Fri,
    Sat,
    Sun,
}

impl Weekday {
    pub fn as_str(self) -> &'static str {
        match self {
            Weekday::Mon => "mon",
            Weekday::Tue => "tue",
            Weekday::Wed => "wed",
            Weekday::Thu => "thu",
            Weekday::Fri => "fri",
            Weekday::Sat => "sat",
            Weekday::Sun => "sun",
        }
    }
}

impl fmt::Display for Weekday {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NetworkKind {
    Wifi,
    Cellular,
    Metered,
    Ethernet,
    Offline,
    Other,
}

impl fmt::Display for NetworkKind {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", serde_json::to_string(self).unwrap_or_default().trim_matches('"'))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TunnelState {
    Up,
    Down,
    Connecting,
    Error,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ClipboardKind {
    Url,
    WalletAddress,
    PasswordLike,
    Text,
    Image,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Channel {
    Stable,
    Beta,
    Canary,
}

impl fmt::Display for Channel {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", serde_json::to_string(self).unwrap_or_default().trim_matches('"'))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ShieldsLevel {
    Standard,
    Aggressive,
    Maximum,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CookiePolicy {
    Allow,
    BlockThirdParty,
    BlockAll,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum EmbedPolicy {
    ClickToLoad,
    BlockAll,
    Allow,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ResourceKind {
    Scripts,
    Images,
    Media,
    Fonts,
    Xhr,
    WebSocket,
    Frames,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DataScope {
    Cache,
    Cookies,
    SiteData,
    History,
    Everything,
    SiteOnly,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(deny_unknown_fields, default)]
pub struct SitePolicy {
    pub private: Option<bool>,
    pub shields: Option<ShieldsLevel>,
    pub js: Option<bool>,
    pub images: Option<bool>,
    pub cookies: Option<CookiePolicy>,
    pub embeds: Option<EmbedPolicy>,
    pub location: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Trigger {
    Startup,
    Navigate { #[serde(default)] host: Option<String> },
    SiteMatch { pattern: String },
    Schedule {
        #[serde(default)] days: Vec<Weekday>,
        #[serde(default)] start: Option<String>,
        #[serde(default)] end: Option<String>,
    },
    Idle { seconds: u64 },
    DownloadComplete {
        #[serde(default)] mime: Option<String>,
        #[serde(default)] extension: Option<String>,
    },
    TunnelState { state: TunnelState },
    NetworkChange { network: NetworkKind },
    Battery { below: u8 },
    ScreenLock,
    ScreenUnlock,
    ClipboardPaste { clipboard: ClipboardKind },
    WatchFolder { path: String },
    PageChanged { url: String },
    SavedSearchMatch { query: String },
    TabIdle { seconds: u64 },
    UpdateInstalled { #[serde(default)] channel: Option<Channel> },
    LeakTestFailed { #[serde(default)] profile: Option<String> },
    PrivateSessionExit,
}

impl Trigger {
    pub fn describe(&self) -> String {
        match self {
            Trigger::Startup => "startup".into(),
            Trigger::Navigate { host } => match host {
                Some(h) => format!("navigate(host={h})"),
                None => "navigate(any)".into(),
            },
            Trigger::SiteMatch { pattern } => format!("site_match({pattern})"),
            Trigger::Schedule { days, start, end } => format!(
                "schedule(days={}, window={}-{})",
                if days.is_empty() {
                    "all".into()
                } else {
                    days.iter().map(|d| d.as_str()).collect::<Vec<_>>().join(",")
                },
                start.as_deref().unwrap_or("00:00"),
                end.as_deref().unwrap_or("24:00")
            ),
            Trigger::Idle { seconds } => format!("idle({seconds}s)"),
            Trigger::DownloadComplete { mime, extension } => format!(
                "download_complete(mime={}, ext={})",
                mime.as_deref().unwrap_or("*"),
                extension.as_deref().unwrap_or("*")
            ),
            Trigger::TunnelState { state } => format!("tunnel_state({state:?})"),
            Trigger::NetworkChange { network } => format!("network_change({network})"),
            Trigger::Battery { below } => format!("battery(<{below}%)"),
            Trigger::ScreenLock => "screen_lock".into(),
            Trigger::ScreenUnlock => "screen_unlock".into(),
            Trigger::ClipboardPaste { clipboard } => format!("clipboard_paste({clipboard:?})"),
            Trigger::WatchFolder { path } => format!("watch_folder({path})"),
            Trigger::PageChanged { url } => format!("page_changed({url})"),
            Trigger::SavedSearchMatch { query } => format!("saved_search_match({query:?})"),
            Trigger::TabIdle { seconds } => format!("tab_idle({seconds}s)"),
            Trigger::UpdateInstalled { channel } => {
                format!("update_installed({})", channel.map(|c| c.to_string()).unwrap_or_else(|| "any".into()))
            }
            Trigger::LeakTestFailed { profile } => {
                format!("leak_test_failed({})", profile.as_deref().unwrap_or("any"))
            }
            Trigger::PrivateSessionExit => "private_session_exit".into(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Condition {
    HostMatches { pattern: String },
    UrlMatches { pattern: String },
    CategoryIn { categories: Vec<String> },
    TimeWindow {
        #[serde(default)] days: Vec<Weekday>,
        start: String,
        end: String,
    },
    Network { network: NetworkKind },
    BatteryBelow { percent: u8 },
    TunnelActive,
    ProfileIs { profile: String },
    PageIsPrivate,
    ChannelIs { channel: Channel },
    ClipboardIs { clipboard: ClipboardKind },
}

impl Condition {
    pub fn describe(&self) -> String {
        match self {
            Condition::HostMatches { pattern } => format!("host_matches({pattern})"),
            Condition::UrlMatches { pattern } => format!("url_matches({pattern})"),
            Condition::CategoryIn { categories } => format!("category_in({})", categories.join(",")),
            Condition::TimeWindow { days, start, end } => format!(
                "time_window({} {start}-{end})",
                if days.is_empty() {
                    "all".into()
                } else {
                    days.iter().map(|d| d.as_str()).collect::<Vec<_>>().join(",")
                }
            ),
            Condition::Network { network } => format!("network({network})"),
            Condition::BatteryBelow { percent } => format!("battery_below({percent}%)"),
            Condition::TunnelActive => "tunnel_active".into(),
            Condition::ProfileIs { profile } => format!("profile_is({profile})"),
            Condition::PageIsPrivate => "page_is_private".into(),
            Condition::ChannelIs { channel } => format!("channel_is({channel})"),
            Condition::ClipboardIs { clipboard } => format!("clipboard_is({clipboard:?})"),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Action {
    OpenPrivate,
    OpenInWorkspace { name: String },
    ApplySitePolicy { policy: SitePolicy },
    SetShields { level: ShieldsLevel },
    SwitchLocation { profile: String },
    AllowTemporarily { seconds: u64 },
    BlockResource { resource: ResourceKind },
    ClearSiteData { scope: DataScope },
    HibernateTab,
    CloseTab,
    MoveDownload { destination: String },
    QuarantineDownload,
    Notify { message: String },
    RunRecipe { recipe_id: String },
    LockVault,
    RunLeakTest,
    RollbackLocation,
    SaveToFind { #[serde(default)] tag: Option<String> },
    SetSearchEngine { engine: String },
    CallLocalWebhook { url: String },
}

impl Action {
    pub fn describe(&self) -> String {
        match self {
            Action::OpenPrivate => "open_private".into(),
            Action::OpenInWorkspace { name } => format!("open_workspace({name})"),
            Action::ApplySitePolicy { .. } => "apply_site_policy".into(),
            Action::SetShields { level } => format!("set_shields({level:?})"),
            Action::SwitchLocation { profile } => format!("switch_location({profile})"),
            Action::AllowTemporarily { seconds } => format!("allow_temporarily({seconds}s)"),
            Action::BlockResource { resource } => format!("block_resource({resource:?})"),
            Action::ClearSiteData { scope } => format!("clear_site_data({scope:?})"),
            Action::HibernateTab => "hibernate_tab".into(),
            Action::CloseTab => "close_tab".into(),
            Action::MoveDownload { destination } => format!("move_download({destination})"),
            Action::QuarantineDownload => "quarantine_download".into(),
            Action::Notify { message } => format!("notify({message:?})"),
            Action::RunRecipe { recipe_id } => format!("run_recipe({recipe_id})"),
            Action::LockVault => "lock_vault".into(),
            Action::RunLeakTest => "run_leak_test".into(),
            Action::RollbackLocation => "rollback_location".into(),
            Action::SaveToFind { tag } => format!("save_to_find(tag={})", tag.as_deref().unwrap_or("-")),
            Action::SetSearchEngine { engine } => format!("set_search_engine({engine})"),
            Action::CallLocalWebhook { url } => format!("call_local_webhook({url})"),
        }
    }
}

// ---------------------------------------------------------------------------
// Recipe
// ---------------------------------------------------------------------------

fn default_version() -> u32 {
    1
}
fn default_enabled() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Recipe {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default = "default_version")]
    pub version: u32,
    #[serde(default = "default_enabled")]
    pub enabled: bool,
    #[serde(default)]
    pub priority: i32,
    #[serde(default)]
    pub capabilities: Vec<Capability>,
    pub triggers: Vec<Trigger>,
    #[serde(default)]
    pub conditions: Vec<Condition>,
    pub actions: Vec<Action>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RecipePack {
    pub recipes: Vec<Recipe>,
}

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

#[derive(Debug, Error, PartialEq, Eq)]
pub enum RecipeError {
    #[error("recipe id must be 1..=64 chars of [a-z0-9._-]: {0:?}")]
    InvalidId(String),
    #[error("recipe name must be 1..=80 chars")]
    InvalidName,
    #[error("recipe must declare at least one trigger")]
    NoTriggers,
    #[error("recipe must declare at least one action")]
    NoActions,
    #[error("priority must be within -{MAX_PRIORITY}..={MAX_PRIORITY}")]
    PriorityOutOfRange,
    #[error("invalid time {0:?}; expected HH:MM")]
    InvalidTime(String),
    #[error("invalid field: {0}")]
    InvalidField(String),
    #[error("missing required capabilities: {}", .0.iter().map(|c| c.as_str()).collect::<Vec<_>>().join(", "))]
    MissingCapabilities(BTreeSet<Capability>),
    #[error("duplicate recipe id: {0}")]
    DuplicateId(String),
    #[error("unresolved recipe reference: {0}")]
    UnresolvedRecipe(String),
}

#[derive(Debug, Error)]
pub enum EngineError {
    #[error("failed to parse TOML recipe: {0}")]
    ParseToml(String),
    #[error("invalid recipe: {0}")]
    Invalid(#[from] RecipeError),
}

// ---------------------------------------------------------------------------
// Event / runtime context
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Event {
    Startup,
    Navigate {
        #[serde(default)]
        host: Option<String>,
        #[serde(default)]
        url: Option<String>,
    },
    SiteMatch {
        #[serde(default)]
        host: Option<String>,
        #[serde(default)]
        url: Option<String>,
    },
    Schedule,
    Idle { seconds: u64 },
    DownloadComplete {
        #[serde(default)]
        mime: Option<String>,
        #[serde(default)]
        extension: Option<String>,
    },
    TunnelState { state: TunnelState },
    NetworkChange { network: NetworkKind },
    Battery { percent: u8 },
    ScreenLock,
    ScreenUnlock,
    ClipboardPaste { clipboard: ClipboardKind },
    WatchFolder { path: String },
    PageChanged { url: String },
    SavedSearchMatch { query: String },
    TabIdle { seconds: u64 },
    UpdateInstalled {
        #[serde(default)]
        channel: Option<Channel>,
    },
    LeakTestFailed {
        #[serde(default)]
        profile: Option<String>,
    },
    PrivateSessionExit,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RuntimeContext {
    pub event: Event,
    #[serde(default)]
    pub host: Option<String>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub category: Option<String>,
    #[serde(default)]
    pub day: Option<Weekday>,
    #[serde(default)]
    pub minute_of_day: Option<u16>,
    #[serde(default)]
    pub network: Option<NetworkKind>,
    #[serde(default)]
    pub battery_percent: Option<u8>,
    #[serde(default)]
    pub tunnel_active: Option<bool>,
    #[serde(default)]
    pub profile: Option<String>,
    #[serde(default)]
    pub is_private: Option<bool>,
    #[serde(default)]
    pub channel: Option<Channel>,
    #[serde(default)]
    pub clipboard_kind: Option<ClipboardKind>,
}

impl RuntimeContext {
    pub fn new(event: Event) -> Self {
        Self {
            event,
            host: None,
            url: None,
            category: None,
            day: None,
            minute_of_day: None,
            network: None,
            battery_percent: None,
            tunnel_active: None,
            profile: None,
            is_private: None,
            channel: None,
            clipboard_kind: None,
        }
    }

    pub fn eff_host(&self) -> Option<&str> {
        self.host.as_deref().or(match &self.event {
            Event::Navigate { host, .. } | Event::SiteMatch { host, .. } => host.as_deref(),
            _ => None,
        })
    }

    pub fn eff_url(&self) -> Option<&str> {
        self.url.as_deref().or(match &self.event {
            Event::Navigate { url, .. } | Event::SiteMatch { url, .. } => url.as_deref(),
            Event::PageChanged { url } => Some(url.as_str()),
            _ => None,
        })
    }

    pub fn eff_network(&self) -> Option<NetworkKind> {
        self.network.or(match &self.event {
            Event::NetworkChange { network } => Some(*network),
            _ => None,
        })
    }

    pub fn eff_battery(&self) -> Option<u8> {
        self.battery_percent.or(match &self.event {
            Event::Battery { percent } => Some(*percent),
            _ => None,
        })
    }

    pub fn eff_clipboard(&self) -> Option<ClipboardKind> {
        self.clipboard_kind.or(match &self.event {
            Event::ClipboardPaste { clipboard } => Some(*clipboard),
            _ => None,
        })
    }

    pub fn eff_channel(&self) -> Option<Channel> {
        self.channel.or(match &self.event {
            Event::UpdateInstalled { channel } => *channel,
            _ => None,
        })
    }
}

// ---------------------------------------------------------------------------
// Glob + clock helpers
// ---------------------------------------------------------------------------

/// Case-insensitive wildcard match: `*` = any sequence, `?` = one char.
pub fn glob_match(pattern: &str, text: &str) -> bool {
    let p: Vec<char> = pattern.to_lowercase().chars().collect();
    let t: Vec<char> = text.to_lowercase().chars().collect();
    let (mut pi, mut ti, mut star, mut match_i) = (0usize, 0usize, None, 0usize);
    while ti < t.len() {
        if pi < p.len() && (p[pi] == '?' || p[pi] == t[ti]) {
            pi += 1;
            ti += 1;
        } else if pi < p.len() && p[pi] == '*' {
            star = Some(pi);
            match_i = ti;
            pi += 1;
        } else if let Some(s) = star {
            pi = s + 1;
            match_i += 1;
            ti = match_i;
        } else {
            return false;
        }
    }
    while pi < p.len() && p[pi] == '*' {
        pi += 1;
    }
    pi == p.len()
}

pub fn parse_hhmm(s: &str) -> Result<u16, RecipeError> {
    let (h, m) = s.split_once(':').ok_or_else(|| RecipeError::InvalidTime(s.to_string()))?;
    if h.len() != 2 || m.len() != 2 || !h.chars().all(|c| c.is_ascii_digit()) || !m.chars().all(|c| c.is_ascii_digit()) {
        return Err(RecipeError::InvalidTime(s.to_string()));
    }
    let hh: u16 = h.parse().map_err(|_| RecipeError::InvalidTime(s.to_string()))?;
    let mm: u16 = m.parse().map_err(|_| RecipeError::InvalidTime(s.to_string()))?;
    if hh > 23 || mm > 59 {
        return Err(RecipeError::InvalidTime(s.to_string()));
    }
    Ok(hh * 60 + mm)
}

fn minute_in_window(minute: u16, start: u16, end: u16) -> bool {
    if start <= end {
        minute >= start && minute < end
    } else {
        minute >= start || minute < end
    }
}

fn day_matches(days: &[Weekday], day: Option<Weekday>) -> bool {
    days.is_empty() || day.is_some_and(|d| days.contains(&d))
}

// ---------------------------------------------------------------------------
// Recipe validation & capabilities
// ---------------------------------------------------------------------------

impl Recipe {
    pub fn required_capabilities(&self) -> BTreeSet<Capability> {
        let mut set = BTreeSet::new();
        for t in &self.triggers {
            match t {
                Trigger::Schedule { .. } => {
                    set.insert(Capability::Scheduler);
                }
                Trigger::ClipboardPaste { .. } => {
                    set.insert(Capability::ReadClipboardOnPaste);
                }
                Trigger::WatchFolder { .. } => {
                    set.insert(Capability::WatchFolders);
                }
                Trigger::TabIdle { .. } | Trigger::PageChanged { .. } => {
                    set.insert(Capability::ReadTabs);
                }
                Trigger::SavedSearchMatch { .. } => {
                    set.insert(Capability::FindIndexRead);
                }
                Trigger::UpdateInstalled { .. } => {
                    set.insert(Capability::UpdatePolicy);
                }
                Trigger::TunnelState { .. } | Trigger::LeakTestFailed { .. } => {
                    set.insert(Capability::TunnelControl);
                }
                _ => {}
            }
        }
        for a in &self.actions {
            match a {
                Action::OpenPrivate | Action::OpenInWorkspace { .. } | Action::HibernateTab | Action::CloseTab => {
                    set.insert(Capability::ManageTabs);
                }
                Action::ApplySitePolicy { .. }
                | Action::SetShields { .. }
                | Action::AllowTemporarily { .. }
                | Action::BlockResource { .. } => {
                    set.insert(Capability::SiteSettingsWrite);
                }
                Action::SwitchLocation { .. } | Action::RollbackLocation => {
                    set.insert(Capability::LocationControl);
                }
                Action::ClearSiteData { .. } => {
                    set.insert(Capability::DataClear);
                }
                Action::MoveDownload { .. } | Action::QuarantineDownload => {
                    set.insert(Capability::WriteDownloads);
                }
                Action::Notify { .. } => {
                    set.insert(Capability::Notifications);
                }
                Action::LockVault => {
                    set.insert(Capability::VaultLock);
                }
                Action::RunLeakTest => {
                    set.insert(Capability::TunnelControl);
                }
                Action::SaveToFind { .. } => {
                    set.insert(Capability::FindIndexWrite);
                }
                Action::SetSearchEngine { .. } => {
                    set.insert(Capability::SettingsWrite);
                }
                Action::CallLocalWebhook { .. } => {
                    set.insert(Capability::LocalWebhook);
                }
                Action::RunRecipe { .. } => {}
            }
        }
        set
    }

    pub fn validate(&self) -> Result<(), RecipeError> {
        if self.id.is_empty()
            || self.id.len() > 64
            || !self
                .id
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, '.' | '_' | '-'))
        {
            return Err(RecipeError::InvalidId(self.id.clone()));
        }
        if self.name.trim().is_empty() || self.name.chars().count() > 80 {
            return Err(RecipeError::InvalidName);
        }
        if self.version == 0 {
            return Err(RecipeError::InvalidField("version must be >= 1".into()));
        }
        if self.priority.abs() > MAX_PRIORITY {
            return Err(RecipeError::PriorityOutOfRange);
        }
        if self.triggers.is_empty() {
            return Err(RecipeError::NoTriggers);
        }
        if self.actions.is_empty() {
            return Err(RecipeError::NoActions);
        }
        for t in &self.triggers {
            validate_trigger(t)?;
        }
        for c in &self.conditions {
            validate_condition(c)?;
        }
        for a in &self.actions {
            validate_action(a)?;
        }
        let required = self.required_capabilities();
        let declared: BTreeSet<Capability> = self.capabilities.iter().copied().collect();
        let missing: BTreeSet<Capability> = required.difference(&declared).copied().collect();
        if !missing.is_empty() {
            return Err(RecipeError::MissingCapabilities(missing));
        }
        Ok(())
    }
}

fn validate_time_pair(start: &Option<String>, end: &Option<String>, required: bool) -> Result<(), RecipeError> {
    match (start, end) {
        (Some(s), Some(e)) => {
            let sm = parse_hhmm(s)?;
            let em = parse_hhmm(e)?;
            if sm == em {
                return Err(RecipeError::InvalidField("time window start and end must differ".into()));
            }
            Ok(())
        }
        (None, None) if !required => Ok(()),
        _ => Err(RecipeError::InvalidField("start and end must be provided together".into())),
    }
}

fn validate_trigger(t: &Trigger) -> Result<(), RecipeError> {
    match t {
        Trigger::Navigate { host: Some(h) } | Trigger::SiteMatch { pattern: h } if h.trim().is_empty() => {
            Err(RecipeError::InvalidField("pattern/host must not be empty".into()))
        }
        Trigger::Schedule { start, end, .. } => validate_time_pair(start, end, false),
        Trigger::Idle { seconds } | Trigger::TabIdle { seconds } => {
            if *seconds == 0 {
                Err(RecipeError::InvalidField("seconds must be > 0".into()))
            } else {
                Ok(())
            }
        }
        Trigger::Battery { below } => {
            if !(1..=100).contains(below) {
                Err(RecipeError::InvalidField("battery below must be 1..=100".into()))
            } else {
                Ok(())
            }
        }
        Trigger::WatchFolder { path } if path.trim().is_empty() => {
            Err(RecipeError::InvalidField("watch folder path must not be empty".into()))
        }
        Trigger::PageChanged { url } if url.trim().is_empty() => {
            Err(RecipeError::InvalidField("page changed url pattern must not be empty".into()))
        }
        Trigger::SavedSearchMatch { query } if query.trim().is_empty() => {
            Err(RecipeError::InvalidField("saved search query must not be empty".into()))
        }
        Trigger::DownloadComplete { mime: Some(m), .. } if m.trim().is_empty() => {
            Err(RecipeError::InvalidField("mime must not be empty".into()))
        }
        Trigger::DownloadComplete { extension: Some(e), .. } if e.trim().is_empty() => {
            Err(RecipeError::InvalidField("extension must not be empty".into()))
        }
        _ => Ok(()),
    }
}

fn validate_condition(c: &Condition) -> Result<(), RecipeError> {
    match c {
        Condition::HostMatches { pattern } | Condition::UrlMatches { pattern } if pattern.trim().is_empty() => {
            Err(RecipeError::InvalidField("condition pattern must not be empty".into()))
        }
        Condition::CategoryIn { categories } if categories.is_empty() => {
            Err(RecipeError::InvalidField("categories must not be empty".into()))
        }
        Condition::TimeWindow { start, end, .. } => validate_time_pair(&Some(start.clone()), &Some(end.clone()), true),
        Condition::BatteryBelow { percent } => {
            if !(1..=100).contains(percent) {
                Err(RecipeError::InvalidField("battery percent must be 1..=100".into()))
            } else {
                Ok(())
            }
        }
        Condition::ProfileIs { profile } if profile.trim().is_empty() => {
            Err(RecipeError::InvalidField("profile must not be empty".into()))
        }
        _ => Ok(()),
    }
}

fn validate_loopback_url(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    lower.starts_with("http://127.0.0.1")
        || lower.starts_with("http://localhost")
        || lower.starts_with("https://localhost")
        || lower.starts_with("http://[::1]")
}

fn validate_action(a: &Action) -> Result<(), RecipeError> {
    match a {
        Action::OpenInWorkspace { name } if name.trim().is_empty() => {
            Err(RecipeError::InvalidField("workspace name must not be empty".into()))
        }
        Action::SwitchLocation { profile } if profile.trim().is_empty() => {
            Err(RecipeError::InvalidField("location profile must not be empty".into()))
        }
        Action::AllowTemporarily { seconds } => {
            if *seconds == 0 || *seconds > 86_400 {
                Err(RecipeError::InvalidField("allow_temporarily seconds must be 1..=86400".into()))
            } else {
                Ok(())
            }
        }
        Action::MoveDownload { destination } if destination.trim().is_empty() => {
            Err(RecipeError::InvalidField("download destination must not be empty".into()))
        }
        Action::Notify { message } if message.trim().is_empty() => {
            Err(RecipeError::InvalidField("notification message must not be empty".into()))
        }
        Action::RunRecipe { recipe_id } if recipe_id.trim().is_empty() => {
            Err(RecipeError::InvalidField("run_recipe id must not be empty".into()))
        }
        Action::SetSearchEngine { engine } if engine.trim().is_empty() => {
            Err(RecipeError::InvalidField("search engine must not be empty".into()))
        }
        Action::CallLocalWebhook { url } if !validate_loopback_url(url) => {
            Err(RecipeError::InvalidField("local webhook must target loopback host only".into()))
        }
        _ => Ok(()),
    }
}

// ---------------------------------------------------------------------------
// Matching
// ---------------------------------------------------------------------------

pub fn trigger_matches(trigger: &Trigger, ctx: &RuntimeContext) -> bool {
    match (trigger, &ctx.event) {
        (Trigger::Startup, Event::Startup) => true,
        (Trigger::Navigate { host }, Event::Navigate { .. } | Event::SiteMatch { .. }) => match host {
            None => true,
            Some(pattern) => ctx.eff_host().is_some_and(|h| glob_match(pattern, h)),
        },
        (Trigger::SiteMatch { pattern }, Event::Navigate { .. } | Event::SiteMatch { .. }) => {
            ctx.eff_host().is_some_and(|h| glob_match(pattern, h))
        }
        (
            Trigger::Schedule { days, start, end },
            Event::Schedule,
        ) => {
            if !day_matches(days, ctx.day) {
                return false;
            }
            match (start, end, ctx.minute_of_day) {
                (Some(s), Some(e), Some(m)) => match (parse_hhmm(s), parse_hhmm(e)) {
                    (Ok(sm), Ok(em)) => minute_in_window(m, sm, em),
                    _ => false,
                },
                (None, None, _) => true,
                _ => false,
            }
        }
        (Trigger::Idle { seconds }, Event::Idle { seconds: actual }) => actual >= seconds,
        (Trigger::DownloadComplete { mime, extension }, Event::DownloadComplete { mime: em, extension: ee }) => {
            let mime_ok = mime.as_ref().is_none_or(|want| em.as_ref().is_some_and(|got| got.eq_ignore_ascii_case(want)));
            let ext_ok = extension.as_ref().is_none_or(|want| {
                ee.as_ref().is_some_and(|got| {
                    got.trim_start_matches('.').eq_ignore_ascii_case(want.trim_start_matches('.'))
                })
            });
            mime_ok && ext_ok
        }
        (Trigger::TunnelState { state: want }, Event::TunnelState { state: got }) => want == got,
        (Trigger::NetworkChange { network: want }, Event::NetworkChange { network: got }) => want == got,
        (Trigger::Battery { below }, Event::Battery { percent }) => percent < below,
        (Trigger::ScreenLock, Event::ScreenLock) => true,
        (Trigger::ScreenUnlock, Event::ScreenUnlock) => true,
        (Trigger::ClipboardPaste { clipboard: want }, Event::ClipboardPaste { clipboard: got }) => want == got,
        (Trigger::WatchFolder { path: pattern }, Event::WatchFolder { path }) => glob_match(pattern, path),
        (Trigger::PageChanged { url: pattern }, Event::PageChanged { url }) => glob_match(pattern, url),
        (Trigger::SavedSearchMatch { query }, Event::SavedSearchMatch { query: actual }) => {
            actual.to_lowercase().contains(&query.to_lowercase())
        }
        (Trigger::TabIdle { seconds }, Event::TabIdle { seconds: actual }) => actual >= seconds,
        (Trigger::UpdateInstalled { channel: want }, Event::UpdateInstalled { channel: got }) => {
            want.map_or(true, |w| *got == Some(w))
        }
        (Trigger::LeakTestFailed { profile: want }, Event::LeakTestFailed { profile: got }) => {
            want.as_ref().is_none_or(|w| got.as_ref().is_some_and(|g| g.eq_ignore_ascii_case(w)))
        }
        (Trigger::PrivateSessionExit, Event::PrivateSessionExit) => true,
        _ => false,
    }
}

pub fn condition_matches(condition: &Condition, ctx: &RuntimeContext) -> bool {
    match condition {
        Condition::HostMatches { pattern } => ctx.eff_host().is_some_and(|h| glob_match(pattern, h)),
        Condition::UrlMatches { pattern } => ctx.eff_url().is_some_and(|u| glob_match(pattern, u)),
        Condition::CategoryIn { categories } => ctx
            .category
            .as_ref()
            .is_some_and(|c| categories.iter().any(|x| x.eq_ignore_ascii_case(c))),
        Condition::TimeWindow { days, start, end } => {
            if !day_matches(days, ctx.day) {
                return false;
            }
            match (parse_hhmm(start), parse_hhmm(end), ctx.minute_of_day) {
                (Ok(s), Ok(e), Some(m)) => minute_in_window(m, s, e),
                _ => false,
            }
        }
        Condition::Network { network } => ctx.eff_network() == Some(*network),
        Condition::BatteryBelow { percent } => ctx.eff_battery().is_some_and(|b| b < *percent),
        Condition::TunnelActive => ctx.tunnel_active == Some(true),
        Condition::ProfileIs { profile } => ctx
            .profile
            .as_ref()
            .is_some_and(|p| p.eq_ignore_ascii_case(profile)),
        Condition::PageIsPrivate => ctx.is_private == Some(true),
        Condition::ChannelIs { channel } => ctx.eff_channel() == Some(*channel),
        Condition::ClipboardIs { clipboard } => ctx.eff_clipboard() == Some(*clipboard),
    }
}

// ---------------------------------------------------------------------------
// Engine + dry-run simulator
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct SimulationResult {
    pub recipe_id: String,
    pub name: String,
    pub priority: i32,
    pub matched: bool,
    pub actions: Vec<Action>,
    pub trace: Vec<String>,
}

impl SimulationResult {
    pub fn explain(&self) -> String {
        let mut out = String::new();
        out.push_str(&format!(
            "[{}] {} (priority {}) -> {}\n",
            self.recipe_id,
            self.name,
            self.priority,
            if self.matched { "MATCH" } else { "no match" }
        ));
        for line in &self.trace {
            out.push_str(&format!("  - {line}\n"));
        }
        if self.matched {
            for a in &self.actions {
                out.push_str(&format!("  => {}\n", a.describe()));
            }
        }
        out
    }
}

#[derive(Debug, Clone)]
pub struct Engine {
    recipes: Vec<Recipe>,
}

impl Engine {
    /// Parse a single recipe or a `[[recipes]]` pack from TOML.
    pub fn from_toml_str(src: &str) -> Result<Self, EngineError> {
        let single = toml::from_str::<Recipe>(src);
        let recipes = match single {
            Ok(r) => vec![r],
            Err(single_err) => match toml::from_str::<RecipePack>(src) {
                Ok(pack) => pack.recipes,
                Err(pack_err) => {
                    return Err(EngineError::ParseToml(format!("{single_err}; pack: {pack_err}")));
                }
            },
        };
        Ok(Self::from_recipes(recipes)?)
    }

    pub fn from_recipes(recipes: Vec<Recipe>) -> Result<Self, RecipeError> {
        let mut seen = HashSet::new();
        for r in &recipes {
            r.validate()?;
            if !seen.insert(r.id.clone()) {
                return Err(RecipeError::DuplicateId(r.id.clone()));
            }
        }
        for r in &recipes {
            for a in &r.actions {
                if let Action::RunRecipe { recipe_id } = a {
                    if !seen.contains(recipe_id) {
                        return Err(RecipeError::UnresolvedRecipe(recipe_id.clone()));
                    }
                }
            }
        }
        let mut sorted = recipes;
        sorted.sort_by(|a, b| b.priority.cmp(&a.priority).then_with(|| a.id.cmp(&b.id)));
        Ok(Self { recipes: sorted })
    }

    pub fn recipes(&self) -> &[Recipe] {
        &self.recipes
    }

    /// Simulate an event/context. Returns one result per recipe in priority order;
    /// `matched == true` entries are the dry-run plan.
    pub fn simulate(&self, ctx: &RuntimeContext) -> Vec<SimulationResult> {
        let mut results = Vec::with_capacity(self.recipes.len());
        for recipe in &self.recipes {
            let mut trace = Vec::new();
            if !recipe.enabled {
                trace.push("recipe disabled".into());
                results.push(SimulationResult {
                    recipe_id: recipe.id.clone(),
                    name: recipe.name.clone(),
                    priority: recipe.priority,
                    matched: false,
                    actions: Vec::new(),
                    trace,
                });
                continue;
            }
            let matched_trigger = recipe.triggers.iter().find(|t| trigger_matches(t, ctx));
            let Some(trigger) = matched_trigger else {
                trace.push(format!(
                    "no trigger matched (checked: {})",
                    recipe
                        .triggers
                        .iter()
                        .map(|t| t.describe())
                        .collect::<Vec<_>>()
                        .join(", ")
                ));
                results.push(SimulationResult {
                    recipe_id: recipe.id.clone(),
                    name: recipe.name.clone(),
                    priority: recipe.priority,
                    matched: false,
                    actions: Vec::new(),
                    trace,
                });
                continue;
            };
            trace.push(format!("trigger matched: {}", trigger.describe()));
            let mut all_ok = true;
            for cond in &recipe.conditions {
                if condition_matches(cond, ctx) {
                    trace.push(format!("condition passed: {}", cond.describe()));
                } else {
                    trace.push(format!("condition failed: {}", cond.describe()));
                    all_ok = false;
                    break;
                }
            }
            results.push(SimulationResult {
                recipe_id: recipe.id.clone(),
                name: recipe.name.clone(),
                priority: recipe.priority,
                matched: all_ok,
                actions: if all_ok {
                    recipe.actions.clone()
                } else {
                    Vec::new()
                },
                trace,
            });
        }
        results
    }

    pub fn matching(&self, ctx: &RuntimeContext) -> Vec<SimulationResult> {
        self.simulate(ctx).into_iter().filter(|r| r.matched).collect()
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_recipe() -> Recipe {
        Recipe {
            id: "finance-private".into(),
            name: "Finance auto-private".into(),
            description: "Open finance sites privately with aggressive shields".into(),
            version: 1,
            enabled: true,
            priority: 10,
            capabilities: vec![Capability::ManageTabs, Capability::SiteSettingsWrite],
            triggers: vec![Trigger::SiteMatch { pattern: "*.bank.example".into() }],
            conditions: vec![Condition::Network { network: NetworkKind::Wifi }],
            actions: vec![
                Action::OpenPrivate,
                Action::SetShields { level: ShieldsLevel::Aggressive },
            ],
        }
    }

    #[test]
    fn glob_basics() {
        assert!(glob_match("*.bank.example", "online.bank.example"));
        assert!(!glob_match("*.bank.example", "bank.example"));
        assert!(glob_match("*bank*", "MyBank.example"));
        assert!(glob_match("a?c", "abc"));
        assert!(glob_match("*", "anything"));
        assert!(!glob_match("a*b", "ac"));
    }

    #[test]
    fn validation_requires_capabilities() {
        let mut r = sample_recipe();
        r.capabilities = vec![Capability::ManageTabs];
        let err = r.validate().unwrap_err();
        assert_eq!(err, RecipeError::MissingCapabilities(BTreeSet::from([Capability::SiteSettingsWrite])));
        r.capabilities.push(Capability::SiteSettingsWrite);
        r.validate().unwrap();
    }

    #[test]
    fn validation_rejects_bad_inputs() {
        let mut r = sample_recipe();
        r.id = "Bad ID".into();
        assert!(matches!(r.validate(), Err(RecipeError::InvalidId(_))));

        let mut r = sample_recipe();
        r.triggers = vec![];
        assert_eq!(r.validate().unwrap_err(), RecipeError::NoTriggers);

        let mut r = sample_recipe();
        r.triggers = vec![Trigger::Schedule {
            days: vec![Weekday::Mon],
            start: Some("25:00".into()),
            end: Some("26:00".into()),
        }];
        r.required_capabilities();
        r.capabilities = vec![Capability::Scheduler, Capability::ManageTabs, Capability::SiteSettingsWrite];
        assert!(matches!(r.validate(), Err(RecipeError::InvalidTime(_))));
    }

    #[test]
    fn simulate_matches_trigger_and_condition() {
        let engine = Engine::from_recipes(vec![sample_recipe()]).unwrap();
        let mut ctx = RuntimeContext::new(Event::Navigate {
            host: Some("online.bank.example".into()),
            url: Some("https://online.bank.example/login".into()),
        });
        ctx.network = Some(NetworkKind::Wifi);
        let results = engine.simulate(&ctx);
        assert_eq!(results.len(), 1);
        assert!(results[0].matched);
        assert_eq!(results[0].actions.len(), 2);
        assert!(results[0].trace[0].contains("trigger matched"));
        let explain = results[0].explain();
        assert!(explain.contains("MATCH"));
        assert!(explain.contains("set_shields"));

        ctx.network = Some(NetworkKind::Cellular);
        let results = engine.simulate(&ctx);
        assert!(!results[0].matched);
        assert!(results[0].trace.iter().any(|t| t.contains("condition failed")));
    }

    #[test]
    fn schedule_wraps_midnight_and_days() {
        let r = Recipe {
            id: "night-shift".into(),
            name: "Night Shift".into(),
            description: String::new(),
            version: 1,
            enabled: true,
            priority: 0,
            capabilities: vec![Capability::Scheduler, Capability::SiteSettingsWrite],
            triggers: vec![Trigger::Schedule {
                days: vec![Weekday::Fri],
                start: Some("22:00".into()),
                end: Some("06:00".into()),
            }],
            conditions: vec![],
            actions: vec![Action::SetShields { level: ShieldsLevel::Maximum }],
        };
        let engine = Engine::from_recipes(vec![r]).unwrap();

        let mut ctx = RuntimeContext::new(Event::Schedule);
        ctx.day = Some(Weekday::Fri);
        ctx.minute_of_day = Some(23 * 60 + 30);
        assert_eq!(engine.matching(&ctx).len(), 1);

        ctx.minute_of_day = Some(5 * 60);
        assert_eq!(engine.matching(&ctx).len(), 1);

        ctx.minute_of_day = Some(12 * 60);
        assert_eq!(engine.matching(&ctx).len(), 0);

        ctx.day = Some(Weekday::Sat);
        ctx.minute_of_day = Some(23 * 60 + 30);
        assert_eq!(engine.matching(&ctx).len(), 0);
    }

    #[test]
    fn v1_1_triggers_and_webhook_guard() {
        let toml = r#"
id = "clean-copied-url"
name = "Clean copied URL"
description = "Copied URLs are sanitized and opened privately."
priority = 50
capabilities = ["read_clipboard_on_paste", "manage_tabs", "notifications"]

[[triggers]]
kind = "clipboard_paste"
kind = "clipboard_paste"
"#;
        // Bad duplicate key must fail to parse.
        assert!(Engine::from_toml_str(toml).is_err());

        let r = Recipe {
            id: "clean-copied-url".into(),
            name: "Clean copied URL".into(),
            description: String::new(),
            version: 1,
            enabled: true,
            priority: 50,
            capabilities: vec![
                Capability::ReadClipboardOnPaste,
                Capability::ManageTabs,
                Capability::Notifications,
            ],
            triggers: vec![Trigger::ClipboardPaste { clipboard: ClipboardKind::Url }],
            conditions: vec![],
            actions: vec![Action::OpenPrivate, Action::Notify { message: "Opened clean URL privately".into() }],
        };
        let engine = Engine::from_recipes(vec![r]).unwrap();
        let ctx = RuntimeContext::new(Event::ClipboardPaste { clipboard: ClipboardKind::Url });
        assert_eq!(engine.matching(&ctx).len(), 1);
        let ctx = RuntimeContext::new(Event::ClipboardPaste { clipboard: ClipboardKind::Image });
        assert_eq!(engine.matching(&ctx).len(), 0);

        let mut bad = sample_recipe();
        bad.actions = vec![Action::CallLocalWebhook { url: "https://evil.example/hook".into() }];
        bad.capabilities = vec![Capability::LocalWebhook, Capability::ManageTabs, Capability::SiteSettingsWrite];
        assert!(bad.validate().is_err());
    }

    #[test]
    fn loads_toml_single_and_pack() {
        let single = r#"
id = "startup-lock"
name = "Lock vault on start"
capabilities = ["vault_lock"]
[[triggers]]
kind = "startup"
[[actions]]
kind = "lock_vault"
"#;
        let engine = Engine::from_toml_str(single).unwrap();
        assert_eq!(engine.recipes().len(), 1);
        assert_eq!(engine.matching(&RuntimeContext::new(Event::Startup)).len(), 1);

        let pack = r#"
[[recipes]]
id = "a"
name = "A"
capabilities = ["notifications"]
[[recipes.triggers]]
kind = "startup"
[[recipes.actions]]
kind = "notify"
message = "hello"

[[recipes]]
id = "b"
name = "B"
capabilities = ["notifications"]
[[recipes.triggers]]
kind = "screen_lock"
[[recipes.actions]]
kind = "notify"
message = "locked"
"#;
        let engine = Engine::from_toml_str(pack).unwrap();
        assert_eq!(engine.recipes().len(), 2);
        // Priority tie sorted by id: a before b.
        assert_eq!(engine.recipes()[0].id, "a");
    }

    #[test]
    fn run_recipe_reference_must_resolve() {
        let mut a = sample_recipe();
        a.actions.push(Action::RunRecipe { recipe_id: "missing".into() });
        let err = Engine::from_recipes(vec![a]).unwrap_err();
        assert_eq!(err, RecipeError::UnresolvedRecipe("missing".into()));
    }
}
