//! Gloam Windows browser application state, WebView2 wiring and event handling.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

use serde_json::Value;
use std::time::Instant;
use windows::core::{w, Interface, PCWSTR};
use windows::Win32::Foundation::{HINSTANCE, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Dwm::{
    DwmSetWindowAttribute, DWMWA_CAPTION_COLOR, DWMWA_TEXT_COLOR, DWMWA_USE_IMMERSIVE_DARK_MODE,
};
use windows::Win32::Graphics::Gdi::*;
use windows::Win32::System::Com::IStream;
use windows::Win32::UI::HiDpi::GetDpiForWindow;
use windows::Win32::UI::Input::KeyboardAndMouse::{GetFocus, GetKeyState, SetFocus};
use windows::Win32::UI::Shell::{DefSubclassProc, SetWindowSubclass};
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::Security::Credentials::UI::{
    UserConsentVerifier, UserConsentVerificationResult, UserConsentVerifierAvailability,
};
use webview2_com::{
    AcceleratorKeyPressedEventHandler, AddScriptToExecuteOnDocumentCreatedCompletedHandler,
    ClearBrowsingDataCompletedHandler, CoreWebView2EnvironmentOptions,
    ContainsFullScreenElementChangedEventHandler, CreateCoreWebView2ControllerCompletedHandler,
    CreateCoreWebView2EnvironmentCompletedHandler, DocumentTitleChangedEventHandler, DownloadStartingEventHandler,
    ExecuteScriptCompletedHandler, HistoryChangedEventHandler,
    Microsoft::Web::WebView2::Win32::*, NavigationCompletedEventHandler,
    NavigationStartingEventHandler, NewWindowRequestedEventHandler, SourceChangedEventHandler,
    WebMessageReceivedEventHandler, WebResourceRequestedEventHandler, take_pwstr,
};

use crate::autofill;
use crate::clipboard;
use crate::downloads::{self, DownloadRuntime};
use crate::history::{self, History};
use crate::import;
use crate::pages::{self, AccentInfo, EngineInfo, PageConfig, RecipesPageData, HISTORY_PAGE_LIMIT};
use crate::recipes::RecipeRuntime;
use crate::session::{self, Session};
use crate::sync::{self, SyncServer};
use crate::update::{self, UpdateEvent, UpdateRuntime};
use crate::vault::{self, Vault};
use crate::theme::{
    self, normalize_bookmark_url, normalize_homepage, normalize_update_repo,
    sanitize_bookmark_title, Settings, Bookmark, THEMES, ACCENT_PRESETS, SEARCH_ENGINES,
    MAX_NOTE_CHARS, MAX_CUSTOM_FILTER_CHARS,
};
use crate::ui::{self, Hit};

use gloam_filter::ResourceKind;
use gloam_recipes::{Action, Event};

pub const EDIT_ID: usize = 101;
const CUE_BANNER: u32 = 0x1501;
const EM_SETSEL: u32 = 0x00B1;

pub const CMD_NEW_TAB: u32 = 3001;
pub const CMD_NEW_PRIVATE_TAB: u32 = 3002;
pub const CMD_BOOKMARKS: u32 = 3003;
pub const CMD_SETTINGS: u32 = 3004;
pub const CMD_RECIPES: u32 = 3005;
pub const CMD_ABOUT: u32 = 3006;
pub const CMD_TOGGLE_SHIELDS: u32 = 3007;
pub const CMD_EXIT: u32 = 3008;
pub const CMD_HISTORY: u32 = 3009;
pub const CMD_CHECK_UPDATES: u32 = 3010;
pub const CMD_DOWNLOADS: u32 = 3011;

const VK_RETURN: i32 = 0x0D;
const VK_ESCAPE: i32 = 0x1B;
const VK_TAB: i32 = 0x09;
const VK_CONTROL: i32 = 0x11;
const VK_MENU: i32 = 0x12;
const VK_L: i32 = 0x4C;
const VK_T: i32 = 0x54;
const VK_W: i32 = 0x57;
const VK_N: i32 = 0x4E;
const VK_R: i32 = 0x52;
const VK_F5: i32 = 0x74;
const VK_F6: i32 = 0x75;
const VK_LEFT: i32 = 0x25;
const VK_UP: i32 = 0x26;
const VK_RIGHT: i32 = 0x27;
const VK_DOWN: i32 = 0x28;
const VK_ADD: i32 = 0x6B;
const VK_SUBTRACT: i32 = 0x6D;
const VK_OEM_PLUS: i32 = 0xBB;
const VK_OEM_MINUS: i32 = 0xBD;
const VK_OEM_COMMA: i32 = 0xBC;
const VK_0: i32 = 0x30;
const VK_J: i32 = 0x4A;

thread_local! {
    static APP: RefCell<Option<Rc<RefCell<App>>>> = const { RefCell::new(None) };
}

pub fn install_app(app: Rc<RefCell<App>>) {
    APP.with(|cell| *cell.borrow_mut() = Some(app));
}

pub fn clear_app() {
    APP.with(|cell| *cell.borrow_mut() = None);
}

pub fn with_app<R>(f: impl FnOnce(&mut App) -> R) -> Option<R> {
    APP.with(|cell| {
        // WebView2 and Win32 can re-enter the message loop synchronously (for
        // example while an EDIT control is being updated). Never panic on a
        // nested borrow; skip the re-entrant call instead.
        let guard = cell.try_borrow().ok()?;
        let rc = guard.as_ref()?;
        let mut app = rc.try_borrow_mut().ok()?;
        Some(f(&mut app))
    })
}

pub(crate) const WM_GLOAM_EVENT: u32 = 0x8001;

/// Events extracted from WebView2 callbacks. WebView2 callbacks can run
/// synchronously inside our own message handling, so they only enqueue owned
/// data and post a notification; the real work happens in `WM_GLOAM_EVENT`.
pub enum WebEvent {
    Environment {
        result: windows::core::Result<()>,
        env: Option<ICoreWebView2Environment>,
    },
    ControllerReady {
        tab_id: u64,
        result: windows::core::Result<()>,
        controller: Option<ICoreWebView2Controller>,
    },
    NavigationStarting {
        tab_id: u64,
        uri: String,
        cleaned: String,
        cancel: bool,
    },
    SourceChanged {
        tab_id: u64,
    },
    DocumentTitleChanged {
        tab_id: u64,
    },
    HistoryChanged {
        tab_id: u64,
    },
    NavigationCompleted {
        tab_id: u64,
        success: bool,
    },
    NewWindowRequested {
        tab_id: u64,
        uri: String,
        user_initiated: bool,
    },
    DarkScriptInstalled {
        tab_id: u64,
        result: windows::core::Result<()>,
        script_id: String,
    },
    ShieldsScriptInstalled {
        tab_id: u64,
        result: windows::core::Result<()>,
        script_id: String,
    },
    BrowsingDataCleared {
        result: windows::core::Result<()>,
    },
    WebMessage {
        tab_id: u64,
        message: String,
    },
    DownloadStarting {
        tab_id: u64,
        url: String,
        content_disposition: String,
        suggested_path: String,
    },
    FullScreenChanged {
        tab_id: u64,
        fullscreen: bool,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SuggestKind {
    Search,
    History,
}

#[derive(Debug, Clone)]
pub struct SuggestItem {
    pub kind: SuggestKind,
    pub label: String,
    pub detail: String,
    pub value: String,
}

thread_local! {
    static EVENT_QUEUE: RefCell<Vec<WebEvent>> = const { RefCell::new(Vec::new()) };
}

fn post_event(hwnd: HWND, event: WebEvent) {
    EVENT_QUEUE.with(|queue| queue.borrow_mut().push(event));
    unsafe {
        let _ = PostMessageW(Some(hwnd), WM_GLOAM_EVENT, WPARAM(0), LPARAM(0));
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum InternalPage {
    Start { focus: Option<&'static str> },
    Settings { focus: Option<&'static str> },
    Recipes,
    About,
    Downloads,
}

impl InternalPage {
    pub fn parse(text: &str) -> Option<Self> {
        let lower = text.trim().to_ascii_lowercase();
        let rest = lower
            .strip_prefix("gloam://")
            .or_else(|| lower.strip_prefix("gloam:"))?;
        let rest = rest
            .split(['#', '?'])
            .next()
            .unwrap_or("")
            .trim_matches('/');
        match rest {
            "" | "start" | "newtab" => Some(Self::Start { focus: None }),
            "bookmarks" => Some(Self::Start { focus: Some("bookmarks") }),
            "settings" | "preferences" | "options" => Some(Self::Settings { focus: None }),
            "customize" | "themes" | "theme" | "appearance" => {
                Some(Self::Settings { focus: Some("appearance") })
            }
            "startup" | "on-startup" => Some(Self::Settings { focus: Some("startup") }),
            "engine" | "search-engine" => Some(Self::Settings { focus: Some("search") }),
            "widgets" => Some(Self::Settings { focus: Some("widgets") }),
            "history" => Some(Self::Settings { focus: Some("history") }),
            "privacy" | "shields" => Some(Self::Settings { focus: Some("privacy") }),
            "sync" | "device-sync" | "android-sync" => {
                Some(Self::Settings { focus: Some("sync") })
            }
            "updates" | "update" => Some(Self::Settings { focus: Some("updates") }),
            "data" | "reset" => Some(Self::Settings { focus: Some("data") }),
            "shortcuts" | "keys" => Some(Self::Settings { focus: Some("shortcuts") }),
            "search" => Some(Self::Settings { focus: Some("search") }),
            "recipes" | "automation" => Some(Self::Recipes),
            "about" => Some(Self::About),
            "downloads" | "download" | "dl" => Some(Self::Downloads),
            _ => None,
        }
    }

    pub fn url(self) -> &'static str {
        match self {
            Self::Start { .. } => "gloam://start",
            Self::Settings { .. } => "gloam://settings",
            Self::Recipes => "gloam://recipes",
            Self::About => "gloam://about",
            Self::Downloads => "gloam://downloads",
        }
    }

    pub fn title(self) -> &'static str {
        match self {
            Self::Start { .. } => "New Tab",
            Self::Settings { .. } => "Settings",
            Self::Recipes => "Recipes log",
            Self::About => "About Gloam",
            Self::Downloads => "Downloads",
        }
    }

    /// The named section a page should scroll to, if any.
    pub fn focus(self) -> Option<&'static str> {
        match self {
            Self::Start { focus } | Self::Settings { focus } => focus,
            _ => None,
        }
    }
}

/// Heuristic mirroring `gloam_url::resolve_input`: true when the text will be
/// sent to the search engine (queries and bangs) rather than navigated to.
fn is_search_input(text: &str) -> bool {
    let t = text.trim();
    if t.is_empty() {
        return false;
    }
    let lower = t.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return false;
    }
    if t.starts_with('!') {
        return true;
    }
    if !t.contains(char::is_whitespace) && !t.contains('@') {
        let authority = t.split(['/', '?', '#']).next().unwrap_or("");
        let host = authority.split(':').next().unwrap_or("");
        if host.eq_ignore_ascii_case("localhost")
            || host.parse::<std::net::Ipv4Addr>().is_ok()
            || host.contains('.')
        {
            return false;
        }
    }
    true
}

pub struct Tab {
    pub id: u64,
    pub controller: Option<ICoreWebView2Controller>,
    pub webview: Option<ICoreWebView2>,
    pub pending_options: Option<ICoreWebView2ControllerOptions>,
    pub private: bool,
    pub title: String,
    pub url: String,
    pub internal: Option<InternalPage>,
    pub pending_url: Option<String>,
    pub pending_internal: Option<InternalPage>,
    pub loading: bool,
    pub can_back: bool,
    pub can_forward: bool,
    pub blocked: u64,
    pub zoom: f64,
    pub dark_script_id: Option<String>,
    /// Document-start Shields script registration (cosmetic filtering agent
    /// + YouTube ad blocking; present while Shields are enabled on this tab).
    pub shields_script_id: Option<String>,
    pub shields_script_pending: bool,
    /// URL for which the current cosmetic plan was computed.
    pub cosmetic_url: String,
    /// Generic-selector exceptions for the current page.
    pub cosmetic_exceptions: HashSet<String>,
    /// True when the page opted out of generic cosmetic filtering.
    pub cosmetic_generichide: bool,
    /// Last URL for which scriptlets were injected into the current document.
    pub cosmetic_script_url: Option<String>,
    /// True while the page currently holds an HTML fullscreen element.
    pub wants_fullscreen: bool,
}

pub struct App {
    pub hwnd: HWND,
    pub hinstance: HINSTANCE,
    pub scale: f32,
    pub settings: Settings,
    pub filter: gloam_filter::FilterEngine,
    pub recipes: RecipeRuntime,
    pub history: History,
    pub tabs: Vec<Tab>,
    pub active: usize,
    pub next_tab_id: u64,
    pub session_blocked: u64,
    pub env: Option<ICoreWebView2Environment>,
    pub env_options: Option<ICoreWebView2EnvironmentOptions>,
    pub env_failed: bool,
    pub edit: HWND,
    pub edit_font: HFONT,
    pub edit_brush: HBRUSH,
    /// Local-network Android sync listener (present while running).
    pub sync_server: Option<SyncServer>,
    /// Last bind/start error for the sync listener, shown in Settings.
    pub sync_error: Option<String>,
    /// GitHub release check, installer download and silent update state.
    pub update: UpdateRuntime,
    /// Local download manager (normal tabs only; private tabs bypass it).
    pub downloads: DownloadRuntime,
    /// Last time the Downloads page was refreshed with live progress.
    last_downloads_push: Instant,
    /// Native fullscreen (HTML5 video / streaming sites): all chrome hidden
    /// and the window borderless over the current monitor.
    pub fullscreen: bool,
    pub fullscreen_tab: Option<u64>,
    saved_style: Option<isize>,
    saved_placement: Option<WINDOWPLACEMENT>,
    /// Omnibox suggestion popup (top-level, no-activate, owned).
    pub suggest_hwnd: HWND,
    pub suggest_items: Vec<SuggestItem>,
    pub suggest_selected: usize,
    pub suggest_visible: bool,
    /// DPAPI-protected password vault (autofill + encrypted sync).
    pub vault: Vault,
    /// Windows Hello verification currently awaiting the user.
    autofill_pending: bool,
    /// Last autofill prompt per tab (rate limit).
    autofill_prompt_at: HashMap<u64, Instant>,
    /// Windows Hello availability key for Settings.
    pub hello_status: String,
    /// One-shot notice shown on the Settings vault section.
    pub vault_notice: String,
    /// True while the clipboard format listener is registered.
    clipboard_listening: bool,
}

impl App {
    pub fn new(hwnd: HWND, hinstance: HINSTANCE) -> Result<Self, String> {
        let dpi = unsafe { GetDpiForWindow(hwnd) };
        let scale = if dpi > 0 { (dpi as f32 / 96.0).clamp(0.75, 2.0) } else { 1.0 };
        let mut settings = Settings::load();
        settings.normalize();

        let filter = gloam_filter::FilterEngine::with_base_and_extra(&settings.custom_filters)
            .map_err(|e| format!("Gloam filter list failed to load: {e}"))?;
        let mut recipes = RecipeRuntime::load();
        recipes.record_startup();

        let edit_font = crate::ui::make_font((-15.0 * scale) as i32, 400, w!("Segoe UI"));
        let edit = unsafe {
            CreateWindowExW(
                Default::default(),
                w!("EDIT"),
                PCWSTR::null(),
                WINDOW_STYLE(WS_CHILD.0 | WS_VISIBLE.0 | ES_AUTOHSCROLL as u32),
                0,
                0,
                10,
                10,
                Some(hwnd),
                Some(HMENU(EDIT_ID as *mut std::ffi::c_void)),
                Some(hinstance),
                None,
            )
            .map_err(|e| format!("Could not create the Gloam omnibox: {e}"))?
        };
        unsafe {
            let _ = SendMessageW(
                edit,
                WM_SETFONT,
                Some(WPARAM(edit_font.0 as usize)),
                Some(LPARAM(1)),
            );
            let cue: Vec<u16> = "Search, type a site, or try !archdaily brutalism"
                .encode_utf16()
                .chain(std::iter::once(0))
                .collect();
            let _ = SendMessageW(
                edit,
                CUE_BANNER,
                Some(WPARAM(1)),
                Some(LPARAM(cue.as_ptr() as isize)),
            );
            let _ = SetWindowSubclass(
                edit,
                Some(edit_subclass_proc),
                1,
                0,
            );
        }

        let palette = settings.theme().palette(&settings.accent);
        let edit_brush = unsafe { CreateSolidBrush(palette.surface) };
        // A hidden top-level popup (same window class, different hwnd) so the
        // suggestion list can float above the WebView2 airspace.
        let suggest_hwnd = unsafe {
            CreateWindowExW(
                WINDOW_EX_STYLE(WS_EX_TOOLWINDOW.0 | WS_EX_NOACTIVATE.0),
                w!("GloamBrowser"),
                PCWSTR::null(),
                WS_POPUP,
                0,
                0,
                10,
                10,
                Some(hwnd),
                None,
                Some(hinstance),
                None,
            )
            .unwrap_or_default()
        };

        let mut app = Self {
            hwnd,
            hinstance,
            scale,
            settings,
            filter,
            recipes,
            history: History::load(),
            tabs: Vec::new(),
            active: 0,
            next_tab_id: 1,
            session_blocked: 0,
            env: None,
            env_options: None,
            env_failed: false,
            edit,
            edit_font,
            edit_brush,
            sync_server: None,
            sync_error: None,
            update: UpdateRuntime::new(),
            downloads: DownloadRuntime::new(),
            last_downloads_push: Instant::now()
                - std::time::Duration::from_secs(10),
            fullscreen: false,
            fullscreen_tab: None,
            saved_style: None,
            saved_placement: None,
            suggest_hwnd,
            suggest_items: Vec::new(),
            suggest_selected: 0,
            suggest_visible: false,
            vault: Vault::load(),
            autofill_pending: false,
            autofill_prompt_at: HashMap::new(),
            hello_status: "checking".to_string(),
            vault_notice: String::new(),
            clipboard_listening: false,
        };
        app.apply_theme();
        Ok(app)
    }

    pub fn start(&mut self) -> Option<String> {
        let _ = self.settings.save();
        self.start_sync_server();
        if self.settings.sync_clipboard {
            self.start_clipboard_watch();
        }
        self.refresh_hello_availability();
        // Automatic update check: one GitHub Releases API request at startup.
        // Results appear on the new-tab page and in Settings → Updates.
        self.start_update_check(false);
        self.start_environment()
    }

    pub fn shutdown(&mut self) {
        // Stop the listener first so no worker is left waiting on the UI
        // thread while WebView2 controllers and the window go away.
        self.stop_sync_server();
        if self.clipboard_listening {
            clipboard::stop_listening(self.hwnd);
            self.clipboard_listening = false;
        }
        self.update.cancel_download();
        // Persist in-flight downloads as paused so the next launch resumes.
        self.downloads.shutdown();
        let _ = self.settings.save();
        if self.settings.restore_tabs {
            self.persist_session();
        } else {
            Session::clear();
        }
        for tab in &self.tabs {
            if let Some(controller) = &tab.controller {
                let _ = unsafe { controller.Close() };
            }
        }
        self.tabs.clear();
        self.env = None;
        self.env_options = None;
    }

    /// Save the normal tabs so "Continue where you left off" can reopen them.
    /// Private tabs are never written to disk.
    fn persist_session(&self) {
        if !self.settings.restore_tabs {
            return;
        }
        let mut urls: Vec<String> = Vec::new();
        let mut active = 0usize;
        for (index, tab) in self.tabs.iter().enumerate() {
            if tab.private || !session::is_restorable(&tab.url) {
                continue;
            }
            if index <= self.active {
                active = urls.len();
            }
            urls.push(tab.url.clone());
            if urls.len() >= session::MAX_SESSION_TABS {
                break;
            }
        }
        let _ = Session { urls, active }.save();
    }

    /// Reopen the saved normal-tab session. Returns `false` when there is
    /// nothing to restore.
    fn restore_session(&mut self) -> bool {
        if !self.settings.restore_tabs {
            return false;
        }
        let Some(saved) = Session::load() else {
            return false;
        };
        for url in saved.urls {
            self.new_tab(false, Some(url));
        }
        if self.tabs.is_empty() {
            return false;
        }
        let active = saved.active.min(self.tabs.len() - 1);
        self.activate_tab(active);
        true
    }

    // -------------------------------------------------------------------------
    // WebView2 environment / controllers
    // -------------------------------------------------------------------------

    fn start_environment(&mut self) -> Option<String> {
        let path = Settings::webview_user_data_folder();
        let _ = std::fs::create_dir_all(&path);
        let user_data = path.to_string_lossy().into_owned();

        let opts = CoreWebView2EnvironmentOptions::default();
        unsafe {
            // Keep WebView2 lean and local-first for the early desktop release.
            opts.set_additional_browser_arguments(
                "--disable-features=msSmartScreenProtection --no-first-run --no-default-browser-check".into(),
            );
        }
        let options: ICoreWebView2EnvironmentOptions = opts.into();
        self.env_options = Some(options.clone());

        let hwnd = self.hwnd;
        let handler =
            CreateCoreWebView2EnvironmentCompletedHandler::create(Box::new(move |result, env| {
                post_event(hwnd, WebEvent::Environment { result, env });
                Ok(())
            }));

        let user_data_hstring = windows::core::HSTRING::from(user_data.as_str());
        let result = unsafe {
            CreateCoreWebView2EnvironmentWithOptions(
                PCWSTR::null(),
                PCWSTR::from_raw(user_data_hstring.as_ptr()),
                self.env_options.as_ref().unwrap(),
                &handler,
            )
        };
        match result {
            Ok(()) => None,
            Err(err) => {
                self.env_options = None;
                self.env_failed = true;
                Some(format!(
                    "Gloam could not start the Chromium WebView2 runtime.\n\n{err}\n\nInstall or repair Microsoft Edge WebView2 Runtime, then open Gloam again."
                ))
            }
        }
    }

    fn on_environment_created(
        &mut self,
        result: windows::core::Result<()>,
        env: Option<ICoreWebView2Environment>,
    ) -> Option<String> {
        match (result, env) {
            (Ok(()), Some(env)) => {
                self.env = Some(env);
                if !self.restore_session() {
                    self.new_tab(false, None);
                }
                None
            }
            (Err(err), _) => {
                self.env_failed = true;
                Some(format!(
                    "Gloam could not start the Chromium WebView2 runtime.\n\n{err}\n\nInstall or repair Microsoft Edge WebView2 Runtime, then open Gloam again."
                ))
            }
            (Ok(()), None) => {
                self.env_failed = true;
                Some("Gloam could not start the Chromium WebView2 runtime (no environment returned).".into())
            }
        }
    }

    fn create_controller(&mut self, tab_id: u64) -> Result<(), String> {
        let Some(env) = self.env.clone() else {
            return Err("WebView2 environment is not ready".into());
        };
        let private = self
            .tab(tab_id)
            .map(|tab| tab.private)
            .unwrap_or(false);

        let hwnd = self.hwnd;
        let handler = CreateCoreWebView2ControllerCompletedHandler::create(Box::new(
            move |result, controller| {
                post_event(hwnd, WebEvent::ControllerReady { tab_id, result, controller });
                Ok(())
            },
        ));

        if let Ok(env10) = env.cast::<ICoreWebView2Environment10>() {
            let options = unsafe { env10.CreateCoreWebView2ControllerOptions() }
                .map_err(|e| format!("Could not create controller options: {e}"))?;
            if private {
                unsafe {
                    options.SetProfileName(w!("GloamPrivate"))
                        .map_err(|e| format!("Could not set the private profile: {e}"))?;
                    options.SetIsInPrivateModeEnabled(true)
                        .map_err(|e| format!("Could not enable private mode: {e}"))?;
                }
            }
            unsafe {
                env10.CreateCoreWebView2ControllerWithOptions(hwnd, &options, &handler)
                    .map_err(|e| format!("Could not create the tab: {e}"))?;
            }
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.pending_options = Some(options);
            }
            Ok(())
        } else if private {
            Err("This WebView2 runtime cannot create private profiles. Update Microsoft Edge WebView2 Runtime.".into())
        } else {
            unsafe {
                env.CreateCoreWebView2Controller(hwnd, &handler)
                    .map_err(|e| format!("Could not create the tab: {e}"))
            }
        }
    }

    fn on_controller_ready(
        &mut self,
        tab_id: u64,
        result: windows::core::Result<()>,
        controller: Option<ICoreWebView2Controller>,
    ) -> Option<String> {
        let Some(index) = self.tab_index(tab_id) else {
            if let Some(controller) = controller {
                let _ = unsafe { controller.Close() };
            }
            return None;
        };
        let controller = match (result, controller) {
            (Ok(()), Some(controller)) => controller,
            (Err(err), _) => {
                self.tabs.remove(index);
                if self.tabs.is_empty() {
                    self.new_tab(false, None);
                } else {
                    self.active = self.active.min(self.tabs.len() - 1);
                    self.activate_tab(self.active);
                }
                return Some(format!("Gloam could not open this tab.\n\n{err}"));
            }
            (Ok(()), None) => {
                self.tabs.remove(index);
                if self.tabs.is_empty() {
                    self.new_tab(false, None);
                }
                return Some("Gloam could not open this tab (no controller returned).".into());
            }
        };

        let webview = match unsafe { controller.CoreWebView2() } {
            Ok(webview) => webview,
            Err(err) => {
                let _ = unsafe { controller.Close() };
                self.tabs.remove(index);
                if self.tabs.is_empty() {
                    self.new_tab(false, None);
                }
                return Some(format!("Gloam could not initialise this tab.\n\n{err}"));
            }
        };

        if let Err(err) = unsafe { self.setup_controller(&controller, &webview, tab_id) } {
            let _ = unsafe { controller.Close() };
            self.tabs.remove(index);
            if self.tabs.is_empty() {
                self.new_tab(false, None);
            }
            return Some(format!("Gloam could not configure this tab.\n\n{err}"));
        }

        let is_active = index == self.active;
        let bounds = self.content_rect();
        unsafe {
            let _ = controller.SetBounds(bounds);
            let _ = controller.SetIsVisible(is_active);
            if is_active {
                let _ = controller.MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
            }
        }

        let shields_on = self.settings.shields_enabled;
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.controller = Some(controller.clone());
            tab.webview = Some(webview);
            tab.pending_options = None;
            if shields_on && tab.shields_script_id.is_none() {
                tab.shields_script_pending = true;
            }
        }
        // Apply the active theme (private tint, preferred colour scheme, tab
        // background) to the freshly created webview before it navigates.
        self.apply_theme();
        let zoom_factor = (self.settings.default_zoom as f64 / 100.0).clamp(0.25, 3.0);
        unsafe {
            let _ = controller.SetZoomFactor(zoom_factor);
        }
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.zoom = zoom_factor;
        }

        let pending_url = self.tab_mut(tab_id).and_then(|tab| tab.pending_url.take());
        let pending_internal = self.tab_mut(tab_id).and_then(|tab| tab.pending_internal.take());
        if let Some(url) = pending_url {
            self.navigate_tab_url(tab_id, &url, true);
        } else if let Some(page) = pending_internal {
            self.show_internal(tab_id, page);
        } else {
            self.show_internal(tab_id, InternalPage::Start { focus: None });
        }
        self.refresh_ui();
        None
    }

    unsafe fn setup_controller(
        &self,
        controller: &ICoreWebView2Controller,
        webview: &ICoreWebView2,
        tab_id: u64,
    ) -> Result<(), String> {
        let base = self.settings.active_theme().effective(&self.settings.accent);
        let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
        let tab_theme = if private { base.private_variant() } else { base };
        let palette = tab_theme.palette("");
        let color = COREWEBVIEW2_COLOR {
            A: 255,
            R: (palette.bg.0 & 0xFF) as u8,
            G: ((palette.bg.0 >> 8) & 0xFF) as u8,
            B: ((palette.bg.0 >> 16) & 0xFF) as u8,
        };
        if let Ok(controller2) = controller.cast::<ICoreWebView2Controller2>() {
            let _ = controller2.SetDefaultBackgroundColor(color);
        }
        let scheme = if self.settings.prefers_dark_scheme() {
            COREWEBVIEW2_PREFERRED_COLOR_SCHEME_DARK
        } else {
            COREWEBVIEW2_PREFERRED_COLOR_SCHEME_LIGHT
        };
        set_preferred_scheme(webview, scheme);

        // Full dark mode: install the page darkening script on every new
        // document before the first navigation starts.
        if self.settings.force_dark {
            let hwnd = self.hwnd;
            let handler = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(Box::new(
                move |result, script_id| {
                    post_event(hwnd, WebEvent::DarkScriptInstalled { tab_id, result, script_id });
                    Ok(())
                },
            ));
            let script = windows::core::HSTRING::from(crate::dark::DARK_SCRIPT);
            let _ = webview.AddScriptToExecuteOnDocumentCreated(
                PCWSTR::from_raw(script.as_ptr()),
                &handler,
            );
        }

        // Shields: install the cosmetic-filtering agent + YouTube ad-blocking
        // script before the first navigation. Each part exits immediately on
        // hosts it does not handle.
        if self.settings.shields_enabled {
            let hwnd = self.hwnd;
            let handler = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(Box::new(
                move |result, script_id| {
                    post_event(hwnd, WebEvent::ShieldsScriptInstalled { tab_id, result, script_id });
                    Ok(())
                },
            ));
            let script = windows::core::HSTRING::from(crate::shields::script());
            let _ = webview.AddScriptToExecuteOnDocumentCreated(
                PCWSTR::from_raw(script.as_ptr()),
                &handler,
            );
        }

        // Password autofill chip (normal tabs only; never private tabs). The
        // script never sees saved passwords: the host verifies with Windows
        // Hello and fills only the credential matching the tab's own host.
        if !private {
            let handler = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(Box::new(
                |_result, _script_id| Ok(()),
            ));
            let script = windows::core::HSTRING::from(autofill::PAGE_SCRIPT);
            let _ = webview.AddScriptToExecuteOnDocumentCreated(
                PCWSTR::from_raw(script.as_ptr()),
                &handler,
            );
        }

        let settings = webview.Settings().map_err(|e| e.to_string())?;
        let _ = settings.SetIsScriptEnabled(true);
        let _ = settings.SetIsWebMessageEnabled(true);
        let _ = settings.SetAreDefaultContextMenusEnabled(true);
        let _ = settings.SetAreDevToolsEnabled(false);
        let _ = settings.SetIsStatusBarEnabled(false);
        let _ = settings.SetAreHostObjectsAllowed(false);
        let _ = settings.SetIsZoomControlEnabled(true);
        if let Ok(settings3) = settings.cast::<ICoreWebView2Settings3>() {
            let _ = settings3.SetAreBrowserAcceleratorKeysEnabled(false);
        }

        let _ = webview
            .AddWebResourceRequestedFilter(w!("*"), COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL);

        let hwnd = self.hwnd;
        let mut token: i64 = 0;
        webview
            .add_NavigationStarting(
                &NavigationStartingEventHandler::create(Box::new(move |_sender, args| {
                    if let Some(args) = args {
                        let mut uri_ptr = windows::core::PWSTR::null();
                        if unsafe { args.Uri(&mut uri_ptr) }.is_ok() {
                            let uri = take_pwstr(uri_ptr);
                            let is_http = uri.starts_with("http://") || uri.starts_with("https://");
                            let clean_urls = with_app(|app| app.settings.clean_urls).unwrap_or(false);
                            let cleaned = if is_http && clean_urls { gloam_url::clean_url(&uri) } else { uri.clone() };
                            let cancel = is_http && cleaned != uri;
                            if cancel {
                                let _ = unsafe { args.SetCancel(true) };
                            }
                            post_event(hwnd, WebEvent::NavigationStarting { tab_id, uri, cleaned, cancel });
                        }
                    }
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_SourceChanged(
                &SourceChangedEventHandler::create(Box::new(move |_sender, _args| {
                    post_event(hwnd, WebEvent::SourceChanged { tab_id });
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_DocumentTitleChanged(
                &DocumentTitleChangedEventHandler::create(Box::new(move |_sender, _args| {
                    post_event(hwnd, WebEvent::DocumentTitleChanged { tab_id });
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_HistoryChanged(
                &HistoryChangedEventHandler::create(Box::new(move |_sender, _args| {
                    post_event(hwnd, WebEvent::HistoryChanged { tab_id });
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_NavigationCompleted(
                &NavigationCompletedEventHandler::create(Box::new(move |_sender, args| {
                    let mut success = windows::core::BOOL(0);
                    if let Some(args) = args {
                        let _ = unsafe { args.IsSuccess(&mut success) };
                    }
                    post_event(hwnd, WebEvent::NavigationCompleted { tab_id, success: success.as_bool() });
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_NewWindowRequested(
                &NewWindowRequestedEventHandler::create(Box::new(move |_sender, args| {
                    if let Some(args) = args {
                        let _ = unsafe { args.SetHandled(true) };
                        let mut uri_ptr = windows::core::PWSTR::null();
                        if unsafe { args.Uri(&mut uri_ptr) }.is_ok() {
                            let uri = take_pwstr(uri_ptr);
                            if !uri.is_empty() {
                                let mut initiated = windows::core::BOOL(1);
                                let _ = unsafe { args.IsUserInitiated(&mut initiated) };
                                let user_initiated = initiated.as_bool();
                                let block_popups = with_app(|app| app.settings.block_popups).unwrap_or(true);
                                if user_initiated || !block_popups {
                                    post_event(hwnd, WebEvent::NewWindowRequested { tab_id, uri, user_initiated });
                                }
                            }
                        }
                    }
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_WebResourceRequested(
                &WebResourceRequestedEventHandler::create(Box::new(move |_sender, args| {
                    if let Some(args) = args {
                        on_web_resource_requested(tab_id, &args);
                    }
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        webview
            .add_WebMessageReceived(
                &WebMessageReceivedEventHandler::create(Box::new(move |_sender, args| {
                    if let Some(args) = args {
                        let mut message_ptr = windows::core::PWSTR::null();
                        if unsafe { args.TryGetWebMessageAsString(&mut message_ptr) }.is_ok() {
                            let message = take_pwstr(message_ptr);
                            if !message.is_empty() {
                                post_event(hwnd, WebEvent::WebMessage { tab_id, message });
                            }
                        }
                    }
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;
        controller
            .add_AcceleratorKeyPressed(
                &AcceleratorKeyPressedEventHandler::create(Box::new(move |_sender, args| {
                    if let Some(args) = args {
                        let handled = on_accelerator_key_pressed(&args);
                        if handled {
                            let _ = args.SetHandled(true);
                        }
                    }
                    Ok(())
                })),
                &mut token,
            )
            .map_err(|e| e.to_string())?;

        // Downloads: intercept WebView2's built-in single-stream download on
        // normal tabs so Gloam can fetch the file itself (parallel ranges,
        // pause/resume, live progress, source tracking). Private tabs keep
        // WebView2's untouched flow and are never recorded. Non-HTTP(S)
        // targets (blob:, data:, file:) are also left to WebView2.
        if let Ok(webview4) = webview.cast::<ICoreWebView2_4>() {
            let handler = DownloadStartingEventHandler::create(Box::new(
                move |_sender, args| {
                    let Some(args) = args else {
                        return Ok(());
                    };
                    let private = with_app(|app| {
                        app.tab(tab_id).map(|tab| tab.private).unwrap_or(true)
                    })
                    .unwrap_or(true);
                    if private {
                        return Ok(());
                    }
                    let operation = args.DownloadOperation().ok();
                    let mut uri_ptr = windows::core::PWSTR::null();
                    let mut url = String::new();
                    if let Some(op) = &operation {
                        if unsafe { op.Uri(&mut uri_ptr) }.is_ok() {
                            url = take_pwstr(uri_ptr);
                        }
                    }
                    let lower = url.to_ascii_lowercase();
                    if !lower.starts_with("http://") && !lower.starts_with("https://") {
                        return Ok(());
                    }
                    // Take over the download; the real work happens in
                    // WM_GLOAM_EVENT so no Win32 calls happen inside this
                    // WebView2 callback thread.
                    let _ = unsafe { args.SetCancel(true) };
                    let _ = unsafe { args.SetHandled(true) };
                    let mut content_disposition = String::new();
                    let mut suggested_path = String::new();
                    if let Some(op) = &operation {
                        let mut cd_ptr = windows::core::PWSTR::null();
                        if unsafe { op.ContentDisposition(&mut cd_ptr) }.is_ok() {
                            content_disposition = take_pwstr(cd_ptr);
                        }
                        let mut path_ptr = windows::core::PWSTR::null();
                        if unsafe { op.ResultFilePath(&mut path_ptr) }.is_ok() {
                            suggested_path = take_pwstr(path_ptr);
                        }
                    }
                    post_event(
                        hwnd,
                        WebEvent::DownloadStarting {
                            tab_id,
                            url,
                            content_disposition,
                            suggested_path,
                        },
                    );
                    Ok(())
                },
            ));
            if let Err(err) = webview4.add_DownloadStarting(&handler, &mut token) {
                eprintln!("Gloam could not hook WebView2 downloads: {err}");
            }
            // Fullscreen video (YouTube, Netflix, ...): WebView2 tells us when
            // the page enters or leaves HTML fullscreen so the native chrome
            // and window frame can disappear completely.
            let fs_handler = ContainsFullScreenElementChangedEventHandler::create(Box::new(
                move |sender, _args| {
                    let mut is_fullscreen = false;
                    if let Some(sender) = sender {
                        if let Ok(webview4) = sender.cast::<ICoreWebView2_4>() {
                            let mut value = windows::core::BOOL(0);
                            if unsafe { webview4.ContainsFullScreenElement(&mut value) }.is_ok() {
                                is_fullscreen = value.as_bool();
                            }
                        }
                    }
                    post_event(hwnd, WebEvent::FullScreenChanged { tab_id, fullscreen: is_fullscreen });
                    Ok(())
                },
            ));
            if let Err(err) = webview4.add_ContainsFullScreenElementChanged(&fs_handler, &mut token) {
                eprintln!("Gloam could not hook WebView2 fullscreen: {err}");
            }
        }
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Tabs and navigation
    // -------------------------------------------------------------------------

    pub fn tab(&self, tab_id: u64) -> Option<&Tab> {
        self.tabs.iter().find(|tab| tab.id == tab_id)
    }

    pub fn tab_mut(&mut self, tab_id: u64) -> Option<&mut Tab> {
        self.tabs.iter_mut().find(|tab| tab.id == tab_id)
    }

    pub fn tab_index(&self, tab_id: u64) -> Option<usize> {
        self.tabs.iter().position(|tab| tab.id == tab_id)
    }

    pub fn active_tab(&self) -> Option<&Tab> {
        self.tabs.get(self.active)
    }

    pub fn active_tab_mut(&mut self) -> Option<&mut Tab> {
        self.tabs.get_mut(self.active)
    }

    pub fn tab_webview(&self, tab_id: u64) -> Option<ICoreWebView2> {
        self.tab(tab_id).and_then(|tab| tab.webview.clone())
    }

    pub fn new_tab(&mut self, private: bool, target: Option<String>) {
        if self.env.is_none() {
            return;
        }
        let id = self.next_tab_id;
        self.next_tab_id += 1;

        // Initial state is the start page. A target is either an http(s) URL
        // (normal or restored tab) or a known `gloam://` internal page.
        let mut internal = Some(InternalPage::Start { focus: None });
        let mut url = "gloam://start".to_string();
        let mut title = if private { "New Private Tab".to_string() } else { "New Tab".to_string() };
        let mut pending_url = None;
        let mut pending_internal = None;
        if let Some(target) = target {
            let trimmed = target.trim();
            if let Some(page) = InternalPage::parse(trimmed) {
                internal = None;
                pending_internal = Some(page);
                url = page.url().to_string();
                title = page.title().to_string();
            } else if !trimmed.is_empty() {
                let cleaned = if self.settings.clean_urls {
                    gloam_url::clean_url(trimmed)
                } else {
                    trimmed.to_string()
                };
                internal = None;
                url = cleaned.clone();
                title = theme::host_of(&cleaned);
                pending_url = Some(cleaned);
            }
        }

        let tab = Tab {
            id,
            controller: None,
            webview: None,
            pending_options: None,
            private,
            title,
            url,
            internal,
            pending_url,
            pending_internal,
            loading: true,
            can_back: false,
            can_forward: false,
            blocked: 0,
            zoom: (self.settings.default_zoom as f64 / 100.0).clamp(0.25, 3.0),
            dark_script_id: None,
            shields_script_id: None,
            shields_script_pending: false,
            cosmetic_url: String::new(),
            cosmetic_exceptions: HashSet::new(),
            cosmetic_generichide: false,
            cosmetic_script_url: None,
            wants_fullscreen: false,
        };
        self.tabs.push(tab);
        self.active = self.tabs.len() - 1;
        // Switch to the new tab immediately: hide every existing WebView and
        // retint the chrome before the new controller finishes creating, so the
        // window never sits on the old tab while WebView2 spins up.
        let active = self.active;
        for (i, tab) in self.tabs.iter().enumerate() {
            if let Some(controller) = &tab.controller {
                unsafe {
                    let _ = controller.SetIsVisible(i == active);
                }
            }
        }
        self.apply_theme();
        self.sync_omnibox();
        self.refresh_ui();
        if let Err(err) = self.create_controller(id) {
            if let Some(index) = self.tab_index(id) {
                self.tabs.remove(index);
            }
            if self.tabs.is_empty() {
                self.new_tab(false, None);
            } else {
                self.active = self.active.min(self.tabs.len() - 1);
                let active = self.active;
                for (i, tab) in self.tabs.iter().enumerate() {
                    if let Some(controller) = &tab.controller {
                        unsafe {
                            let _ = controller.SetIsVisible(i == active);
                        }
                    }
                }
            }
            show_fatal(self.hwnd, &format!("Gloam could not open a new tab.\n\n{err}"));
        }
        self.refresh_ui();
    }

    pub fn new_private_tab(&mut self) {
        self.new_tab(true, None);
    }

    /// Open an internal page (Settings, History, Bookmarks, About, …) in a
    /// **new** tab, leaving the tab the user is currently on untouched. The new
    /// tab becomes active. `show_internal` defers navigation until the new
    /// tab's WebView2 controller is ready (it stores the page as pending).
    pub fn open_internal_new_tab(&mut self, page: InternalPage) {
        let private = self.active_tab().map(|tab| tab.private).unwrap_or(false);
        self.new_tab(private, None);
        if let Some(tab_id) = self.active_tab().map(|tab| tab.id) {
            self.show_internal(tab_id, page);
        }
    }

    /// Downloads always open in a normal tab: downloads only exist for normal
    /// tabs, so a private-tab Downloads page would just be empty.
    pub fn open_downloads(&mut self) {
        self.new_tab(false, None);
        if let Some(tab_id) = self.active_tab().map(|tab| tab.id) {
            self.show_internal(tab_id, InternalPage::Downloads);
        }
    }

    pub fn activate_tab(&mut self, index: usize) {
        if index >= self.tabs.len() {
            return;
        }
        self.hide_suggestions();
        let target_id = self.tabs[index].id;
        let target_wants_fullscreen = self.tabs[index].wants_fullscreen;
        if self.fullscreen && self.fullscreen_tab != Some(target_id) {
            self.exit_fullscreen();
        }
        self.active = index;
        for (i, tab) in self.tabs.iter().enumerate() {
            if let Some(controller) = &tab.controller {
                unsafe {
                    let _ = controller.SetIsVisible(i == index);
                    if i == index {
                        let _ = controller.MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
                    }
                }
            }
        }
        // Re-tint the native chrome: a private tab gets the private palette.
        self.apply_theme();
        self.sync_omnibox();
        // Internal pages can go stale while the user browses in another tab
        // (history, blocked counters, session stats); refresh them on focus.
        if self.tabs.get(index).map(|tab| tab.internal.is_some()).unwrap_or(false) {
            self.broadcast_config();
        }
        if target_wants_fullscreen && !self.fullscreen {
            self.enter_fullscreen(target_id);
        }
        self.refresh_ui();
    }

    pub fn close_active_tab(&mut self) {
        self.close_tab_at(self.active);
    }

    pub fn close_tab_at(&mut self, index: usize) {
        let Some(tab) = self.tabs.get(index) else {
            return;
        };
        let was_private = tab.private;
        let closing_id = tab.id;
        if let Some(controller) = &tab.controller {
            let _ = unsafe { controller.Close() };
        }
        self.tabs.remove(index);
        if self.fullscreen && self.fullscreen_tab == Some(closing_id) {
            self.exit_fullscreen();
        }

        if was_private && !self.tabs.iter().any(|tab| tab.private) {
            self.record_private_session_exit();
        }

        if self.tabs.is_empty() {
            self.new_tab(false, None);
        } else {
            let next = index.min(self.tabs.len() - 1);
            self.activate_tab(next);
        }
    }

    pub fn navigate_active(&mut self, input: &str) {
        let Some(tab_id) = self.active_tab().map(|tab| tab.id) else {
            return;
        };
        self.navigate_tab(tab_id, input);
    }

    pub fn navigate_tab(&mut self, tab_id: u64, input: &str) {
        let text = input.trim();
        if text.is_empty() {
            return;
        }
        self.hide_suggestions();
        if let Some(page) = InternalPage::parse(text) {
            self.show_internal(tab_id, page);
            return;
        }
        let custom_bangs: Vec<(String, String, String)> = self
            .settings
            .custom_bangs
            .iter()
            .map(|b| (b.keyword.clone(), b.search.clone(), b.home.clone()))
            .collect();
        let url = gloam_url::resolve_input_with_bangs(
            text,
            &self.settings.engine,
            self.settings.clean_urls,
            &custom_bangs,
        );
        if url.is_empty() {
            return;
        }
        if self.settings.search_new_tab && is_search_input(text) {
            // "Open searches in a new tab": keep this tab where it is and
            // run the query in a fresh tab of the same privacy mode.
            let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
            self.new_tab(private, Some(url));
            return;
        }
        self.navigate_tab_url(tab_id, &url, true);
    }

    pub fn navigate_tab_url(&mut self, tab_id: u64, url: &str, focus: bool) {
        let cleaned = if self.settings.clean_urls {
            gloam_url::clean_url(url)
        } else {
            url.trim().to_string()
        };
        if cleaned.is_empty() {
            return;
        }
        let Some(tab) = self.tab(tab_id) else {
            return;
        };
        let has_webview = tab.webview.is_some();
        if !has_webview {
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.pending_url = Some(cleaned);
                tab.internal = None;
            }
            self.refresh_ui();
            return;
        }
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.internal = None;
            tab.url = cleaned.clone();
            tab.loading = true;
            if tab.title.trim().is_empty() {
                tab.title = theme::host_of(&cleaned);
            }
        }
        let hstring = windows::core::HSTRING::from(cleaned.as_str());
        let _ = unsafe { webview.Navigate(PCWSTR::from_raw(hstring.as_ptr())) };
        self.sync_omnibox();
        self.refresh_ui();
        if focus {
            self.focus_active_webview();
        }
    }

    pub fn show_internal(&mut self, tab_id: u64, page: InternalPage) {
        let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
        let focus = page.focus().unwrap_or("");
        let html = self.render_page(page, private, focus);
        let Some(webview) = self.tab_webview(tab_id) else {
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.pending_internal = Some(page);
                tab.pending_url = None;
            }
            return;
        };
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.internal = Some(page);
            tab.url = page.url().into();
            tab.title = page.title().into();
            tab.loading = true;
            tab.pending_url = None;
            tab.pending_internal = None;
        }
        let hstring = windows::core::HSTRING::from(html.as_str());
        let _ = unsafe { webview.NavigateToString(PCWSTR::from_raw(hstring.as_ptr())) };
        self.sync_omnibox();
        self.refresh_ui();
        self.focus_active_webview();
    }

    pub fn reload_active(&mut self) {
        let Some(tab_id) = self.active_tab().map(|tab| tab.id) else {
            return;
        };
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let loading = self.active_tab().map(|tab| tab.loading).unwrap_or(false);
        unsafe {
            if loading {
                let _ = webview.Stop();
            } else {
                let _ = webview.Reload();
            }
        }
        if let Some(tab) = self.active_tab_mut() {
            tab.loading = !loading;
        }
        self.refresh_ui();
        self.focus_active_webview();
    }

    pub fn go_back(&mut self) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        if !tab.can_back {
            return;
        }
        if let Some(webview) = self.tab_webview(tab.id) {
            let _ = unsafe { webview.GoBack() };
            self.refresh_ui();
            self.focus_active_webview();
        }
    }

    pub fn go_forward(&mut self) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        if !tab.can_forward {
            return;
        }
        if let Some(webview) = self.tab_webview(tab.id) {
            let _ = unsafe { webview.GoForward() };
            self.refresh_ui();
            self.focus_active_webview();
        }
    }

    pub fn zoom_active(&mut self, delta: f64) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        let Some(controller) = tab.controller.clone() else {
            return;
        };
        let mut current = tab.zoom;
        unsafe {
            let _ = controller.ZoomFactor(&mut current);
        }
        let next = if delta == 0.0 {
            (self.settings.default_zoom as f64 / 100.0).clamp(0.25, 3.0)
        } else {
            (current + delta).clamp(0.25, 3.0)
        };
        unsafe {
            let _ = controller.SetZoomFactor(next);
        }
        if let Some(tab) = self.active_tab_mut() {
            tab.zoom = next;
        }
        self.refresh_ui();
    }

    pub fn focus_active_webview(&self) {
        if let Some(controller) = self.active_tab().and_then(|tab| tab.controller.clone()) {
            unsafe {
                let _ = controller.MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
            }
        }
    }

    pub fn focus_omnibox(&self) {
        unsafe {
            let _ = SetFocus(Some(self.edit));
            let _ = SendMessageW(
                self.edit,
                EM_SETSEL,
                Some(WPARAM(0)),
                Some(LPARAM(-1)),
            );
        }
    }

    // -------------------------------------------------------------------------
    // Toolbar actions / settings
    // -------------------------------------------------------------------------

    pub fn toggle_shields(&mut self) {
        self.settings.shields_enabled = !self.settings.shields_enabled;
        let _ = self.settings.save();
        self.apply_shields_script(self.settings.shields_enabled);
        self.broadcast_config();
        self.refresh_ui();
    }

    pub fn bookmark_current(&mut self) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        let url = tab.url.clone();
        if !url.starts_with("http://") && !url.starts_with("https://") {
            return;
        }
        let title = sanitize_bookmark_title(&tab.title, &url);
        if let Some(index) = self.settings.bookmarks.iter().position(|b| b.url == url) {
            self.settings.bookmarks.remove(index);
        } else {
            self.settings.bookmarks.push(Bookmark { title, url });
        }
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Theme currently used for the native chrome: the active theme, tinted
    /// toward the private hue while a private tab is in front.
    pub fn chrome_theme(&self) -> theme::Theme {
        let base = self.settings.active_theme().effective(&self.settings.accent);
        if self.active_tab().map(|tab| tab.private).unwrap_or(false) {
            base.private_variant()
        } else {
            base
        }
    }

    pub fn chrome_palette(&self) -> theme::Palette {
        self.chrome_theme().palette("")
    }

    fn apply_theme(&mut self) {
        let base = self.settings.active_theme().effective(&self.settings.accent);
        let chrome_theme = self.chrome_theme();
        let palette = chrome_theme.palette("");
        unsafe {
            if !self.edit_brush.0.is_null() {
                let _ = DeleteObject(self.edit_brush.into());
            }
            self.edit_brush = CreateSolidBrush(palette.surface);

            let dark: i32 = if base.is_dark { 1 } else { 0 };
            let _ = DwmSetWindowAttribute(
                self.hwnd,
                DWMWA_USE_IMMERSIVE_DARK_MODE,
                (&dark as *const i32).cast(),
                std::mem::size_of::<i32>() as u32,
            );
            let caption = chrome_theme.caption_dword();
            let _ = DwmSetWindowAttribute(
                self.hwnd,
                DWMWA_CAPTION_COLOR,
                (&caption as *const u32).cast(),
                std::mem::size_of::<u32>() as u32,
            );
            let text_color = ((palette.text.0 & 0xFF) << 16) | (palette.text.0 & 0xFF00) | ((palette.text.0 >> 16) & 0xFF);
            let _ = DwmSetWindowAttribute(
                self.hwnd,
                DWMWA_TEXT_COLOR,
                (&text_color as *const u32).cast(),
                std::mem::size_of::<u32>() as u32,
            );
            let _ = InvalidateRect(Some(self.hwnd), None, false);
            if !self.edit.0.is_null() {
                let _ = InvalidateRect(Some(self.edit), None, false);
            }
        }

        let scheme = if self.settings.prefers_dark_scheme() {
            COREWEBVIEW2_PREFERRED_COLOR_SCHEME_DARK
        } else {
            COREWEBVIEW2_PREFERRED_COLOR_SCHEME_LIGHT
        };
        for tab in &self.tabs {
            let tab_theme = if tab.private { base.private_variant() } else { base };
            let tab_palette = tab_theme.palette("");
            let color = COREWEBVIEW2_COLOR {
                A: 255,
                R: (tab_palette.bg.0 & 0xFF) as u8,
                G: ((tab_palette.bg.0 >> 8) & 0xFF) as u8,
                B: ((tab_palette.bg.0 >> 16) & 0xFF) as u8,
            };
            if let Some(controller) = &tab.controller {
                if let Ok(controller2) = controller.cast::<ICoreWebView2Controller2>() {
                    let _ = unsafe { controller2.SetDefaultBackgroundColor(color) };
                }
            }
            if let Some(webview) = &tab.webview {
                set_preferred_scheme(webview, scheme);
            }
        }
    }

    /// Enable or disable the full-dark page script on every open tab and
    /// update the live documents.
    fn apply_full_dark(&mut self, enable: bool) {
        let tabs: Vec<(u64, Option<ICoreWebView2>)> = self
            .tabs
            .iter()
            .map(|tab| (tab.id, tab.webview.clone()))
            .collect();
        let hwnd = self.hwnd;
        for (tab_id, webview) in tabs {
            if enable {
                let Some(webview) = webview else { continue };
                let already = self
                    .tab(tab_id)
                    .map(|tab| tab.dark_script_id.is_some())
                    .unwrap_or(false);
                if !already {
                    let handler = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(
                        Box::new(move |result, script_id| {
                            post_event(
                                hwnd,
                                WebEvent::DarkScriptInstalled { tab_id, result, script_id },
                            );
                            Ok(())
                        }),
                    );
                    let script = windows::core::HSTRING::from(crate::dark::DARK_SCRIPT);
                    let _ = unsafe {
                        webview.AddScriptToExecuteOnDocumentCreated(
                            PCWSTR::from_raw(script.as_ptr()),
                            &handler,
                        )
                    };
                }
                run_script(&webview, crate::dark::DARK_ENABLE_JS);
            } else {
                let script_id = self.tab_mut(tab_id).and_then(|tab| tab.dark_script_id.take());
                if let Some(webview) = webview {
                    if let Some(script_id) = script_id {
                        let id = windows::core::HSTRING::from(script_id.as_str());
                        let _ = unsafe {
                            webview.RemoveScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(id.as_ptr()))
                        };
                    }
                    run_script(&webview, crate::dark::DARK_DISABLE_JS);
                }
            }
        }
    }

    /// Register or remove the Shields document-start script (cosmetic agent +
    /// YouTube ad blocking) on every open tab when Shields are toggled. It
    /// takes effect on the next document.
    fn apply_shields_script(&mut self, enable: bool) {
        let hwnd = self.hwnd;
        let tabs: Vec<u64> = self.tabs.iter().map(|tab| tab.id).collect();
        for tab_id in tabs {
            if enable {
                let webview = match self.tab_mut(tab_id) {
                    Some(tab) => {
                        if tab.shields_script_id.is_some() || tab.shields_script_pending {
                            continue;
                        }
                        tab.shields_script_pending = true;
                        tab.webview.clone()
                    }
                    None => continue,
                };
                let Some(webview) = webview else { continue };
                let handler = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(Box::new(
                    move |result, script_id| {
                        post_event(hwnd, WebEvent::ShieldsScriptInstalled { tab_id, result, script_id });
                        Ok(())
                    },
                ));
                let script = windows::core::HSTRING::from(crate::shields::script());
                let _ = unsafe {
                    webview.AddScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(script.as_ptr()), &handler)
                };
            } else {
                let (webview, script_id) = match self.tab_mut(tab_id) {
                    Some(tab) => {
                        tab.shields_script_pending = false;
                        (tab.webview.clone(), tab.shields_script_id.take())
                    }
                    None => continue,
                };
                if let (Some(webview), Some(script_id)) = (webview, script_id) {
                    let id = windows::core::HSTRING::from(script_id.as_str());
                    let _ = unsafe {
                        webview.RemoveScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(id.as_ptr()))
                    };
                }
            }
        }
    }

    pub fn change_theme(&mut self, id: &str) {
        if !THEMES.iter().any(|theme| theme.id == id) {
            return;
        }
        self.settings.theme = id.into();
        let _ = self.settings.save();
        self.apply_theme();
        self.broadcast_config();
        self.refresh_ui();
    }

    pub fn change_accent(&mut self, accent: &str) {
        let accent = accent.trim();
        if !accent.is_empty() {
            if let Some(preset) = ACCENT_PRESETS.iter().find(|(_, _, hex)| *hex == accent) {
                if preset.2.is_empty() {
                    self.settings.accent = String::new();
                } else {
                    self.settings.accent = preset.2.into();
                }
            } else if theme::parse_hex_rgb(accent).is_some() {
                self.settings.accent = accent.to_ascii_uppercase();
            } else {
                return;
            }
        } else {
            self.settings.accent = String::new();
        }
        let _ = self.settings.save();
        self.apply_theme();
        self.broadcast_config();
        self.refresh_ui();
    }

    pub fn change_engine(&mut self, engine: &str) {
        if !theme::is_known_engine(engine) {
            return;
        }
        self.settings.engine = engine.into();
        let _ = self.settings.save();
        self.broadcast_config();
    }

    pub fn toggle_widget(&mut self, name: &str, enabled: bool) {
        match name {
            "clock" => self.settings.widgets.clock = enabled,
            "shields" => self.settings.widgets.shields = enabled,
            "note" => self.settings.widgets.note = enabled,
            "engine" => self.settings.widgets.engine = enabled,
            "calc" => self.settings.widgets.calc = enabled,
            "convert" => self.settings.widgets.convert = enabled,
            "grid" => self.settings.widgets.grid = enabled,
            "phoneNotes" => self.settings.widgets.phone_notes = enabled,
            _ => return,
        }
        let _ = self.settings.save();
        self.apply_theme();
        self.broadcast_config();
        self.refresh_ui();
    }

    pub fn set_note(&mut self, note: &str) {
        self.settings.note = note.chars().take(MAX_NOTE_CHARS).collect();
        let _ = self.settings.save();
        self.broadcast_config();
    }

    /// Add or replace a user-defined `!keyword` bang. Invalid input is ignored
    /// and the Settings page is refreshed with the current list either way.
    pub fn add_custom_bang(&mut self, keyword: &str, label: &str, search: &str) {
        let Some(bang) = (theme::CustomBang {
            keyword: keyword.to_string(),
            label: label.to_string(),
            search: search.to_string(),
            home: String::new(),
        })
        .normalized() else {
            self.broadcast_config();
            return;
        };
        // A custom bang cannot shadow a built-in one (the built-in wins).
        self.settings.custom_bangs.retain(|b| b.keyword != bang.keyword);
        self.settings.custom_bangs.push(bang);
        theme::normalize_custom_bangs(&mut self.settings.custom_bangs);
        self.save_and_broadcast();
    }

    pub fn remove_custom_bang(&mut self, keyword: &str) {
        let keyword = theme::normalize_bang_keyword(keyword);
        if keyword.is_empty() {
            return;
        }
        self.settings.custom_bangs.retain(|b| b.keyword != keyword);
        theme::normalize_custom_bangs(&mut self.settings.custom_bangs);
        self.save_and_broadcast();
    }

    pub fn set_bookmarks(&mut self, bookmarks: Vec<Bookmark>) {
        self.settings.bookmarks = bookmarks;
        self.settings.normalize();
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    pub fn add_bookmark(&mut self, title: &str, url: &str) {
        let Some(url) = normalize_bookmark_url(url) else {
            return;
        };
        if self.settings.bookmarks.iter().any(|b| b.url == url) {
            return;
        }
        let title = sanitize_bookmark_title(title, &url);
        self.settings.bookmarks.push(Bookmark { title, url });
        self.settings.normalize();
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    // -------------------------------------------------------------------------
    // Local-network Android sync
    // -------------------------------------------------------------------------

    /// Start (or restart) the LAN sync listener when enabled. The listener
    /// binds synchronously so a busy port is reported in Settings instead of
    /// failing silently on a worker thread.
    fn start_sync_server(&mut self) {
        self.stop_sync_server();
        self.sync_error = None;
        if !self.settings.sync_enabled {
            return;
        }
        if self.settings.sync_token.is_empty() && self.settings.sync_paired_devices.is_empty() {
            self.settings.sync_token = sync::generate_token();
            let _ = self.settings.save();
        }
        match SyncServer::spawn(
            self.hwnd,
            self.settings.sync_port,
            env!("CARGO_PKG_VERSION").to_string(),
        ) {
            Ok(server) => self.sync_server = Some(server),
            Err(err) => {
                let reason = match err.kind() {
                    std::io::ErrorKind::AddrInUse => "port is already in use".to_string(),
                    std::io::ErrorKind::PermissionDenied => {
                        "permission denied (blocked by firewall or a reserved port)".to_string()
                    }
                    _ => err.to_string(),
                };
                self.sync_error = Some(format!(
                    "Could not start sync on port {}: {}. Free the port or change \"syncPort\" in settings.json, then toggle sync off and on.",
                    self.settings.sync_port, reason
                ));
            }
        }
    }

    fn stop_sync_server(&mut self) {
        // Drop stops the worker flag and joins the short-lived accept loop.
        self.sync_server.take();
    }

    fn set_sync_enabled(&mut self, enabled: bool) {
        self.settings.sync_enabled = enabled;
        if enabled
            && self.settings.sync_token.is_empty()
            && self.settings.sync_paired_devices.is_empty()
        {
            self.settings.sync_token = sync::generate_token();
        }
        let _ = self.settings.save();
        if enabled {
            self.start_sync_server();
        } else {
            self.stop_sync_server();
            self.sync_error = None;
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Issue a fresh one-time pairing code. Existing paired devices keep
    /// working because they authenticate with their own long-lived tokens.
    fn regenerate_sync_code(&mut self) {
        if !self.settings.sync_enabled {
            self.broadcast_config();
            return;
        }
        self.settings.sync_token = sync::generate_token();
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Unpair every Android device immediately. If sync is on, a fresh
    /// one-time pairing code is generated for the next device.
    fn forget_sync_devices(&mut self) {
        self.settings.sync_paired_devices.clear();
        self.settings.sync_last_device.clear();
        self.settings.sync_last_at = 0;
        self.settings.sync_last_bookmarks = 0;
        self.settings.sync_last_history = 0;
        if self.settings.sync_enabled {
            self.settings.sync_token = sync::generate_token();
        }
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Register the Win32 clipboard format listener (opt-in clipboard sync).
    fn start_clipboard_watch(&mut self) {
        if self.clipboard_listening {
            return;
        }
        if clipboard::start_listening(self.hwnd) {
            self.clipboard_listening = true;
        }
    }

    /// A clipboard change on this PC: mirror the new text into the sync
    /// payload. Echoes of text written from the phone are ignored because
    /// they equal the stored text.
    pub fn on_clipboard_update(&mut self) {
        if !self.settings.sync_clipboard {
            return;
        }
        let Some(text) = clipboard::read_text() else {
            return;
        };
        if text == self.settings.sync_clipboard_text {
            return;
        }
        let text: String = text.chars().take(sync::MAX_CLIPBOARD_CHARS).collect();
        if text.is_empty() {
            return;
        }
        self.settings.sync_clipboard_text = text;
        self.settings.sync_clipboard_at = sync::now_millis();
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Ask Windows Hello whether it is available, for the Settings page. The
    /// check completes on a worker thread; the result is queued for the UI.
    fn refresh_hello_availability(&mut self) {
        let hwnd_raw = self.hwnd.0 as isize;
        match UserConsentVerifier::CheckAvailabilityAsync() {
            Ok(operation) => {
                let _ = operation.when(move |outcome| {
                    let status = match outcome {
                        Ok(value) if value.0 == UserConsentVerifierAvailability::Available.0 => "available",
                        Ok(value) if value.0 == UserConsentVerifierAvailability::DeviceNotPresent.0 => "no_device",
                        Ok(value) if value.0 == UserConsentVerifierAvailability::NotConfiguredForUser.0 => "not_configured",
                        Ok(value) if value.0 == UserConsentVerifierAvailability::DisabledByPolicy.0 => "policy",
                        Ok(_) => "busy",
                        Err(_) => "unavailable",
                    };
                    autofill::push_hello_status(status.to_string());
                    let _ = unsafe {
                        PostMessageW(
                            Some(HWND(hwnd_raw as *mut std::ffi::c_void)),
                            WM_GLOAM_EVENT,
                            WPARAM(0),
                            LPARAM(0),
                        )
                    };
                });
            }
            Err(_) => {
                self.hello_status = "unavailable".to_string();
            }
        }
    }

    /// Kick off the Windows Hello verification for an autofill request. The
    /// callback runs on a worker thread: it only queues the outcome and wakes
    /// the UI thread; the vault is read (and the password filled) here.
    fn start_autofill_verification(
        &mut self,
        tab_id: u64,
        host: String,
        username_hint: String,
        request_id: u64,
    ) {
        self.autofill_pending = true;
        let hwnd_raw = self.hwnd.0 as isize;
        let message = windows::core::HSTRING::from(autofill::VERIFY_MESSAGE);
        match UserConsentVerifier::RequestVerificationAsync(&message) {
            Ok(operation) => {
                let registered = operation.when(move |outcome| {
                    let outcome_key = match &outcome {
                        Ok(value) if value.0 == UserConsentVerificationResult::Verified.0 => "verified",
                        Ok(value) if value.0 == UserConsentVerificationResult::Canceled.0 => "canceled",
                        Ok(value) if value.0 == UserConsentVerificationResult::RetriesExhausted.0 => "retries",
                        Ok(_) => "failed",
                        Err(_) => "failed",
                    };
                    autofill::push_result(autofill::PendingVerification {
                        tab_id,
                        host: host.clone(),
                        username_hint: username_hint.clone(),
                        request_id,
                        outcome: outcome_key.to_string(),
                    });
                    let _ = unsafe {
                        PostMessageW(
                            Some(HWND(hwnd_raw as *mut std::ffi::c_void)),
                            WM_GLOAM_EVENT,
                            WPARAM(0),
                            LPARAM(0),
                        )
                    };
                });
                if registered.is_err() {
                    self.autofill_pending = false;
                }
            }
            Err(_) => {
                self.autofill_pending = false;
            }
        }
    }

    /// Apply a completed Windows Hello verification: fill the matching
    /// credential (re-checked against the tab's own current host) or report
    /// why the fill did not happen.
    fn handle_autofill_result(&mut self, result: autofill::PendingVerification) {
        self.autofill_pending = false;
        let Some(webview) = self.tab_webview(result.tab_id) else {
            return;
        };
        let eligible = self
            .tab(result.tab_id)
            .map(|tab| !tab.private && tab.internal.is_none() && is_http_url(&tab.url))
            .unwrap_or(false);
        let status = if !eligible || !self.settings.autofill_enabled {
            "failed".to_string()
        } else {
            // The page may have navigated while the prompt was open: only
            // fill when the tab is still on the same site.
            let now_host = self
                .current_tab_source(result.tab_id)
                .map(|url| theme::host_of(&url))
                .unwrap_or_default();
            if now_host.is_empty()
                || (!now_host.eq_ignore_ascii_case(&result.host)
                    && !vault::hosts_match(&now_host, &result.host))
            {
                "failed".to_string()
            } else {
                match result.outcome.as_str() {
                    "verified" => {
                        let matches = self.vault.matching_logins(&result.host);
                        let chosen = matches
                            .iter()
                            .find(|login| {
                                !result.username_hint.trim().is_empty()
                                    && login.username.eq_ignore_ascii_case(result.username_hint.trim())
                            })
                            .or_else(|| matches.first())
                            .map(|login| (*login).clone());
                        match chosen {
                            Some(login) => {
                                let script =
                                    autofill::fill_script(&login.username, &login.password);
                                run_script(&webview, &script);
                                "filled".to_string()
                            }
                            None => "no_login".to_string(),
                        }
                    }
                    "canceled" => "cancelled".to_string(),
                    "retries" => "retries".to_string(),
                    _ => "failed".to_string(),
                }
            }
        };
        let message = serde_json::json!({
            "type": "gloam-autofill-status",
            "requestId": result.request_id,
            "status": status,
        });
        if let Ok(text) = serde_json::to_string(&message) {
            let hstring = windows::core::HSTRING::from(text.as_str());
            let _ = unsafe { webview.PostWebMessageAsJson(PCWSTR::from_raw(hstring.as_ptr())) };
        }
    }

    /// Tell the autofill chip script whether this site has saved logins.
    fn post_autofill_meta(&self, tab_id: u64, count: usize) {
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let message = serde_json::json!({
            "type": "gloam-autofill-meta",
            "available": count > 0,
            "count": count,
        });
        if let Ok(text) = serde_json::to_string(&message) {
            let hstring = windows::core::HSTRING::from(text.as_str());
            let _ = unsafe { webview.PostWebMessageAsJson(PCWSTR::from_raw(hstring.as_ptr())) };
        }
    }

    /// Clipboard sync toggle: seed/stop the shared clipboard mirror.
    fn set_sync_clipboard(&mut self, enabled: bool) {
        self.settings.sync_clipboard = enabled;
        if enabled {
            // Seed the shared clipboard with the current PC clipboard so the
            // phone receives what is already copied.
            if let Some(text) = clipboard::read_text() {
                let text: String = text.chars().take(sync::MAX_CLIPBOARD_CHARS).collect();
                if !text.is_empty() {
                    self.settings.sync_clipboard_text = text;
                    self.settings.sync_clipboard_at = sync::now_millis();
                }
            }
            self.start_clipboard_watch();
        } else {
            self.settings.sync_clipboard_text.clear();
            self.settings.sync_clipboard_at = 0;
            if self.clipboard_listening {
                clipboard::stop_listening(self.hwnd);
                self.clipboard_listening = false;
            }
        }
        self.settings.normalize();
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    fn add_share(&mut self, text: &str, url: &str, title: &str) {
        match sync::new_share(text, url, title) {
            Some(share) => {
                sync::merge_shares(&mut self.settings.sync_shares, &[share]);
                let _ = self.settings.save();
                self.vault_notice = "Shared with your paired devices at the next sync.".to_string();
            }
            None => {
                self.vault_notice = "Enter some text or a link to share.".to_string();
            }
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn share_current_tab(&mut self) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        let url = tab.url.clone();
        if !is_http_url(&url) {
            self.vault_notice = "Open a web page first, then share it.".to_string();
            self.broadcast_config();
            return;
        }
        let title = if tab.title.trim().is_empty() {
            theme::host_of(&url)
        } else {
            tab.title.clone()
        };
        match sync::new_share(&title, &url, &title) {
            Some(share) => {
                sync::merge_shares(&mut self.settings.sync_shares, &[share]);
                let _ = self.settings.save();
                self.vault_notice =
                    "Current tab shared with your paired devices at the next sync.".to_string();
            }
            None => {}
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn remove_share(&mut self, id: &str) {
        self.settings.sync_shares.retain(|share| share.id != id);
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    fn open_share(&mut self, id: &str) {
        let target = self
            .settings
            .sync_shares
            .iter()
            .find(|share| share.id == id)
            .map(|share| {
                if !share.url.is_empty() {
                    share.url.clone()
                } else {
                    share.text.clone()
                }
            });
        if let Some(target) = target {
            if is_http_url(&target) {
                self.new_tab(false, Some(target));
            }
        }
    }

    fn copy_synced_clipboard(&mut self) {
        if self.settings.sync_clipboard_text.is_empty() {
            return;
        }
        if clipboard::write_text(&self.settings.sync_clipboard_text) {
            self.vault_notice = "Shared clipboard text copied to this PC.".to_string();
            self.broadcast_config();
        }
    }

    /// Import logins/contacts from a browser or spreadsheet export file.
    fn import_vault_file(&mut self) {
        let Some(path) = import::pick_import_file(self.hwnd) else {
            return;
        };
        match import::parse_file(&path) {
            Ok(parsed) => {
                let (logins, profiles) = self.vault.import_all(&parsed.logins, &parsed.profiles);
                let _ = self.vault.save();
                let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("the file");
                self.vault_notice = format!(
                    "Imported {logins} logins and {profiles} contact details from {name}."
                );
            }
            Err(err) => {
                self.vault_notice = format!("Import failed: {err}");
            }
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    /// After a sync, push any newer shared clipboard text from the phone into
    /// the Windows clipboard (the listener ignores the echo).
    fn apply_synced_clipboard(&mut self, before: &str) {
        if !self.settings.sync_clipboard {
            return;
        }
        if self.settings.sync_clipboard_text.is_empty() {
            return;
        }
        if self.settings.sync_clipboard_text != before {
            let _ = clipboard::write_text(&self.settings.sync_clipboard_text);
        }
    }

    /// Answer pairing/sync requests forwarded from the LAN worker. Everything
    /// touches App state on this (the UI) thread.
    fn process_sync_requests(&mut self) {
        let requests = sync::take_pending_requests();
        if requests.is_empty() {
            return;
        }
        for request in requests {
            let reply = if !self.settings.sync_enabled {
                sync::SyncHttpReply::error(503, "disabled", "Sync server is off")
            } else {
                self.handle_sync_request(
                    &request.method,
                    &request.path,
                    &request.auth,
                    &request.body,
                )
            };
            let _ = request.reply.send(reply);
        }
    }

    fn handle_sync_request(
        &mut self,
        method: &str,
        path: &str,
        auth: &str,
        body: &str,
    ) -> sync::SyncHttpReply {
        let version = env!("CARGO_PKG_VERSION");
        match (method, path) {
            ("POST", "/api/v1/pair") => {
                let parsed = match serde_json::from_str::<sync::PairRequest>(body) {
                    Ok(request) => request,
                    Err(_) => {
                        return sync::SyncHttpReply::error(
                            400,
                            "bad_request",
                            "Body must be valid JSON with code, deviceId and deviceName",
                        )
                    }
                };
                match sync::pair_device(&parsed, &mut self.settings, version) {
                    Ok(value) => {
                        let _ = self.settings.save();
                        self.broadcast_config();
                        self.refresh_ui();
                        sync::SyncHttpReply::json(200, &value)
                    }
                    Err((status, code, message)) => {
                        sync::SyncHttpReply::error(status, code, &message)
                    }
                }
            }
            ("GET", "/api/v1/snapshot") => {
                match sync::snapshot_response(
                    auth,
                    &mut self.settings,
                    &self.history,
                    &self.vault,
                    version,
                    true,
                ) {
                    Ok(value) => {
                        let _ = self.settings.save();
                        self.broadcast_config();
                        self.refresh_ui();
                        sync::SyncHttpReply::json(200, &value)
                    }
                    Err((status, code, message)) => {
                        sync::SyncHttpReply::error(status, code, &message)
                    }
                }
            }
            ("POST", "/api/v1/sync") => {
                let parsed = match serde_json::from_str::<sync::SyncPayload>(body) {
                    Ok(payload) => payload,
                    Err(_) => {
                        return sync::SyncHttpReply::error(
                            400,
                            "bad_request",
                            "Body must be valid JSON with protocol, deviceId, bookmarks and history",
                        )
                    }
                };
                let clipboard_before = self.settings.sync_clipboard_text.clone();
                match sync::sync_response(
                    auth,
                    &parsed,
                    &mut self.settings,
                    &mut self.history,
                    &mut self.vault,
                    version,
                ) {
                    Ok(value) => {
                        let _ = self.settings.save();
                        let _ = self.history.save();
                        let _ = self.vault.save();
                        self.apply_synced_clipboard(&clipboard_before);
                        self.broadcast_config();
                        self.refresh_ui();
                        sync::SyncHttpReply::json(200, &value)
                    }
                    Err((status, code, message)) => {
                        sync::SyncHttpReply::error(status, code, &message)
                    }
                }
            }
            _ => sync::SyncHttpReply::error(404, "not_found", "Unknown sync endpoint"),
        }
    }

    // -------------------------------------------------------------------------
    // GitHub updates (check, download, install)
    // -------------------------------------------------------------------------

    fn start_update_check(&mut self, manual: bool) {
        if !manual && !self.settings.auto_check_updates {
            return;
        }
        if !self.update.begin_check() {
            return;
        }
        let repo = self.settings.update_repo.clone();
        let version = env!("CARGO_PKG_VERSION").to_string();
        if let Err(err) = update::spawn_check(self.hwnd, repo, version) {
            self.update.apply_check_result(Err(err));
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn set_auto_check_updates(&mut self, enabled: bool) {
        self.settings.auto_check_updates = enabled;
        let _ = self.settings.save();
        if enabled && self.update.checked_at == 0 && !self.update.is_checking() {
            self.start_update_check(false);
            return;
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn start_update_download(&mut self, install_after: bool) {
        if self.update.is_downloading() || self.update.is_installing() {
            return;
        }
        if !self.update.available {
            return;
        }
        let Some(latest) = self.update.latest.clone() else {
            return;
        };
        if !latest.has_installer || latest.asset_url.is_empty() {
            return;
        }
        let path = update::installer_path(&latest.tag);
        let file_name = path
            .file_name()
            .map(|name| name.to_string_lossy().into_owned())
            .unwrap_or_else(|| "GloamSetup.exe".into());
        let cancel = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        self.update.begin_download(
            &latest.tag,
            latest.asset_size,
            install_after,
            &file_name,
            cancel.clone(),
        );
        let request = update::DownloadRequest {
            tag: latest.tag.clone(),
            asset_name: latest.asset_name.clone(),
            asset_url: latest.asset_url.clone(),
            asset_size: latest.asset_size,
            asset_digest: latest.asset_digest.clone(),
            install_after,
        };
        if let Err(err) = update::spawn_download(self.hwnd, request, cancel) {
            self.update.fail_download(err);
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn install_downloaded_update(&mut self) {
        let Some(path) = self.update.download_path() else {
            return;
        };
        if self.update.is_installing() {
            return;
        }
        match update::launch_installer(&path) {
            Ok(()) => {
                self.update.mark_installing();
                self.broadcast_config();
                self.refresh_ui();
                // Close Gloam so the installer can replace Gloam.exe; the
                // installer relaunches it with /AUTOLAUNCH=1.
                unsafe {
                    let _ = PostMessageW(Some(self.hwnd), WM_CLOSE, WPARAM(0), LPARAM(0));
                }
            }
            Err(err) => {
                self.update.fail_download(err);
                self.broadcast_config();
                self.refresh_ui();
            }
        }
    }

    fn cancel_update_download(&mut self) {
        if self.update.is_downloading() {
            self.update.cancel_download();
        }
    }

    fn dismiss_update(&mut self, tag: &str) {
        let Some(latest) = &self.update.latest else {
            return;
        };
        if latest.tag.eq_ignore_ascii_case(tag.trim()) {
            self.settings.update_dismissed_tag = latest.tag.clone();
            let _ = self.settings.save();
            self.broadcast_config();
            self.refresh_ui();
        }
    }

    fn undismiss_update(&mut self) {
        if !self.settings.update_dismissed_tag.is_empty() {
            self.settings.update_dismissed_tag.clear();
            let _ = self.settings.save();
            self.broadcast_config();
            self.refresh_ui();
        }
    }

    /// Apply queued file-download worker events. Progress is throttled so the
    /// Downloads page re-renders a few times a second at most; status changes
    /// (paused, done, failed) always broadcast immediately.
    fn process_download_events(&mut self) {
        let events = downloads::take_events();
        if events.is_empty() {
            return;
        }
        let mut status_changed = false;
        for event in events {
            if self.downloads.apply_event(self.hwnd, event) {
                status_changed = true;
            }
        }
        if status_changed
            || self.last_downloads_push.elapsed() >= std::time::Duration::from_millis(220)
        {
            self.last_downloads_push = Instant::now();
            self.broadcast_config();
            self.refresh_ui();
        }
    }

    fn process_update_events(&mut self) {
        let events = update::take_events();
        if events.is_empty() {
            return;
        }
        let mut changed = false;
        for event in events {
            match event {
                UpdateEvent::CheckFinished { repo, result } => {
                    if repo != self.settings.update_repo {
                        continue;
                    }
                    self.update.apply_check_result(result);
                    changed = true;
                }
                UpdateEvent::DownloadProgress { tag, received, total } => {
                    if self.update.apply_progress(&tag, received, total) {
                        changed = true;
                    }
                }
                UpdateEvent::DownloadFinished {
                    tag,
                    install_after,
                    result,
                    cancelled,
                } => {
                    let ready = self.update.apply_download_finished(&tag, result, cancelled);
                    changed = true;
                    // Publish the downloaded state first so the UI can show
                    // progress/install feedback, then launch the installer.
                    self.broadcast_config();
                    self.refresh_ui();
                    if install_after && ready.is_some() {
                        self.install_downloaded_update();
                        return;
                    }
                }
            }
        }
        if changed {
            self.broadcast_config();
            self.refresh_ui();
        }
    }

    // -------------------------------------------------------------------------
    // Settings actions
    // -------------------------------------------------------------------------

    fn save_and_broadcast(&mut self) {
        let _ = self.settings.save();
        self.broadcast_config();
        self.refresh_ui();
    }

    fn set_bool_setting(&mut self, which: &str, enabled: bool) {
        match which {
            "force-dark" => {
                self.settings.force_dark = enabled;
                let _ = self.settings.save();
                self.apply_theme();
                self.apply_full_dark(enabled);
                self.broadcast_config();
                self.refresh_ui();
            }
            "restore-tabs" => {
                self.settings.restore_tabs = enabled;
                if !enabled {
                    Session::clear();
                }
                self.save_and_broadcast();
            }
            "clock-24h" => {
                self.settings.clock_24h = enabled;
                self.save_and_broadcast();
            }
            "shields" => {
                self.settings.shields_enabled = enabled;
                self.apply_shields_script(enabled);
                self.save_and_broadcast();
            }
            "clean-urls" => {
                self.settings.clean_urls = enabled;
                self.save_and_broadcast();
            }
            "autofill" => {
                self.settings.autofill_enabled = enabled;
                self.save_and_broadcast();
            }
            "sync-shares" => {
                self.settings.sync_shares_enabled = enabled;
                self.save_and_broadcast();
            }
            "history-enabled" => {
                self.settings.history_enabled = enabled;
                self.save_and_broadcast();
            }
            "block-popups" => {
                self.settings.block_popups = enabled;
                self.save_and_broadcast();
            }
            "send-gpc" => {
                self.settings.send_gpc = enabled;
                self.save_and_broadcast();
            }
            "search-new-tab" => {
                self.settings.search_new_tab = enabled;
                self.save_and_broadcast();
            }
            _ => {}
        }
    }

    /// Replace the user's custom Shield rules ("My filters") and rebuild the
    /// filter engine. Network rules apply to requests immediately; cosmetic
    /// rules and scriptlets apply to pages loaded after the rebuild.
    fn set_custom_filters(&mut self, input: &str) {
        let text: String = input.trim().chars().take(MAX_CUSTOM_FILTER_CHARS).collect();
        if text == self.settings.custom_filters {
            self.broadcast_config();
            return;
        }
        self.settings.custom_filters = text;
        let _ = self.settings.save();
        self.rebuild_filter();
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Build the Gloam Shield engine with the bundled suite plus the current
    /// custom rules. The bundled lists always parse; on the impossible error
    /// path the previous engine stays active.
    fn rebuild_filter(&mut self) {
        if let Ok(engine) = gloam_filter::FilterEngine::with_base_and_extra(&self.settings.custom_filters) {
            self.filter = engine;
            for tab in &mut self.tabs {
                tab.cosmetic_url.clear();
                tab.cosmetic_script_url = None;
                tab.cosmetic_exceptions.clear();
                tab.cosmetic_generichide = false;
            }
        }
    }

    fn set_default_zoom(&mut self, value: u32) {
        if !(75..=200).contains(&value) {
            return;
        }
        self.settings.default_zoom = value;
        let _ = self.settings.save();
        let factor = (value as f64 / 100.0).clamp(0.25, 3.0);
        for tab in &mut self.tabs {
            if let Some(controller) = &tab.controller {
                let _ = unsafe { controller.SetZoomFactor(factor) };
            }
            tab.zoom = factor;
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    fn set_homepage(&mut self, input: &str) {
        if let Some(url) = normalize_homepage(input) {
            self.settings.homepage = url;
            let _ = self.settings.save();
        }
        self.broadcast_config();
    }

    fn set_update_repo(&mut self, input: &str) {
        let mut changed = false;
        if let Some(repo) = normalize_update_repo(input) {
            if repo != self.settings.update_repo {
                self.settings.update_repo = repo;
                self.settings.update_dismissed_tag.clear();
                changed = true;
            }
        }
        if changed {
            self.update.reset();
            let _ = self.settings.save();
            self.broadcast_config();
            self.refresh_ui();
            if self.settings.auto_check_updates {
                self.start_update_check(false);
            }
        } else {
            self.broadcast_config();
        }
    }

    fn clear_history(&mut self) {
        if self.history.clear() {
            let _ = self.history.save();
        }
        self.broadcast_config();
        self.refresh_ui();
    }

    /// Ask WebView2 to wipe cookies, cache and site data for the normal
    /// profile. The private profile is InPrivate and keeps nothing anyway.
    fn clear_webview_data(&mut self) {
        let Some(webview) = self
            .tabs
            .iter()
            .find(|tab| !tab.private)
            .or_else(|| self.tabs.first())
            .and_then(|tab| tab.webview.clone())
        else {
            return;
        };
        let hwnd = self.hwnd;
        let handler = ClearBrowsingDataCompletedHandler::create(Box::new(move |result| {
            post_event(hwnd, WebEvent::BrowsingDataCleared { result });
            Ok(())
        }));
        unsafe {
            if let Ok(webview13) = webview.cast::<ICoreWebView2_13>() {
                if let Ok(profile) = webview13.Profile() {
                    if let Ok(profile2) = profile.cast::<ICoreWebView2Profile2>() {
                        let _ = profile2.ClearBrowsingDataAll(&handler);
                    }
                }
            }
        }
    }

    fn delete_history(&mut self, url: &str) {
        if self.history.remove_url(url) {
            let _ = self.history.save();
            self.broadcast_config();
        }
    }

    pub fn handle_page_message(&mut self, tab_id: u64, value: &Value) {
        let action = value.get("action").and_then(Value::as_str).unwrap_or("");
        let text_value = |key: &str| value.get(key).and_then(Value::as_str).unwrap_or("").to_string();
        let flag = |key: &str| value.get(key).and_then(Value::as_bool).unwrap_or(false);
        match action {
            "navigate" => {
                let input = text_value("value");
                self.navigate_tab(tab_id, &input);
            }
            "open" => {
                let url = text_value("value");
                self.navigate_tab(tab_id, &url);
            }
            "open-new" => {
                let url = text_value("value").trim().to_string();
                if url.starts_with("http://") || url.starts_with("https://") {
                    let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
                    self.new_tab(private, Some(url));
                }
            }
            "open-page" => {
                let page = match text_value("value").as_str() {
                    "start" => InternalPage::Start { focus: None },
                    "bookmarks" => InternalPage::Start { focus: Some("bookmarks") },
                    "recipes" => InternalPage::Recipes,
                    "about" => InternalPage::About,
                    "downloads" => InternalPage::Downloads,
                    "settings" => InternalPage::Settings { focus: None },
                    "appearance" | "customize" | "themes" => {
                        InternalPage::Settings { focus: Some("appearance") }
                    }
                    "startup" => InternalPage::Settings { focus: Some("startup") },
                    "search" | "engine" => InternalPage::Settings { focus: Some("search") },
                    "widgets" => InternalPage::Settings { focus: Some("widgets") },
                    "history" => InternalPage::Settings { focus: Some("history") },
                    "privacy" | "shields" => InternalPage::Settings { focus: Some("privacy") },
                    "passwords" | "vault" | "autofill" => InternalPage::Settings { focus: Some("passwords") },
                    "sync" | "device-sync" | "android-sync" => {
                        InternalPage::Settings { focus: Some("sync") }
                    }
                    "updates" => InternalPage::Settings { focus: Some("updates") },
                    "data" | "reset" => InternalPage::Settings { focus: Some("data") },
                    "shortcuts" => InternalPage::Settings { focus: Some("shortcuts") },
                    _ => return,
                };
                // Browser activities open in their own tab so the page the user
                // is reading is never replaced by Settings / History / About.
                match page {
                    InternalPage::Downloads => self.open_downloads(),
                    other => self.open_internal_new_tab(other),
                }
            }
            "set-theme" => self.change_theme(&text_value("value")),
            "set-accent" => self.change_accent(&text_value("value")),
            "set-engine" => self.change_engine(&text_value("value")),
            "toggle-widget" => {
                let enabled = flag("enabled");
                self.toggle_widget(&text_value("value"), enabled);
            }
            "set-note" => self.set_note(&text_value("value")),
            "toggle-shields" => self.toggle_shields(),
            "set-shields" => self.set_bool_setting("shields", flag("enabled")),
            "set-force-dark" => self.set_bool_setting("force-dark", flag("enabled")),
            "set-clock-24h" => self.set_bool_setting("clock-24h", flag("enabled")),
            "set-clean-urls" => self.set_bool_setting("clean-urls", flag("enabled")),
            "set-autofill-enabled" => self.set_bool_setting("autofill", flag("enabled")),
            "set-custom-filters" => self.set_custom_filters(&text_value("value")),
            "add-custom-bang" => {
                let keyword = text_value("keyword");
                let label = text_value("label");
                let search = text_value("search");
                self.add_custom_bang(&keyword, &label, &search);
            }
            "remove-custom-bang" => self.remove_custom_bang(&text_value("keyword")),
            "set-history-enabled" => self.set_bool_setting("history-enabled", flag("enabled")),
            "set-restore-tabs" => self.set_bool_setting("restore-tabs", flag("enabled")),
            "set-block-popups" => self.set_bool_setting("block-popups", flag("enabled")),
            "set-send-gpc" => self.set_bool_setting("send-gpc", flag("enabled")),
            "set-search-new-tab" => self.set_bool_setting("search-new-tab", flag("enabled")),
            "set-default-zoom" => {
                let value = value.get("value").and_then(Value::as_u64).unwrap_or(100) as u32;
                self.set_default_zoom(value);
            }
            "set-homepage" => self.set_homepage(&text_value("value")),
            "set-update-repo" => self.set_update_repo(&text_value("value")),
            "set-auto-check-updates" => self.set_auto_check_updates(flag("enabled")),
            "check-updates" => self.start_update_check(true),
            "update-download" => self.start_update_download(flag("install")),
            "update-install" => self.install_downloaded_update(),
            "update-cancel-download" => self.cancel_update_download(),
            "update-dismiss" => self.dismiss_update(&text_value("tag")),
            "update-undismiss" => self.undismiss_update(),
            "set-sync-enabled" => self.set_sync_enabled(flag("enabled")),
            "regenerate-sync-code" => self.regenerate_sync_code(),
            "forget-sync-devices" => self.forget_sync_devices(),
            "set-sync-clipboard" => self.set_sync_clipboard(flag("enabled")),
            "set-sync-shares" => self.set_bool_setting("sync-shares", flag("enabled")),
            "share-add" => self.add_share(&text_value("text"), &text_value("url"), &text_value("title")),
            "share-current-tab" => self.share_current_tab(),
            "share-remove" => self.remove_share(&text_value("id")),
            "share-open" => self.open_share(&text_value("id")),
            "clipboard-copy" => self.copy_synced_clipboard(),
            "vault-add-login" => {
                let login = vault::VaultLogin {
                    url: text_value("url"),
                    username: text_value("username"),
                    password: text_value("password"),
                    title: text_value("title"),
                };
                match vault::normalize_login(&login) {
                    Some(clean) => {
                        if self.vault.add_login(&clean) {
                            let _ = self.vault.save();
                            self.vault_notice = "Login saved to the encrypted vault.".to_string();
                        } else {
                            self.vault_notice = "That login is already in the vault.".to_string();
                        }
                    }
                    None => {
                        self.vault_notice =
                            "Could not save: check the site URL and field lengths.".to_string();
                    }
                }
                self.broadcast_config();
                self.refresh_ui();
            }
            "vault-remove-login" => {
                if let Some(index) = value.get("index").and_then(Value::as_u64) {
                    if self.vault.remove_login(index as usize) {
                        let _ = self.vault.save();
                        self.vault_notice = "Login removed from the vault.".to_string();
                    }
                }
                self.broadcast_config();
                self.refresh_ui();
            }
            "vault-import" => self.import_vault_file(),
            "download-pause" => {
                if let Some(id) = value.get("id").and_then(Value::as_u64) {
                    self.downloads.pause(id);
                    self.broadcast_config();
                    self.refresh_ui();
                }
            }
            "download-resume" => {
                if let Some(id) = value.get("id").and_then(Value::as_u64) {
                    let _ = self.downloads.resume(id, self.hwnd);
                    self.broadcast_config();
                    self.refresh_ui();
                }
            }
            "download-cancel" => {
                if let Some(id) = value.get("id").and_then(Value::as_u64) {
                    self.downloads.cancel(id);
                    self.broadcast_config();
                    self.refresh_ui();
                }
            }
            "download-remove" => {
                if let Some(id) = value.get("id").and_then(Value::as_u64) {
                    self.downloads.remove(id);
                    self.broadcast_config();
                    self.refresh_ui();
                }
            }
            "download-clear" => {
                self.downloads.clear_finished();
                self.broadcast_config();
                self.refresh_ui();
            }
            "download-open" => {
                if let Some(id) = value.get("id").and_then(Value::as_u64) {
                    if let Some(path) = downloads::find_path(&self.downloads.views(), id) {
                        let _ = downloads::open_file(&path);
                    }
                }
            }
            "download-folder" => {
                let path = value
                    .get("id")
                    .and_then(Value::as_u64)
                    .and_then(|id| downloads::find_path(&self.downloads.views(), id));
                let _ = downloads::open_folder(path.as_deref());
            }
            "history-open" => {
                let url = text_value("url");
                if history::is_trackable_url(&url) {
                    self.navigate_tab_url(tab_id, &url, true);
                }
            }
            "history-open-new" => {
                let url = text_value("url");
                if history::is_trackable_url(&url) {
                    let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
                    self.new_tab(private, Some(url));
                }
            }
            "history-delete" => self.delete_history(&text_value("url")),
            "history-clear" => self.clear_history(),
            "clear-browsing-data" => {
                self.clear_history();
                Session::clear();
                self.clear_webview_data();
            }
            "reset-preferences" => {
                self.stop_sync_server();
                self.sync_error = None;
                self.settings.reset_preferences();
                self.update.reset();
                Session::clear();
                let _ = self.settings.save();
                self.rebuild_filter();
                self.apply_theme();
                self.apply_full_dark(self.settings.force_dark);
                self.apply_shields_script(self.settings.shields_enabled);
                self.broadcast_config();
                self.refresh_ui();
                self.start_update_check(false);
            }
            "restore-bookmarks" => {
                let defaults = Settings::default();
                self.settings.bookmarks = defaults.bookmarks;
                self.settings.normalize();
                let _ = self.settings.save();
                self.broadcast_config();
                self.refresh_ui();
            }
            "reset-all" => {
                self.stop_sync_server();
                self.sync_error = None;
                self.settings = Settings::default();
                self.settings.normalize();
                self.update.reset();
                let _ = self.settings.save();
                self.rebuild_filter();
                self.clear_history();
                Session::clear();
                self.clear_webview_data();
                self.apply_theme();
                self.apply_full_dark(self.settings.force_dark);
                self.apply_shields_script(self.settings.shields_enabled);
                self.broadcast_config();
                self.refresh_ui();
                self.start_update_check(false);
            }
            "set-bookmarks" => {
                let Ok(bookmarks) = serde_json::from_value::<Vec<Bookmark>>(value.get("bookmarks").cloned().unwrap_or(Value::Array(vec![]))) else {
                    return;
                };
                self.set_bookmarks(bookmarks);
            }
            "add-bookmark" => {
                let title = text_value("title");
                let url = text_value("url");
                self.add_bookmark(&title, &url);
            }
            _ => {}
        }
    }

    // -------------------------------------------------------------------------
    // Recipes
    // -------------------------------------------------------------------------

    fn record_private_session_exit(&mut self) {
        let event = Event::PrivateSessionExit;
        let matched = self.recipes.evaluate(&event, None, None, false);
        let note = if matched.is_empty() {
            "Private session ended; all private tabs are closed.".to_string()
        } else {
            String::new()
        };
        self.recipes.record(&event, None, None, false, &matched, &note);
    }

    fn apply_recipe_actions(
        &mut self,
        _tab_id: u64,
        matched: &[gloam_recipes::SimulationResult],
        private: bool,
        url: &str,
    ) -> String {
        let mut notes = Vec::new();
        for result in matched {
            for action in &result.actions {
                match action {
                    Action::OpenPrivate => {
                        if !private {
                            self.new_tab(true, Some(url.to_string()));
                            notes.push("Opened this site in a private tab".into());
                        } else {
                            notes.push("Already in a private tab; shields applied".into());
                        }
                    }
                    Action::SetShields { level } => {
                        self.settings.shields_enabled = true;
                        notes.push(format!("Shields raised to {level:?}"));
                    }
                    Action::Notify { message } => notes.push(message.clone()),
                    other => notes.push(format!("{} is not wired in this build", other.describe())),
                }
            }
        }
        notes.join(" · ")
    }

    // -------------------------------------------------------------------------
    // Page rendering / config
    // -------------------------------------------------------------------------

    pub fn page_config(
        &self,
        private: bool,
        focus: &str,
        with_history: bool,
        with_downloads: bool,
    ) -> PageConfig {
        let theme = self.settings.active_theme();
        let accent = self.settings.accent.clone();
        let effective = theme.effective(&accent);
        let accent_effective = theme::hex_u32(effective.accent);
        let (history_entries, history_total) = if with_history {
            (self.history.recent(HISTORY_PAGE_LIMIT).to_vec(), self.history.len())
        } else {
            (Vec::new(), 0)
        };
        // Private tabs never see the download list: the list itself stays
        // empty for them even though downloads only exist for normal tabs.
        let downloads = if with_downloads && !private {
            self.downloads.views()
        } else {
            Vec::new()
        };
        PageConfig {
            version: env!("CARGO_PKG_VERSION").to_string(),
            theme: theme.info(&accent),
            theme_id: theme.id.to_string(),
            selected_theme: self.settings.theme.clone(),
            dark_override: self.settings.dark_override_active(),
            force_dark: self.settings.force_dark,
            accent: accent.clone(),
            accent_effective,
            engine: self.settings.engine.clone(),
            shields: self.settings.shields_enabled,
            private,
            widgets: self.settings.widgets,
            note: self.settings.note.clone(),
            bookmarks: self.settings.bookmarks.clone(),
            clock_24h: self.settings.clock_24h,
            clean_urls: self.settings.clean_urls,
            custom_filters: self.settings.custom_filters.clone(),
            custom_bangs: self.settings.custom_bangs.clone(),
            sync_notes: if private { Vec::new() } else { self.settings.sync_notes.clone() },
            history_enabled: self.settings.history_enabled,
            restore_tabs: self.settings.restore_tabs,
            block_popups: self.settings.block_popups,
            send_gpc: self.settings.send_gpc,
            search_new_tab: self.settings.search_new_tab,
            default_zoom: self.settings.default_zoom,
            homepage: self.settings.homepage.clone(),
            update_repo: self.settings.update_repo.clone(),
            auto_check_updates: self.settings.auto_check_updates,
            update: self.update.info(&self.settings, env!("CARGO_PKG_VERSION")),
            sync: sync::SyncInfo::from_settings(
                &self.settings,
                &self.vault,
                self.sync_server.is_some(),
                self.sync_error.as_deref(),
            ),
            autofill_enabled: self.settings.autofill_enabled,
            autofill_hello: self.hello_status.clone(),
            vault_logins: self.vault.summaries(),
            vault_profiles: self.vault.profiles.len(),
            vault_notice: self.vault_notice.clone(),
            history: history_entries,
            history_total,
            downloads,
            blocked_total: self.settings.total_blocked,
            blocked_session: self.session_blocked,
            cleaned_total: self.settings.total_cleaned,
            filter_rules: self.filter.rule_count(),
            recipe_count: self.recipes.recipe_count(),
            recipe_logs: self.recipes.log_count(),
            themes: THEMES
                .iter()
                .map(|theme| {
                    if theme.id == self.settings.theme {
                        theme.info(&accent)
                    } else {
                        theme.info("")
                    }
                })
                .collect(),
            accents: ACCENT_PRESETS
                .iter()
                .map(|(id, name, hex)| AccentInfo {
                    id,
                    name,
                    hex,
                })
                .collect(),
            engines: SEARCH_ENGINES
                .iter()
                .map(|(id, name)| EngineInfo { id, name })
                .collect(),
            focus: focus.to_string(),
        }
    }

    fn render_page(&self, page: InternalPage, private: bool, focus: &str) -> String {
        let with_history = matches!(page, InternalPage::Settings { .. });
        let with_downloads = matches!(page, InternalPage::Downloads);
        let config = self.page_config(private, focus, with_history, with_downloads);
        match page {
            InternalPage::Start { .. } => {
                if private {
                    pages::private_start_page(&config)
                } else {
                    pages::start_page(&config)
                }
            }
            InternalPage::Settings { .. } => crate::settings_page::settings_page(&config),
            InternalPage::Recipes => {
                let cards = self.recipes.recipe_cards();
                let log = self.recipes.log().to_vec();
                pages::recipes_page(&RecipesPageData {
                    config: &config,
                    recipes: &cards,
                    log: &log,
                })
            }
            InternalPage::About => pages::about_page(&config),
            InternalPage::Downloads => pages::downloads_page(&config),
        }
    }

    pub fn broadcast_config(&mut self) {
        for tab in &self.tabs {
            let (with_history, with_downloads) = match tab.internal {
                Some(InternalPage::Start { .. }) => (false, false),
                Some(InternalPage::Settings { .. }) => (true, false),
                Some(InternalPage::Downloads) => (false, true),
                _ => continue,
            };
            let Some(webview) = &tab.webview else {
                continue;
            };
            let config = self.page_config(tab.private, "", with_history, with_downloads);
            let envelope = serde_json::json!({
                "type": "gloam-config",
                "config": config,
            });
            let Ok(text) = serde_json::to_string(&envelope) else {
                continue;
            };
            let hstring = windows::core::HSTRING::from(text.as_str());
            let _ = unsafe {
                webview.PostWebMessageAsJson(PCWSTR::from_raw(hstring.as_ptr()))
            };
        }
    }

    // -------------------------------------------------------------------------
    // UI helpers
    // -------------------------------------------------------------------------

    pub fn refresh_ui(&mut self) {
        self.sync_omnibox();
        self.update_title();
        unsafe {
            let _ = InvalidateRect(Some(self.hwnd), None, false);
        }
    }

    pub fn sync_omnibox(&self) {
        let Some(tab) = self.active_tab() else {
            return;
        };
        let text = match tab.internal {
            Some(InternalPage::Start { .. }) => String::new(),
            _ => tab.url.clone(),
        };
        self.set_edit_text(&text);
    }

    pub fn sync_omnibox_if_idle(&self) {
        let focus = unsafe { GetFocus() };
        if focus.0 != self.edit.0 {
            self.sync_omnibox();
        }
    }

    pub fn set_edit_text(&self, text: &str) {
        let hstring = windows::core::HSTRING::from(text);
        unsafe {
            let _ = SetWindowTextW(self.edit, PCWSTR::from_raw(hstring.as_ptr()));
        }
    }

    pub fn get_edit_text(&self) -> String {
        let mut buffer = vec![0u16; 4096];
        let len = unsafe { GetWindowTextW(self.edit, &mut buffer) };
        if len <= 0 {
            return String::new();
        }
        String::from_utf16_lossy(&buffer[..len as usize])
    }

    pub fn update_title(&self) {
        let title = if let Some(tab) = self.active_tab() {
            let base: String = if tab.title.trim().is_empty() {
                if tab.private {
                    "Gloam Private".into()
                } else {
                    "Gloam — The quiet browser. Built for architecture.".into()
                }
            } else if tab.private {
                format!("{} · Gloam Private", tab.title)
            } else {
                format!("{} — Gloam", tab.title)
            };
            base
        } else {
            "Gloam — The quiet browser. Built for architecture.".to_string()
        };
        let hstring = windows::core::HSTRING::from(title);
        unsafe {
            let _ = SetWindowTextW(self.hwnd, PCWSTR::from_raw(hstring.as_ptr()));
        }
    }

    // -------------------------------------------------------------------------
    // Fullscreen (HTML5 video / streaming sites)
    // -------------------------------------------------------------------------

    fn handle_fullscreen_changed(&mut self, tab_id: u64, fullscreen: bool) {
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.wants_fullscreen = fullscreen;
        }
        let active_id = self.active_tab().map(|tab| tab.id);
        if fullscreen {
            if active_id == Some(tab_id) {
                self.enter_fullscreen(tab_id);
            }
        } else if self.fullscreen_tab == Some(tab_id) {
            self.exit_fullscreen();
        }
    }

    pub fn enter_fullscreen(&mut self, tab_id: u64) {
        if self.fullscreen {
            return;
        }
        self.hide_suggestions();
        self.fullscreen = true;
        self.fullscreen_tab = Some(tab_id);
        unsafe {
            let mut placement = WINDOWPLACEMENT {
                length: std::mem::size_of::<WINDOWPLACEMENT>() as u32,
                ..Default::default()
            };
            if GetWindowPlacement(self.hwnd, &mut placement).is_ok() {
                self.saved_placement = Some(placement);
            }
            let style = GetWindowLongPtrW(self.hwnd, GWL_STYLE);
            self.saved_style = Some(style);
            let monitor = MonitorFromWindow(self.hwnd, MONITOR_DEFAULTTONEAREST);
            let mut info = MONITORINFO {
                cbSize: std::mem::size_of::<MONITORINFO>() as u32,
                ..Default::default()
            };
            if GetMonitorInfoW(monitor, &mut info).as_bool() {
                let r = info.rcMonitor;
                let borderless = (style
                    & !(WS_CAPTION.0 as isize
                        | WS_THICKFRAME.0 as isize
                        | WS_MINIMIZEBOX.0 as isize
                        | WS_MAXIMIZEBOX.0 as isize
                        | WS_SYSMENU.0 as isize))
                    | WS_POPUP.0 as isize
                    | WS_VISIBLE.0 as isize;
                let _ = SetWindowLongPtrW(self.hwnd, GWL_STYLE, borderless);
                let _ = SetWindowPos(
                    self.hwnd,
                    Some(HWND_TOP),
                    r.left,
                    r.top,
                    r.right - r.left,
                    r.bottom - r.top,
                    SWP_FRAMECHANGED | SWP_NOOWNERZORDER,
                );
            }
            let _ = ShowWindow(self.edit, SW_HIDE);
        }
        if let Some(webview) = self.tab_webview(tab_id) {
            unsafe {
                if let Some(controller) = self.tab(tab_id).and_then(|t| t.controller.as_ref()) {
                    let _ = controller.MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
                }
                let _ = webview;
            }
        }
        self.resize_webviews();
        self.invalidate_chrome();
    }

    pub fn exit_fullscreen(&mut self) {
        if !self.fullscreen {
            return;
        }
        self.fullscreen = false;
        self.fullscreen_tab = None;
        unsafe {
            let _ = ShowWindow(self.edit, SW_SHOW);
            if let Some(style) = self.saved_style.take() {
                let _ = SetWindowLongPtrW(self.hwnd, GWL_STYLE, style);
            }
            if let Some(placement) = self.saved_placement.take() {
                let _ = SetWindowPlacement(self.hwnd, &placement);
                let _ = ShowWindow(self.hwnd, SHOW_WINDOW_CMD(placement.showCmd as i32));
            }
            let _ = SetWindowPos(
                self.hwnd,
                None,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_FRAMECHANGED,
            );
        }
        self.resize_webviews();
        self.invalidate_chrome();
    }

    pub fn content_rect(&self) -> RECT {
        let mut client = RECT::default();
        unsafe {
            let _ = GetClientRect(self.hwnd, &mut client);
        }
        let layout = self.layout();
        RECT {
            left: 0,
            top: layout.content_top,
            right: client.right - client.left,
            bottom: client.bottom - client.top,
        }
    }

    pub fn on_click(&mut self, x: i32, y: i32) -> Option<ui::MenuRequest> {
        if self.fullscreen {
            return None;
        }
        let layout = self.layout();
        match ui::hit_test(&layout, x, y) {
            Hit::Tab(index) => {
                self.activate_tab(index);
                self.focus_active_webview();
                None
            }
            Hit::TabClose(index) => {
                self.close_tab_at(index);
                None
            }
            Hit::NewTab => {
                self.new_tab(false, None);
                None
            }
            Hit::Back => {
                self.go_back();
                None
            }
            Hit::Forward => {
                self.go_forward();
                None
            }
            Hit::Reload => {
                self.reload_active();
                None
            }
            Hit::Home => {
                if let Some(tab_id) = self.active_tab().map(|tab| tab.id) {
                    let homepage = self.settings.homepage.clone();
                    if homepage.is_empty() {
                        self.show_internal(tab_id, InternalPage::Start { focus: None });
                    } else {
                        self.navigate_tab_url(tab_id, &homepage, true);
                    }
                }
                None
            }
            Hit::Settings => {
                self.open_internal_new_tab(InternalPage::Settings { focus: None });
                None
            }
            Hit::Shield => {
                self.toggle_shields();
                None
            }
            Hit::Private => {
                self.new_private_tab();
                None
            }
            Hit::Star => {
                self.bookmark_current();
                self.focus_active_webview();
                None
            }
            Hit::Menu => Some(ui::MenuRequest { x, y }),
            Hit::None => None,
        }
    }

    pub fn handle_menu_command(&mut self, command: u32) {
        match command {
            CMD_NEW_TAB => self.new_tab(false, None),
            CMD_NEW_PRIVATE_TAB => self.new_private_tab(),
            CMD_BOOKMARKS => {
                self.open_internal_new_tab(InternalPage::Start { focus: Some("bookmarks") });
            }
            CMD_SETTINGS => {
                self.open_internal_new_tab(InternalPage::Settings { focus: None });
            }
            CMD_HISTORY => {
                self.open_internal_new_tab(InternalPage::Settings { focus: Some("history") });
            }
            CMD_DOWNLOADS => self.open_downloads(),
            CMD_RECIPES => {
                self.open_internal_new_tab(InternalPage::Recipes);
            }
            CMD_ABOUT => {
                self.open_internal_new_tab(InternalPage::About);
            }
            CMD_CHECK_UPDATES => {
                self.open_internal_new_tab(InternalPage::Settings { focus: Some("updates") });
                self.start_update_check(true);
            }
            CMD_TOGGLE_SHIELDS => self.toggle_shields(),
            CMD_EXIT => {
                let _ = unsafe { DestroyWindow(self.hwnd) };
            }
            _ => {}
        }
    }

    pub fn handle_shortcut(&mut self, virtual_key: i32) -> bool {
        if self.fullscreen && virtual_key == VK_ESCAPE {
            if let Some(tab_id) = self.fullscreen_tab {
                if let Some(webview) = self.tab_webview(tab_id) {
                    run_script(&webview, "try{document.exitFullscreen&&document.exitFullscreen();}catch(e){}");
                }
            }
            self.exit_fullscreen();
            return true;
        }
        let ctrl = key_down(VK_CONTROL);
        let shift = key_down(0x10);
        let alt = key_down(VK_MENU);

        if ctrl && virtual_key == VK_L {
            self.focus_omnibox();
            return true;
        }
        if ctrl && virtual_key == VK_T && !shift {
            self.new_tab(false, None);
            return true;
        }
        if ctrl && shift && virtual_key == VK_N {
            self.new_private_tab();
            return true;
        }
        if ctrl && virtual_key == VK_W {
            self.close_active_tab();
            return true;
        }
        if ctrl && virtual_key == VK_TAB {
            let count = self.tabs.len();
            if count > 0 {
                let delta = if shift { -1 } else { 1 };
                let next = (self.active as isize + delta).rem_euclid(count as isize) as usize;
                self.activate_tab(next);
            }
            return true;
        }
        if ctrl && (virtual_key == VK_R || virtual_key == VK_F5) {
            self.reload_active();
            return true;
        }
        if alt && virtual_key == VK_LEFT {
            self.go_back();
            return true;
        }
        if alt && virtual_key == VK_RIGHT {
            self.go_forward();
            return true;
        }
        if ctrl && (virtual_key == VK_OEM_PLUS || virtual_key == VK_ADD) {
            self.zoom_active(0.1);
            return true;
        }
        if ctrl && (virtual_key == VK_OEM_MINUS || virtual_key == VK_SUBTRACT) {
            self.zoom_active(-0.1);
            return true;
        }
        if ctrl && virtual_key == VK_0 {
            self.zoom_active(0.0);
            return true;
        }
        if ctrl && virtual_key == VK_OEM_COMMA {
            self.open_internal_new_tab(InternalPage::Settings { focus: None });
            return true;
        }
        if ctrl && virtual_key == VK_J {
            self.open_downloads();
            return true;
        }
        if virtual_key == VK_F5 {
            self.reload_active();
            return true;
        }
        if virtual_key == VK_F6 {
            self.focus_omnibox();
            return true;
        }
        false
    }

    fn handle_edit_key(&mut self, virtual_key: i32) -> bool {
        if self.suggest_visible && !self.suggest_items.is_empty() {
            if virtual_key == VK_DOWN {
                self.suggest_selected = (self.suggest_selected + 1) % self.suggest_items.len();
                self.invalidate_suggestions();
                return true;
            }
            if virtual_key == VK_UP {
                let count = self.suggest_items.len();
                self.suggest_selected = (self.suggest_selected + count - 1) % count;
                self.invalidate_suggestions();
                return true;
            }
            if virtual_key == VK_RETURN {
                let index = self.suggest_selected.min(self.suggest_items.len() - 1);
                self.accept_suggestion(index);
                return true;
            }
            if virtual_key == VK_ESCAPE {
                self.hide_suggestions();
                return true;
            }
        }
        if virtual_key == VK_RETURN {
            let text = self.get_edit_text();
            self.hide_suggestions();
            self.navigate_active(&text);
            self.focus_active_webview();
            return true;
        }
        if virtual_key == VK_ESCAPE {
            self.hide_suggestions();
            self.sync_omnibox();
            self.focus_active_webview();
            return true;
        }
        self.handle_shortcut(virtual_key)
    }

    // -------------------------------------------------------------------------
    // Omnibox suggestions (history + continue/search option)
    // -------------------------------------------------------------------------

    pub fn hide_suggestions(&mut self) {
        if self.suggest_visible {
            self.suggest_visible = false;
            self.suggest_items.clear();
            self.suggest_selected = 0;
            unsafe {
                let _ = ShowWindow(self.suggest_hwnd, SW_HIDE);
            }
        }
    }

    fn invalidate_suggestions(&self) {
        unsafe {
            let _ = InvalidateRect(Some(self.suggest_hwnd), None, false);
        }
    }

    pub fn on_edit_changed(&mut self) {
        if self.fullscreen {
            self.hide_suggestions();
            return;
        }
        let focused = unsafe { GetFocus() } == self.edit;
        if !focused || !self.settings.suggestions_enabled {
            self.hide_suggestions();
            return;
        }
        let query = self.get_edit_text().trim().to_string();
        if query.is_empty() {
            self.hide_suggestions();
            return;
        }
        let engine_name = SEARCH_ENGINES
            .iter()
            .find(|(id, _)| *id == self.settings.engine)
            .map(|(_, name)| *name)
            .unwrap_or("Google");
        let looks_like_url = !query.contains(' ')
            && (query.starts_with("http://")
                || query.starts_with("https://")
                || (query.contains('.') && !query.contains(' ')));
        let mut items = Vec::new();
        let (label, detail) = if looks_like_url {
            (format!("Open {query}"), "Go to address".to_string())
        } else {
            (
                format!("Search {engine_name} for \u{201c}{query}\u{201d}"),
                "Continue with this search".to_string(),
            )
        };
        items.push(SuggestItem {
            kind: SuggestKind::Search,
            label,
            detail,
            value: query.clone(),
        });
        let private = self.active_tab().map(|tab| tab.private).unwrap_or(false);
        if !private {
            for entry in self.history.suggest(&query, 7) {
                let detail = entry.url.clone();
                items.push(SuggestItem {
                    kind: SuggestKind::History,
                    label: entry.title,
                    detail,
                    value: entry.url,
                });
            }
        }
        self.suggest_items = items;
        self.suggest_selected = 0;
        self.position_suggestions();
    }

    fn position_suggestions(&mut self) {
        if self.suggest_items.is_empty() {
            self.hide_suggestions();
            return;
        }
        let layout = self.layout();
        let row_h = ((48.0 * self.scale).round() as i32).max(30);
        let pad = ((5.0 * self.scale).round() as i32).max(2);
        let height = self.suggest_items.len() as i32 * row_h + pad * 2;
        let width = (layout.omnibox.right - layout.omnibox.left)
            .max((360.0 * self.scale) as i32)
            .min((layout.width - (16.0 * self.scale) as i32).max(120));
        let mut origin = POINT {
            x: layout.omnibox.left,
            y: layout.edit.bottom + ((4.0 * self.scale) as i32),
        };
        unsafe {
            let _ = ClientToScreen(self.hwnd, &mut origin);
            let monitor = MonitorFromWindow(self.hwnd, MONITOR_DEFAULTTONEAREST);
            let mut info = MONITORINFO {
                cbSize: std::mem::size_of::<MONITORINFO>() as u32,
                ..Default::default()
            };
            if GetMonitorInfoW(monitor, &mut info).as_bool() {
                let work = info.rcWork;
                if origin.x + width > work.right {
                    origin.x = (work.right - width).max(work.left);
                }
                if origin.x < work.left {
                    origin.x = work.left;
                }
                if origin.y + height > work.bottom {
                    origin.y = (work.bottom - height).max(work.top);
                }
            }
            let _ = SetWindowPos(
                self.suggest_hwnd,
                Some(HWND_TOP),
                origin.x,
                origin.y,
                width,
                height,
                SWP_NOACTIVATE | SWP_SHOWWINDOW,
            );
        }
        self.suggest_visible = true;
        self.invalidate_suggestions();
    }

    pub fn suggest_index_at(&self, y: i32) -> Option<usize> {
        if self.suggest_items.is_empty() {
            return None;
        }
        let row_h = ((48.0 * self.scale).round() as i32).max(30);
        let pad = ((5.0 * self.scale).round() as i32).max(2);
        if y < pad {
            return None;
        }
        let index = ((y - pad) / row_h) as usize;
        if index < self.suggest_items.len() {
            Some(index)
        } else {
            None
        }
    }

    pub fn hover_suggestion(&mut self, y: i32) {
        if let Some(index) = self.suggest_index_at(y) {
            if index != self.suggest_selected {
                self.suggest_selected = index;
                self.invalidate_suggestions();
            }
        }
    }

    pub fn accept_suggestion(&mut self, index: usize) {
        let Some(item) = self.suggest_items.get(index).cloned() else {
            return;
        };
        self.hide_suggestions();
        self.set_edit_text(&item.value);
        self.navigate_active(&item.value);
        self.focus_active_webview();
    }

    // -------------------------------------------------------------------------
    // Queued WebView2 events
    // -------------------------------------------------------------------------

    pub fn drain_web_events(&mut self) -> Option<String> {
        let events = EVENT_QUEUE.with(|queue| std::mem::take(&mut *queue.borrow_mut()));
        let mut fatal = None;
        for event in events {
            if let Some(message) = self.handle_web_event(event) {
                fatal = Some(message);
                break;
            }
        }
        // Sync requests share the same wake-up message; handle them on every
        // drain so a LAN client never waits for the next WebView2 event.
        self.process_sync_requests();
        // Update check/download workers also post this wake-up message.
        self.process_update_events();
        // File download workers post the same wake-up message.
        self.process_download_events();
        // Windows Hello availability + autofill verification results arrive
        // on worker threads and wake the UI thread with the same message.
        if let Some(status) = autofill::take_hello_status() {
            self.hello_status = status;
            self.broadcast_config();
        }
        for result in autofill::take_results() {
            self.handle_autofill_result(result);
        }
        fatal
    }

    fn handle_web_event(&mut self, event: WebEvent) -> Option<String> {
        match event {
            WebEvent::Environment { result, env } => self.on_environment_created(result, env),
            WebEvent::ControllerReady { tab_id, result, controller } => {
                self.on_controller_ready(tab_id, result, controller)
            }
            WebEvent::NavigationStarting { tab_id, uri, cleaned, cancel } => {
                self.hide_suggestions();
                self.handle_navigation_starting(tab_id, &uri, &cleaned, cancel);
                None
            }
            WebEvent::SourceChanged { tab_id } => {
                self.handle_source_changed(tab_id);
                None
            }
            WebEvent::DocumentTitleChanged { tab_id } => {
                self.handle_document_title_changed(tab_id);
                None
            }
            WebEvent::HistoryChanged { tab_id } => {
                self.handle_history_changed(tab_id);
                None
            }
            WebEvent::NavigationCompleted { tab_id, success } => {
                self.handle_navigation_completed(tab_id, success);
                None
            }
            WebEvent::NewWindowRequested { tab_id, uri, .. } => {
                let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
                self.new_tab(private, Some(uri));
                None
            }
            WebEvent::DarkScriptInstalled { tab_id, result, script_id } => {
                if result.is_ok() && !script_id.is_empty() {
                    if self.settings.force_dark {
                        if let Some(tab) = self.tab_mut(tab_id) {
                            tab.dark_script_id = Some(script_id);
                        }
                    } else if let Some(webview) = self.tab_webview(tab_id) {
                        // Full dark mode was switched off while the script
                        // registration was still in flight.
                        let id = windows::core::HSTRING::from(script_id.as_str());
                        let _ = unsafe {
                            webview.RemoveScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(id.as_ptr()))
                        };
                    }
                }
                None
            }
            WebEvent::ShieldsScriptInstalled { tab_id, result, script_id } => {
                if let Some(tab) = self.tab_mut(tab_id) {
                    tab.shields_script_pending = false;
                }
                if result.is_ok() && !script_id.is_empty() {
                    if self.settings.shields_enabled {
                        if let Some(tab) = self.tab_mut(tab_id) {
                            // Keep only the latest registration if two raced.
                            let previous = tab.shields_script_id.replace(script_id);
                            if let (Some(previous), Some(webview)) = (previous, tab.webview.clone()) {
                                let id = windows::core::HSTRING::from(previous.as_str());
                                let _ = unsafe {
                                    webview.RemoveScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(id.as_ptr()))
                                };
                            }
                        }
                    } else if let Some(webview) = self.tab_webview(tab_id) {
                        // Shields were switched off while the registration was
                        // still in flight.
                        let id = windows::core::HSTRING::from(script_id.as_str());
                        let _ = unsafe {
                            webview.RemoveScriptToExecuteOnDocumentCreated(PCWSTR::from_raw(id.as_ptr()))
                        };
                    }
                }
                None
            }
            WebEvent::BrowsingDataCleared { result } => {
                if let Err(err) = result {
                    let _ = err;
                }
                self.broadcast_config();
                self.refresh_ui();
                None
            }
            WebEvent::WebMessage { tab_id, message } => {
                // Only Gloam's own internal pages may drive settings actions.
                // http(s) pages may only report cosmetic-filter observations.
                let trusted = self.tab(tab_id).map(|tab| tab.internal.is_some()).unwrap_or(false);
                if trusted {
                    if let Ok(value) = serde_json::from_str::<Value>(&message) {
                        self.handle_page_message(tab_id, &value);
                    }
                } else {
                    self.handle_content_message(tab_id, &message);
                }
                None
            }
            WebEvent::FullScreenChanged { tab_id, fullscreen } => {
                self.handle_fullscreen_changed(tab_id, fullscreen);
                None
            }
            WebEvent::DownloadStarting {
                tab_id,
                url,
                content_disposition,
                suggested_path,
            } => {
                // The WebView2 callback already cancelled its own download;
                // only normal tabs reach here. Record the source page while
                // the tab is still on it, then let the local manager fetch.
                let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(true);
                if !private {
                    // Download Guard: executables, scripts, installers and the
                    // double-extension trick need an explicit yes first. The
                    // check is local and offline; declining records nothing
                    // and downloads nothing.
                    let guard_name = downloads::file_name_from(
                        &url,
                        if content_disposition.trim().is_empty() {
                            None
                        } else {
                            Some(content_disposition.as_str())
                        },
                        if suggested_path.trim().is_empty() {
                            None
                        } else {
                            Some(suggested_path.as_str())
                        },
                    );
                    let (risk, double_extension) = downloads::classify_risk(&guard_name);
                    if risk == downloads::Risk::Dangerous
                        && !confirm_risky_download(self.hwnd, &guard_name, double_extension)
                    {
                        return None;
                    }
                    let (page_url, page_title) = self
                        .tab(tab_id)
                        .map(|tab| {
                            (
                                tab.url.clone(),
                                tab.title.trim().to_string(),
                            )
                        })
                        .unwrap_or_default();
                    let page_url = if page_url.starts_with("http://")
                        || page_url.starts_with("https://")
                    {
                        page_url
                    } else {
                        String::new()
                    };
                    let suggested = if suggested_path.trim().is_empty() {
                        None
                    } else {
                        Some(suggested_path)
                    };
                    let _ = self.downloads.start(
                        self.hwnd,
                        url,
                        page_url,
                        page_title,
                        suggested,
                        if content_disposition.trim().is_empty() {
                            None
                        } else {
                            Some(content_disposition)
                        },
                    );
                    self.broadcast_config();
                    self.refresh_ui();
                }
                None
            }
        }
    }

    // -------------------------------------------------------------------------
    // Cosmetic filtering bridge (content script -> host -> page)
    // -------------------------------------------------------------------------

    /// Handle an untrusted message posted by the Shields cosmetic agent in a
    /// web page. Only the fixed `gloam` message shapes are honoured; token
    /// inputs are length/charset checked and CSS/JS passed back is always
    /// JSON-encoded before it reaches `ExecuteScript`.
    fn handle_content_message(&mut self, tab_id: u64, message: &str) {
        let eligible = self
            .tab(tab_id)
            .map(|tab| tab.internal.is_none())
            .unwrap_or(false);
        if !eligible {
            return;
        }
        let Ok(value) = serde_json::from_str::<Value>(message) else {
            return;
        };
        let Some(kind) = value.get("gloam").and_then(Value::as_str) else {
            return;
        };
        match kind {
            // Autofill queries work independently of Shields. The host never
            // trusts the page: the site host is always re-read from the tab's
            // own URL and private tabs never install the bridge script.
            "autofill-query" => {
                if !self.settings.autofill_enabled {
                    self.post_autofill_meta(tab_id, 0);
                    return;
                }
                let Some(url) = self.current_tab_source(tab_id) else {
                    return;
                };
                if !is_http_url(&url) {
                    return;
                }
                let host = theme::host_of(&url);
                let count = self.vault.matching_logins(&host).len();
                self.post_autofill_meta(tab_id, count);
            }
            "autofill-request" => {
                if !self.settings.autofill_enabled || self.autofill_pending {
                    return;
                }
                let eligible = self
                    .tab(tab_id)
                    .map(|tab| !tab.private && tab.internal.is_none())
                    .unwrap_or(false);
                if !eligible {
                    return;
                }
                let Some(url) = self.current_tab_source(tab_id) else {
                    return;
                };
                if !is_http_url(&url) {
                    return;
                }
                let host = theme::host_of(&url);
                if host.is_empty() || self.vault.matching_logins(&host).is_empty() {
                    return;
                }
                let request_id = value.get("requestId").and_then(Value::as_u64).unwrap_or(0);
                let username_hint: String = value
                    .get("usernameHint")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .chars()
                    .take(120)
                    .collect();
                // Rate-limit Hello prompts so a busy page cannot spam them.
                let now = Instant::now();
                if let Some(last) = self.autofill_prompt_at.get(&tab_id) {
                    if now.duration_since(*last).as_millis() < 1500 {
                        return;
                    }
                }
                self.autofill_prompt_at.insert(tab_id, now);
                self.start_autofill_verification(tab_id, host, username_hint, request_id);
            }
            "cosmetic-hello" | "cosmetic-ready" => {
                if !self.settings.shields_enabled {
                    return;
                }
                let Some(url) = self.current_tab_source(tab_id) else {
                    return;
                };
                if is_http_url(&url) {
                    self.apply_cosmetic_plan(tab_id, &url, true);
                }
            }
            "cosmetic-scan" => {
                if !self.settings.shields_enabled {
                    return;
                }
                let Some(url) = self.current_tab_source(tab_id) else {
                    return;
                };
                if !is_http_url(&url) {
                    return;
                }
                let stale = self
                    .tab(tab_id)
                    .map(|tab| tab.cosmetic_url != url)
                    .unwrap_or(true);
                if stale {
                    self.apply_cosmetic_plan(tab_id, &url, true);
                }
                let Some(tab) = self.tab(tab_id) else {
                    return;
                };
                if tab.cosmetic_generichide {
                    return;
                }
                let exceptions = tab.cosmetic_exceptions.clone();
                let classes = token_list(&value, "classes", 500);
                let ids = token_list(&value, "ids", 200);
                if classes.is_empty() && ids.is_empty() {
                    return;
                }
                let css = self.filter.generic_css(&classes, &ids, &exceptions);
                if css.is_empty() {
                    return;
                }
                if let Some(webview) = self.tab_webview(tab_id) {
                    let css_json = serde_json::to_string(&css).unwrap_or_else(|_| "\"\"".into());
                    let js = format!(
                        "try{{window.__gloamCosmetic&&window.__gloamCosmetic.addGeneric({css_json});}}catch(e){{}}"
                    );
                    run_script(&webview, &js);
                }
            }
            _ => {}
        }
    }

    /// Compute and apply the URL-specific cosmetic plan for `url` to the tab:
    /// base hide CSS always, scriptlets once per URL per document.
    fn apply_cosmetic_plan(&mut self, tab_id: u64, url: &str, allow_script: bool) {
        if !self.settings.shields_enabled || !is_http_url(url) {
            return;
        }
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let plan = self.filter.cosmetic_plan(url);
        let need_script = match self.tab_mut(tab_id) {
            Some(tab) => {
                tab.cosmetic_url = url.to_string();
                tab.cosmetic_exceptions = plan.exceptions.clone();
                tab.cosmetic_generichide = plan.generichide;
                let need = allow_script
                    && !plan.script.is_empty()
                    && tab.cosmetic_script_url.as_deref() != Some(url);
                if need {
                    tab.cosmetic_script_url = Some(url.to_string());
                }
                need
            }
            None => return,
        };
        let css_json = serde_json::to_string(&plan.hide_css).unwrap_or_else(|_| "\"\"".into());
        let js = format!(
            "try{{window.__gloamCosmetic&&window.__gloamCosmetic.setBase({css_json});}}catch(e){{}}"
        );
        run_script(&webview, &js);
        if need_script {
            run_script(&webview, &plan.script);
        }
    }

    /// The webview's current top-level source URL, read synchronously.
    fn current_tab_source(&self, tab_id: u64) -> Option<String> {
        let webview = self.tab_webview(tab_id)?;
        let mut uri_ptr = windows::core::PWSTR::null();
        unsafe { webview.Source(&mut uri_ptr) }.ok()?;
        Some(take_pwstr(uri_ptr))
    }

    fn handle_navigation_starting(&mut self, tab_id: u64, uri: &str, cleaned: &str, cancel: bool) {
        // A new document starts: cosmetic state is re-established by the
        // inbound script's hello / the SourceChanged event for the new URL.
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.cosmetic_url.clear();
            tab.cosmetic_exceptions.clear();
            tab.cosmetic_generichide = false;
            tab.cosmetic_script_url = None;
        }
        let internal = self.tab(tab_id).and_then(|tab| tab.internal);
        if uri.starts_with("http://") || uri.starts_with("https://") {
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.internal = None;
                tab.loading = true;
                tab.url = cleaned.to_string();
                if tab.title.trim().is_empty() {
                    tab.title = theme::host_of(cleaned);
                }
            }

            if cancel {
                self.settings.total_cleaned = self.settings.total_cleaned.saturating_add(1);
                if let Some(webview) = self.tab_webview(tab_id) {
                    let hstring = windows::core::HSTRING::from(cleaned);
                    let _ = unsafe { webview.Navigate(PCWSTR::from_raw(hstring.as_ptr())) };
                }
                self.sync_omnibox();
                self.refresh_ui();
                return;
            }

            let host = theme::host_of(cleaned);
            let private = self.tab(tab_id).map(|tab| tab.private).unwrap_or(false);
            let event = Event::SiteMatch {
                host: Some(host.clone()),
                url: Some(cleaned.to_string()),
            };
            let matched = self.recipes.evaluate(&event, Some(&host), Some(cleaned), private);
            if !matched.is_empty() {
                let note = self.apply_recipe_actions(tab_id, &matched, private, cleaned);
                self.recipes.record(&event, Some(&host), Some(cleaned), private, &matched, &note);
            }
            self.sync_omnibox();
            self.refresh_ui();
        } else if uri.is_empty() || uri == "about:blank" {
            if internal.is_none() {
                if let Some(tab) = self.tab_mut(tab_id) {
                    tab.internal = Some(InternalPage::Start { focus: None });
                    tab.url = "gloam://start".into();
                    tab.title = "New Tab".into();
                    tab.loading = false;
                }
            }
            self.refresh_ui();
        } else {
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.loading = true;
            }
            self.refresh_ui();
        }
    }

    fn handle_source_changed(&mut self, tab_id: u64) {
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let mut uri_ptr = windows::core::PWSTR::null();
        if unsafe { webview.Source(&mut uri_ptr) }.is_err() {
            return;
        }
        let uri = take_pwstr(uri_ptr);
        let internal = self.tab(tab_id).and_then(|tab| tab.internal);

        if uri.is_empty() || uri == "about:blank" {
            if internal.is_none() {
                if let Some(tab) = self.tab_mut(tab_id) {
                    tab.internal = Some(InternalPage::Start { focus: None });
                    tab.url = "gloam://start".into();
                    tab.title = "New Tab".into();
                }
            }
            self.sync_omnibox_if_idle();
            self.update_title();
            self.invalidate_chrome();
            return;
        }

        if uri.starts_with("http://") || uri.starts_with("https://") {
            let cleaned = if self.settings.clean_urls {
                gloam_url::clean_url(&uri)
            } else {
                uri.clone()
            };
            if let Some(tab) = self.tab_mut(tab_id) {
                tab.internal = None;
                tab.url = cleaned;
                if tab.title.trim().is_empty() {
                    tab.title = theme::host_of(&tab.url);
                }
            }
            self.sync_omnibox_if_idle();
            self.update_title();
            self.invalidate_chrome();
            if is_http_url(&uri) {
                self.apply_cosmetic_plan(tab_id, &uri, true);
            }
        }
    }

    fn handle_document_title_changed(&mut self, tab_id: u64) {
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let mut title_ptr = windows::core::PWSTR::null();
        if unsafe { webview.DocumentTitle(&mut title_ptr) }.is_err() {
            return;
        }
        let title = take_pwstr(title_ptr);
        let Some(tab) = self.tab_mut(tab_id) else {
            return;
        };
        if tab.internal.is_some() {
            return;
        }
        if !title.trim().is_empty() && title != "about:blank" {
            tab.title = title.clone();
        } else {
            return;
        }
        let private = tab.private;
        let url = tab.url.clone();
        self.update_title();
        self.invalidate_chrome();
        if !private && self.settings.history_enabled && self.history.update_title(&url, &title) {
            let _ = self.history.save();
            self.broadcast_config();
        }
    }

    fn handle_history_changed(&mut self, tab_id: u64) {
        let Some(webview) = self.tab_webview(tab_id) else {
            return;
        };
        let mut can_back = windows::core::BOOL(0);
        let mut can_forward = windows::core::BOOL(0);
        let _ = unsafe { webview.CanGoBack(&mut can_back) };
        let _ = unsafe { webview.CanGoForward(&mut can_forward) };
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.can_back = can_back.as_bool();
            tab.can_forward = can_forward.as_bool();
        }
        self.invalidate_chrome();
    }

    fn handle_navigation_completed(&mut self, tab_id: u64, success: bool) {
        let history_enabled = self.settings.history_enabled;
        let mut record: Option<(String, String)> = None;
        if let Some(tab) = self.tab_mut(tab_id) {
            tab.loading = false;
            if !success && tab.url.starts_with("http") && tab.title.trim().is_empty() {
                tab.title = theme::host_of(&tab.url);
            }
            if success
                && history_enabled
                && !tab.private
                && tab.internal.is_none()
                && history::is_trackable_url(&tab.url)
            {
                record = Some((tab.url.clone(), tab.title.clone()));
            }
        }
        self.handle_history_changed(tab_id);
        if let Some((url, title)) = record {
            if self.history.record(&url, &title, history::now_unix()) {
                let _ = self.history.save();
                self.broadcast_config();
            }
        }
        self.persist_session();
        self.sync_omnibox_if_idle();
        self.update_title();
        self.invalidate_chrome();
    }
}

/// Set `prefers-color-scheme` for page content through the WebView2 profile.
fn set_preferred_scheme(webview: &ICoreWebView2, scheme: COREWEBVIEW2_PREFERRED_COLOR_SCHEME) {
    if let Ok(webview13) = webview.cast::<ICoreWebView2_13>() {
        if let Ok(profile) = unsafe { webview13.Profile() } {
            let _ = unsafe { profile.SetPreferredColorScheme(scheme) };
        }
    }
}

/// Fire-and-forget script execution used by the full-dark toggle.
fn run_script(webview: &ICoreWebView2, script: &str) {
    let handler = ExecuteScriptCompletedHandler::create(Box::new(|_result, _json| Ok(())));
    let hstring = windows::core::HSTRING::from(script);
    let _ = unsafe { webview.ExecuteScript(PCWSTR::from_raw(hstring.as_ptr()), &handler) };
}

/// Download Guard: ask before fetching a file whose type can run code
/// (executables, scripts, installers, disk images) or that uses the
/// double-extension trick. Local and offline; the default answer is "No".
fn confirm_risky_download(hwnd: HWND, file_name: &str, double_extension: bool) -> bool {
    let message = if double_extension {
        format!(
            "\"{file_name}\"\n\nhas two file extensions (for example .pdf.exe). This is a \ncommon disguise trick used by malware.\n\n\
             Files like this can run code and harm your computer or data.\nOnly download files from sources you trust.\n\nDownload anyway?"
        )
    } else {
        format!(
            "\"{file_name}\"\n\nis an executable, script or installer file.\n\n\
             Files like this can run code and harm your computer or data.\nOnly download files from sources you trust.\n\nDownload anyway?"
        )
    };
    let title = "Gloam — risky download";
    let message_w: Vec<u16> = message.encode_utf16().chain(std::iter::once(0)).collect();
    let title_w: Vec<u16> = title.encode_utf16().chain(std::iter::once(0)).collect();
    let result = unsafe {
        MessageBoxW(
            Some(hwnd),
            PCWSTR(message_w.as_ptr()),
            PCWSTR(title_w.as_ptr()),
            MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_TASKMODAL,
        )
    };
    result == IDYES
}

fn key_down(virtual_key: i32) -> bool {
    unsafe { (GetKeyState(virtual_key) as u16 & 0x8000) != 0 }
}

unsafe extern "system" fn edit_subclass_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
    _uidsubclass: usize,
    _dwrefdata: usize,
) -> LRESULT {
    if msg == WM_KEYDOWN {
        let virtual_key = (wparam.0 as u32 & 0xFFFF) as i32;
        if with_app(|app| app.handle_edit_key(virtual_key)).unwrap_or(false) {
            return LRESULT(0);
        }
    }
    // Clicking the omnibox selects the whole address, the way every other
    // browser behaves — no partial drag-selection or caret placement on click.
    if msg == WM_LBUTTONDOWN || msg == WM_LBUTTONDBLCLK {
        unsafe {
            let _ = SetFocus(Some(hwnd));
            let _ = SendMessageW(hwnd, EM_SETSEL, Some(WPARAM(0)), Some(LPARAM(-1)));
        }
        return LRESULT(0);
    }
    if msg == WM_LBUTTONUP {
        return LRESULT(0);
    }
    unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) }
}

fn is_http_url(url: &str) -> bool {
    url.starts_with("http://") || url.starts_with("https://")
}

/// Read a bounded array of CSS-token-safe strings from a content-script
/// message (`classes` / `ids`). Anything outside `[A-Za-z0-9_-]{1,80}` is
/// dropped.
fn token_list(value: &Value, key: &str, limit: usize) -> Vec<String> {
    let mut out = Vec::new();
    let Some(items) = value.get(key).and_then(Value::as_array) else {
        return out;
    };
    for item in items.iter().take(limit) {
        let Some(text) = item.as_str() else {
            continue;
        };
        if text.is_empty() || text.len() > 80 {
            continue;
        }
        if text
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        {
            out.push(text.to_string());
        }
    }
    out
}

fn show_fatal(hwnd: HWND, message: &str) {
    let text = windows::core::HSTRING::from(message);
    let caption = windows::core::HSTRING::from("Gloam");
    unsafe {
        let _ = MessageBoxW(
            Some(hwnd),
            PCWSTR::from_raw(text.as_ptr()),
            PCWSTR::from_raw(caption.as_ptr()),
            MB_OK | MB_ICONERROR,
        );
        let _ = DestroyWindow(hwnd);
    }
}

// ---------------------------------------------------------------------------
// WebView2 event callbacks
// ---------------------------------------------------------------------------







fn on_web_resource_requested(tab_id: u64, args: &ICoreWebView2WebResourceRequestedEventArgs) {
    let Ok(request) = (unsafe { args.Request() }) else {
        return;
    };
    let mut uri_ptr = windows::core::PWSTR::null();
    if unsafe { request.Uri(&mut uri_ptr) }.is_err() {
        return;
    }
    let uri = take_pwstr(uri_ptr);
    let mut method_ptr = windows::core::PWSTR::null();
    let _ = unsafe { request.Method(&mut method_ptr) };
    let method = take_pwstr(method_ptr);
    let mut context = COREWEBVIEW2_WEB_RESOURCE_CONTEXT_OTHER;
    let _ = unsafe { args.ResourceContext(&mut context) };
    let resource = resource_kind(context);

    let (send_gpc, decision) = with_app(|app| {
        let send_gpc = app.settings.send_gpc;
        let decision = if !app.settings.shields_enabled {
            None
        } else if let Some(tab) = app.tab(tab_id) {
            if uri.starts_with("http://")
                || uri.starts_with("https://")
                || uri.starts_with("ws://")
                || uri.starts_with("wss://")
            {
                let source_url = if matches!(resource, ResourceKind::Document) {
                    uri.clone()
                } else if tab.url.starts_with("http://") || tab.url.starts_with("https://") {
                    tab.url.clone()
                } else {
                    String::new()
                };
                Some(app.filter.check(&uri, &source_url, resource, &method))
            } else {
                None
            }
        } else {
            None
        };
        (send_gpc, decision)
    })
    .unwrap_or((false, None));

    // Global Privacy Control / Do Not Track headers for web requests.
    if send_gpc && (uri.starts_with("http://") || uri.starts_with("https://")) {
        if let Ok(headers) = unsafe { request.Headers() } {
            let _ = unsafe { headers.SetHeader(w!("Sec-GPC"), w!("1")) };
            let _ = unsafe { headers.SetHeader(w!("DNT"), w!("1")) };
        }
    }

    let Some(decision) = decision else {
        return;
    };
    if !decision.blocked {
        // `$removeparam` rules: hand Chromium a 307 redirect to the rewritten
        // URL (the method is preserved and the new URL is filtered again).
        if let Some(rewritten) = decision.rewritten_url.as_deref() {
            if rewritten != uri
                && is_http_url(rewritten)
                && !rewritten.bytes().any(|b| b == b'\r' || b == b'\n')
            {
                with_app(|app| {
                    let Some(env) = app.env.clone() else {
                        return;
                    };
                    let stream: Option<IStream> =
                        unsafe { windows::Win32::UI::Shell::SHCreateMemStream(Some(b"")) };
                    let headers = windows::core::HSTRING::from(format!(
                        "Location: {rewritten}\r\nCache-Control: no-store\r\nContent-Length: 0\r\n"
                    ));
                    let response = unsafe {
                        env.CreateWebResourceResponse(
                            stream.as_ref(),
                            307,
                            w!("Temporary Redirect"),
                            PCWSTR::from_raw(headers.as_ptr()),
                        )
                    };
                    if let Ok(response) = response {
                        let _ = unsafe { args.SetResponse(&response) };
                    }
                });
            }
        }
        return;
    }

    with_app(|app| {
        let Some(tab) = app.tab_mut(tab_id) else {
            return;
        };
        tab.blocked = tab.blocked.saturating_add(1);
        app.session_blocked = app.session_blocked.saturating_add(1);
        app.settings.total_blocked = app.settings.total_blocked.saturating_add(1);
        if app.settings.total_blocked % 25 == 0 {
            let _ = app.settings.save();
        }

        let Some(env) = app.env.clone() else {
            return;
        };
        // `$redirect` / `$redirect-rule` matches serve a bundled stub resource
        // (noop script, 1x1 GIF, silent MP4, …) so pages that depend on an ad
        // SDK's existence keep working without the real ad code.
        let (status, reason, header_text, body): (i32, &str, String, Vec<u8>) =
            if let Some(redirect) = decision.redirect.as_ref() {
                (
                    200,
                    "OK",
                    format!(
                        "Content-Type: {}\r\nCache-Control: no-store\r\nContent-Length: {}\r\n",
                        redirect.content_type,
                        redirect.body.len()
                    ),
                    redirect.body.clone(),
                )
            } else {
                (
                    403,
                    "Blocked by Gloam",
                    "Content-Type: text/plain\r\nCache-Control: no-store, no-cache\r\n".into(),
                    Vec::new(),
                )
            };
        let init: Option<&[u8]> = if body.is_empty() { None } else { Some(body.as_slice()) };
        let stream: Option<IStream> =
            unsafe { windows::Win32::UI::Shell::SHCreateMemStream(init) };
        let headers = windows::core::HSTRING::from(header_text);
        let reason_wide = windows::core::HSTRING::from(reason);
        let response = unsafe {
            env.CreateWebResourceResponse(
                stream.as_ref(),
                status,
                PCWSTR::from_raw(reason_wide.as_ptr()),
                PCWSTR::from_raw(headers.as_ptr()),
            )
        };
        if let Ok(response) = response {
            let _ = unsafe { args.SetResponse(&response) };
        }
        app.invalidate_chrome();
    });
}


fn on_accelerator_key_pressed(args: &ICoreWebView2AcceleratorKeyPressedEventArgs) -> bool {
    let mut kind = COREWEBVIEW2_KEY_EVENT_KIND(-1);
    if unsafe { args.KeyEventKind(&mut kind) }.is_err() {
        return false;
    }
    if kind != COREWEBVIEW2_KEY_EVENT_KIND_KEY_DOWN && kind != COREWEBVIEW2_KEY_EVENT_KIND_SYSTEM_KEY_DOWN {
        return false;
    }
    let mut virtual_key = 0u32;
    if unsafe { args.VirtualKey(&mut virtual_key) }.is_err() {
        return false;
    }
    with_app(|app| app.handle_shortcut(virtual_key as i32)).unwrap_or(false)
}

fn resource_kind(context: COREWEBVIEW2_WEB_RESOURCE_CONTEXT) -> ResourceKind {
    if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT {
        ResourceKind::Document
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_STYLESHEET {
        ResourceKind::Stylesheet
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_IMAGE {
        ResourceKind::Image
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_MEDIA {
        ResourceKind::Media
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_FONT {
        ResourceKind::Font
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_SCRIPT {
        ResourceKind::Script
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_XML_HTTP_REQUEST {
        ResourceKind::XmlHttpRequest
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_FETCH {
        ResourceKind::Fetch
    } else if context == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_WEBSOCKET {
        ResourceKind::Websocket
    } else {
        ResourceKind::Other
    }
}

// ---------------------------------------------------------------------------
// Main window procedure
// ---------------------------------------------------------------------------

pub unsafe extern "system" fn wnd_proc(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    let is_suggest_popup = with_app(|app| app.suggest_hwnd == hwnd).unwrap_or(false);
    if is_suggest_popup {
        match msg {
            WM_MOUSEACTIVATE => return LRESULT(3), // MA_NOACTIVATE
            WM_ERASEBKGND => return LRESULT(1),
            WM_PAINT => {
                let mut ps = PAINTSTRUCT::default();
                let hdc = BeginPaint(hwnd, &mut ps);
                with_app(|app| app.paint_suggestions(hdc));
                let _ = EndPaint(hwnd, &ps);
                return LRESULT(0);
            }
            WM_MOUSEMOVE => {
                let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as i32;
                with_app(|app| app.hover_suggestion(y));
                return LRESULT(0);
            }
            WM_LBUTTONDOWN => {
                let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as i32;
                with_app(|app| {
                    if let Some(index) = app.suggest_index_at(y) {
                        app.accept_suggestion(index);
                    }
                });
                return LRESULT(0);
            }
            _ => return DefWindowProcW(hwnd, msg, wparam, lparam),
        }
    }
    match msg {
        WM_ERASEBKGND => LRESULT(1),
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            let hdc = BeginPaint(hwnd, &mut ps);
            with_app(|app| app.paint(hdc));
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        WM_SIZE => {
            with_app(|app| {
                app.hide_suggestions();
                app.resize_webviews();
                app.invalidate_chrome();
            });
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        WM_LBUTTONDOWN => {
            let x = (lparam.0 & 0xFFFF) as i16 as i32;
            let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as i32;
            let _ = SetFocus(Some(hwnd));
            let menu = with_app(|app| app.on_click(x, y)).flatten();
            if let Some(request) = menu {
                ui::show_menu(hwnd, request.x, request.y);
            }
            LRESULT(0)
        }
        WM_KEYDOWN => {
            let virtual_key = (wparam.0 as u32 & 0xFFFF) as i32;
            if with_app(|app| app.handle_shortcut(virtual_key)).unwrap_or(false) {
                return LRESULT(0);
            }
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        clipboard::WM_CLIPBOARDUPDATE => {
            with_app(|app| app.on_clipboard_update());
            LRESULT(0)
        }
        WM_GLOAM_EVENT => {
            let fatal = with_app(|app| app.drain_web_events()).flatten();
            if let Some(message) = fatal {
                show_fatal(hwnd, &message);
            }
            LRESULT(0)
        }
        WM_COMMAND => {
            let control_id = (wparam.0 & 0xFFFF) as usize;
            let notification = ((wparam.0 >> 16) & 0xFFFF) as u32;
            if control_id == EDIT_ID {
                match notification {
                    EN_SETFOCUS => {
                        with_app(|app| app.invalidate_chrome());
                    }
                    EN_KILLFOCUS => {
                        with_app(|app| {
                            app.hide_suggestions();
                            app.invalidate_chrome();
                        });
                    }
                    EN_CHANGE => {
                        with_app(|app| {
                            app.on_edit_changed();
                            app.invalidate_chrome();
                        });
                    }
                    _ => {}
                }
                return LRESULT(0);
            }
            if notification == 0 {
                with_app(|app| app.handle_menu_command(control_id as u32));
            }
            LRESULT(0)
        }
        WM_CTLCOLOREDIT => {
            // For WM_CTLCOLOREDIT the HDC arrives in wParam and the control
            // handle in lParam (some other WM_CTLCOLOR* messages swap them).
            let hdc = HDC(wparam.0 as *mut std::ffi::c_void);
            let mut brush = HBRUSH::default();
            with_app(|app| {
                let palette = app.chrome_palette();
                unsafe {
                    SetBkColor(hdc, palette.surface);
                    SetTextColor(hdc, palette.text);
                }
                brush = app.edit_brush;
            });
            if !brush.0.is_null() {
                return LRESULT(brush.0 as isize);
            }
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        WM_GETMINMAXINFO => {
            let info = lparam.0 as *mut MINMAXINFO;
            if !info.is_null() {
                let scale = with_app(|app| app.scale).unwrap_or(1.0);
                unsafe {
                    (*info).ptMinTrackSize.x = (820.0 * scale) as i32;
                    (*info).ptMinTrackSize.y = (540.0 * scale) as i32;
                }
            }
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        WM_DPICHANGED => {
            let dpi = (wparam.0 as u32 & 0xFFFF) as u32;
            if dpi > 0 {
                with_app(|app| {
                    app.scale = (dpi as f32 / 96.0).clamp(0.75, 2.0);
                    app.resize_webviews();
                    app.invalidate_chrome();
                });
            }
            let suggested = lparam.0 as *const RECT;
            if !suggested.is_null() {
                unsafe {
                    let rect = *suggested;
                    let _ = SetWindowPos(
                        hwnd,
                        None,
                        rect.left,
                        rect.top,
                        rect.right - rect.left,
                        rect.bottom - rect.top,
                        SWP_NOZORDER | SWP_NOACTIVATE,
                    );
                }
            }
            LRESULT(0)
        }
        WM_CLOSE => {
            with_app(|app| app.shutdown());
            let _ = DestroyWindow(hwnd);
            LRESULT(0)
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}