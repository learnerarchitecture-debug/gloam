//! GitHub Releases update checker, in-app installer download and silent update.
//!
//! Gloam checks the public GitHub repository configured in
//! `settings.updateRepo` (default `learnerarchitecture-debug/gloam`) for the
//! latest published release. When a newer version exists the new-tab page
//! shows a banner with the release notes ("what's new") and a one-click
//! **Download & install** action.
//!
//! Updates are downloaded over HTTPS directly from the GitHub release asset
//! (never from a third-party host), checked against the asset size, PE header
//! and GitHub's SHA-256 digest when provided, then installed silently with
//! Inno Setup and Gloam relaunches.
//!
//! There is no account and no telemetry; the only outbound traffic is the
//! GitHub API request and the release-asset download.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::ffi::c_void;
use std::fs::{self, File};
use std::io::Write;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use windows::core::PCWSTR;
use windows::Win32::Foundation::HWND;
use windows::Win32::Networking::WinHttp::*;
use windows::Win32::UI::WindowsAndMessaging::PostMessageW;

use crate::app::WM_GLOAM_EVENT;
use crate::theme::Settings;

pub const MAX_RELEASES: usize = 20;
pub const MAX_RESPONSE_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_NOTES_CHARS: usize = 12_000;
pub const MAX_HISTORY: usize = 8;
const MAX_INSTALLER_BYTES: u64 = 256 * 1024 * 1024;
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const CANCELLED: &str = "__gloam_download_cancelled__";

// ---------------------------------------------------------------------------
// Serializable state for the UI
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseSummary {
    pub tag: String,
    pub name: String,
    pub published_at: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseView {
    pub tag: String,
    pub name: String,
    pub version: String,
    pub published_at: String,
    pub html_url: String,
    pub notes: String,
    pub asset_name: String,
    pub asset_url: String,
    pub asset_size: u64,
    pub asset_digest: String,
    pub has_installer: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadInfo {
    /// idle | downloading | downloaded | installing | error
    pub state: String,
    pub received: u64,
    pub total: u64,
    pub percent: u32,
    pub error: String,
    pub file_name: String,
    pub install_after: bool,
}

impl Default for DownloadInfo {
    fn default() -> Self {
        Self {
            state: "idle".into(),
            received: 0,
            total: 0,
            percent: 0,
            error: String::new(),
            file_name: String::new(),
            install_after: false,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateInfo {
    pub auto_check: bool,
    pub current: String,
    pub repo: String,
    /// idle | checking | done | error
    pub status: String,
    pub checked_at: u64,
    pub available: bool,
    /// newer | same | older | unknown | none
    pub relation: String,
    pub dismissed: bool,
    pub error: String,
    pub latest: Option<ReleaseView>,
    pub history: Vec<ReleaseSummary>,
    pub download: DownloadInfo,
}

// ---------------------------------------------------------------------------
// GitHub JSON + version handling
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Deserialize)]
struct GitHubRelease {
    #[serde(default)]
    tag_name: String,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    html_url: Option<String>,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    assets: Vec<GitHubAsset>,
}

#[derive(Debug, Clone, Deserialize)]
struct GitHubAsset {
    #[serde(default)]
    name: String,
    #[serde(default)]
    browser_download_url: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    digest: Option<String>,
}

#[derive(Debug, Clone)]
pub struct CheckResult {
    pub latest: Option<ReleaseView>,
    pub history: Vec<ReleaseSummary>,
    pub available: bool,
    pub relation: String,
}

/// Parse a release tag such as `v1.2.0`, `1.2` or `release-v1.2.3`.
pub fn parse_version(text: &str) -> Option<(u32, u32, u32)> {
    let start = text.find(|c: char| c.is_ascii_digit())?;
    let core: String = text[start..]
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '.')
        .collect();
    let parts: Vec<&str> = core.split('.').filter(|part| !part.is_empty()).collect();
    if parts.is_empty() || parts.len() > 3 {
        return None;
    }
    let mut nums = [0u32; 3];
    for (index, part) in parts.iter().enumerate() {
        if part.len() > 9 {
            return None;
        }
        nums[index] = part.parse().ok()?;
    }
    Some((nums[0], nums[1], nums[2]))
}

pub fn version_string(version: (u32, u32, u32)) -> String {
    format!("{}.{}.{}", version.0, version.1, version.2)
}

fn release_notes(body: &str) -> String {
    let trimmed = body.trim();
    if trimmed.chars().count() <= MAX_NOTES_CHARS {
        return trimmed.to_string();
    }
    let mut out: String = trimmed.chars().take(MAX_NOTES_CHARS).collect();
    out.push_str("\n…");
    out
}

/// Pick the Windows installer asset from a release. Only `.exe` assets hosted
/// on HTTPS are considered, preferring `GloamSetup-<version>.exe` then any
/// `GloamSetup*.exe`, then any `.exe` with "setup" in its name.
fn select_installer<'a>(
    assets: &'a [GitHubAsset],
    version: &str,
) -> Option<&'a GitHubAsset> {
    let is_https_github = |url: &str| {
        let lower = url.to_ascii_lowercase();
        if !lower.starts_with("https://github.com/") {
            return false;
        }
        let host = lower[8..].split('/').next().unwrap_or("");
        host == "github.com" || host.ends_with(".github.com")
    };
    let exes: Vec<&GitHubAsset> = assets
        .iter()
        .filter(|asset| {
            asset.name.to_ascii_lowercase().ends_with(".exe")
                && is_https_github(&asset.browser_download_url)
        })
        .collect();
    let wanted = format!("gloamsetup-{}.exe", version.to_ascii_lowercase());
    exes.iter()
        .copied()
        .find(|asset| asset.name.eq_ignore_ascii_case(&wanted))
        .or_else(|| {
            exes.iter().copied().find(|asset| {
                let name = asset.name.to_ascii_lowercase();
                name.starts_with("gloamsetup") || (name.contains("gloam") && name.contains("setup"))
            })
        })
        .or_else(|| {
            exes.iter()
                .copied()
                .find(|asset| asset.name.to_ascii_lowercase().contains("setup"))
        })
}

/// Turn the GitHub `/releases` payload into the latest release, history and
/// update-availability decision.
pub fn parse_releases_json(json: &str, current_version: &str) -> Result<CheckResult, String> {
    let releases: Vec<GitHubRelease> =
        serde_json::from_str(json).map_err(|e| format!("Unexpected response from the update service ({e})."))?;
    Ok(build_check_result(&releases, current_version))
}

fn build_check_result(releases: &[GitHubRelease], current_version: &str) -> CheckResult {
    let mut visible: Vec<&GitHubRelease> = releases
        .iter()
        .filter(|release| {
            !release.draft && !release.prerelease && !release.tag_name.trim().is_empty()
        })
        .collect();
    // Highest semver first; releases without a parseable version keep their
    // API order at the end of the list.
    visible.sort_by(|a, b| {
        match (parse_version(&a.tag_name), parse_version(&b.tag_name)) {
            (Some(va), Some(vb)) => vb.cmp(&va),
            (Some(_), None) => std::cmp::Ordering::Less,
            (None, Some(_)) => std::cmp::Ordering::Greater,
            (None, None) => std::cmp::Ordering::Equal,
        }
    });
    let Some(latest_release) = visible.first().copied() else {
        return CheckResult {
            latest: None,
            history: Vec::new(),
            available: false,
            relation: "none".into(),
        };
    };

    let latest_version = parse_version(&latest_release.tag_name);
    let current_version_parsed = parse_version(current_version);
    let (available, relation) = match (latest_version, current_version_parsed) {
        (Some(latest), Some(current)) => match latest.cmp(&current) {
            std::cmp::Ordering::Greater => (true, "newer"),
            std::cmp::Ordering::Equal => (false, "same"),
            std::cmp::Ordering::Less => (false, "older"),
        },
        _ => {
            let latest_tag = latest_release.tag_name.trim().trim_start_matches(['v', 'V']);
            let current = current_version.trim().trim_start_matches(['v', 'V']);
            if latest_tag.eq_ignore_ascii_case(current) {
                (false, "same")
            } else {
                (false, "unknown")
            }
        }
    };

    let display_version = latest_version
        .map(version_string)
        .unwrap_or_else(|| latest_release.tag_name.trim().trim_start_matches(['v', 'V']).to_string());
    let tag = latest_release.tag_name.trim().to_string();
    let name = latest_release
        .name
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .unwrap_or(&tag)
        .to_string();
    let installer = select_installer(&latest_release.assets, &display_version);
    let latest = ReleaseView {
        tag: tag.clone(),
        name,
        version: display_version,
        published_at: latest_release.published_at.clone().unwrap_or_default(),
        html_url: latest_release.html_url.clone().unwrap_or_default(),
        notes: release_notes(latest_release.body.as_deref().unwrap_or("")),
        asset_name: installer.map(|asset| asset.name.clone()).unwrap_or_default(),
        asset_url: installer
            .map(|asset| asset.browser_download_url.clone())
            .unwrap_or_default(),
        asset_size: installer.map(|asset| asset.size).unwrap_or(0),
        asset_digest: installer
            .and_then(|asset| asset.digest.clone())
            .unwrap_or_default(),
        has_installer: installer.is_some(),
    };

    let history = visible
        .iter()
        .skip(1)
        .take(MAX_HISTORY)
        .map(|release| {
            let history_tag = release.tag_name.trim().to_string();
            ReleaseSummary {
                name: release
                    .name
                    .as_deref()
                    .map(str::trim)
                    .filter(|value| !value.is_empty())
                    .unwrap_or(&history_tag)
                    .to_string(),
                tag: history_tag,
                published_at: release.published_at.clone().unwrap_or_default(),
                url: release.html_url.clone().unwrap_or_default(),
            }
        })
        .collect();

    CheckResult {
        latest: Some(latest),
        history,
        available,
        relation: relation.to_string(),
    }
}

// ---------------------------------------------------------------------------
// WinHTTP (HTTPS) client
// ---------------------------------------------------------------------------

struct InternetHandle(*mut c_void);

impl Drop for InternetHandle {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                let _ = WinHttpCloseHandle(self.0);
            }
        }
    }
}

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(std::iter::once(0)).collect()
}

fn parse_https_url(url: &str) -> Result<(String, String), String> {
    let lower = url.to_ascii_lowercase();
    if !lower.starts_with("https://") {
        return Err("Update downloads must use HTTPS.".into());
    }
    let rest = &url[8..];
    let (host, path) = match rest.find('/') {
        Some(index) => (&rest[..index], &rest[index..]),
        None => (rest, "/"),
    };
    if host.is_empty()
        || host.len() > 253
        || !host
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-')
        || path.chars().any(|c| c == '\r' || c == '\n')
    {
        return Err("Unsupported update URL.".into());
    }
    Ok((host.to_string(), path.to_string()))
}

fn is_github_download_host(host: &str) -> bool {
    let host = host.to_ascii_lowercase();
    host == "github.com" || host.ends_with(".github.com") || host.ends_with(".githubusercontent.com")
}

/// Perform a GET request over HTTPS and stream the response body to `sink`.
/// Returns the HTTP status code. Redirects are followed except HTTPS -> HTTP.
fn winhttp_get(
    url: &str,
    headers: &str,
    timeout_ms: i32,
    mut sink: impl FnMut(&[u8]) -> Result<(), String>,
) -> Result<u16, String> {
    let (host, path) = parse_https_url(url)?;
    let agent = wide(&format!("Gloam/{}", env!("CARGO_PKG_VERSION")));
    let host_w = wide(&host);
    let verb_w = wide("GET");
    let path_w = wide(&path);
    let headers_w = wide(headers);
    let headers_slice = &headers_w[..headers_w.len().saturating_sub(1)];

    let session = unsafe {
        let mut session = WinHttpOpen(
            PCWSTR(agent.as_ptr()),
            WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
            PCWSTR::null(),
            PCWSTR::null(),
            0,
        );
        if session.is_null() {
            session = WinHttpOpen(
                PCWSTR(agent.as_ptr()),
                WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
                PCWSTR::null(),
                PCWSTR::null(),
                0,
            );
        }
        session
    };
    if session.is_null() {
        return Err("Could not start an HTTPS connection (WinHTTP).".into());
    }
    let session = InternetHandle(session);
    unsafe {
        let _ = WinHttpSetTimeouts(session.0, 8_000, 10_000, 10_000, timeout_ms);
    }

    let connection = unsafe {
        WinHttpConnect(
            session.0,
            PCWSTR(host_w.as_ptr()),
            INTERNET_DEFAULT_HTTPS_PORT,
            0,
        )
    };
    if connection.is_null() {
        return Err(format!("Could not connect to {host}."));
    }
    let connection = InternetHandle(connection);

    let request = unsafe {
        WinHttpOpenRequest(
            connection.0,
            PCWSTR(verb_w.as_ptr()),
            PCWSTR(path_w.as_ptr()),
            PCWSTR::null(),
            PCWSTR::null(),
            std::ptr::null(),
            WINHTTP_FLAG_SECURE,
        )
    };
    if request.is_null() {
        return Err("Could not create an HTTPS request.".into());
    }
    let request = InternetHandle(request);

    let redirect_policy: u32 = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
    unsafe {
        let _ = WinHttpSetOption(
            Some(request.0 as *const c_void),
            WINHTTP_OPTION_REDIRECT_POLICY,
            Some(&redirect_policy.to_le_bytes()),
        );
        WinHttpSendRequest(
            request.0,
            if headers_slice.is_empty() {
                None
            } else {
                Some(headers_slice)
            },
            None,
            0,
            0,
            0,
        )
    }
    .map_err(|e| format!("Could not send the HTTPS request: {e}"))?;

    unsafe { WinHttpReceiveResponse(request.0, std::ptr::null_mut()) }
        .map_err(|e| format!("Could not reach the update service: {e}"))?;

    let mut status: u32 = 0;
    let mut status_len = std::mem::size_of::<u32>() as u32;
    let status_name: PCWSTR = PCWSTR::null();
    unsafe {
        WinHttpQueryHeaders(
            request.0,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            status_name,
            Some(&mut status as *mut u32 as *mut c_void),
            &mut status_len,
            std::ptr::null_mut(),
        )
    }
    .map_err(|e| format!("Could not read the HTTPS response status: {e}"))?;

    let mut buffer = vec![0u8; 64 * 1024];
    loop {
        let mut available: u32 = 0;
        unsafe { WinHttpQueryDataAvailable(request.0, &mut available) }
            .map_err(|e| format!("The update connection was interrupted: {e}"))?;
        if available == 0 {
            break;
        }
        let to_read = (available as usize).min(buffer.len());
        let mut read: u32 = 0;
        unsafe {
            WinHttpReadData(
                request.0,
                buffer.as_mut_ptr() as *mut c_void,
                to_read as u32,
                &mut read,
            )
        }
        .map_err(|e| format!("Reading the update response failed: {e}"))?;
        if read == 0 {
            break;
        }
        sink(&buffer[..read as usize])?;
    }

    Ok(status as u16)
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0)
}

/// Query GitHub's public Releases API for `repo` and parse the result.
fn fetch_releases(repo: &str, version: &str) -> Result<CheckResult, String> {
    let url = format!("https://api.github.com/repos/{repo}/releases?per_page=20");
    let headers = format!(
        "Accept: application/vnd.github+json\r\nUser-Agent: Gloam/{version}\r\nX-GitHub-Api-Version: 2022-11-28\r\n"
    );
    let mut body: Vec<u8> = Vec::new();
    let status = winhttp_get(&url, &headers, 15_000, |chunk| {
        if body.len().saturating_add(chunk.len()) > MAX_RESPONSE_BYTES {
            return Err("The response from the update service was too large.".into());
        }
        body.extend_from_slice(chunk);
        Ok(())
    })?;
    match status {
        200 => {
            let text = String::from_utf8_lossy(&body);
            parse_releases_json(&text, version)
        }
        404 => Err("No published updates were found. Try again later.".into()),
        403 | 429 => Err(
            "The update service is busy right now. Try again later.".into(),
        ),
        other => Err(format!("The update service returned HTTP {other}. Try again later.")),
    }
}

// ---------------------------------------------------------------------------
// Background events (worker -> UI thread)
// ---------------------------------------------------------------------------

pub enum UpdateEvent {
    CheckFinished {
        repo: String,
        result: Result<CheckResult, String>,
    },
    DownloadProgress {
        tag: String,
        received: u64,
        total: u64,
    },
    DownloadFinished {
        tag: String,
        install_after: bool,
        result: Result<PathBuf, String>,
        cancelled: bool,
    },
}

static UPDATE_INBOX: OnceLock<Mutex<Vec<UpdateEvent>>> = OnceLock::new();

fn inbox() -> &'static Mutex<Vec<UpdateEvent>> {
    UPDATE_INBOX.get_or_init(|| Mutex::new(Vec::new()))
}

fn post_update_event(hwnd_addr: usize, event: UpdateEvent) {
    if let Ok(mut queue) = inbox().lock() {
        queue.push(event);
    }
    let hwnd = HWND(hwnd_addr as *mut c_void);
    unsafe {
        let _ = PostMessageW(Some(hwnd), WM_GLOAM_EVENT, windows::Win32::Foundation::WPARAM(0), windows::Win32::Foundation::LPARAM(0));
    }
}

/// Called on the UI thread from `drain_web_events`.
pub fn take_events() -> Vec<UpdateEvent> {
    inbox()
        .lock()
        .map(|mut queue| std::mem::take(&mut *queue))
        .unwrap_or_default()
}

pub fn spawn_check(hwnd: HWND, repo: String, version: String) -> Result<(), String> {
    let hwnd_addr = hwnd.0 as usize;
    thread::Builder::new()
        .name("gloam-update-check".into())
        .spawn(move || {
            let result = fetch_releases(&repo, &version);
            post_update_event(
                hwnd_addr,
                UpdateEvent::CheckFinished { repo, result },
            );
        })
        .map(|_| ())
        .map_err(|e| format!("Could not start the update check: {e}"))
}

// ---------------------------------------------------------------------------
// Download + verification
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct DownloadRequest {
    pub tag: String,
    pub asset_name: String,
    pub asset_url: String,
    pub asset_size: u64,
    pub asset_digest: String,
    pub install_after: bool,
}

pub fn updates_dir() -> PathBuf {
    Settings::data_dir().join("updates")
}

/// Safe file-name-friendly form of a release tag.
pub fn safe_tag(tag: &str) -> String {
    let cleaned: String = tag
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
        .take(48)
        .collect();
    let cleaned = cleaned.trim_matches('.');
    if cleaned.is_empty() {
        "latest".into()
    } else {
        cleaned.to_string()
    }
}

pub fn installer_path(tag: &str) -> PathBuf {
    updates_dir().join(format!("GloamSetup-{}.exe", safe_tag(tag)))
}

fn parse_sha256_digest(digest: &str) -> Option<[u8; 32]> {
    let trimmed = digest.trim();
    let hex = trimmed
        .strip_prefix("sha256:")
        .or_else(|| trimmed.strip_prefix("SHA256:"))?;
    if hex.len() != 64 || !hex.chars().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = [0u8; 32];
    let bytes = hex.as_bytes();
    for index in 0..32 {
        let high = (bytes[index * 2] as char).to_digit(16)?;
        let low = (bytes[index * 2 + 1] as char).to_digit(16)?;
        out[index] = ((high << 4) | low) as u8;
    }
    Some(out)
}

fn sha256_file(path: &Path) -> Result<[u8; 32], String> {
    let mut file = File::open(path).map_err(|e| format!("Could not open the downloaded installer: {e}"))?;
    let mut hasher = Sha256::new();
    let mut buffer = [0u8; 64 * 1024];
    loop {
        use std::io::Read;
        let read = file
            .read(&mut buffer)
            .map_err(|e| format!("Could not read the downloaded installer: {e}"))?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    let digest = hasher.finalize();
    let mut out = [0u8; 32];
    out.copy_from_slice(&digest);
    Ok(out)
}

fn verify_downloaded_installer(path: &Path, request: &DownloadRequest) -> Result<u64, String> {
    let metadata = fs::metadata(path).map_err(|e| format!("The downloaded installer is missing: {e}"))?;
    let size = metadata.len();
    if size == 0 {
        return Err("The downloaded installer is empty.".into());
    }
    if size > MAX_INSTALLER_BYTES {
        return Err("The downloaded installer is unexpectedly large.".into());
    }
    if request.asset_size > 0 && size != request.asset_size {
        return Err(format!(
            "The installer size does not match the published update ({} bytes instead of {}).",
            size, request.asset_size
        ));
    }
    let mut header = [0u8; 2];
    {
        use std::io::Read;
        let mut file = File::open(path).map_err(|e| format!("Could not open the downloaded installer: {e}"))?;
        file.read_exact(&mut header)
            .map_err(|_| "The downloaded file is not a Windows executable.".to_string())?;
    }
    if &header != b"MZ" {
        return Err("The downloaded file is not a valid Windows installer.".into());
    }
    if let Some(expected) = parse_sha256_digest(&request.asset_digest) {
        let actual = sha256_file(path)?;
        let mut diff = 0u8;
        for (a, b) in actual.iter().zip(expected.iter()) {
            diff |= a ^ b;
        }
        if diff != 0 {
            return Err("The installer SHA-256 digest does not match the published update.".into());
        }
    }
    Ok(size)
}

enum DownloadOutcome {
    Done(PathBuf),
    Cancelled,
    Failed(String),
}

fn download_installer(
    request: &DownloadRequest,
    cancel: &Arc<AtomicBool>,
    progress: impl Fn(u64, u64),
) -> DownloadOutcome {
    let dir = updates_dir();
    if let Err(err) = fs::create_dir_all(&dir) {
        return DownloadOutcome::Failed(format!("Could not create the updates folder: {err}"));
    }
    let target = installer_path(&request.tag);
    let part = target.with_extension("exe.part");
    let _ = fs::remove_file(&part);
    let _ = fs::remove_file(&target);

    if request.asset_size > MAX_INSTALLER_BYTES {
        return DownloadOutcome::Failed("The installer is larger than Gloam will download.".into());
    }
    if let Err(err) = parse_https_url(&request.asset_url) {
        return DownloadOutcome::Failed(err);
    }
    let (host, _) = match parse_https_url(&request.asset_url) {
        Ok(value) => value,
        Err(err) => return DownloadOutcome::Failed(err),
    };
    if !is_github_download_host(&host) {
        return DownloadOutcome::Failed("The update asset is not hosted on a trusted HTTPS host.".into());
    }

    let mut file = match File::create(&part) {
        Ok(file) => file,
        Err(err) => return DownloadOutcome::Failed(format!("Could not create the installer file: {err}")),
    };
    let total = request.asset_size;
    let mut received: u64 = 0;
    let mut last_report = Instant::now();
    let headers = format!(
        "Accept: application/octet-stream\r\nUser-Agent: Gloam/{}\r\n",
        env!("CARGO_PKG_VERSION")
    );
    let mut cancelled = false;
    let result = winhttp_get(&request.asset_url, &headers, 30_000, |chunk| {
        if cancel.load(Ordering::Relaxed) {
            cancelled = true;
            return Err(CANCELLED.into());
        }
        received += chunk.len() as u64;
        if received > MAX_INSTALLER_BYTES || (total > 0 && received > total) {
            return Err("The installer download exceeded its expected size.".into());
        }
        file.write_all(chunk)
            .map_err(|e| format!("Could not write the installer: {e}"))?;
        if last_report.elapsed() >= Duration::from_millis(150) {
            progress(received, total);
            last_report = Instant::now();
        }
        Ok(())
    });
    progress(received, total);
    let _ = file.flush();
    drop(file);

    let outcome = match result {
        Ok(200) => {
            if cancel.load(Ordering::Relaxed) {
                DownloadOutcome::Cancelled
            } else {
                match verify_downloaded_installer(&part, request) {
                    Ok(_) => match fs::rename(&part, &target) {
                        Ok(()) => DownloadOutcome::Done(target),
                        Err(err) => DownloadOutcome::Failed(format!(
                            "Could not save the downloaded installer: {err}"
                        )),
                    },
                    Err(err) => DownloadOutcome::Failed(err),
                }
            }
        }
        Ok(other) => DownloadOutcome::Failed(format!("The update service returned HTTP {other} for the installer download.")),
        Err(err) if cancelled || err == CANCELLED || cancel.load(Ordering::Relaxed) => {
            DownloadOutcome::Cancelled
        }
        Err(err) => DownloadOutcome::Failed(err),
    };

    if !matches!(outcome, DownloadOutcome::Done(_)) {
        let _ = fs::remove_file(&part);
    }
    if let DownloadOutcome::Done(ref path) = outcome {
        // Keep only the newest downloaded installer.
        if let Ok(entries) = fs::read_dir(&dir) {
            for entry in entries.flatten() {
                let entry_path = entry.path();
                if entry_path == *path {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().to_ascii_lowercase();
                if name.starts_with("gloamsetup-") && (name.ends_with(".exe") || name.ends_with(".part")) {
                    let _ = fs::remove_file(entry_path);
                }
            }
        }
    }
    outcome
}

pub fn spawn_download(
    hwnd: HWND,
    request: DownloadRequest,
    cancel: Arc<AtomicBool>,
) -> Result<(), String> {
    let hwnd_addr = hwnd.0 as usize;
    let tag = request.tag.clone();
    let install_after = request.install_after;
    thread::Builder::new()
        .name("gloam-update-download".into())
        .spawn(move || {
            let tag_for_progress = tag.clone();
            let outcome = download_installer(&request, &cancel, |received, total| {
                post_update_event(
                    hwnd_addr,
                    UpdateEvent::DownloadProgress {
                        tag: tag_for_progress.clone(),
                        received,
                        total,
                    },
                );
            });
            let (result, cancelled) = match outcome {
                DownloadOutcome::Done(path) => (Ok(path), false),
                DownloadOutcome::Cancelled => (Err("Download cancelled.".to_string()), true),
                DownloadOutcome::Failed(err) => (Err(err), false),
            };
            post_update_event(
                hwnd_addr,
                UpdateEvent::DownloadFinished {
                    tag,
                    install_after,
                    result,
                    cancelled,
                },
            );
        })
        .map(|_| ())
        .map_err(|e| format!("Could not start the update download: {e}"))
}

/// Launch the downloaded Inno Setup installer silently. The installer runs in
/// its own process (so it survives Gloam closing), uses Restart Manager via
/// `/CLOSEAPPLICATIONS` if Gloam still holds Gloam.exe, and relaunches Gloam
/// via `/AUTOLAUNCH=1`. `/DELETEINSTALLER=1` asks the installer to delete the
/// downloaded setup file from the updates folder once installation succeeds.
pub fn launch_installer(path: &Path) -> Result<(), String> {
    if !path.exists() {
        return Err("The downloaded installer is no longer on disk. Download the update again.".into());
    }
    let mut command = Command::new(path);
    command
        .arg("/VERYSILENT")
        .arg("/SUPPRESSMSGBOXES")
        .arg("/NORESTART")
        .arg("/CLOSEAPPLICATIONS")
        .arg("/AUTOLAUNCH=1")
        .arg("/DELETEINSTALLER=1")
        .creation_flags(CREATE_NO_WINDOW);
    command
        .spawn()
        .map(|_| ())
        .map_err(|e| format!("Could not launch the Gloam installer: {e}"))
}

// ---------------------------------------------------------------------------
// UI-thread runtime state
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
struct DownloadState {
    state: String,
    tag: String,
    received: u64,
    total: u64,
    error: String,
    file_name: String,
    install_after: bool,
    path: Option<PathBuf>,
    cancel: Option<Arc<AtomicBool>>,
}

impl Default for DownloadState {
    fn default() -> Self {
        Self {
            state: "idle".into(),
            tag: String::new(),
            received: 0,
            total: 0,
            error: String::new(),
            file_name: String::new(),
            install_after: false,
            path: None,
            cancel: None,
        }
    }
}

pub struct UpdateRuntime {
    pub status: String,
    pub checked_at: u64,
    pub error: String,
    pub latest: Option<ReleaseView>,
    pub history: Vec<ReleaseSummary>,
    pub available: bool,
    pub relation: String,
    download: DownloadState,
}

impl Default for UpdateRuntime {
    fn default() -> Self {
        Self {
            status: "idle".into(),
            checked_at: 0,
            error: String::new(),
            latest: None,
            history: Vec::new(),
            available: false,
            relation: "none".into(),
            download: DownloadState::default(),
        }
    }
}

impl UpdateRuntime {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn is_checking(&self) -> bool {
        self.status == "checking"
    }

    pub fn is_downloading(&self) -> bool {
        self.download.state == "downloading"
    }

    pub fn is_installing(&self) -> bool {
        self.download.state == "installing"
    }

    pub fn download_file_name(&self) -> String {
        self.download.file_name.clone()
    }

    pub fn download_path(&self) -> Option<PathBuf> {
        self.download.path.clone()
    }

    pub fn download_tag(&self) -> String {
        self.download.tag.clone()
    }

    pub fn info(&self, settings: &Settings, current_version: &str) -> UpdateInfo {
        let dismissed = match (&self.latest, settings.update_dismissed_tag.trim()) {
            (Some(latest), tag) if !tag.is_empty() => latest.tag.eq_ignore_ascii_case(tag),
            _ => false,
        };
        let percent = if self.download.total > 0 {
            ((self.download.received.min(self.download.total) as u128 * 100)
                / self.download.total as u128) as u32
        } else {
            0
        };
        UpdateInfo {
            auto_check: settings.auto_check_updates,
            current: current_version.to_string(),
            repo: settings.update_repo.clone(),
            status: self.status.clone(),
            checked_at: self.checked_at,
            available: self.available,
            relation: self.relation.clone(),
            dismissed,
            error: self.error.clone(),
            latest: self.latest.clone(),
            history: self.history.clone(),
            download: DownloadInfo {
                state: if self.download.state.is_empty() {
                    "idle".into()
                } else {
                    self.download.state.clone()
                },
                received: self.download.received,
                total: self.download.total,
                percent,
                error: self.download.error.clone(),
                file_name: self.download.file_name.clone(),
                install_after: self.download.install_after,
            },
        }
    }

    /// Clear the check result and cancel any in-flight download.
    pub fn reset(&mut self) {
        self.cancel_download();
        self.status = "idle".into();
        self.checked_at = 0;
        self.error.clear();
        self.latest = None;
        self.history.clear();
        self.available = false;
        self.relation = "none".into();
        self.download = DownloadState::default();
    }

    pub fn cancel_download(&mut self) {
        if let Some(cancel) = &self.download.cancel {
            cancel.store(true, Ordering::SeqCst);
        }
    }

    /// Mark a check as started. Returns false when a check or download is
    /// already using the update channel.
    pub fn begin_check(&mut self) -> bool {
        if self.is_checking() || self.is_downloading() || self.download.state == "installing" {
            return false;
        }
        self.status = "checking".into();
        self.error.clear();
        true
    }

    pub fn apply_check_result(&mut self, result: Result<CheckResult, String>) {
        self.status = "done".into();
        self.checked_at = now_unix();
        match result {
            Ok(check) => {
                self.error.clear();
                self.latest = check.latest;
                self.history = check.history;
                self.available = check.available;
                self.relation = check.relation;
                // A check that changes the target release supersedes a
                // previously downloaded installer.
                let keep_download = match (&self.latest, self.download.state.as_str(), self.download.tag.is_empty()) {
                    (Some(latest), "downloaded", false) => latest.tag == self.download.tag,
                    _ => false,
                };
                if self.download.state != "installing"
                    && !(keep_download && self.download.path.as_ref().map(|p| p.exists()).unwrap_or(false))
                {
                    self.download = DownloadState::default();
                }
            }
            Err(err) => {
                self.error = err;
                self.status = "error".into();
                // Keep any previous latest release visible, but do not claim
                // an update is available from a failed check.
                self.available = false;
            }
        }
    }

    pub fn begin_download(
        &mut self,
        tag: &str,
        total: u64,
        install_after: bool,
        file_name: &str,
        cancel: Arc<AtomicBool>,
    ) {
        self.download = DownloadState {
            state: "downloading".into(),
            tag: tag.to_string(),
            received: 0,
            total,
            error: String::new(),
            file_name: file_name.to_string(),
            install_after,
            path: None,
            cancel: Some(cancel),
        };
    }

    pub fn fail_download(&mut self, message: String) {
        self.download.state = "error".into();
        self.download.error = message;
        self.download.cancel = None;
    }

    pub fn apply_progress(&mut self, tag: &str, received: u64, total: u64) -> bool {
        if self.download.state != "downloading" || self.download.tag != tag {
            return false;
        }
        self.download.received = received;
        if total > 0 {
            self.download.total = total;
        }
        true
    }

    /// Apply the worker's finished download. Returns `Some(path)` when a
    /// verified installer is ready and the caller should start installation.
    pub fn apply_download_finished(
        &mut self,
        tag: &str,
        result: Result<PathBuf, String>,
        cancelled: bool,
    ) -> Option<PathBuf> {
        if self.download.tag != tag {
            return None;
        }
        self.download.cancel = None;
        if cancelled {
            self.download = DownloadState {
                state: "idle".into(),
                ..DownloadState::default()
            };
            return None;
        }
        match result {
            Ok(path) => {
                self.download.state = "downloaded".into();
                self.download.path = Some(path.clone());
                self.download.received = self.download.total;
                self.download.error.clear();
                if self.download.install_after {
                    Some(path)
                } else {
                    None
                }
            }
            Err(err) => {
                self.download.state = "error".into();
                self.download.error = err;
                None
            }
        }
    }

    pub fn mark_installing(&mut self) {
        self.download.state = "installing".into();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_json() -> &'static str {
        r###"[
          {
            "tag_name": "v1.3.0",
            "name": "Gloam 1.3",
            "draft": false,
            "prerelease": false,
            "published_at": "2027-01-02T10:00:00Z",
            "html_url": "https://github.com/learnerarchitecture-debug/gloam/releases/tag/v1.3.0",
            "body": "## What's new\n- Auto update\n- Better sync",
            "assets": [
              {"name": "GloamSetup-1.3.0.exe", "browser_download_url": "https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.3.0/GloamSetup-1.3.0.exe", "size": 1234, "digest": "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},
              {"name": "notes.txt", "browser_download_url": "https://github.com/learnerarchitecture-debug/gloam/releases/download/v1.3.0/notes.txt", "size": 20}
            ]
          },
          {
            "tag_name": "v1.4.0-rc1",
            "name": "RC",
            "draft": false,
            "prerelease": true,
            "assets": []
          },
          {
            "tag_name": "v1.2.0",
            "name": "Gloam 1.2",
            "draft": false,
            "prerelease": false,
            "published_at": "2026-11-01T10:00:00Z",
            "html_url": "https://github.com/learnerarchitecture-debug/gloam/releases/tag/v1.2.0",
            "body": "Old notes",
            "assets": []
          },
          {
            "tag_name": "v9.9.9",
            "name": "Draft",
            "draft": true,
            "prerelease": false,
            "assets": []
          }
        ]"###
    }

    #[test]
    fn version_parsing_handles_tags() {
        assert_eq!(parse_version("v1.2.3"), Some((1, 2, 3)));
        assert_eq!(parse_version("1.2"), Some((1, 2, 0)));
        assert_eq!(parse_version("release-v2.0.1-beta"), Some((2, 0, 1)));
        assert_eq!(parse_version("nightly"), None);
        assert!(parse_version("v1.2.3") > parse_version("v1.2.2"));
    }

    #[test]
    fn releases_pick_highest_stable_and_installer_asset() {
        let check = parse_releases_json(sample_json(), "1.1.0").unwrap();
        assert!(check.available);
        assert_eq!(check.relation, "newer");
        let latest = check.latest.unwrap();
        assert_eq!(latest.tag, "v1.3.0");
        assert_eq!(latest.version, "1.3.0");
        assert_eq!(latest.name, "Gloam 1.3");
        assert!(latest.has_installer);
        assert_eq!(latest.asset_name, "GloamSetup-1.3.0.exe");
        assert_eq!(latest.asset_size, 1234);
        assert!(latest.asset_digest.starts_with("sha256:"));
        assert!(latest.notes.contains("Auto update"));
        assert_eq!(check.history.len(), 1);
        assert_eq!(check.history[0].tag, "v1.2.0");
    }

    #[test]
    fn same_or_older_release_is_not_an_update() {
        let same = parse_releases_json(sample_json(), "1.3.0").unwrap();
        assert!(!same.available);
        assert_eq!(same.relation, "same");
        let older = parse_releases_json(sample_json(), "2.0.0").unwrap();
        assert!(!older.available);
        assert_eq!(older.relation, "older");
    }

    #[test]
    fn release_without_setup_exe_has_no_installer() {
        let json = r#"[{"tag_name":"v2.0.0","name":"Two","assets":[
            {"name":"portable.zip","browser_download_url":"https://github.com/a/b/releases/download/v2.0.0/portable.zip","size":10},
            {"name":"evil.exe","browser_download_url":"https://example.com/evil.exe","size":10}
        ]}]"#;
        let check = parse_releases_json(json, "1.1.0").unwrap();
        let latest = check.latest.unwrap();
        assert!(latest.has_installer == false);
        assert_eq!(latest.asset_url, "");
    }

    #[test]
    fn installer_digest_and_safe_tag_helpers() {
        let digest = format!("sha256:{}", "ab".repeat(32));
        let parsed = parse_sha256_digest(&digest).unwrap();
        assert_eq!(parsed[0], 0xab);
        assert_eq!(parsed[31], 0xab);
        assert!(parse_sha256_digest("md5:abc").is_none());
        assert!(parse_sha256_digest("sha256:xyz").is_none());
        assert_eq!(safe_tag("v1.2.0"), "v1.2.0");
        assert_eq!(safe_tag("../../evil"), "evil");
        assert_eq!(safe_tag(""), "latest");
        assert!(installer_path("../../evil").ends_with("GloamSetup-evil.exe"));
    }

    #[test]
    fn runtime_tracks_available_check_and_download_states() {
        let mut settings = Settings::default();
        settings.auto_check_updates = true;
        let mut runtime = UpdateRuntime::new();
        assert!(runtime.begin_check());
        assert!(!runtime.begin_check());
        runtime.apply_check_result(parse_releases_json(sample_json(), "1.1.0"));
        let info = runtime.info(&settings, "1.1.0");
        assert_eq!(info.status, "done");
        assert!(info.available);
        assert!(!info.dismissed);
        settings.update_dismissed_tag = "v1.3.0".into();
        assert!(runtime.info(&settings, "1.1.0").dismissed);
        settings.update_dismissed_tag = "v1.2.0".into();
        assert!(!runtime.info(&settings, "1.1.0").dismissed);

        let tag = runtime.latest.as_ref().unwrap().tag.clone();
        runtime.begin_download(&tag, 1000, true, "GloamSetup-v1.3.0.exe", Arc::new(AtomicBool::new(false)));
        assert!(runtime.apply_progress(&tag, 500, 1000));
        assert_eq!(runtime.info(&settings, "1.1.0").download.percent, 50);
        let ready = runtime.apply_download_finished(
            &tag,
            Ok(PathBuf::from("C:/tmp/GloamSetup-v1.3.0.exe")),
            false,
        );
        assert!(ready.is_some());
        assert_eq!(runtime.info(&settings, "1.1.0").download.state, "downloaded");
    }

    /// Manual smoke test (network): `cargo test --offline -p gloam-windows live_ -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn live_github_check_smoke() {
        let repo = "learnerarchitecture-debug/gloam";
        let check = fetch_releases(repo, "1.1.0").expect("GitHub check should succeed");
        println!(
            "latest={:?} available={} relation={} history={}",
            check.latest.as_ref().map(|r| (&r.tag, &r.asset_name, r.asset_digest.len())),
            check.available,
            check.relation,
            check.history.len()
        );
    }

    /// Manual smoke test (network): downloads the newest published Windows
    /// installer into `%LOCALAPPDATA%\Gloam\updates` and verifies it.
    #[test]
    #[ignore]
    fn live_download_installer_smoke() {
        let repo = "learnerarchitecture-debug/gloam";
        let check = fetch_releases(repo, "1.0.0").expect("GitHub check should succeed");
        let latest = check.latest.expect("a published release is required");
        assert!(latest.has_installer, "release must carry a GloamSetup-*.exe asset");
        let cancel = Arc::new(AtomicBool::new(false));
        let request = DownloadRequest {
            tag: latest.tag.clone(),
            asset_name: latest.asset_name.clone(),
            asset_url: latest.asset_url.clone(),
            asset_size: latest.asset_size,
            asset_digest: latest.asset_digest.clone(),
            install_after: false,
        };
        match download_installer(&request, &cancel, |received, total| {
            if received == total || total == 0 {
                println!("downloaded {received}/{total}");
            }
        }) {
            DownloadOutcome::Done(path) => {
                println!("verified installer at {}", path.display());
                assert!(path.exists());
            }
            DownloadOutcome::Cancelled => panic!("download was unexpectedly cancelled"),
            DownloadOutcome::Failed(err) => panic!("download failed: {err}"),
        }
    }
}
