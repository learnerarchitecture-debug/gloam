//! Local-network device sync (Android -> Windows) for Gloam.
//!
//! Pairing is **one-time**: Gloam on Windows shows a 12-character pairing code
//! in Settings, the Android app calls `POST /api/v1/pair` with that code and
//! its device name once, and Windows consumes the code, returning a long-lived
//! device token. Every later `POST /api/v1/sync` or `GET /api/v1/snapshot`
//! authenticates with that device token, so the user never types the pairing
//! code again.
//!
//! Protocol v1 exchanges bookmarks and browsing history. Protocol v2 (Gloam
//! 1.4) adds `notes` (the phone's quick-note pinboard, phone-owned so
//! deletions propagate) and `vaultBlob` (an AES-256-GCM envelope encrypted
//! with the paired device token). Protocol v3 (Gloam 1.5) makes the vault
//! exchange bi-directional: Windows decrypts the phone's envelope with the
//! paired device token, merges it into its DPAPI-protected local vault, and
//! returns a fresh envelope so logins move both ways automatically. v3 also
//! adds opt-in `clipboard` and `shares` exchange. v1/v2 peers keep working;
//! absent fields default to empty.
//!
//! There is no account, no cloud relay and no outbound connection: data moves
//! directly over the LAN.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::collections::hash_map::RandomState;
use std::collections::HashSet;
use std::hash::{BuildHasher, Hash, Hasher};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, SyncSender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use sha2::Digest;
use serde_json::{json, Value};
use windows::Win32::Foundation::{HWND, LPARAM, WPARAM};
use windows::Win32::UI::WindowsAndMessaging::PostMessageW;

use crate::app::WM_GLOAM_EVENT;
use crate::crypto;
use crate::history::{self, History, HistoryEntry};
use crate::vault::Vault;
use crate::theme::{
    normalize_bookmark_url, sanitize_bookmark_title, Bookmark, Settings, MAX_BOOKMARKS,
};

pub const SYNC_PROTOCOL: u32 = 3;
pub const DEFAULT_SYNC_PORT: u16 = 47_823;
/// Length of the one-time pairing code (shown grouped as `XXXX-XXXX-XXXX`).
pub const TOKEN_LEN: usize = 12;
/// Length of a long-lived per-device token issued after pairing.
pub const DEVICE_TOKEN_LEN: usize = 32;
pub const MAX_PAIRED_DEVICES: usize = 16;
/// Request body cap. History (up to 2,000 entries), notes (up to 300 × 4,000
/// chars) and the encrypted vault blob can legitimately add up to a few MB;
/// anything larger is rejected before reading the body.
pub const MAX_BODY_BYTES: usize = 6 * 1024 * 1024;
pub const MAX_INCOMING_BOOKMARKS: usize = 256;
pub const MAX_INCOMING_HISTORY: usize = 2_000;
pub const MAX_INCOMING_NOTES: usize = 300;
pub const MAX_STORED_NOTES: usize = 300;
pub const MAX_NOTE_CHARS: usize = 4_000;
pub const MAX_NOTE_URL_CHARS: usize = 2_000;
/// Largest vault envelope accepted from a paired phone. Windows decrypts,
/// merges and re-encrypts it with the paired device token in protocol v3.
pub const MAX_VAULT_BLOB_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_INCOMING_SHARES: usize = 100;
pub const MAX_STORED_SHARES: usize = 200;
pub const MAX_SHARE_TEXT_CHARS: usize = 4_000;
pub const MAX_SHARE_URL_CHARS: usize = 2_000;
pub const MAX_SHARE_TITLE_CHARS: usize = 200;
pub const MAX_CLIPBOARD_CHARS: usize = 16_000;

const MAX_HEADER_BYTES: usize = 16 * 1024;
const TOKEN_ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
static TOKEN_COUNTER: AtomicU64 = AtomicU64::new(0);

// ---------------------------------------------------------------------------
// Wire types
// ---------------------------------------------------------------------------

/// A paired Android (or other) device. Created once by `POST /api/v1/pair`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    /// Long-lived bearer token. Stored only in this Windows profile and in
    /// the paired app's private storage; never shown in the Settings page.
    pub token: String,
    pub paired_at: u64,
    pub last_sync_at: u64,
}

impl Default for PairedDevice {
    fn default() -> Self {
        Self {
            id: String::new(),
            name: String::new(),
            token: String::new(),
            paired_at: 0,
            last_sync_at: 0,
        }
    }
}

/// Body of `POST /api/v1/pair`.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct PairRequest {
    pub protocol: u32,
    /// One-time pairing code shown in Gloam Settings (dashes optional).
    pub code: String,
    pub device_id: String,
    pub device_name: String,
}

/// A quick note (protocol v2). Mirrors Android's `NoteItem` JSON.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct SyncNote {
    pub id: String,
    pub text: String,
    /// Epoch milliseconds, set by the phone.
    pub updated_at: u64,
    pub url: String,
}

/// A link/text shared between the phone and this PC (protocol v3). Merged
/// additively by `id`; capped newest-first.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct SyncShare {
    pub id: String,
    pub text: String,
    pub url: String,
    pub title: String,
    /// Epoch milliseconds.
    pub created_at: u64,
}

/// Latest clipboard text shared over the local sync link (protocol v3).
/// Only exchanged when the user enables clipboard sync; private windows are
/// never involved and copied text never leaves the LAN.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct SyncClipboard {
    pub text: String,
    /// Epoch milliseconds set by the device that copied the text.
    pub updated_at: u64,
}

/// Body of `POST /api/v1/sync`.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct SyncPayload {
    pub protocol: u32,
    pub device_id: String,
    pub device_name: String,
    pub sent_at: u64,
    pub bookmarks: Vec<Bookmark>,
    pub history: Vec<HistoryEntry>,
    /// Protocol v2: the phone's full notes list (phone-owned; replaces the
    /// stored copy so deletions propagate). Absent in v1 bodies.
    pub notes: Vec<SyncNote>,
    /// Protocol v2+: encrypted vault envelope (AES-256-GCM + PBKDF2 envelope
    /// keyed with the paired device token). Absent when vault sync is off on
    /// the phone.
    pub vault_blob: String,
    /// Protocol v3: latest clipboard text when clipboard sync is enabled.
    pub clipboard: Option<SyncClipboard>,
    /// Protocol v3: shares known to the phone (additive merge by id).
    pub shares: Vec<SyncShare>,
}

/// Safe device details exposed to the Settings page (never the token).
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDeviceInfo {
    pub name: String,
    pub paired_at: u64,
    pub last_sync_at: u64,
}

/// Sync state embedded in the Settings page config.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncInfo {
    pub enabled: bool,
    pub running: bool,
    pub port: u16,
    pub device_name: String,
    pub urls: Vec<String>,
    /// One-time pairing code, or empty when no code is open (off, already
    /// used, or not generated yet). The UI shows the paired state instead.
    pub token_display: String,
    pub paired_devices: Vec<PairedDeviceInfo>,
    pub last_device: String,
    pub last_at: u64,
    pub last_bookmarks: u32,
    pub last_history: u32,
    pub last_notes: u32,
    /// True when this PC has vault entries or a stored envelope fallback.
    pub vault_stored: bool,
    pub vault_logins: usize,
    pub vault_profiles: usize,
    /// Protocol v3 clipboard/share sync toggles and inbox summary.
    pub clipboard_sync: bool,
    pub shares_sync: bool,
    pub clipboard_stored: bool,
    pub clipboard_preview: String,
    pub shares: Vec<SyncShare>,
    pub error: String,
}

impl SyncInfo {
    pub fn from_settings(settings: &Settings, vault: &Vault, running: bool, error: Option<&str>) -> Self {
        let enabled = settings.sync_enabled;
        let token_display = if enabled && settings.sync_token.len() == TOKEN_LEN {
            format_token(&settings.sync_token)
        } else {
            String::new()
        };
        Self {
            enabled,
            running: enabled && running,
            port: settings.sync_port,
            device_name: settings.sync_device_name.clone(),
            urls: local_urls(settings.sync_port),
            token_display,
            paired_devices: settings
                .sync_paired_devices
                .iter()
                .map(|device| PairedDeviceInfo {
                    name: device.name.clone(),
                    paired_at: device.paired_at,
                    last_sync_at: device.last_sync_at,
                })
                .collect(),
            last_device: settings.sync_last_device.clone(),
            last_at: settings.sync_last_at,
            last_bookmarks: settings.sync_last_bookmarks,
            last_history: settings.sync_last_history,
            last_notes: settings.sync_last_notes,
            vault_stored: !vault.is_empty() || !settings.sync_vault_blob.is_empty(),
            vault_logins: vault.logins.len(),
            vault_profiles: vault.profiles.len(),
            clipboard_sync: settings.sync_clipboard,
            shares_sync: settings.sync_shares_enabled,
            clipboard_stored: !settings.sync_clipboard_text.is_empty(),
            clipboard_preview: clipboard_preview(&settings.sync_clipboard_text),
            shares: settings.sync_shares.clone(),
            error: error.unwrap_or("").to_string(),
        }
    }
}

// ---------------------------------------------------------------------------
// Pairing code + network helpers
// ---------------------------------------------------------------------------

/// Uppercase alphanumerics only; removes spaces/dashes from typed codes.
pub fn normalize_token(input: &str) -> String {
    input
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_uppercase())
        .collect()
}

fn random_chars(len: usize) -> String {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let seq = TOKEN_COUNTER.fetch_add(1, Ordering::Relaxed);
    let state = RandomState::new();
    let mut bytes = Vec::with_capacity(len + 8);
    let mut round = 0u64;
    while bytes.len() < len {
        let mut hasher = state.build_hasher();
        now.hash(&mut hasher);
        std::process::id().hash(&mut hasher);
        seq.hash(&mut hasher);
        round.hash(&mut hasher);
        bytes.extend_from_slice(&hasher.finish().to_le_bytes());
        round = round.wrapping_add(1);
    }
    let mut out = String::with_capacity(len);
    for (i, byte) in bytes.iter().take(len).enumerate() {
        let idx = (*byte as usize + i * 7) % TOKEN_ALPHABET.len();
        out.push(TOKEN_ALPHABET[idx] as char);
    }
    out
}

/// Generate a 12-character one-time pairing code (60 bits).
pub fn generate_token() -> String {
    random_chars(TOKEN_LEN)
}

/// Generate a 32-character device token (160 bits) issued after pairing.
pub fn generate_device_token() -> String {
    random_chars(DEVICE_TOKEN_LEN)
}

/// Format a one-time pairing code as `ABCD-EFGH-JKLM` for display.
pub fn format_token(token: &str) -> String {
    let raw = normalize_token(token);
    if raw.len() != TOKEN_LEN {
        return raw;
    }
    format!("{}-{}-{}", &raw[0..4], &raw[4..8], &raw[8..12])
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

/// True when `provided` matches a 12-character pairing code.
pub fn token_matches(expected: &str, provided: &str) -> bool {
    let expected = normalize_token(expected);
    let provided = normalize_token(provided);
    expected.len() == TOKEN_LEN
        && provided.len() == expected.len()
        && constant_time_eq(expected.as_bytes(), provided.as_bytes())
}

/// True when `provided` matches a 32-character device token.
pub fn device_token_matches(expected: &str, provided: &str) -> bool {
    let expected = normalize_token(expected);
    let provided = normalize_token(provided);
    expected.len() == DEVICE_TOKEN_LEN
        && provided.len() == expected.len()
        && constant_time_eq(expected.as_bytes(), provided.as_bytes())
}

pub fn clean_device_name(input: &str) -> String {
    let mut text: String = input
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(48)
        .collect();
    if text.is_empty() {
        text = "Gloam PC".to_string();
    }
    text
}

pub fn clean_device_id(input: &str) -> String {
    input
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.' | ':'))
        .take(64)
        .collect()
}

pub fn default_device_name() -> String {
    let raw = std::env::var("COMPUTERNAME")
        .ok()
        .filter(|name| !name.trim().is_empty())
        .unwrap_or_else(|| "Gloam PC".to_string());
    clean_device_name(&raw)
}

/// Best-effort primary LAN IPv4 address of this PC. Connecting a UDP socket
/// sends no packets; it only asks the routing table which local address would
/// reach the outside world. Falls back to loopback when offline.
pub fn local_lan_ip() -> Option<String> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("8.8.8.8:80").ok()?;
    let addr = socket.local_addr().ok()?;
    let ip = addr.ip();
    if ip.is_loopback() || ip.is_unspecified() {
        return None;
    }
    Some(ip.to_string())
}

/// Addresses shown in Settings: the Wi-Fi/LAN address first (reachable from a
/// phone on the same network), then loopback for `adb reverse` USB sessions.
pub fn local_urls(port: u16) -> Vec<String> {
    let mut urls = Vec::new();
    if let Some(ip) = local_lan_ip() {
        urls.push(format!("http://{ip}:{port}"));
    }
    let loopback = format!("http://127.0.0.1:{port}");
    if !urls.iter().any(|u| u == &loopback) {
        urls.push(loopback);
    }
    urls
}

// ---------------------------------------------------------------------------
// Merge helpers
// ---------------------------------------------------------------------------

/// Merge incoming bookmarks into the local list. Existing bookmarks are kept;
/// duplicates (by canonical URL) and invalid URLs are skipped until the
/// `MAX_BOOKMARKS` limit is reached. Returns the number added.
pub fn merge_bookmarks(local: &mut Vec<Bookmark>, incoming: &[Bookmark]) -> usize {
    let mut seen: HashSet<String> = local.iter().map(|b| b.url.clone()).collect();
    let mut added = 0;
    for bookmark in incoming {
        if local.len() >= MAX_BOOKMARKS {
            break;
        }
        let Some(url) = normalize_bookmark_url(&bookmark.url) else {
            continue;
        };
        if !seen.insert(url.clone()) {
            continue;
        }
        let title = sanitize_bookmark_title(&bookmark.title, &url);
        local.push(Bookmark { title, url });
        added += 1;
    }
    added
}

/// Protocols accepted from peers: v1 (bookmarks + history only) and v2 (adds
/// notes + opaque vault blob). 0 is treated as "unspecified" and allowed, as
/// in v1.
fn protocol_supported(protocol: u32) -> bool {
    protocol <= SYNC_PROTOCOL
}

/// Trim/normalize one note from a phone. Mirrors Android's `NoteItem` rules:
/// id is alphanumeric with `-`/`_` (max 64), text is capped at 4,000 chars.
pub fn clean_note(raw: &SyncNote) -> Option<SyncNote> {
    let id: String = raw
        .id
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_'))
        .take(64)
        .collect();
    let text_src = raw.text.trim();
    if id.is_empty() || text_src.is_empty() {
        return None;
    }
    let text: String = text_src.chars().take(MAX_NOTE_CHARS).collect();
    let url: String = raw
        .url
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(MAX_NOTE_URL_CHARS)
        .collect();
    Some(SyncNote {
        id,
        text,
        updated_at: raw.updated_at,
        url,
    })
}

/// Clean, dedupe (newest `updatedAt` wins) and cap notes newest-first.
pub fn clean_notes(notes: &mut Vec<SyncNote>) {
    let mut by_id: std::collections::HashMap<String, SyncNote> = std::collections::HashMap::new();
    for raw in notes.iter() {
        let Some(note) = clean_note(raw) else {
            continue;
        };
        match by_id.get(&note.id) {
            Some(existing) if existing.updated_at >= note.updated_at => {}
            _ => {
                by_id.insert(note.id.clone(), note);
            }
        }
    }
    let mut merged: Vec<SyncNote> = by_id.into_values().collect();
    merged.sort_by(|a, b| {
        b.updated_at
            .cmp(&a.updated_at)
            .then_with(|| a.id.cmp(&b.id))
    });
    merged.truncate(MAX_STORED_NOTES);
    *notes = merged;
}

// ---------------------------------------------------------------------------
// Protocol v3 helpers: clipboard + shares
// ---------------------------------------------------------------------------

pub fn now_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn clipboard_preview(text: &str) -> String {
    let single: String = text
        .chars()
        .map(|c| if c == '\n' || c == '\r' || c == '\t' { ' ' } else { c })
        .filter(|c| !c.is_control())
        .take(90)
        .collect();
    single.trim().to_string()
}

/// Clean clipboard text received from a paired phone (NULs dropped, length capped).
pub fn clean_clipboard(raw: &SyncClipboard) -> SyncClipboard {
    let text: String = raw
        .text
        .chars()
        .filter(|c| *c != '\0')
        .take(MAX_CLIPBOARD_CHARS)
        .collect();
    SyncClipboard {
        text,
        updated_at: raw.updated_at,
    }
}

fn hex_of(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push_str(&format!("{byte:02x}"));
    }
    out
}

/// Clean/normalize one share. If the id is empty a deterministic id derived
/// from the content is used so duplicate shares converge across devices.
pub fn clean_share(raw: &SyncShare) -> Option<SyncShare> {
    let text: String = raw
        .text
        .trim()
        .chars()
        .filter(|c| *c != '\0')
        .take(MAX_SHARE_TEXT_CHARS)
        .collect();
    let url: String = raw
        .url
        .trim()
        .chars()
        .filter(|c| !c.is_control() && !c.is_whitespace())
        .take(MAX_SHARE_URL_CHARS)
        .collect();
    let title: String = raw
        .title
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(MAX_SHARE_TITLE_CHARS)
        .collect();
    if text.is_empty() && url.is_empty() {
        return None;
    }
    let url = if url.starts_with("http://") || url.starts_with("https://") {
        url
    } else {
        String::new()
    };
    let mut id: String = raw
        .id
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_'))
        .take(64)
        .collect();
    if id.is_empty() {
        let digest = hex_of(&sha2::Sha256::digest(format!("{url}\n{text}").as_bytes()));
        id = format!("s{}", &digest[..24.min(digest.len())]);
    }
    Some(SyncShare {
        id,
        text,
        url,
        title,
        created_at: raw.created_at,
    })
}

/// Merge incoming shares into the local list additively (dedupe by id,
/// newest `created_at` wins) and cap newest-first.
pub fn merge_shares(local: &mut Vec<SyncShare>, incoming: &[SyncShare]) {
    let mut by_id: std::collections::HashMap<String, SyncShare> = std::collections::HashMap::new();
    for raw in local.iter().chain(incoming.iter().take(MAX_INCOMING_SHARES)) {
        let Some(share) = clean_share(raw) else {
            continue;
        };
        match by_id.get(&share.id) {
            Some(existing) if existing.created_at >= share.created_at => {}
            _ => {
                by_id.insert(share.id.clone(), share);
            }
        }
    }
    let mut merged: Vec<SyncShare> = by_id.into_values().collect();
    merged.sort_by(|a, b| {
        b.created_at
            .cmp(&a.created_at)
            .then_with(|| a.id.cmp(&b.id))
    });
    merged.truncate(MAX_STORED_SHARES);
    *local = merged;
}

/// Create a new share authored on this PC with a unique id.
pub fn new_share(text: &str, url: &str, title: &str) -> Option<SyncShare> {
    let now = now_millis();
    let mut random = crypto::random_bytes(5).ok()?;
    let mut id = format!("w{now:x}");
    for byte in &random {
        id.push(char::from_digit((byte & 0x0F) as u32, 16).unwrap_or('0'));
    }
    random.clear();
    clean_share(&SyncShare {
        id,
        text: text.to_string(),
        url: url.to_string(),
        title: title.to_string(),
        created_at: now,
    })
}

// ---------------------------------------------------------------------------
// HTTP server
// ---------------------------------------------------------------------------

#[derive(Debug)]
pub struct SyncHttpReply {
    pub status: u16,
    pub body: String,
}

impl SyncHttpReply {
    pub fn json(status: u16, value: &Value) -> Self {
        Self {
            status,
            body: serde_json::to_string(value).unwrap_or_else(|_| "{}".to_string()),
        }
    }

    pub fn error(status: u16, code: &str, message: &str) -> Self {
        Self::json(
            status,
            &json!({ "ok": false, "code": code, "error": message }),
        )
    }
}

/// A validated request forwarded to the UI thread, which owns the settings
/// (pairing code + paired device tokens) and the bookmarks/history stores.
pub struct PendingRequest {
    pub method: String,
    pub path: String,
    /// Bearer token / pairing header extracted from the request, if any.
    pub auth: String,
    pub body: String,
    pub reply: SyncSender<SyncHttpReply>,
}

static SYNC_INBOX: OnceLock<Mutex<Vec<PendingRequest>>> = OnceLock::new();

fn inbox() -> &'static Mutex<Vec<PendingRequest>> {
    SYNC_INBOX.get_or_init(|| Mutex::new(Vec::new()))
}

/// Called on the UI thread from `drain_web_events`.
pub fn take_pending_requests() -> Vec<PendingRequest> {
    inbox()
        .lock()
        .map(|mut queue| std::mem::take(&mut *queue))
        .unwrap_or_default()
}

/// Running sync listener. Dropping it stops and joins the worker thread.
pub struct SyncServer {
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

impl SyncServer {
    pub fn spawn(hwnd: HWND, port: u16, version: String) -> std::io::Result<Self> {
        let listener = TcpListener::bind(("0.0.0.0", port))?;
        listener.set_nonblocking(true)?;
        let stop = Arc::new(AtomicBool::new(false));
        let thread_stop = stop.clone();
        let device_name = default_device_name();
        // HWND wraps a raw pointer and is not `Send`; carry the handle value
        // and rebuild it inside the worker. PostMessageW is thread-safe.
        let hwnd_addr = hwnd.0 as usize;
        let thread = thread::Builder::new()
            .name("gloam-sync".to_string())
            .spawn(move || {
                let hwnd = HWND(hwnd_addr as *mut std::ffi::c_void);
                server_loop(listener, hwnd, &device_name, &version, &thread_stop);
            })?;
        Ok(Self {
            stop,
            thread: Some(thread),
        })
    }
}

impl Drop for SyncServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

fn server_loop(
    listener: TcpListener,
    hwnd: HWND,
    device_name: &str,
    version: &str,
    stop: &Arc<AtomicBool>,
) {
    while !stop.load(Ordering::Relaxed) {
        match listener.accept() {
            Ok((stream, _addr)) => {
                handle_connection(stream, hwnd, device_name, version, stop);
            }
            Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                thread::sleep(Duration::from_millis(25));
            }
            Err(_) => {
                thread::sleep(Duration::from_millis(50));
            }
        }
    }
}

#[derive(Debug)]
struct HttpError {
    status: u16,
    code: &'static str,
    message: &'static str,
}

impl HttpError {
    fn new(status: u16, code: &'static str, message: &'static str) -> Self {
        Self {
            status,
            code,
            message,
        }
    }
}

#[derive(Debug)]
struct HttpRequest {
    method: String,
    path: String,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
}

impl HttpRequest {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(key, _)| key == name)
            .map(|(_, value)| value.as_str())
    }

    /// Extract a device token from `X-Gloam-Device-Token`, `X-Gloam-Pairing`
    /// or `Authorization: Bearer ...`.
    fn auth_token(&self) -> String {
        if let Some(value) = self.header("x-gloam-device-token") {
            return value.trim().to_string();
        }
        if let Some(value) = self.header("x-gloam-pairing") {
            return value.trim().to_string();
        }
        if let Some(value) = self.header("authorization") {
            let trimmed = value.trim();
            if trimmed.len() >= 7 && trimmed[..7].eq_ignore_ascii_case("bearer ") {
                return trimmed[7..].trim().to_string();
            }
            return trimmed.to_string();
        }
        String::new()
    }
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|window| window == b"\r\n\r\n")
}

fn read_request(stream: &mut TcpStream) -> Result<HttpRequest, HttpError> {
    let mut buf = Vec::with_capacity(4096);
    let mut chunk = [0u8; 4096];
    let head_end = loop {
        if let Some(pos) = find_header_end(&buf) {
            break pos;
        }
        if buf.len() > MAX_HEADER_BYTES {
            return Err(HttpError::new(431, "headers_too_large", "Request headers are too large"));
        }
        match stream.read(&mut chunk) {
            Ok(0) => return Err(HttpError::new(400, "bad_request", "Incomplete request")),
            Ok(n) => buf.extend_from_slice(&chunk[..n]),
            Err(err)
                if matches!(
                    err.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                return Err(HttpError::new(408, "timeout", "Request timed out"));
            }
            Err(_) => return Err(HttpError::new(400, "bad_request", "Could not read request")),
        }
    };

    let head = String::from_utf8_lossy(&buf[..head_end]);
    let mut lines = head.split("\r\n");
    let request_line = lines
        .next()
        .ok_or_else(|| HttpError::new(400, "bad_request", "Missing request line"))?;
    let mut parts = request_line.split_whitespace();
    let method = parts
        .next()
        .ok_or_else(|| HttpError::new(400, "bad_request", "Missing HTTP method"))?
        .to_ascii_uppercase();
    let target = parts
        .next()
        .ok_or_else(|| HttpError::new(400, "bad_request", "Missing request target"))?;
    let path = target.split(['?', '#']).next().unwrap_or("/").to_string();
    if !path.starts_with('/') {
        return Err(HttpError::new(400, "bad_request", "Unsupported request target"));
    }

    let mut headers = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        let Some((name, value)) = line.split_once(':') else {
            return Err(HttpError::new(400, "bad_request", "Malformed header"));
        };
        headers.push((name.trim().to_ascii_lowercase(), value.trim().to_string()));
    }

    let content_length = match headers.iter().find(|(key, _)| key == "content-length") {
        Some((_, value)) => value
            .parse::<usize>()
            .map_err(|_| HttpError::new(400, "bad_request", "Invalid Content-Length"))?,
        None => 0,
    };
    if content_length > MAX_BODY_BYTES {
        return Err(HttpError::new(413, "too_large", "Request body is too large"));
    }

    let mut body = buf[head_end + 4..].to_vec();
    if body.len() > content_length {
        body.truncate(content_length);
    }
    while body.len() < content_length {
        let remaining = content_length - body.len();
        let mut temp = vec![0u8; remaining.min(8192)];
        match stream.read(&mut temp) {
            Ok(0) => return Err(HttpError::new(400, "bad_request", "Incomplete request body")),
            Ok(n) => body.extend_from_slice(&temp[..n]),
            Err(err)
                if matches!(
                    err.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                return Err(HttpError::new(408, "timeout", "Request body timed out"));
            }
            Err(_) => return Err(HttpError::new(400, "bad_request", "Could not read body")),
        }
    }

    Ok(HttpRequest {
        method,
        path,
        headers,
        body,
    })
}

fn handle_connection(
    mut stream: TcpStream,
    hwnd: HWND,
    device_name: &str,
    version: &str,
    stop: &Arc<AtomicBool>,
) {
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
    let reply = match read_request(&mut stream) {
        Ok(request) => route_request(request, hwnd, device_name, version, stop),
        Err(err) => SyncHttpReply::error(err.status, err.code, err.message),
    };
    write_reply(&mut stream, &reply);
}

fn route_request(
    req: HttpRequest,
    hwnd: HWND,
    device_name: &str,
    version: &str,
    stop: &Arc<AtomicBool>,
) -> SyncHttpReply {
    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/api/v1/ping") => {
            return SyncHttpReply::json(
                200,
                &json!({
                    "ok": true,
                    "app": "Gloam",
                    "protocol": SYNC_PROTOCOL,
                    "version": version,
                    "deviceName": device_name,
                    "serverTime": history::now_unix(),
                }),
            );
        }
        ("POST", "/api/v1/pair") | ("GET", "/api/v1/snapshot") | ("POST", "/api/v1/sync") => {}
        (_, "/api/v1/pair") | (_, "/api/v1/snapshot") | (_, "/api/v1/sync") => {
            return SyncHttpReply::error(405, "method_not_allowed", "Method not allowed");
        }
        _ => return SyncHttpReply::error(404, "not_found", "Unknown sync endpoint"),
    }

    let auth = req.auth_token();
    let body = if req.method == "POST" {
        match String::from_utf8(req.body) {
            Ok(text) => text,
            Err(_) => return SyncHttpReply::error(400, "bad_request", "Body must be UTF-8 JSON"),
        }
    } else {
        String::new()
    };
    forward_to_ui(hwnd, &req.method, &req.path, auth, body, stop)
}

fn forward_to_ui(
    hwnd: HWND,
    method: &str,
    path: &str,
    auth: String,
    body: String,
    stop: &Arc<AtomicBool>,
) -> SyncHttpReply {
    let (tx, rx) = mpsc::sync_channel(1);
    let Ok(mut queue) = inbox().lock() else {
        return SyncHttpReply::error(500, "internal", "Sync queue is unavailable");
    };
    queue.push(PendingRequest {
        method: method.to_string(),
        path: path.to_string(),
        auth,
        body,
        reply: tx,
    });
    drop(queue);

    if unsafe { PostMessageW(Some(hwnd), WM_GLOAM_EVENT, WPARAM(0), LPARAM(0)) }.is_err() {
        return SyncHttpReply::error(503, "unavailable", "Gloam is closing");
    }

    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        if stop.load(Ordering::Relaxed) {
            return SyncHttpReply::error(503, "stopping", "Sync server is stopping");
        }
        match rx.recv_timeout(Duration::from_millis(100)) {
            Ok(reply) => return reply,
            Err(mpsc::RecvTimeoutError::Timeout) => {
                if Instant::now() >= deadline {
                    return SyncHttpReply::error(504, "timeout", "Gloam did not answer in time");
                }
            }
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                return SyncHttpReply::error(500, "internal", "Sync request was dropped");
            }
        }
    }
}

fn reason_phrase(status: u16) -> &'static str {
    match status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        404 => "Not Found",
        405 => "Method Not Allowed",
        408 => "Request Timeout",
        409 => "Conflict",
        413 => "Payload Too Large",
        431 => "Request Header Fields Too Large",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
        504 => "Gateway Timeout",
        _ => "Error",
    }
}

fn write_reply(stream: &mut TcpStream, reply: &SyncHttpReply) {
    let head = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n",
        reply.status,
        reason_phrase(reply.status),
        reply.body.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(reply.body.as_bytes());
    let _ = stream.flush();
}

// ---------------------------------------------------------------------------
// Pairing + authentication (runs on the UI thread)
// ---------------------------------------------------------------------------

fn device_index_for_token(settings: &Settings, provided: &str) -> Option<usize> {
    if normalize_token(provided).len() != DEVICE_TOKEN_LEN {
        return None;
    }
    settings
        .sync_paired_devices
        .iter()
        .position(|device| device_token_matches(&device.token, provided))
}

/// One-time pairing: validate the code from Settings, register the Android
/// device, issue its long-lived token and consume the pairing code so it can
/// never be used again. Returns the JSON response or an HTTP error tuple.
pub fn pair_device(
    request: &PairRequest,
    settings: &mut Settings,
    version: &str,
) -> Result<Value, (u16, &'static str, String)> {
    if !protocol_supported(request.protocol) {
        return Err((
            400,
            "unsupported_protocol",
            format!(
                "Unsupported sync protocol {} (supported: 1-{})",
                request.protocol, SYNC_PROTOCOL
            ),
        ));
    }
    if settings.sync_token.len() != TOKEN_LEN || !token_matches(&settings.sync_token, &request.code) {
        return Err((
            401,
            "invalid_pairing_code",
            "Pairing code is incorrect or has already been used. Generate a new code in Gloam on Windows."
                .to_string(),
        ));
    }
    let device_id = clean_device_id(&request.device_id);
    if device_id.is_empty() {
        return Err((400, "missing_device_id", "deviceId is required".to_string()));
    }
    let device_name = if request.device_name.trim().is_empty() {
        "Android device".to_string()
    } else {
        clean_device_name(&request.device_name)
    };
    let already_paired = settings.sync_paired_devices.iter().any(|d| d.id == device_id);
    if !already_paired && settings.sync_paired_devices.len() >= MAX_PAIRED_DEVICES {
        return Err((
            409,
            "too_many_devices",
            format!("Pairing limit reached ({MAX_PAIRED_DEVICES}). Forget devices in Gloam Settings first."),
        ));
    }
    let token = generate_device_token();
    let now = history::now_unix();
    settings.sync_paired_devices.retain(|d| d.id != device_id);
    settings.sync_paired_devices.push(PairedDevice {
        id: device_id.clone(),
        name: device_name.clone(),
        token: token.clone(),
        paired_at: now,
        last_sync_at: 0,
    });
    // Consume the one-time code.
    settings.sync_token.clear();
    Ok(json!({
        "ok": true,
        "paired": true,
        "protocol": SYNC_PROTOCOL,
        "app": "Gloam",
        "version": version,
        "deviceId": device_id,
        "deviceName": device_name,
        "serverName": settings.sync_device_name,
        "deviceToken": token,
        "pairedAt": now,
        "serverTime": now,
    }))
}

fn auth_error() -> (u16, &'static str, String) {
    (
        401,
        "not_paired",
        "This device is not paired. Pair once with the code shown in Gloam on Windows, or generate a new code if needed."
            .to_string(),
    )
}

/// Build the response for `GET /api/v1/snapshot`. Marks the paired device's
/// last-sync timestamp when `touch` is true. In protocol v3 the local vault is
/// encrypted with the requesting device's token so a freshly paired phone can
/// pull Windows logins immediately.
pub fn snapshot_response(
    auth: &str,
    settings: &mut Settings,
    history: &History,
    vault: &Vault,
    version: &str,
    touch: bool,
) -> Result<Value, (u16, &'static str, String)> {
    let Some(index) = device_index_for_token(settings, auth) else {
        return Err(auth_error());
    };
    let device_token = settings.sync_paired_devices[index].token.clone();
    let now = history::now_unix();
    if touch {
        settings.sync_paired_devices[index].last_sync_at = now;
    }
    let vault_blob = if !vault.is_empty() {
        crypto::encrypt_envelope(&vault.to_json(), &device_token, crypto::DEFAULT_ITERATIONS)
            .unwrap_or_default()
    } else {
        settings.sync_vault_blob.clone()
    };
    let clipboard = if settings.sync_clipboard {
        json!({
            "text": settings.sync_clipboard_text,
            "updatedAt": settings.sync_clipboard_at,
        })
    } else {
        json!({ "text": "", "updatedAt": 0 })
    };
    let shares = if settings.sync_shares_enabled {
        settings.sync_shares.clone()
    } else {
        Vec::new()
    };
    Ok(json!({
        "ok": true,
        "protocol": SYNC_PROTOCOL,
        "app": "Gloam",
        "version": version,
        "deviceName": settings.sync_device_name,
        "serverTime": now,
        "bookmarks": settings.bookmarks,
        "history": history.entries(),
        "historyTotal": history.len(),
        "notes": settings.sync_notes,
        "vaultBlob": vault_blob,
        "clipboard": clipboard,
        "shares": shares,
        "settings": {
            "clipboardSync": settings.sync_clipboard,
            "sharesSync": settings.sync_shares_enabled,
        },
    }))
}

/// Authenticate a paired device and merge a `/api/v1/sync` payload into the
/// local bookmarks, history, notes, vault, clipboard mirror and share list.
/// Returns the merged snapshot plus counts.
pub fn sync_response(
    auth: &str,
    payload: &SyncPayload,
    settings: &mut Settings,
    history: &mut History,
    vault: &mut Vault,
    version: &str,
) -> Result<Value, (u16, &'static str, String)> {
    let Some(index) = device_index_for_token(settings, auth) else {
        return Err(auth_error());
    };
    if !protocol_supported(payload.protocol) {
        return Err((
            400,
            "unsupported_protocol",
            format!(
                "Unsupported sync protocol {} (supported: 1-{})",
                payload.protocol, SYNC_PROTOCOL
            ),
        ));
    }
    if payload.notes.len() > MAX_INCOMING_NOTES {
        return Err((
            400,
            "too_many_notes",
            format!("At most {MAX_INCOMING_NOTES} notes per sync"),
        ));
    }
    if payload.vault_blob.len() > MAX_VAULT_BLOB_BYTES {
        return Err((
            413,
            "vault_too_large",
            format!("Vault payload exceeds {MAX_VAULT_BLOB_BYTES} bytes"),
        ));
    }
    if payload.bookmarks.len() > MAX_INCOMING_BOOKMARKS {
        return Err((
            400,
            "too_many_bookmarks",
            format!("At most {MAX_INCOMING_BOOKMARKS} bookmarks per sync"),
        ));
    }
    if payload.history.len() > MAX_INCOMING_HISTORY {
        return Err((
            400,
            "too_much_history",
            format!("At most {MAX_INCOMING_HISTORY} history entries per sync"),
        ));
    }
    if payload.shares.len() > MAX_INCOMING_SHARES {
        return Err((
            400,
            "too_many_shares",
            format!("At most {MAX_INCOMING_SHARES} shares per sync"),
        ));
    }
    // Capture the authenticated device before normalize() runs so cleanup
    // cannot shift list indexes; the token itself is never logged or echoed.
    let device_id = settings.sync_paired_devices[index].id.clone();
    let device_token = settings.sync_paired_devices[index].token.clone();
    let stored_name = settings.sync_paired_devices[index].name.clone();
    let added_bookmarks = merge_bookmarks(&mut settings.bookmarks, &payload.bookmarks);

    // Protocol v2: the phone's note list is authoritative for the pinboard.
    // Replacing it (rather than unioning) means a note deleted on the phone
    // disappears here and is not echoed back to be resurrected. v1 phones
    // never send `notes`, so their stored pinboard is left untouched.
    let mut notes_added = 0usize;
    let mut notes_updated = 0usize;
    if payload.protocol >= 2 {
        let mut incoming_notes = payload.notes.clone();
        clean_notes(&mut incoming_notes);
        for note in &incoming_notes {
            match settings.sync_notes.iter().find(|existing| existing.id == note.id) {
                None => notes_added += 1,
                Some(existing)
                    if existing.text != note.text
                        || existing.url != note.url
                        || existing.updated_at != note.updated_at =>
                {
                    notes_updated += 1;
                }
                Some(_) => {}
            }
        }
        settings.sync_notes = incoming_notes;
    }

    // Protocol v3 vault exchange: decrypt with the paired device token, merge
    // into the local DPAPI vault, and answer with a fresh envelope containing
    // the merged vault so logins move both ways. v2 peers use the same
    // envelope format, so they benefit too; if an old v2 envelope cannot be
    // opened it is stored and echoed verbatim as before.
    let mut added_vault_logins = 0usize;
    let mut added_vault_profiles = 0usize;
    let mut vault_envelope = String::new();
    let received_vault = !payload.vault_blob.trim().is_empty();
    if payload.protocol >= 2 {
        if received_vault {
            let incoming_blob = payload.vault_blob.trim();
            if let Some(plain) = crypto::decrypt_envelope(incoming_blob, &device_token) {
                let (logins, profiles) = vault.merge_json(&plain);
                added_vault_logins = logins;
                added_vault_profiles = profiles;
                // Clear any legacy opaque fallback now that we can read the vault.
                settings.sync_vault_blob.clear();
                vault_envelope = crypto::encrypt_envelope(
                    &vault.to_json(),
                    &device_token,
                    crypto::DEFAULT_ITERATIONS,
                )
                .unwrap_or_default();
            } else if payload.protocol >= 3 {
                return Err((
                    400,
                    "vault_unreadable",
                    "The encrypted vault could not be opened with this paired device token. Re-pair the phone if Gloam was reset on either device.".to_string(),
                ));
            } else {
                settings.sync_vault_blob = incoming_blob.to_string();
                vault_envelope = incoming_blob.to_string();
            }
        } else if !settings.sync_vault_blob.is_empty() {
            vault_envelope = settings.sync_vault_blob.clone();
        }
    }

    // Protocol v3 clipboard exchange: last-writer-wins by millisecond stamp.
    // Only exchanged when clipboard sync is enabled on this PC.
    let mut clipboard = SyncClipboard::default();
    if settings.sync_clipboard {
        if let Some(raw) = &payload.clipboard {
            let incoming = clean_clipboard(raw);
            if !incoming.text.is_empty() {
                let newer = incoming.updated_at >= settings.sync_clipboard_at;
                let changed = incoming.text != settings.sync_clipboard_text;
                if changed && (newer || settings.sync_clipboard_text.is_empty()) {
                    settings.sync_clipboard_text = incoming.text;
                    settings.sync_clipboard_at = incoming.updated_at.max(1);
                }
            }
        }
        clipboard = SyncClipboard {
            text: settings.sync_clipboard_text.clone(),
            updated_at: settings.sync_clipboard_at,
        };
    }

    // Protocol v3 shares: additive merge by id (newest created_at wins).
    let mut shares_added = 0usize;
    if settings.sync_shares_enabled {
        let before: HashSet<String> = settings.sync_shares.iter().map(|s| s.id.clone()).collect();
        merge_shares(&mut settings.sync_shares, &payload.shares);
        shares_added = settings
            .sync_shares
            .iter()
            .filter(|share| !before.contains(&share.id))
            .count();
    }
    let shares_response = if settings.sync_shares_enabled {
        settings.sync_shares.clone()
    } else {
        Vec::new()
    };

    settings.normalize();
    let notes_count = settings.sync_notes.len();
    let added_history = history.merge_entries(&payload.history);
    let now = history::now_unix();
    let device_name = if stored_name.trim().is_empty() {
        if payload.device_name.trim().is_empty() {
            "Android device".to_string()
        } else {
            clean_device_name(&payload.device_name)
        }
    } else {
        stored_name
    };
    if let Some(device) = settings.sync_paired_devices.iter_mut().find(|d| d.id == device_id) {
        device.last_sync_at = now;
    }
    settings.sync_last_device = device_name.clone();
    settings.sync_last_at = now;
    settings.sync_last_bookmarks = added_bookmarks.min(u32::MAX as usize) as u32;
    settings.sync_last_history = added_history.min(u32::MAX as usize) as u32;
    settings.sync_last_notes = (notes_added + notes_updated).min(u32::MAX as usize) as u32;
    settings.sync_last_shares = shares_added.min(u32::MAX as usize) as u32;
    Ok(json!({
        "ok": true,
        "paired": true,
        "protocol": SYNC_PROTOCOL,
        "app": "Gloam",
        "version": version,
        "deviceName": settings.sync_device_name,
        "serverTime": now,
        "received": {
            "bookmarks": payload.bookmarks.len(),
            "history": payload.history.len(),
            "notes": payload.notes.len(),
            "vault": received_vault,
            "clipboard": settings.sync_clipboard
                && payload
                    .clipboard
                    .as_ref()
                    .map(|c| !c.text.is_empty())
                    .unwrap_or(false),
            "shares": payload.shares.len(),
            "device": device_name,
        },
        "added": {
            "bookmarks": added_bookmarks,
            "history": added_history,
            "notes": notes_added,
            "notesUpdated": notes_updated,
            "notesStored": notes_count,
            "vaultLogins": added_vault_logins,
            "vaultProfiles": added_vault_profiles,
            "shares": shares_added,
        },
        "bookmarks": settings.bookmarks,
        "history": history.entries(),
        "historyTotal": history.len(),
        "notes": settings.sync_notes,
        "vaultBlob": vault_envelope,
        "clipboard": clipboard,
        "shares": shares_response,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vault::VaultLogin;

    #[test]
    fn tokens_format_and_match_case_insensitively() {
        let token = generate_token();
        assert_eq!(token.len(), TOKEN_LEN);
        assert!(token.chars().all(|c| TOKEN_ALPHABET.contains(&(c as u8))));
        let display = format_token(&token);
        assert_eq!(display.len(), 14);
        assert!(token_matches(&token, &display));
        assert!(token_matches(&display, &token.to_lowercase()));
        assert!(!token_matches(&token, "AAAA-BBBB-CCCC"));
        assert!(!token_matches(&token, ""));
        assert_eq!(format_token("bad"), "BAD");

        let device = generate_device_token();
        assert_eq!(device.len(), DEVICE_TOKEN_LEN);
        assert!(device_token_matches(&device, &device.to_lowercase()));
        assert!(!device_token_matches(&device, &token));
    }

    #[test]
    fn generated_tokens_do_not_repeat() {
        let first = generate_token();
        let second = generate_token();
        assert_ne!(first, second);
        let device_a = generate_device_token();
        let device_b = generate_device_token();
        assert_ne!(device_a, device_b);
    }

    #[test]
    fn merge_bookmarks_dedupes_normalizes_and_caps() {
        let mut local = vec![Bookmark {
            title: "ArchDaily".into(),
            url: "https://www.archdaily.com/".into(),
        }];
        let incoming = vec![
            Bookmark {
                title: "Duplicate".into(),
                url: "https://www.archdaily.com".into(),
            },
            Bookmark {
                title: "Dezeen".into(),
                url: "dezeen.com".into(),
            },
            Bookmark {
                title: "Bad".into(),
                url: "javascript:alert(1)".into(),
            },
            Bookmark {
                title: "".into(),
                url: "https://example.com/".into(),
            },
        ];
        let added = merge_bookmarks(&mut local, &incoming);
        assert_eq!(added, 2);
        assert_eq!(local.len(), 3);
        assert_eq!(local[1].url, "https://dezeen.com/");
        assert_eq!(local[2].title, "example.com");

        let many: Vec<Bookmark> = (0..100)
            .map(|i| Bookmark {
                title: format!("Site {i}"),
                url: format!("https://site{i}.example/"),
            })
            .collect();
        merge_bookmarks(&mut local, &many);
        assert_eq!(local.len(), MAX_BOOKMARKS);
    }

    fn enabled_settings() -> Settings {
        let mut settings = Settings::default();
        settings.normalize();
        settings.sync_enabled = true;
        settings.sync_token = generate_token();
        settings
    }

    #[test]
    fn pairing_is_one_time_and_returns_reusable_device_token() {
        let mut settings = enabled_settings();
        let code = settings.sync_token.clone();
        let request = PairRequest {
            protocol: 1,
            code: format_token(&code),
            device_id: "phone-1".into(),
            device_name: "Pixel 8".into(),
        };
        let response = pair_device(&request, &mut settings, "1.1.0").unwrap();
        assert_eq!(response["ok"], true);
        assert_eq!(response["paired"], true);
        assert_eq!(response["serverName"], settings.sync_device_name);
        let device_token = response["deviceToken"].as_str().unwrap().to_string();
        assert_eq!(device_token.len(), DEVICE_TOKEN_LEN);
        assert!(settings.sync_token.is_empty(), "pairing code must be consumed");
        assert_eq!(settings.sync_paired_devices.len(), 1);
        assert_eq!(settings.sync_paired_devices[0].name, "Pixel 8");

        // Reusing the same one-time code fails.
        let second = pair_device(&request, &mut settings, "1.1.0");
        assert_eq!(second.unwrap_err().1, "invalid_pairing_code");

        // The device token works for snapshot and sync without any pairing code.
        let snapshot = snapshot_response(&device_token, &mut settings, &History::new(10), &Vault::default(), "1.1.0", true).unwrap();
        assert_eq!(snapshot["ok"], true);
        assert!(!settings.sync_token.is_empty() || settings.sync_paired_devices[0].last_sync_at > 0);
        assert!(snapshot_response("WRONG", &mut settings, &History::new(10), &Vault::default(), "1.1.0", false).is_err());
    }

    #[test]
    fn re_pairing_same_device_rotates_token_and_new_code_works_for_other_device() {
        let mut settings = enabled_settings();
        let first = PairRequest {
            protocol: 1,
            code: settings.sync_token.clone(),
            device_id: "phone-1".into(),
            device_name: "Phone One".into(),
        };
        let old_token = pair_device(&first, &mut settings, "1.1.0").unwrap()["deviceToken"]
            .as_str()
            .unwrap()
            .to_string();

        // Generate a new one-time code for a second device.
        settings.sync_token = generate_token();
        let second = PairRequest {
            protocol: 1,
            code: settings.sync_token.clone(),
            device_id: "phone-2".into(),
            device_name: "Phone Two".into(),
        };
        pair_device(&second, &mut settings, "1.1.0").unwrap();
        assert_eq!(settings.sync_paired_devices.len(), 2);

        // Re-pair phone one with another fresh code; old token must stop working.
        settings.sync_token = generate_token();
        let again = PairRequest {
            protocol: 1,
            code: settings.sync_token.clone(),
            device_id: "phone-1".into(),
            device_name: "Phone One Renamed".into(),
        };
        let new_token = pair_device(&again, &mut settings, "1.1.0").unwrap()["deviceToken"]
            .as_str()
            .unwrap()
            .to_string();
        assert_ne!(old_token, new_token);
        assert_eq!(settings.sync_paired_devices.len(), 2);
        assert!(snapshot_response(&old_token, &mut settings, &History::new(10), &Vault::default(), "1.1.0", false).is_err());
        assert!(snapshot_response(&new_token, &mut settings, &History::new(10), &Vault::default(), "1.1.0", false).is_ok());
    }

    #[test]
    fn wrong_or_expired_pairing_code_is_rejected() {
        let mut settings = enabled_settings();
        let saved = settings.sync_token.clone();
        let bad = PairRequest {
            protocol: 1,
            code: "AAAA-BBBB-CCCC".into(),
            device_id: "phone-1".into(),
            device_name: "Pixel".into(),
        };
        assert_eq!(pair_device(&bad, &mut settings, "1.1.0").unwrap_err().1, "invalid_pairing_code");
        assert_eq!(settings.sync_token, saved);
        assert!(settings.sync_paired_devices.is_empty());

        settings.sync_token.clear();
        let mut request = bad;
        request.code = saved;
        assert_eq!(pair_device(&request, &mut settings, "1.1.0").unwrap_err().1, "invalid_pairing_code");
    }

    #[test]
    fn sync_merges_history_and_bookmarks_for_paired_device() {
        let mut settings = enabled_settings();
        let pair = PairRequest {
            protocol: 1,
            code: settings.sync_token.clone(),
            device_id: "phone-1".into(),
            device_name: "Pixel 8".into(),
        };
        let token = pair_device(&pair, &mut settings, "1.1.0").unwrap()["deviceToken"]
            .as_str()
            .unwrap()
            .to_string();
        let mut history = History::new(10);
        history.record("https://local.example/", "Local", 100);
        let payload = SyncPayload {
            protocol: 1,
            device_id: "phone-1".into(),
            device_name: "Pixel 8".into(),
            sent_at: 1,
            bookmarks: vec![Bookmark {
                title: "Phone Bookmark".into(),
                url: "https://phone.example/".into(),
            }],
            history: vec![
                HistoryEntry {
                    url: "https://phone.example/page".into(),
                    title: "Phone page".into(),
                    visited_at: 200,
                },
                HistoryEntry {
                    url: "https://local.example/".into(),
                    title: "Local newer".into(),
                    visited_at: 300,
                },
                HistoryEntry {
                    url: "javascript:alert(1)".into(),
                    title: "Bad".into(),
                    visited_at: 400,
                },
            ],
            notes: Vec::new(),
            vault_blob: String::new(),
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &payload, &mut settings, &mut history, &mut Vault::default(), "1.1.0").unwrap();
        assert_eq!(value["ok"], true);
        assert_eq!(value["added"]["bookmarks"], 1);
        assert_eq!(value["added"]["history"], 1);
        assert_eq!(settings.sync_last_device, "Pixel 8");
        assert_eq!(settings.sync_last_bookmarks, 1);
        assert_eq!(settings.sync_last_history, 1);
        assert!(settings.sync_paired_devices[0].last_sync_at > 0);
        assert_eq!(history.len(), 2);
        assert_eq!(history.entries()[0].url, "https://local.example/");
        assert_eq!(history.entries()[0].title, "Local newer");
        assert!(settings.bookmarks.iter().any(|b| b.url == "https://phone.example/"));
        assert!(settings.sync_enabled);

        // Unpaired token cannot sync.
        let err = sync_response("NOPE", &payload, &mut settings, &mut history, &mut Vault::default(), "1.1.0").unwrap_err();
        assert_eq!(err.1, "not_paired");
    }

    #[test]
    fn sync_rejects_wrong_protocol_and_oversized_lists() {
        let mut settings = enabled_settings();
        let pair = PairRequest {
            protocol: 1,
            code: settings.sync_token.clone(),
            device_id: "phone-1".into(),
            device_name: "Pixel".into(),
        };
        let token = pair_device(&pair, &mut settings, "1.1.0").unwrap()["deviceToken"]
            .as_str()
            .unwrap()
            .to_string();
        let mut history = History::new(10);
        let bad_protocol = SyncPayload {
            protocol: SYNC_PROTOCOL + 1,
            ..SyncPayload::default()
        };
        assert!(sync_response(&token, &bad_protocol, &mut settings, &mut history, &mut Vault::default(), "1.1.0").is_err());
        let bad_pair = PairRequest {
            protocol: SYNC_PROTOCOL + 1,
            code: generate_token(),
            device_id: "phone-x".into(),
            device_name: "Future Phone".into(),
        };
        assert_eq!(
            pair_device(&bad_pair, &mut settings, "1.1.0").unwrap_err().1,
            "unsupported_protocol"
        );

        let too_many = SyncPayload {
            protocol: 1,
            bookmarks: vec![
                Bookmark {
                    title: "x".into(),
                    url: "https://x.example/".into(),
                };
                MAX_INCOMING_BOOKMARKS + 1
            ],
            ..SyncPayload::default()
        };
        assert!(sync_response(&token, &too_many, &mut settings, &mut history, &mut Vault::default(), "1.1.0").is_err());
    }

    fn paired_settings() -> (Settings, String) {
        let mut settings = enabled_settings();
        let pair = PairRequest {
            protocol: SYNC_PROTOCOL,
            code: settings.sync_token.clone(),
            device_id: "phone-1".into(),
            device_name: "Pixel 8".into(),
        };
        let token = pair_device(&pair, &mut settings, "1.4.0").unwrap()["deviceToken"]
            .as_str()
            .unwrap()
            .to_string();
        (settings, token)
    }

    #[test]
    fn protocol_v2_notes_and_vault_blob_round_trip() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);

        // A v1 peer (older Android app) omits notes/vault: the stored pinboard
        // must be left untouched while the response still carries it.
        settings.sync_notes = vec![SyncNote {
            id: "keep".into(),
            text: "Existing note".into(),
            updated_at: 1,
            url: String::new(),
        }];
        let v1 = SyncPayload {
            protocol: 1,
            ..SyncPayload::default()
        };
        let v1_value = sync_response(&token, &v1, &mut settings, &mut history, &mut Vault::default(), "1.4.0").unwrap();
        assert_eq!(settings.sync_notes.len(), 1);
        assert_eq!(v1_value["ok"], true);
        assert_eq!(v1_value["notes"][0]["id"], "keep");
        assert_eq!(v1_value["received"]["vault"], false);

        // A v2 push replaces the phone-owned note list (cleaned, newest first)
        // and stores the opaque vault envelope verbatim.
        let vault = r#"{"v":1,"kdf":"pbkdf2-sha256","iter":120000,"salt":"c2FsdA==","iv":"aXY=","ct":"Y3Q="}"#;
        let v2 = SyncPayload {
            protocol: 2,
            notes: vec![
                SyncNote {
                    id: "n1".into(),
                    text: "  First note  ".into(),
                    updated_at: 200,
                    url: "https://example.com/article".into(),
                },
                SyncNote {
                    id: "n2".into(),
                    text: "Second stale".into(),
                    updated_at: 100,
                    url: String::new(),
                },
                SyncNote {
                    id: "n2".into(),
                    text: "Second newer".into(),
                    updated_at: 150,
                    url: String::new(),
                },
                SyncNote {
                    id: "bad id!!".into(),
                    text: "Cleaned id".into(),
                    updated_at: 50,
                    url: String::new(),
                },
                SyncNote {
                    id: "   ".into(),
                    text: "No id".into(),
                    updated_at: 10,
                    url: String::new(),
                },
            ],
            vault_blob: vault.to_string(),
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &v2, &mut settings, &mut history, &mut Vault::default(), "1.4.0").unwrap();
        assert_eq!(value["ok"], true);
        assert_eq!(settings.sync_notes.len(), 3);
        assert_eq!(settings.sync_notes[0].id, "n1");
        assert_eq!(settings.sync_notes[0].text, "First note");
        assert_eq!(settings.sync_notes[1].id, "n2");
        assert_eq!(settings.sync_notes[1].text, "Second newer");
        assert!(settings.sync_notes.iter().any(|n| n.id == "badid"));
        assert_eq!(settings.sync_vault_blob, vault);
        assert_eq!(value["notes"].as_array().unwrap().len(), 3);
        assert_eq!(value["vaultBlob"], vault);
        assert_eq!(value["added"]["notes"], 3);
        assert_eq!(value["added"]["notesUpdated"], 0);
        assert_eq!(value["received"]["notes"], 5);
        assert_eq!(value["received"]["vault"], true);
        assert_eq!(value["received"]["device"], "Pixel 8");
        assert_eq!(settings.sync_last_notes, 3);
        assert_eq!(value["protocol"], SYNC_PROTOCOL);

        // Snapshot exposes the stored notes and blob for pairing/pull.
        let snap = snapshot_response(&token, &mut settings, &history, &Vault::default(), "1.4.0", false).unwrap();
        assert_eq!(snap["notes"].as_array().unwrap().len(), 3);
        assert_eq!(snap["vaultBlob"], vault);

        // Deletion on the phone propagates: the next v2 push is authoritative.
        let after_delete = SyncPayload {
            protocol: 2,
            notes: vec![settings.sync_notes[0].clone()],
            vault_blob: String::new(),
            ..SyncPayload::default()
        };
        let value2 =
            sync_response(&token, &after_delete, &mut settings, &mut history, &mut Vault::default(), "1.4.0").unwrap();
        assert_eq!(settings.sync_notes.len(), 1);
        assert_eq!(value2["notes"].as_array().unwrap().len(), 1);
        assert_eq!(value2["added"]["notes"], 0);
        // An absent/empty vaultBlob (vault sync toggled off) keeps the old one.
        assert_eq!(settings.sync_vault_blob, vault);
    }

    #[test]
    fn protocol_v2_rejects_oversized_notes_and_vault() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);

        let too_many_notes = SyncPayload {
            protocol: 2,
            notes: (0..=MAX_INCOMING_NOTES)
                .map(|i| SyncNote {
                    id: format!("n{i}"),
                    text: "note".into(),
                    updated_at: i as u64,
                    url: String::new(),
                })
                .collect(),
            ..SyncPayload::default()
        };
        assert_eq!(
            sync_response(&token, &too_many_notes, &mut settings, &mut history, &mut Vault::default(), "1.4.0")
                .unwrap_err()
                .1,
            "too_many_notes"
        );

        let too_big_vault = SyncPayload {
            protocol: 2,
            vault_blob: "x".repeat(MAX_VAULT_BLOB_BYTES + 1),
            ..SyncPayload::default()
        };
        assert_eq!(
            sync_response(&token, &too_big_vault, &mut settings, &mut history, &mut Vault::default(), "1.4.0")
                .unwrap_err()
                .1,
            "vault_too_large"
        );
        // Nothing was stored by the rejected requests.
        assert!(settings.sync_notes.is_empty());
        assert!(settings.sync_vault_blob.is_empty());
    }

    #[test]
    fn clean_notes_caps_and_is_idempotent() {
        let mut notes: Vec<SyncNote> = (0..MAX_STORED_NOTES + 25)
            .map(|i| SyncNote {
                id: format!("n{i}"),
                text: format!("Note {i}"),
                updated_at: i as u64,
                url: String::new(),
            })
            .collect();
        notes.push(SyncNote {
            id: "x".into(),
            text: "   ".into(),
            updated_at: 999,
            url: String::new(),
        });
        clean_notes(&mut notes);
        assert_eq!(notes.len(), MAX_STORED_NOTES);
        assert_eq!(notes[0].id, format!("n{}", MAX_STORED_NOTES + 24));
        assert!(notes.iter().all(|n| !n.text.trim().is_empty()));
        let snapshot = notes.clone();
        clean_notes(&mut notes);
        assert_eq!(notes, snapshot);
    }

    #[test]
    fn sync_payload_parses_v1_body_without_v2_fields() {
        let body = r#"{
            "protocol": 1,
            "deviceId": "phone-1",
            "deviceName": "Old Phone",
            "sentAt": 5,
            "bookmarks": [{"title": "ArchDaily", "url": "https://archdaily.com/"}],
            "history": [{"url": "https://example.com/", "title": "Example", "visitedAt": 10}]
        }"#;
        let parsed: SyncPayload = serde_json::from_str(body).unwrap();
        assert_eq!(parsed.protocol, 1);
        assert!(parsed.notes.is_empty());
        assert!(parsed.vault_blob.is_empty());
        assert_eq!(parsed.bookmarks.len(), 1);
        assert_eq!(parsed.history.len(), 1);
    }

    #[test]
    fn sync_payload_parses_v2_notes_and_vault() {
        let body = r#"{
            "protocol": 2,
            "deviceId": "phone-1",
            "deviceName": "Pixel 8",
            "sentAt": 6,
            "bookmarks": [],
            "history": [],
            "notes": [
                {"id": "n1", "text": "Remember the blue hour", "updatedAt": 1700000000000, "url": "https://example.com/"}
            ],
            "vaultBlob": "{\"v\":1,\"ct\":\"abc\"}"
        }"#;
        let parsed: SyncPayload = serde_json::from_str(body).unwrap();
        assert_eq!(parsed.protocol, 2);
        assert_eq!(parsed.notes.len(), 1);
        assert_eq!(parsed.notes[0].id, "n1");
        assert_eq!(parsed.notes[0].text, "Remember the blue hour");
        assert_eq!(parsed.notes[0].updated_at, 1_700_000_000_000);
        assert_eq!(parsed.notes[0].url, "https://example.com/");
        assert_eq!(parsed.vault_blob, r#"{"v":1,"ct":"abc"}"#);
    }
    // ------------------------------------------------------------- protocol v3

    fn vault_blob_for(vault: &Vault, token: &str) -> String {
        crate::crypto::encrypt_envelope(&vault.to_json(), token, 120_000).unwrap()
    }

    #[test]
    fn protocol_v3_merges_and_returns_the_vault_both_ways() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);
        let mut vault = Vault::default();
        vault.logins.push(VaultLogin {
            url: "https://pc.example/".into(),
            username: "pc-user".into(),
            password: "pc-pass".into(),
            title: "PC".into(),
        });

        // The phone's vault (one new login + one overlapping update).
        let mut phone_vault = Vault::default();
        phone_vault.logins.push(VaultLogin {
            url: "https://phone.example/".into(),
            username: "phone-user".into(),
            password: "phone-pass".into(),
            title: "Phone".into(),
        });
        phone_vault.logins.push(VaultLogin {
            url: "https://pc.example/".into(),
            username: "pc-user".into(),
            password: "new-pc-pass".into(),
            title: "PC".into(),
        });
        let payload = SyncPayload {
            protocol: SYNC_PROTOCOL,
            vault_blob: vault_blob_for(&phone_vault, &token),
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(value["ok"], true);
        assert_eq!(value["protocol"], 3);
        assert_eq!(value["received"]["vault"], true);
        // One brand-new login; the overlapping one was updated in place.
        assert_eq!(value["added"]["vaultLogins"], 1);
        // Both logins merged; the overlapping one was updated in place.
        assert_eq!(vault.logins.len(), 2);
        let pc = vault.logins.iter().find(|l| l.username == "pc-user").unwrap();
        assert_eq!(pc.password, "new-pc-pass");
        // The legacy opaque fallback is no longer needed once readable.
        assert!(settings.sync_vault_blob.is_empty());
        // The response envelope contains the merged vault and opens with the token.
        let envelope = value["vaultBlob"].as_str().unwrap().to_string();
        assert!(crate::crypto::is_envelope(&envelope));
        let plain = crate::crypto::decrypt_envelope(&envelope, &token).unwrap();
        let merged = Vault::from_portable_json(&plain).unwrap();
        assert_eq!(merged.logins.len(), 2);
        // A fresh snapshot serves the local vault to the paired phone.
        let snap = snapshot_response(&token, &mut settings, &history, &vault, "1.5.0", false).unwrap();
        let snap_envelope = snap["vaultBlob"].as_str().unwrap().to_string();
        let snap_plain = crate::crypto::decrypt_envelope(&snap_envelope, &token).unwrap();
        assert_eq!(Vault::from_portable_json(&snap_plain).unwrap().logins.len(), 2);
    }

    #[test]
    fn protocol_v3_rejects_unreadable_vault_envelopes() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);
        let mut vault = Vault::default();
        let payload = SyncPayload {
            protocol: SYNC_PROTOCOL,
            vault_blob: r#"{"v":1,"kdf":"pbkdf2-sha256","iter":120000,"salt":"c2FsdA==","iv":"aXY=","ct":"Y3Q="}"#.into(),
            ..SyncPayload::default()
        };
        let err = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap_err();
        assert_eq!(err.1, "vault_unreadable");
    }

    #[test]
    fn protocol_v3_clipboard_is_newer_wins_and_only_when_enabled() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);
        let mut vault = Vault::default();

        // Clipboard sync off: the incoming clipboard is ignored.
        let payload = SyncPayload {
            protocol: SYNC_PROTOCOL,
            clipboard: Some(SyncClipboard { text: "from phone".into(), updated_at: 500 }),
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert!(settings.sync_clipboard_text.is_empty());
        assert_eq!(value["received"]["clipboard"], false);
        assert_eq!(value["clipboard"]["text"], "");

        // Clipboard sync on: newer text wins; older text does not clobber it.
        settings.sync_clipboard = true;
        let newer = SyncPayload {
            protocol: SYNC_PROTOCOL,
            clipboard: Some(SyncClipboard { text: "newer text".into(), updated_at: 900 }),
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &newer, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(settings.sync_clipboard_text, "newer text");
        assert_eq!(value["received"]["clipboard"], true);
        let older = SyncPayload {
            protocol: SYNC_PROTOCOL,
            clipboard: Some(SyncClipboard { text: "older text".into(), updated_at: 100 }),
            ..SyncPayload::default()
        };
        sync_response(&token, &older, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(settings.sync_clipboard_text, "newer text");

        // The merged clipboard state is answered back to the phone.
        let echo = SyncPayload { protocol: SYNC_PROTOCOL, ..SyncPayload::default() };
        let value = sync_response(&token, &echo, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(value["clipboard"]["text"], "newer text");
        assert_eq!(value["clipboard"]["updatedAt"], 900);
    }

    #[test]
    fn protocol_v3_shares_merge_additively_and_cap() {
        let (mut settings, token) = paired_settings();
        let mut history = History::new(10);
        let mut vault = Vault::default();
        let payload = SyncPayload {
            protocol: SYNC_PROTOCOL,
            shares: vec![
                SyncShare { id: "s1".into(), text: "Read this".into(), url: "https://example.com/a".into(), title: "A".into(), created_at: 10 },
                SyncShare { id: String::new(), text: "https://example.com/b".into(), ..SyncShare::default() },
                SyncShare { id: "s1".into(), text: "Updated".into(), url: String::new(), title: "A2".into(), created_at: 50 },
                SyncShare { id: "junk id!".into(), text: String::new(), url: String::new(), title: String::new(), ..SyncShare::default() },
            ],
            ..SyncPayload::default()
        };
        let value = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(value["received"]["shares"], 4);
        assert_eq!(settings.sync_shares.len(), 2);
        // Newest created_at first; the id-less share got a deterministic content id.
        assert_eq!(settings.sync_shares[0].id, "s1");
        assert_eq!(settings.sync_shares[0].title, "A2");
        assert!(settings.sync_shares[1].id.starts_with('s'));
        // Re-sending the same shares adds nothing new.
        let again = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(again["added"]["shares"], 0);
        assert_eq!(settings.sync_shares.len(), 2);
        // Shares sync off: nothing merges and nothing is answered back.
        settings.sync_shares_enabled = false;
        let off = sync_response(&token, &payload, &mut settings, &mut history, &mut vault, "1.5.0").unwrap();
        assert_eq!(off["shares"].as_array().unwrap().len(), 0);
    }

    #[test]
    fn clean_share_extracts_urls_and_caps_fields() {
        let share = clean_share(&SyncShare {
            id: String::new(),
            text: "  Look at https://example.com/long  ".into(),
            url: " javascript:alert(1) ".into(),
            title: "x".repeat(MAX_SHARE_TITLE_CHARS + 20),
            created_at: 7,
        })
        .unwrap();
        assert!(!share.id.is_empty());
        assert!(share.url.is_empty(), "non-http urls are dropped");
        assert_eq!(share.title.chars().count(), MAX_SHARE_TITLE_CHARS);
        let url_share = clean_share(&SyncShare {
            id: "w1".into(),
            text: "Check this out".into(),
            url: "https://example.com/page?a=1".into(),
            title: "Page".into(),
            created_at: 8,
        })
        .unwrap();
        assert_eq!(url_share.url, "https://example.com/page?a=1");
        assert!(clean_share(&SyncShare { id: String::new(), text: "   ".into(), url: String::new(), title: String::new(), created_at: 1 }).is_none());
    }
}
