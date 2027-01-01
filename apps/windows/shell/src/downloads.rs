//! Local download manager for normal Windows tabs.
//!
//! Downloads are handed over by WebView2's `DownloadStarting` event. Gloam
//! cancels WebView2's own single-stream download and fetches the file with
//! WinHTTP instead: large files that the server exposes with HTTP Range are
//! split across up to six parallel connections (then merged), while small
//! files and servers without Range support use one resumable stream. Pause,
//! resume, cancel, live progress, speed, ETA, source page and saved folder are
//! all tracked locally on this machine.
//!
//! Private-tab downloads never reach this module: the browser leaves
//! WebView2's own download flow untouched and Gloam records nothing. There is
//! no cloud, account or telemetry in any download path.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::collections::HashMap;
use std::ffi::c_void;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use windows::core::PCWSTR;
use windows::Win32::Foundation::{HWND, LPARAM, WPARAM};
use windows::Win32::Networking::WinHttp::*;
use windows::Win32::UI::Shell::ShellExecuteW;
use windows::Win32::UI::WindowsAndMessaging::{PostMessageW, SW_SHOWNORMAL};

use crate::app::WM_GLOAM_EVENT;
use crate::theme::{self, Settings};

const MAX_CONNECTIONS: u32 = 6;
const MAX_SAVED_TASKS: usize = 200;
const READ_CHUNK: usize = 64 * 1024;
const PROGRESS_STEP: Duration = Duration::from_millis(150);

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(std::iter::once(0)).collect()
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

// ---------------------------------------------------------------------------
// Pure helpers (URL / filename / range planning) with unit tests below
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpTarget {
    pub secure: bool,
    pub host: String,
    pub port: u16,
    pub path: String,
}

/// Parse an http(s) URL into the pieces WinHTTP needs. Rejects control
/// characters (header injection) and non-HTTP schemes.
pub fn parse_http_url(input: &str) -> Result<HttpTarget, String> {
    let url = input.trim();
    if url.is_empty() || url.len() > 8192 {
        return Err("Unsupported download URL.".into());
    }
    if url.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err("Unsupported download URL.".into());
    }
    let (secure, rest) = if let Some(rest) = strip_prefix_ci(url, "https://") {
        (true, rest)
    } else if let Some(rest) = strip_prefix_ci(url, "http://") {
        (false, rest)
    } else {
        return Err("Only HTTP and HTTPS downloads are supported.".into());
    };
    let rest = rest.split('#').next().unwrap_or("");
    let (authority, path) = match rest.find(['/', '?']) {
        Some(index) => (&rest[..index], &rest[index..]),
        None => (rest, "/"),
    };
    if authority.is_empty() || authority.len() > 300 {
        return Err("Unsupported download URL.".into());
    }
    let authority = authority.rsplit('@').next().unwrap_or(authority);
    let (host, port) = if let Some(after) = authority.strip_prefix('[') {
        let Some(end) = after.find(']') else {
            return Err("Unsupported download URL.".into());
        };
        let host = &after[..end];
        let tail = &after[end + 1..];
        let port = if let Some(p) = tail.strip_prefix(':') {
            p.parse::<u16>().map_err(|_| "Unsupported download URL.")?
        } else if tail.is_empty() {
            if secure { 443 } else { 80 }
        } else {
            return Err("Unsupported download URL.".into());
        };
        (host.to_string(), port)
    } else if let Some((host, port_text)) = authority.rsplit_once(':') {
        if authority.matches(':').count() == 1 && !host.is_empty() {
            let port = port_text
                .parse::<u16>()
                .map_err(|_| "Unsupported download URL.".to_string())?;
            (host.to_string(), port)
        } else {
            (authority.to_string(), if secure { 443 } else { 80 })
        }
    } else {
        (authority.to_string(), if secure { 443 } else { 80 })
    };
    if host.is_empty()
        || host.len() > 253
        || !host
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | ':'))
    {
        return Err("Unsupported download URL.".into());
    }
    let path = if path.is_empty() {
        "/".to_string()
    } else if path.starts_with('?') {
        format!("/{path}")
    } else {
        path.to_string()
    };
    Ok(HttpTarget {
        secure,
        host,
        port,
        path,
    })
}

fn strip_prefix_ci<'a>(text: &'a str, prefix: &str) -> Option<&'a str> {
    if text.len() >= prefix.len() && text[..prefix.len()].eq_ignore_ascii_case(prefix) {
        Some(&text[prefix.len()..])
    } else {
        None
    }
}

fn hex_val(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(high), Some(low)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((high << 4) | low);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn sanitize_file_name(raw: &str) -> String {
    let base = raw
        .trim()
        .rsplit(|c| c == '/' || c == '\\')
        .next()
        .unwrap_or("");
    let mut name: String = base
        .chars()
        .map(|c| {
            if c.is_control() || matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*') {
                '_'
            } else {
                c
            }
        })
        .collect();
    name = name.replace("..", "_");
    let name = name.trim_matches(|c| c == '.' || c == ' ').to_string();
    let mut name = if name.is_empty() {
        "gloam-download".to_string()
    } else {
        name
    };
    if name.chars().count() > 120 {
        let ext = match name.rfind('.') {
            Some(dot) if dot > 0 => name[dot..].chars().take(12).collect::<String>(),
            _ => String::new(),
        };
        let keep = 120usize.saturating_sub(ext.chars().count()).max(1);
        let stem: String = name.chars().take(keep).collect();
        name = format!("{stem}{ext}");
    }
    name
}

/// Extract `filename` / `filename*` from a Content-Disposition header.
pub fn content_disposition_filename(header: &str) -> Option<String> {
    let lower = header.to_ascii_lowercase();
    if let Some(idx) = lower.find("filename*=") {
        let rest = &header[idx + "filename*=".len()..];
        let value = rest.split(';').next().unwrap_or("").trim().trim_matches('"');
        let encoded = match value.find("''") {
            Some(pos) => &value[pos + 2..],
            None => value,
        };
        let decoded = percent_decode(encoded);
        if !decoded.trim().is_empty() {
            return Some(sanitize_file_name(&decoded));
        }
    }
    if let Some(idx) = lower.find("filename=") {
        let rest = &header[idx + "filename=".len()..];
        let rest = rest.trim_start();
        let value = if let Some(stripped) = rest.strip_prefix('"') {
            stripped.split('"').next().unwrap_or("")
        } else {
            rest.split(';').next().unwrap_or("").trim()
        };
        let decoded = percent_decode(value);
        if !decoded.trim().is_empty() {
            return Some(sanitize_file_name(&decoded));
        }
    }
    None
}

/// Choose a safe local file name. Prefers WebView2's suggested save path,
/// then Content-Disposition, then the URL path.
pub fn file_name_from(url: &str, content_disposition: Option<&str>, suggested_path: Option<&str>) -> String {
    if let Some(path) = suggested_path {
        let base = path
            .trim()
            .rsplit(|c| c == '/' || c == '\\')
            .next()
            .unwrap_or("")
            .trim();
        if !base.is_empty() && base != "." && base != ".." {
            let clean = sanitize_file_name(base);
            if clean != "gloam-download" || base.is_empty() {
                return clean;
            }
        }
    }
    if let Some(header) = content_disposition {
        if let Some(name) = content_disposition_filename(header) {
            return name;
        }
    }
    let path = url.split('#').next().unwrap_or(url);
    let path = path.split('?').next().unwrap_or(path);
    let last = path.rsplit('/').next().unwrap_or("");
    if last.is_empty() {
        "gloam-download".to_string()
    } else {
        sanitize_file_name(&percent_decode(last))
    }
}

// ---------------------------------------------------------------------------
// Download Guard: local, offline risk classification by file type
// ---------------------------------------------------------------------------

/// Local risk verdict for a downloaded file. Computed purely from the file
/// name — no network lookups, no reputation services, nothing leaves the PC.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Risk {
    Safe,
    Caution,
    Dangerous,
}

impl Risk {
    pub fn as_str(self) -> &'static str {
        match self {
            Risk::Safe => "safe",
            Risk::Caution => "caution",
            Risk::Dangerous => "dangerous",
        }
    }
}

/// Extensions whose files can run code on Windows (or hide running code).
const DANGEROUS_EXTS: &[&str] = &[
    "exe", "msi", "msp", "bat", "cmd", "com", "scr", "ps1", "psm1", "vbs", "vbe", "js", "jse",
    "wsf", "wsh", "jar", "apk", "cpl", "hta", "lnk", "pif", "reg", "scf", "chm", "iso", "img",
    "vhd", "vhdx", "sys", "ocx", "gadget", "application", "appref-ms", "shb",
];

/// Extensions that are documents/archives users open all the time but that can
/// carry unsafe content (archives hold anything; Office macro docs run code).
const CAUTION_EXTS: &[&str] = &[
    "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "cab", "ace", "arj", "lzh", "docm",
    "xlsm", "pptm", "xlam", "ppam", "dotm", "xltm", "potm", "one", "appx", "msix", "deb", "rpm",
];

fn file_extension(name: &str) -> &str {
    match name.rfind('.') {
        Some(index) if index + 1 < name.len() => &name[index + 1..],
        _ => "",
    }
}

/// Classify a download by its file name:
/// - `dangerous`: executable/script/installer/disk-image types, including the
///   classic double-extension trick (`invoice.pdf.exe`).
/// - `caution`: archives and macro-enabled Office documents.
/// - everything else is `safe`.
///
/// Returns `(risk, double_extension)`. Pure and offline; unit-tested below.
pub fn classify_risk(file_name: &str) -> (Risk, bool) {
    let lower = file_name.to_ascii_lowercase();
    let ext = file_extension(&lower);
    let dots = lower.matches('.').count();
    let double_extension = DANGEROUS_EXTS.contains(&ext) && dots >= 2;
    if DANGEROUS_EXTS.contains(&ext) {
        return (Risk::Dangerous, double_extension);
    }
    if CAUTION_EXTS.contains(&ext) {
        return (Risk::Caution, false);
    }
    (Risk::Safe, false)
}

/// Parse `Content-Range: bytes start-end/total` (total may be `*`).
pub fn parse_content_range(header: &str) -> Option<(u64, u64, Option<u64>)> {
    let lower = header.to_ascii_lowercase();
    let idx = lower.find("bytes")?;
    let rest = header.get(idx + 5..)?.trim();
    let mut parts = rest.splitn(2, '/');
    let range = parts.next()?.trim();
    let total = parts.next().map(|t| t.trim());
    let (start_text, end_text) = range.split_once('-')?;
    let start = start_text.trim().parse::<u64>().ok()?;
    let end = end_text.trim().parse::<u64>().ok()?;
    if end < start {
        return None;
    }
    let total = total.and_then(|text| text.parse::<u64>().ok());
    Some((start, end, total))
}

pub fn connections_for_size(total: u64) -> u32 {
    if total == 0 {
        1
    } else if total < 512 * 1024 {
        1
    } else if total < 4 * 1024 * 1024 {
        2
    } else if total < 16 * 1024 * 1024 {
        4
    } else {
        MAX_CONNECTIONS
    }
}

/// Inclusive byte range `(start, end)` for segment `index` of `count`.
pub fn segment_range(total: u64, index: u32, count: u32) -> Option<(u64, u64)> {
    if total == 0 || count == 0 || index >= count {
        return None;
    }
    let count = count as u64;
    let index = index as u64;
    let base = total / count;
    let rem = total % count;
    let start = base * index + index.min(rem);
    let length = base + if index < rem { 1 } else { 0 };
    if length == 0 {
        return None;
    }
    Some((start, start + length - 1))
}

pub fn download_dir() -> PathBuf {
    if let Some(profile) = std::env::var_os("USERPROFILE") {
        return PathBuf::from(profile).join("Downloads").join("Gloam");
    }
    Settings::data_dir().join("downloads")
}

fn part_path(target: &Path, index: u32) -> PathBuf {
    let mut os = target.as_os_str().to_os_string();
    os.push(format!(".part{index}"));
    PathBuf::from(os)
}

fn merge_path(target: &Path) -> PathBuf {
    let mut os = target.as_os_str().to_os_string();
    os.push(".gloam-tmp");
    PathBuf::from(os)
}

fn marker_path(target: &Path) -> PathBuf {
    let mut os = target.as_os_str().to_os_string();
    os.push(".gloam-total");
    PathBuf::from(os)
}

fn cleanup_parts(target: &Path) {
    for index in 0..64 {
        let path = part_path(target, index);
        if path.exists() {
            let _ = fs::remove_file(path);
        }
    }
    for path in [merge_path(target), marker_path(target)] {
        if path.exists() {
            let _ = fs::remove_file(path);
        }
    }
}

fn parts_bytes(target: &Path) -> u64 {
    let mut total = 0u64;
    for index in 0..MAX_CONNECTIONS {
        if let Ok(meta) = fs::metadata(part_path(target, index)) {
            total = total.saturating_add(meta.len());
        }
    }
    total
}

fn partial_bytes(target: &Path) -> u64 {
    let parts = parts_bytes(target);
    if parts > 0 {
        return parts;
    }
    fs::metadata(target).map(|m| m.len()).unwrap_or(0)
}

fn unique_target(dir: &Path, file_name: &str, used: &[PathBuf]) -> PathBuf {
    let dot = file_name.rfind('.');
    let (stem, ext) = match dot {
        Some(index) if index > 0 => (&file_name[..index], &file_name[index..]),
        _ => (file_name, ""),
    };
    for n in 0..500u32 {
        let candidate_name = if n == 0 {
            file_name.to_string()
        } else {
            format!("{stem} ({n}){ext}")
        };
        let candidate = dir.join(&candidate_name);
        if !candidate.exists() && !used.iter().any(|p| p == &candidate) {
            return candidate;
        }
    }
    dir.join(format!("{stem} (500){ext}"))
}

// ---------------------------------------------------------------------------
// WinHTTP transport
// ---------------------------------------------------------------------------

struct HttpRequest {
    session: *mut c_void,
    connection: *mut c_void,
    request: *mut c_void,
}

impl Drop for HttpRequest {
    fn drop(&mut self) {
        unsafe {
            if !self.request.is_null() {
                let _ = WinHttpCloseHandle(self.request);
            }
            if !self.connection.is_null() {
                let _ = WinHttpCloseHandle(self.connection);
            }
            if !self.session.is_null() {
                let _ = WinHttpCloseHandle(self.session);
            }
        }
    }
}

fn user_agent() -> String {
    format!(
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) \
         Chrome/126.0.0.0 Safari/537.36 Gloam/{}",
        env!("CARGO_PKG_VERSION")
    )
}

fn open_request(url: &str, headers: &str) -> Result<HttpRequest, String> {
    let target = parse_http_url(url)?;
    let agent = wide(&user_agent());
    let host_w = wide(&target.host);
    let path_w = wide(&target.path);
    let verb_w = wide("GET");
    let headers_w = wide(headers);
    let headers_slice = if headers_w.len() > 1 {
        &headers_w[..headers_w.len() - 1]
    } else {
        &[][..]
    };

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
        return Err("Could not start an HTTP connection (WinHTTP).".into());
    }
    let mut req = HttpRequest {
        session,
        connection: std::ptr::null_mut(),
        request: std::ptr::null_mut(),
    };
    unsafe {
        let _ = WinHttpSetTimeouts(req.session, 10_000, 15_000, 15_000, 45_000);
    }

    let connection = unsafe {
        WinHttpConnect(
            req.session,
            PCWSTR(host_w.as_ptr()),
            target.port,
            0,
        )
    };
    if connection.is_null() {
        return Err(format!("Could not connect to {}.", target.host));
    }
    req.connection = connection;

    let flags = if target.secure {
        WINHTTP_FLAG_SECURE
    } else {
        WINHTTP_OPEN_REQUEST_FLAGS(0)
    };
    let request = unsafe {
        WinHttpOpenRequest(
            req.connection,
            PCWSTR(verb_w.as_ptr()),
            PCWSTR(path_w.as_ptr()),
            PCWSTR::null(),
            PCWSTR::null(),
            std::ptr::null(),
            flags,
        )
    };
    if request.is_null() {
        return Err("Could not create an HTTP request.".into());
    }
    req.request = request;

    let policy: u32 = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
    unsafe {
        let _ = WinHttpSetOption(
            Some(req.request as *const c_void),
            WINHTTP_OPTION_REDIRECT_POLICY,
            Some(&policy.to_le_bytes()),
        );
        WinHttpSendRequest(
            req.request,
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
    .map_err(|e| format!("Could not send the download request: {e}"))?;

    unsafe { WinHttpReceiveResponse(req.request, std::ptr::null_mut()) }
        .map_err(|e| format!("Could not reach the download server: {e}"))?;

    Ok(req)
}

fn query_status(request: *mut c_void) -> Result<u32, String> {
    let mut status: u32 = 0;
    let mut len = std::mem::size_of::<u32>() as u32;
    unsafe {
        WinHttpQueryHeaders(
            request,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            PCWSTR::null(),
            Some(&mut status as *mut u32 as *mut c_void),
            &mut len,
            std::ptr::null_mut(),
        )
    }
    .map_err(|e| format!("Could not read the download response status: {e}"))?;
    Ok(status)
}

fn query_header_string(request: *mut c_void, query: u32) -> Option<String> {
    let mut len: u32 = 0;
    // First call with a null buffer only asks for the required size and is
    // expected to fail with ERROR_INSUFFICIENT_BUFFER; its length is kept.
    unsafe {
        let _ = WinHttpQueryHeaders(
            request,
            query,
            PCWSTR::null(),
            None,
            &mut len,
            std::ptr::null_mut(),
        );
    }
    if len == 0 {
        return None;
    }
    let mut buffer = vec![0u16; (len as usize / 2) + 2];
    let mut len2 = (buffer.len() * 2) as u32;
    if unsafe {
        WinHttpQueryHeaders(
            request,
            query,
            PCWSTR::null(),
            Some(buffer.as_mut_ptr() as *mut c_void),
            &mut len2,
            std::ptr::null_mut(),
        )
    }
    .is_err()
    {
        return None;
    }
    let chars = (len2 as usize / 2).min(buffer.len());
    let slice = &buffer[..chars];
    let end = slice.iter().position(|&c| c == 0).unwrap_or(slice.len());
    if end == 0 {
        None
    } else {
        Some(String::from_utf16_lossy(&slice[..end]))
    }
}

fn content_length(request: *mut c_void) -> u64 {
    query_header_string(request, WINHTTP_QUERY_CONTENT_LENGTH)
        .and_then(|text| text.trim().parse::<u64>().ok())
        .unwrap_or(0)
}

fn content_range(request: *mut c_void) -> Option<(u64, u64, Option<u64>)> {
    query_header_string(request, WINHTTP_QUERY_CONTENT_RANGE)
        .and_then(|text| parse_content_range(&text))
}

fn send_request(spec: &WorkerSpec, range: Option<&str>) -> Result<(HttpRequest, u32), String> {
    let mut headers = format!(
        "Accept: */*\r\nAccept-Encoding: identity\r\nUser-Agent: {}\r\n",
        user_agent()
    );
    if is_http_url(&spec.page_url) && !spec.page_url.contains(['\r', '\n']) {
        headers.push_str(&format!("Referer: {}\r\n", spec.page_url));
    }
    if let Some(range) = range {
        headers.push_str(&format!("Range: {range}\r\n"));
    }
    let request = open_request(&spec.url, &headers)?;
    let status = query_status(request.request)?;
    Ok((request, status))
}

fn is_http_url(url: &str) -> bool {
    let lower = url.trim().to_ascii_lowercase();
    lower.starts_with("http://") || lower.starts_with("https://")
}

fn read_body_into(
    request: *mut c_void,
    control: &Control,
    mut sink: impl FnMut(&[u8]) -> Result<(), String>,
) -> Result<(), String> {
    let mut buffer = vec![0u8; READ_CHUNK];
    loop {
        if control.stop.load(Ordering::SeqCst) {
            return Ok(());
        }
        let mut available: u32 = 0;
        unsafe { WinHttpQueryDataAvailable(request, &mut available) }
            .map_err(|e| format!("The download connection was interrupted: {e}"))?;
        if available == 0 {
            break;
        }
        let to_read = (available as usize).min(buffer.len());
        let mut read: u32 = 0;
        unsafe {
            WinHttpReadData(
                request,
                buffer.as_mut_ptr() as *mut c_void,
                to_read as u32,
                &mut read,
            )
        }
        .map_err(|e| format!("Reading the download failed: {e}"))?;
        if read == 0 {
            break;
        }
        if control.stop.load(Ordering::SeqCst) {
            return Ok(());
        }
        sink(&buffer[..read as usize])?;
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Worker side
// ---------------------------------------------------------------------------

struct Control {
    stop: AtomicBool,
    cancel: AtomicBool,
}

impl Control {
    fn new() -> Self {
        Self {
            stop: AtomicBool::new(false),
            cancel: AtomicBool::new(false),
        }
    }
    fn stop(&self) -> bool {
        self.stop.load(Ordering::SeqCst)
    }
    fn cancelled(&self) -> bool {
        self.cancel.load(Ordering::SeqCst)
    }
}

struct WorkerSpec {
    id: u64,
    generation: u64,
    url: String,
    page_url: String,
    target: PathBuf,
    known_total: u64,
}

#[derive(Clone, Copy)]
struct Reporter {
    hwnd_addr: usize,
    id: u64,
    generation: u64,
}

impl Reporter {
    fn meta(self, total: u64, connections: u32) {
        post_event(
            self.hwnd_addr,
            DownloadEvent::Meta {
                id: self.id,
                generation: self.generation,
                total,
                connections,
            },
        );
    }
    fn progress(self, received: u64, total: u64) {
        post_event(
            self.hwnd_addr,
            DownloadEvent::Progress {
                id: self.id,
                generation: self.generation,
                received,
                total,
            },
        );
    }
}

enum WorkerEnd {
    Done { received: u64, total: u64 },
    Stopped { received: u64, total: u64 },
    Failed { error: String, total: u64 },
}

fn spawn_worker(hwnd: HWND, spec: WorkerSpec, control: Arc<Control>) -> Result<(), String> {
    let hwnd_addr = hwnd.0 as usize;
    thread::Builder::new()
        .name(format!("gloam-download-{}", spec.id))
        .spawn(move || run_download(hwnd_addr, spec, control))
        .map(|_| ())
        .map_err(|e| format!("Could not start the download worker: {e}"))
}

fn run_download(hwnd_addr: usize, spec: WorkerSpec, control: Arc<Control>) {
    let target = spec.target.clone();
    let reporter = Reporter {
        hwnd_addr,
        id: spec.id,
        generation: spec.generation,
    };
    let end = download_inner(&spec, &control, reporter);
    if control.cancelled() {
        cleanup_parts(&target);
        let _ = fs::remove_file(&target);
        return;
    }
    match end {
        WorkerEnd::Done { received, total } => post_event(
            hwnd_addr,
            DownloadEvent::Done {
                id: spec.id,
                generation: spec.generation,
                received,
                total,
            },
        ),
        WorkerEnd::Stopped { received, total } => {
            let paused_at = received.max(partial_bytes(&target));
            post_event(
                hwnd_addr,
                DownloadEvent::Paused {
                    id: spec.id,
                    generation: spec.generation,
                    received: paused_at,
                    total,
                },
            )
        }
        WorkerEnd::Failed { error, total } => post_event(
            hwnd_addr,
            DownloadEvent::Failed {
                id: spec.id,
                generation: spec.generation,
                received: partial_bytes(&target),
                total,
                error,
            },
        ),
    }
}

fn download_inner(spec: &WorkerSpec, control: &Control, reporter: Reporter) -> WorkerEnd {
    let target = &spec.target;
    if let Some(parent) = target.parent() {
        if let Err(err) = fs::create_dir_all(parent) {
            return WorkerEnd::Failed {
                error: format!("Could not create the downloads folder: {err}"),
                total: spec.known_total,
            };
        }
    }

    // A task that already holds data across restarts is checked against the
    // server first so resumed range downloads keep their original layout.
    if parts_bytes(target) > 0 {
        match send_request(spec, Some("bytes=0-0")) {
            Ok((request, status)) => match status {
                206 => {
                    let total = content_range(request.request)
                        .and_then(|(_, _, total)| total)
                        .unwrap_or(spec.known_total);
                    let connections = connections_for_size(total);
                    drop(request);
                    if total > 0 && connections > 1 {
                        let marker_ok = fs::read_to_string(marker_path(target))
                            .map(|text| text.trim() == total.to_string())
                            .unwrap_or(false);
                        if !marker_ok {
                            cleanup_parts(target);
                        }
                        return run_segmented(spec, control, reporter, total, connections);
                    }
                    cleanup_parts(target);
                }
                200 => {
                    cleanup_parts(target);
                    let total = content_length(request.request);
                    return stream_single(spec, control, reporter, request, 0, false, total);
                }
                other => {
                    return WorkerEnd::Failed {
                        error: format!("The download server returned HTTP {other}."),
                        total: spec.known_total,
                    };
                }
            },
            Err(err) => {
                return WorkerEnd::Failed {
                    error: err,
                    total: spec.known_total,
                };
            }
        }
    }

    let mut attempt = 0;
    loop {
        attempt += 1;
        if control.stop() {
            return WorkerEnd::Stopped {
                received: partial_bytes(target),
                total: spec.known_total,
            };
        }
        let existing = fs::metadata(target).map(|m| m.len()).unwrap_or(0);
        if existing > 0 && spec.known_total > 0 && existing >= spec.known_total {
            return WorkerEnd::Done {
                received: existing,
                total: spec.known_total,
            };
        }
        let range = if existing > 0 {
            format!("bytes={existing}-")
        } else {
            "bytes=0-".to_string()
        };
        let (request, status) = match send_request(spec, Some(&range)) {
            Ok(value) => value,
            Err(err) => {
                return WorkerEnd::Failed {
                    error: err,
                    total: spec.known_total,
                };
            }
        };
        match status {
            206 => {
                let cr = content_range(request.request);
                let start = cr.map(|c| c.0).unwrap_or(if existing > 0 { existing } else { 0 });
                let total = cr.and_then(|c| c.2).unwrap_or(0);
                if existing == 0 && total > 0 && connections_for_size(total) > 1 {
                    drop(request);
                    return run_segmented(spec, control, reporter, total, connections_for_size(total));
                }
                let append = existing > 0 && start == existing;
                let hint = if total > 0 {
                    total
                } else {
                    content_length(request.request)
                };
                return stream_single(
                    spec,
                    control,
                    reporter,
                    request,
                    if append { existing } else { 0 },
                    append,
                    hint,
                );
            }
            200 => {
                if existing > 0 {
                    let _ = fs::remove_file(target);
                }
                let total = content_length(request.request);
                return stream_single(spec, control, reporter, request, 0, false, total);
            }
            416 if existing > 0 && attempt == 1 => {
                drop(request);
                let _ = fs::remove_file(target);
                cleanup_parts(target);
                continue;
            }
            416 if existing == 0 && attempt == 1 => {
                drop(request);
                match send_request(spec, None) {
                    Ok((request, status)) if status == 200 => {
                        let total = content_length(request.request);
                        return stream_single(spec, control, reporter, request, 0, false, total);
                    }
                    Ok((_, other)) => {
                        return WorkerEnd::Failed {
                            error: format!("The download server returned HTTP {other}."),
                            total: 0,
                        };
                    }
                    Err(err) => {
                        return WorkerEnd::Failed { error: err, total: 0 };
                    }
                }
            }
            other => {
                return WorkerEnd::Failed {
                    error: format!("The download server returned HTTP {other}."),
                    total: spec.known_total,
                };
            }
        }
    }
}

fn stream_single(
    spec: &WorkerSpec,
    control: &Control,
    reporter: Reporter,
    request: HttpRequest,
    start_offset: u64,
    append: bool,
    total_hint: u64,
) -> WorkerEnd {
    let target = &spec.target;
    reporter.meta(total_hint, 1);
    let mut file = match OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .open(target)
    {
        Ok(file) => file,
        Err(err) => {
            return WorkerEnd::Failed {
                error: format!("Could not open the download file: {err}"),
                total: total_hint,
            };
        }
    };
    if append {
        if let Err(err) = file
            .seek(SeekFrom::Start(start_offset))
            .and_then(|_| file.set_len(start_offset))
        {
            return WorkerEnd::Failed {
                error: format!("Could not resume the download file: {err}"),
                total: total_hint,
            };
        }
    } else if let Err(err) = file.set_len(0).and_then(|_| file.seek(SeekFrom::Start(0))) {
        return WorkerEnd::Failed {
            error: format!("Could not prepare the download file: {err}"),
            total: total_hint,
        };
    }
    let mut received = start_offset;
    let mut total = total_hint;
    let mut last_report = Instant::now();
    let result = read_body_into(request.request, control, |chunk| {
        file.write_all(chunk)
            .map_err(|e| format!("Could not write the download file: {e}"))?;
        received += chunk.len() as u64;
        if last_report.elapsed() >= PROGRESS_STEP {
            last_report = Instant::now();
            reporter.progress(received, total);
        }
        Ok(())
    });
    let _ = file.flush();
    drop(file);
    if control.stop() {
        return WorkerEnd::Stopped {
            received,
            total,
        };
    }
    if let Err(error) = result {
        return WorkerEnd::Failed { error, total };
    }
    if total == 0 {
        total = received;
    }
    if received < total {
        return WorkerEnd::Failed {
            error: "The download ended early. Resume to keep going.".into(),
            total,
        };
    }
    reporter.progress(received, total);
    WorkerEnd::Done { received, total }
}

fn run_segmented(
    spec: &WorkerSpec,
    control: &Control,
    reporter: Reporter,
    total: u64,
    connections: u32,
) -> WorkerEnd {
    let target = &spec.target;
    let mut ranges: Vec<(u32, u64, u64)> = Vec::new();
    for index in 0..connections {
        if let Some((start, end)) = segment_range(total, index, connections) {
            ranges.push((index, start, end));
        }
    }
    if ranges.is_empty() {
        return WorkerEnd::Failed {
            error: "Could not plan the download segments.".into(),
            total,
        };
    }
    if let Err(err) = fs::write(marker_path(target), total.to_string()) {
        return WorkerEnd::Failed {
            error: format!("Could not prepare the downloads folder: {err}"),
            total,
        };
    }
    let active = ranges.len() as u32;
    reporter.meta(total, active);
    let received = Arc::new(AtomicU64::new(0));
    for (index, start, end) in &ranges {
        let part = part_path(target, *index);
        let seg_len = end - start + 1;
        let current = fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
        let clamped = current.min(seg_len);
        if current > clamped {
            if let Ok(file) = OpenOptions::new().write(true).open(&part) {
                let _ = file.set_len(clamped);
            }
        }
        received.fetch_add(clamped, Ordering::SeqCst);
    }
    let last_report = Arc::new(Mutex::new(Instant::now()));
    let abort = AtomicBool::new(false);
    let first_error: Mutex<Option<String>> = Mutex::new(None);

    thread::scope(|scope| {
        for (index, start, end) in &ranges {
            let received = Arc::clone(&received);
            let last_report = Arc::clone(&last_report);
            let abort = &abort;
            let first_error = &first_error;
            scope.spawn(move || {
                let result = download_segment(
                    spec,
                    control,
                    reporter,
                    *index,
                    *start,
                    *end,
                    total,
                    &received,
                    &last_report,
                    abort,
                );
                if let Err(error) = result {
                    abort.store(true, Ordering::SeqCst);
                    if let Ok(mut slot) = first_error.lock() {
                        if slot.is_none() {
                            *slot = Some(error);
                        }
                    }
                }
            });
        }
    });

    if control.stop() {
        return WorkerEnd::Stopped {
            received: received.load(Ordering::SeqCst),
            total,
        };
    }
    if let Some(error) = first_error.lock().ok().and_then(|slot| slot.clone()) {
        return WorkerEnd::Failed { error, total };
    }
    for (index, start, end) in &ranges {
        let expected = end - start + 1;
        let actual = fs::metadata(part_path(target, *index))
            .map(|m| m.len())
            .unwrap_or(0);
        if actual != expected {
            return WorkerEnd::Failed {
                error: "A download segment ended early. Resume to keep going.".into(),
                total,
            };
        }
    }
    let tmp = merge_path(target);
    let merge_result = (|| -> Result<(), String> {
        let mut out = File::create(&tmp).map_err(|e| format!("Could not create the final file: {e}"))?;
        let mut buffer = vec![0u8; READ_CHUNK];
        for (index, _, _) in &ranges {
            let mut part = File::open(part_path(target, *index))
                .map_err(|e| format!("Could not read a download segment: {e}"))?;
            loop {
                let read = part
                    .read(&mut buffer)
                    .map_err(|e| format!("Could not read a download segment: {e}"))?;
                if read == 0 {
                    break;
                }
                out.write_all(&buffer[..read])
                    .map_err(|e| format!("Could not write the downloaded file: {e}"))?;
            }
        }
        out.flush().map_err(|e| format!("Could not save the downloaded file: {e}"))?;
        drop(out);
        if target.exists() {
            fs::remove_file(target)
                .map_err(|e| format!("Could not replace the downloaded file: {e}"))?;
        }
        fs::rename(&tmp, target)
            .map_err(|e| format!("Could not save the downloaded file: {e}"))?;
        Ok(())
    })();
    if let Err(error) = merge_result {
        let _ = fs::remove_file(&tmp);
        return WorkerEnd::Failed { error, total };
    }
    cleanup_parts(target);
    reporter.progress(total, total);
    WorkerEnd::Done {
        received: total,
        total,
    }
}

#[allow(clippy::too_many_arguments)]
fn download_segment(
    spec: &WorkerSpec,
    control: &Control,
    reporter: Reporter,
    index: u32,
    start: u64,
    end: u64,
    total: u64,
    received: &AtomicU64,
    last_report: &Mutex<Instant>,
    abort: &AtomicBool,
) -> Result<(), String> {
    let target = &spec.target;
    let part = part_path(target, index);
    let seg_len = end - start + 1;
    let mut existing = fs::metadata(&part).map(|m| m.len()).unwrap_or(0).min(seg_len);
    if existing == seg_len {
        return Ok(());
    }
    let mut attempts = 0u32;
    while existing < seg_len {
        if control.stop() || abort.load(Ordering::SeqCst) {
            return Ok(());
        }
        let range = format!("bytes={}-{}", start + existing, end);
        let attempt = (|| -> Result<(), String> {
            let (request, status) = send_request(spec, Some(&range))?;
            if status == 200 {
                return Err("The server stopped supporting range requests.".into());
            }
            if status != 206 {
                return Err(format!("The download server returned HTTP {status}."));
            }
            if let Some((cr_start, _, _)) = content_range(request.request) {
                if cr_start != start + existing {
                    return Err("The server returned an unexpected byte range.".into());
                }
            }
            let mut file = OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(false)
                .open(&part)
                .map_err(|e| format!("Could not open a download segment file: {e}"))?;
            file.seek(SeekFrom::Start(existing))
                .and_then(|_| file.set_len(existing))
                .map_err(|e| format!("Could not prepare a download segment file: {e}"))?;
            let result = read_body_into(request.request, control, |chunk| {
                let remaining = seg_len - existing;
                let take = (chunk.len() as u64).min(remaining) as usize;
                if take == 0 {
                    return Ok(());
                }
                file.write_all(&chunk[..take])
                    .map_err(|e| format!("Could not write a download segment: {e}"))?;
                existing += take as u64;
                let now_total = received.fetch_add(take as u64, Ordering::SeqCst) + take as u64;
                if let Ok(mut last) = last_report.lock() {
                    if last.elapsed() >= PROGRESS_STEP {
                        *last = Instant::now();
                        reporter.progress(now_total, total);
                    }
                }
                Ok(())
            });
            let _ = file.flush();
            result
        })();
        if control.stop() || abort.load(Ordering::SeqCst) {
            return Ok(());
        }
        match attempt {
            Ok(()) => {
                if existing >= seg_len {
                    return Ok(());
                }
                attempts += 1;
                if attempts > 3 {
                    return Err("A download segment ended early.".into());
                }
                thread::sleep(Duration::from_millis(300 * attempts as u64));
            }
            Err(error) => {
                attempts += 1;
                if attempts > 3 {
                    return Err(error);
                }
                thread::sleep(Duration::from_millis(300 * attempts as u64));
            }
        }
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Events (worker -> UI thread)
// ---------------------------------------------------------------------------

pub enum DownloadEvent {
    Meta {
        id: u64,
        generation: u64,
        total: u64,
        connections: u32,
    },
    Progress {
        id: u64,
        generation: u64,
        received: u64,
        total: u64,
    },
    Paused {
        id: u64,
        generation: u64,
        received: u64,
        total: u64,
    },
    Done {
        id: u64,
        generation: u64,
        received: u64,
        total: u64,
    },
    Failed {
        id: u64,
        generation: u64,
        received: u64,
        total: u64,
        error: String,
    },
}

static DOWNLOAD_INBOX: OnceLock<Mutex<Vec<DownloadEvent>>> = OnceLock::new();

fn inbox() -> &'static Mutex<Vec<DownloadEvent>> {
    DOWNLOAD_INBOX.get_or_init(|| Mutex::new(Vec::new()))
}

fn post_event(hwnd_addr: usize, event: DownloadEvent) {
    if let Ok(mut queue) = inbox().lock() {
        queue.push(event);
    }
    let hwnd = HWND(hwnd_addr as *mut c_void);
    unsafe {
        let _ = PostMessageW(Some(hwnd), WM_GLOAM_EVENT, WPARAM(0), LPARAM(0));
    }
}

pub fn take_events() -> Vec<DownloadEvent> {
    inbox()
        .lock()
        .map(|mut queue| std::mem::take(&mut *queue))
        .unwrap_or_default()
}

// ---------------------------------------------------------------------------
// Serializable state for the UI
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadView {
    pub id: u64,
    pub url: String,
    pub page_url: String,
    pub page_title: String,
    pub file_name: String,
    pub path: String,
    pub folder: String,
    pub host: String,
    pub source_host: String,
    /// queued | running | paused | done | failed
    pub status: String,
    pub received: u64,
    pub total: u64,
    pub percent: u32,
    /// Live bytes/second while running; 0 otherwise.
    pub speed: u64,
    /// Seconds remaining while known; 0 otherwise.
    pub eta_seconds: u64,
    pub connections: u32,
    /// safe | caution | dangerous (Download Guard, from the file name)
    pub risk: String,
    /// True for the double-extension trick (e.g. `invoice.pdf.exe`).
    pub double_extension: bool,
    pub error: String,
    pub created_at: u64,
    pub completed_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct TaskRecord {
    id: u64,
    url: String,
    #[serde(default)]
    page_url: String,
    #[serde(default)]
    page_title: String,
    file_name: String,
    path: String,
    /// queued | running | paused | done | failed
    status: String,
    received: u64,
    total: u64,
    #[serde(default)]
    connections: u32,
    #[serde(default)]
    risk: String,
    #[serde(default)]
    double_extension: bool,
    #[serde(default)]
    error: String,
    created_at: u64,
    #[serde(default)]
    completed_at: u64,
    #[serde(skip)]
    generation: u64,
}

#[derive(Clone, Copy)]
struct SpeedSample {
    at: Instant,
    bytes: u64,
    speed: u64,
}

pub struct DownloadRuntime {
    tasks: Vec<TaskRecord>,
    controls: HashMap<u64, Arc<Control>>,
    samples: HashMap<u64, SpeedSample>,
    next_id: u64,
    next_generation: u64,
    last_persist: Instant,
}

impl Default for DownloadRuntime {
    fn default() -> Self {
        Self::new()
    }
}

fn meta_path() -> PathBuf {
    Settings::data_dir().join("downloads.json")
}

impl DownloadRuntime {
    pub fn new() -> Self {
        let mut runtime = Self {
            tasks: Vec::new(),
            controls: HashMap::new(),
            samples: HashMap::new(),
            next_id: 1,
            next_generation: 1,
            last_persist: Instant::now(),
        };
        runtime.load();
        runtime
    }

    fn load(&mut self) {
        let Ok(text) = fs::read_to_string(meta_path()) else {
            return;
        };
        let Ok(records) = serde_json::from_str::<Vec<TaskRecord>>(&text) else {
            return;
        };
        for mut record in records {
            if record.url.is_empty() || record.path.is_empty() {
                continue;
            }
            let path = PathBuf::from(&record.path);
            if record.status == "done" {
                if !path.exists() {
                    continue;
                }
                record.generation = 0;
                self.tasks.push(record);
                continue;
            }
            if record.status == "running" || record.status == "queued" {
                record.status = "paused".into();
            }
            record.generation = 0;
            record.connections = 0;
            record.received = partial_bytes(&path);
            if record.received == 0 && record.status == "failed" {
                // Keep failed entries so the user can retry them.
            }
            self.tasks.push(record);
        }
        if self.tasks.len() > MAX_SAVED_TASKS {
            let remove = self.tasks.len() - MAX_SAVED_TASKS;
            self.tasks.drain(0..remove);
        }
        let max_id = self.tasks.iter().map(|t| t.id).max().unwrap_or(0);
        self.next_id = max_id.saturating_add(1).max(1);
    }

    fn save(&mut self) {
        let text = match serde_json::to_string(&self.tasks) {
            Ok(text) => text,
            Err(_) => return,
        };
        let path = meta_path();
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let tmp = path.with_extension("json.tmp");
        if fs::write(&tmp, text).is_ok() {
            if fs::rename(&tmp, &path).is_err() {
                let _ = fs::copy(&tmp, &path);
                let _ = fs::remove_file(&tmp);
            }
        }
        self.last_persist = Instant::now();
    }

    pub fn is_downloading(&self) -> bool {
        self.tasks
            .iter()
            .any(|t| t.status == "running" || t.status == "queued")
    }

    /// Stop active workers and persist them as paused so the next launch can
    /// resume them. Called while the app is shutting down.
    pub fn shutdown(&mut self) {
        let mut changed = false;
        for task in &mut self.tasks {
            if task.status == "running" || task.status == "queued" {
                if let Some(control) = self.controls.get(&task.id) {
                    control.stop.store(true, Ordering::SeqCst);
                }
                let path = PathBuf::from(&task.path);
                task.status = "paused".into();
                task.connections = 0;
                task.received = partial_bytes(&path);
                changed = true;
            }
        }
        self.controls.clear();
        self.samples.clear();
        if changed {
            self.save();
        }
    }

    pub fn views(&self) -> Vec<DownloadView> {
        let mut list = self.tasks.clone();
        list.sort_by(|a, b| {
            b.created_at
                .cmp(&a.created_at)
                .then_with(|| b.id.cmp(&a.id))
        });
        list.into_iter()
            .map(|task| {
                let percent = if task.total > 0 {
                    ((task.received.min(task.total) as u128 * 100) / task.total as u128) as u32
                } else {
                    0
                };
                let speed = if task.status == "running" {
                    self.samples.get(&task.id).map(|s| s.speed).unwrap_or(0)
                } else {
                    0
                };
                let eta_seconds = if speed > 0 && task.total > task.received {
                    (task.total - task.received) / speed
                } else {
                    0
                };
                let path = PathBuf::from(&task.path);
                let folder = path
                    .parent()
                    .map(|p| p.to_string_lossy().to_string())
                    .unwrap_or_default();
                let source_url = if task.page_url.is_empty() {
                    task.url.as_str()
                } else {
                    task.page_url.as_str()
                };
                DownloadView {
                    id: task.id,
                    url: task.url.clone(),
                    host: theme::host_of(&task.url),
                    source_host: theme::host_of(source_url),
                    page_url: task.page_url.clone(),
                    page_title: task.page_title.clone(),
                    file_name: task.file_name.clone(),
                    path: task.path.clone(),
                    folder,
                    status: task.status.clone(),
                    received: task.received,
                    total: task.total,
                    percent,
                    speed,
                    eta_seconds,
                    connections: if task.status == "running" {
                        task.connections
                    } else {
                        0
                    },
                    risk: if task.risk.is_empty() {
                        "safe".to_string()
                    } else {
                        task.risk.clone()
                    },
                    double_extension: task.double_extension,
                    error: task.error.clone(),
                    created_at: task.created_at,
                    completed_at: task.completed_at,
                }
            })
            .collect()
    }

    pub fn start(
        &mut self,
        hwnd: HWND,
        url: String,
        page_url: String,
        page_title: String,
        suggested_path: Option<String>,
        content_disposition: Option<String>,
    ) -> Result<u64, String> {
        parse_http_url(&url)?;
        let file_name = file_name_from(
            &url,
            content_disposition.as_deref(),
            suggested_path.as_deref(),
        );
        let (risk, double_extension) = classify_risk(&file_name);
        let dir = download_dir();
        fs::create_dir_all(&dir)
            .map_err(|e| format!("Could not create the Gloam downloads folder: {e}"))?;
        let used: Vec<PathBuf> = self.tasks.iter().map(|t| PathBuf::from(&t.path)).collect();
        let target = unique_target(&dir, &file_name, &used);
        let name = target
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or(file_name);
        let id = self.next_id;
        self.next_id = self.next_id.saturating_add(1).max(1);
        let record = TaskRecord {
            id,
            url,
            page_url: if is_http_url(&page_url) {
                page_url
            } else {
                String::new()
            },
            page_title: page_title.chars().take(200).collect(),
            file_name: name,
            path: target.to_string_lossy().to_string(),
            status: "running".into(),
            received: 0,
            total: 0,
            connections: 0,
            risk: risk.as_str().to_string(),
            double_extension,
            error: String::new(),
            created_at: now_unix(),
            completed_at: 0,
            generation: 0,
        };
        self.tasks.push(record);
        if self.tasks.len() > MAX_SAVED_TASKS {
            self.prune_finished();
        }
        self.spawn_new_generation(hwnd, id)?;
        self.save();
        Ok(id)
    }

    fn spawn_new_generation(&mut self, hwnd: HWND, id: u64) -> Result<(), String> {
        let Some(index) = self.tasks.iter().position(|t| t.id == id) else {
            return Ok(());
        };
        let generation = self.next_generation;
        self.next_generation = self.next_generation.wrapping_add(1).max(1);
        self.tasks[index].generation = generation;
        self.tasks[index].status = "running".into();
        self.tasks[index].error.clear();
        self.tasks[index].connections = 0;
        self.samples.remove(&id);
        let spec = WorkerSpec {
            id,
            generation,
            url: self.tasks[index].url.clone(),
            page_url: self.tasks[index].page_url.clone(),
            target: PathBuf::from(&self.tasks[index].path),
            known_total: self.tasks[index].total,
        };
        let control = Arc::new(Control::new());
        self.controls.insert(id, Arc::clone(&control));
        if let Err(err) = spawn_worker(hwnd, spec, control) {
            self.controls.remove(&id);
            self.tasks[index].status = "failed".into();
            self.tasks[index].error = err.clone();
            self.save();
            return Err(err);
        }
        Ok(())
    }

    pub fn pause(&mut self, id: u64) {
        let Some(task) = self.tasks.iter_mut().find(|t| t.id == id) else {
            return;
        };
        if task.status != "running" && task.status != "queued" {
            return;
        }
        if let Some(control) = self.controls.get(&id) {
            control.stop.store(true, Ordering::SeqCst);
        }
        task.status = "paused".into();
        self.samples.remove(&id);
        self.save();
    }

    pub fn resume(&mut self, id: u64, hwnd: HWND) -> Result<(), String> {
        let Some(index) = self.tasks.iter().position(|t| t.id == id) else {
            return Ok(());
        };
        let status = self.tasks[index].status.as_str();
        if status != "paused" && status != "failed" {
            return Ok(());
        }
        if self.controls.contains_key(&id) {
            // The previous worker is still unwinding; spawn as soon as it
            // reports that it stopped so two workers never share part files.
            self.tasks[index].status = "queued".into();
            self.save();
            return Ok(());
        }
        let result = self.spawn_new_generation(hwnd, id);
        self.save();
        result
    }

    pub fn cancel(&mut self, id: u64) {
        self.remove_internal(id, true);
    }

    pub fn remove(&mut self, id: u64) {
        self.remove_internal(id, false);
    }

    fn remove_internal(&mut self, id: u64, cancel: bool) {
        let Some(index) = self.tasks.iter().position(|t| t.id == id) else {
            return;
        };
        let task = self.tasks.remove(index);
        let active = task.status == "running" || task.status == "queued";
        if let Some(control) = self.controls.remove(&id) {
            control.cancel.store(true, Ordering::SeqCst);
            control.stop.store(true, Ordering::SeqCst);
        }
        self.samples.remove(&id);
        let target = PathBuf::from(&task.path);
        if cancel || active {
            cleanup_parts(&target);
            let _ = fs::remove_file(&target);
        } else if task.status != "done" {
            cleanup_parts(&target);
            let _ = fs::remove_file(&target);
        }
        self.save();
    }

    pub fn clear_finished(&mut self) {
        let mut kept = Vec::new();
        for task in self.tasks.drain(..) {
            if task.status == "done" || task.status == "failed" {
                if task.status == "failed" {
                    let target = PathBuf::from(&task.path);
                    cleanup_parts(&target);
                    let _ = fs::remove_file(&target);
                }
                continue;
            }
            kept.push(task);
        }
        self.tasks = kept;
        self.save();
    }

    fn prune_finished(&mut self) {
        while self.tasks.len() > MAX_SAVED_TASKS {
            if let Some(index) = self
                .tasks
                .iter()
                .position(|t| t.status == "done" || t.status == "failed")
            {
                self.tasks.remove(index);
            } else {
                break;
            }
        }
    }

    /// Apply one worker event. Returns true when the change should be pushed
    /// to the Downloads page immediately (status transitions).
    pub fn apply_event(&mut self, hwnd: HWND, event: DownloadEvent) -> bool {
        match event {
            DownloadEvent::Meta {
                id,
                generation,
                total,
                connections,
            } => {
                let Some(index) = self.task_index(id, generation) else {
                    return false;
                };
                if total > 0 {
                    self.tasks[index].total = total;
                }
                self.tasks[index].connections = connections;
                false
            }
            DownloadEvent::Progress {
                id,
                generation,
                received,
                total,
            } => {
                let Some(index) = self.task_index(id, generation) else {
                    return false;
                };
                if total > 0 {
                    self.tasks[index].total = total;
                }
                self.tasks[index].received = received;
                if self.tasks[index].status == "running" {
                    let now = Instant::now();
                    match self.samples.get(&id).copied() {
                        Some(prev) => {
                            let dt = now.duration_since(prev.at).as_secs_f64();
                            if dt >= 0.2 {
                                let delta = received.saturating_sub(prev.bytes);
                                let instant = (delta as f64 / dt) as u64;
                                let smoothed = if prev.speed == 0 {
                                    instant
                                } else {
                                    (prev.speed * 2 + instant) / 3
                                };
                                self.samples.insert(
                                    id,
                                    SpeedSample {
                                        at: now,
                                        bytes: received,
                                        speed: smoothed,
                                    },
                                );
                            }
                        }
                        None => {
                            self.samples.insert(
                                id,
                                SpeedSample {
                                    at: now,
                                    bytes: received,
                                    speed: 0,
                                },
                            );
                        }
                    }
                } else {
                    self.samples.remove(&id);
                }
                if self.last_persist.elapsed() >= Duration::from_secs(2) {
                    self.save();
                }
                false
            }
            DownloadEvent::Paused {
                id,
                generation,
                received,
                total,
            } => {
                let Some(index) = self.task_index(id, generation) else {
                    return true;
                };
                self.controls.remove(&id);
                self.samples.remove(&id);
                if total > 0 {
                    self.tasks[index].total = total;
                }
                if received > 0 {
                    self.tasks[index].received = received;
                }
                if self.tasks[index].status == "queued" {
                    if let Err(err) = self.spawn_new_generation(hwnd, id) {
                        self.tasks[index].status = "failed".into();
                        self.tasks[index].error = err;
                    }
                } else if self.tasks[index].status != "done" {
                    self.tasks[index].status = "paused".into();
                }
                self.tasks[index].connections = 0;
                self.save();
                true
            }
            DownloadEvent::Done {
                id,
                generation,
                received,
                total,
            } => {
                let Some(index) = self.task_index(id, generation) else {
                    return true;
                };
                self.controls.remove(&id);
                self.samples.remove(&id);
                let final_total = if total > 0 { total } else { received };
                self.tasks[index].status = "done".into();
                self.tasks[index].received = final_total;
                self.tasks[index].total = final_total;
                self.tasks[index].connections = 0;
                self.tasks[index].error.clear();
                self.tasks[index].completed_at = now_unix();
                self.save();
                true
            }
            DownloadEvent::Failed {
                id,
                generation,
                received,
                total,
                error,
            } => {
                let Some(index) = self.task_index(id, generation) else {
                    return true;
                };
                self.controls.remove(&id);
                self.samples.remove(&id);
                if total > 0 {
                    self.tasks[index].total = total;
                }
                if received > 0 {
                    self.tasks[index].received = received;
                }
                self.tasks[index].status = "failed".into();
                self.tasks[index].connections = 0;
                self.tasks[index].error = error;
                self.save();
                true
            }
        }
    }

    fn task_index(&self, id: u64, generation: u64) -> Option<usize> {
        self.tasks
            .iter()
            .position(|t| t.id == id && t.generation == generation)
    }
}

// ---------------------------------------------------------------------------
// Shell helpers (open file / reveal folder)
// ---------------------------------------------------------------------------

pub fn open_file(path: &str) -> Result<(), String> {
    let path = Path::new(path);
    if !path.exists() {
        return Err("The downloaded file is no longer on disk.".into());
    }
    let operation = wide("open");
    let file = wide(&path.to_string_lossy());
    let result = unsafe {
        ShellExecuteW(
            None,
            PCWSTR(operation.as_ptr()),
            PCWSTR(file.as_ptr()),
            PCWSTR::null(),
            PCWSTR::null(),
            SW_SHOWNORMAL,
        )
    };
    if result.0 as isize <= 32 {
        Err("Windows could not open the downloaded file.".into())
    } else {
        Ok(())
    }
}

pub fn open_folder(path: Option<&str>) -> Result<(), String> {
    let target: PathBuf = match path {
        Some(path) if !path.is_empty() => {
            let p = PathBuf::from(path);
            if p.is_dir() {
                p
            } else {
                p.parent().map(Path::to_path_buf).unwrap_or_else(download_dir)
            }
        }
        _ => download_dir(),
    };
    let _ = fs::create_dir_all(&target);
    let operation = wide("open");
    let folder = wide(&target.to_string_lossy());
    let result = unsafe {
        ShellExecuteW(
            None,
            PCWSTR(operation.as_ptr()),
            PCWSTR(folder.as_ptr()),
            PCWSTR::null(),
            PCWSTR::null(),
            SW_SHOWNORMAL,
        )
    };
    if result.0 as isize <= 32 {
        Err("Windows could not open the downloads folder.".into())
    } else {
        Ok(())
    }
}

pub fn find_path(views: &[DownloadView], id: u64) -> Option<String> {
    views
        .iter()
        .find(|v| v.id == id)
        .map(|v| v.path.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_http_urls_and_rejects_bad_schemes() {
        let https = parse_http_url("https://Example.com:8443/files/a.zip?x=1#frag").unwrap();
        assert!(https.secure);
        assert_eq!(https.host, "Example.com");
        assert_eq!(https.port, 8443);
        assert_eq!(https.path, "/files/a.zip?x=1");

        let http = parse_http_url("http://cdn.test").unwrap();
        assert!(!http.secure);
        assert_eq!(http.host, "cdn.test");
        assert_eq!(http.port, 80);
        assert_eq!(http.path, "/");

        let query = parse_http_url("https://cdn.test?token=1").unwrap();
        assert_eq!(query.path, "/?token=1");

        assert!(parse_http_url("file:///C:/secret.txt").is_err());
        assert!(parse_http_url("blob:https://x.test/abc").is_err());
        assert!(parse_http_url("https://bad\r\nhost/x").is_err());
        assert!(parse_http_url("https:///nohost").is_err());
    }

    #[test]
    fn sanitizes_and_picks_file_names() {
        assert_eq!(sanitize_file_name("C:\\tmp\\pho:to?.png"), "pho_to_.png");
        assert_eq!(sanitize_file_name("   "), "gloam-download");
        assert!(!sanitize_file_name("a/b/../c").contains(".."));
        assert!(sanitize_file_name(&format!("{}.pdf", "x".repeat(200))).chars().count() <= 120);
        assert_eq!(
            content_disposition_filename("attachment; filename=\"report final.pdf\"").as_deref(),
            Some("report final.pdf")
        );
        assert_eq!(
            content_disposition_filename("attachment; filename*=UTF-8''caf%C3%A9.pdf").as_deref(),
            Some("café.pdf")
        );
        assert_eq!(
            file_name_from("https://x.test/files/archive.zip?token=1", None, None),
            "archive.zip"
        );
        assert_eq!(
            file_name_from(
                "https://x.test/download",
                Some("attachment; filename=\"plan.pdf\""),
                Some("C:\\Users\\me\\Downloads\\ignored.pdf")
            ),
            "ignored.pdf"
        );
        assert_eq!(
            file_name_from("https://x.test/a", Some("attachment; filename*=UTF-8''caf%C3%A9.pdf"), None),
            "café.pdf"
        );
    }

    #[test]
    fn classifies_download_risk_offline() {
        assert_eq!(classify_risk("blueprint.pdf").0, Risk::Safe);
        assert_eq!(classify_risk("photo.jpg").0, Risk::Safe);
        assert_eq!(classify_risk("model.ifc").0, Risk::Safe);
        assert_eq!(classify_risk("no-extension").0, Risk::Safe);

        assert_eq!(classify_risk("setup.exe").0, Risk::Dangerous);
        assert_eq!(classify_risk("SETUP.EXE").0, Risk::Dangerous);
        assert_eq!(classify_risk("tool.msi").0, Risk::Dangerous);
        assert_eq!(classify_risk("script.ps1").0, Risk::Dangerous);
        assert_eq!(classify_risk("app.apk").0, Risk::Dangerous);
        assert_eq!(classify_risk("disk.iso").0, Risk::Dangerous);

        assert_eq!(classify_risk("archive.zip").0, Risk::Caution);
        assert_eq!(classify_risk("report.xlsm").0, Risk::Caution);
        assert_eq!(classify_risk("backup.tar.gz").0, Risk::Caution);

        // The classic double-extension trick stays dangerous and is flagged.
        let (risk, double) = classify_risk("invoice.pdf.exe");
        assert_eq!(risk, Risk::Dangerous);
        assert!(double);
        let (risk, double) = classify_risk("photo.jpg.scr");
        assert_eq!(risk, Risk::Dangerous);
        assert!(double);
        // A plain executable is dangerous but not a double extension.
        let (risk, double) = classify_risk("installer.exe");
        assert_eq!(risk, Risk::Dangerous);
        assert!(!double);
        // Safe files never carry the double-extension flag.
        assert!(!classify_risk("notes.txt").1);
    }

    #[test]
    fn parses_content_range_and_plans_segments() {
        assert_eq!(parse_content_range("bytes 100-199/1000"), Some((100, 199, Some(1000))));
        assert_eq!(parse_content_range("bytes 0-0/*"), Some((0, 0, None)));
        assert_eq!(parse_content_range("bytes */1000"), None);
        assert_eq!(parse_content_range("garbage"), None);

        assert_eq!(connections_for_size(0), 1);
        assert_eq!(connections_for_size(100 * 1024), 1);
        assert_eq!(connections_for_size(1024 * 1024), 2);
        assert_eq!(connections_for_size(8 * 1024 * 1024), 4);
        assert_eq!(connections_for_size(100 * 1024 * 1024), 6);

        let ranges: Vec<(u64, u64)> = (0..3).filter_map(|i| segment_range(10, i, 3)).collect();
        assert_eq!(ranges, vec![(0, 3), (4, 6), (7, 9)]);
        let covered: u64 = ranges.iter().map(|(s, e)| e - s + 1).sum();
        assert_eq!(covered, 10);
        assert_eq!(segment_range(2, 2, 3), None);
        assert_eq!(segment_range(0, 0, 1), None);
    }
}
