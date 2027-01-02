//! Password / contact import for Gloam on Windows.
//!
//! Parses exports from Chromium browsers (Chrome, Edge, Brave...), Firefox,
//! password managers and spreadsheets without any network access:
//!   - CSV / TSV (Chrome/Edge/Brave `name,url,username,password,note`,
//!     Firefox `url,username,password,...`, generic password/profile sheets)
//!   - JSON (arrays of login objects or password-manager exports)
//!   - XLSX (first worksheet with a header row, read directly from the ZIP
//!     parts; no Office install or third-party parser needed)
//!
//! Everything stays local. Imported rows pass through the same normalization
//! as the vault itself before being merged.
//!
//! Developed by Ayush Gupta A� Ac 2026 Ayush Gupta

use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};

use flate2::read::DeflateDecoder;
use serde_json::Value;
use windows::core::{PCWSTR, PWSTR};
use windows::Win32::Foundation::HWND;
use windows::Win32::UI::Controls::Dialogs::{GetOpenFileNameW, OPENFILENAMEW, OFN_FILEMUSTEXIST, OFN_NOCHANGEDIR, OFN_PATHMUSTEXIST};

use crate::vault::{VaultLogin, VaultProfile};

const MAX_FILE_BYTES: usize = 32 * 1024 * 1024;
const MAX_XML_PART_BYTES: usize = 16 * 1024 * 1024;
const MAX_XLSX_EXPANDED_BYTES: usize = 48 * 1024 * 1024;
const MAX_ROWS: usize = 20_000;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedImport {
    pub logins: Vec<VaultLogin>,
    pub profiles: Vec<VaultProfile>,
}

impl ParsedImport {
    pub fn total(&self) -> usize {
        self.logins.len() + self.profiles.len()
    }
}

// ---------------------------------------------------------------------------
// File picker
// ---------------------------------------------------------------------------

/// Show the native Open dialog, filtered to password/contact export files.
pub fn pick_import_file(hwnd: HWND) -> Option<PathBuf> {
    let filter: Vec<u16> = "Password exports (*.csv;*.tsv;*.json;*.xlsx;*.xlsm)\0*.csv;*.tsv;*.json;*.xlsx;*.xlsm\0All files (*.*)\0*.*\0\0"
        .encode_utf16()
        .collect();
    let mut file_buf = vec![0u16; 32_768];
    let mut ofn = OPENFILENAMEW {
        lStructSize: std::mem::size_of::<OPENFILENAMEW>() as u32,
        hwndOwner: hwnd,
        lpstrFilter: PCWSTR(filter.as_ptr()),
        nFilterIndex: 1,
        lpstrFile: PWSTR(file_buf.as_mut_ptr()),
        nMaxFile: file_buf.len() as u32,
        Flags: OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR,
        ..Default::default()
    };
    let ok = unsafe { GetOpenFileNameW(&mut ofn) };
    if !ok.as_bool() {
        return None;
    }
    let len = file_buf.iter().position(|&c| c == 0).unwrap_or(0);
    if len == 0 {
        return None;
    }
    let path = String::from_utf16_lossy(&file_buf[..len]);
    Some(PathBuf::from(path))
}

// ---------------------------------------------------------------------------
// Entry point
// ---------------------------------------------------------------------------

pub fn parse_file(path: &Path) -> Result<ParsedImport, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("Could not read file: {e}"))?;
    if bytes.is_empty() {
        return Err("The file is empty".into());
    }
    if bytes.len() > MAX_FILE_BYTES {
        return Err("The file is too large to import (limit 32 MB)".into());
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if ext == "xlsx" || ext == "xlsm" || (bytes.starts_with(b"PK\x03\x04") && has_xlsx_parts(&bytes)) {
        let parsed = parse_xlsx(&bytes);
        if parsed.total() == 0 {
            return Err("No passwords or contact details were found in that workbook. Make sure the first sheet has a header row (name, url, username, password).".into());
        }
        return Ok(parsed);
    }
    if ext == "xls" {
        return Err("Old .xls workbooks aren't supported directly. Save the sheet as .xlsx or .csv and import again.".into());
    }
    let text = decode_text(&bytes);
    let parsed = if ext == "json" || text.trim_start().starts_with('{') || text.trim_start().starts_with('[') {
        parse_json(&text)
    } else {
        parse_table_text(&text)
    };
    if parsed.total() == 0 {
        return Err("No passwords or contact details were found. Use a CSV/XLSX/JSON export with url and password columns (for example Chrome/Brave/Edge password export).".into());
    }
    Ok(parsed)
}

/// Parse an already-decoded export payload with an optional file name hint.
pub fn parse_text(text: &str, file_name: &str) -> ParsedImport {
    let lower = file_name.to_ascii_lowercase();
    let trimmed = text.trim_start_matches('\u{feff}').trim_start();
    if lower.ends_with(".json") || trimmed.starts_with('{') || trimmed.starts_with('[') {
        parse_json(trimmed)
    } else {
        parse_table_text(trimmed)
    }
}

fn decode_text(bytes: &[u8]) -> String {
    if bytes.starts_with(&[0xFF, 0xFE]) {
        let units: Vec<u16> = bytes[2..]
            .chunks_exact(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .collect();
        return String::from_utf16_lossy(&units);
    }
    if bytes.starts_with(&[0xFE, 0xFF]) {
        let units: Vec<u16> = bytes[2..]
            .chunks_exact(2)
            .map(|c| u16::from_be_bytes([c[0], c[1]]))
            .collect();
        return String::from_utf16_lossy(&units);
    }
    let body = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]).unwrap_or(bytes);
    String::from_utf8_lossy(body).into_owned()
}

fn parse_table_text(text: &str) -> ParsedImport {
    let mut parsed = ParsedImport::default();
    let delimiter = detect_delimiter(text);
    let rows = parse_delimited(text, delimiter);
    parsed.merge_rows(&rows);
    parsed
}

fn detect_delimiter(text: &str) -> char {
    let line = text
        .lines()
        .map(str::trim)
        .find(|line| !line.is_empty())
        .unwrap_or("");
    let commas = line.matches(',').count();
    let tabs = line.matches('\t').count();
    let semis = line.matches(';').count();
    if tabs > commas && tabs >= semis {
        '\t'
    } else if semis > commas && semis > tabs {
        ';'
    } else {
        ','
    }
}

// ---------------------------------------------------------------------------
// CSV / TSV
// ---------------------------------------------------------------------------

fn parse_delimited(text: &str, delimiter: char) -> Vec<Vec<String>> {
    let mut rows: Vec<Vec<String>> = Vec::new();
    let mut row: Vec<String> = Vec::new();
    let mut field = String::new();
    let mut in_quotes = false;
    let mut chars = text.chars().peekable();
    while let Some(ch) = chars.next() {
        if in_quotes {
            if ch == '"' {
                if chars.peek() == Some(&'"') {
                    chars.next();
                    field.push('"');
                } else {
                    in_quotes = false;
                }
            } else {
                field.push(ch);
            }
        } else if ch == '"' && field.is_empty() {
            in_quotes = true;
        } else if ch == delimiter {
            row.push(std::mem::take(&mut field));
        } else if ch == '\n' {
            row.push(std::mem::take(&mut field));
            if row.iter().any(|c| !c.trim().is_empty()) {
                rows.push(std::mem::take(&mut row));
            } else {
                row.clear();
            }
            if rows.len() >= MAX_ROWS + 1 {
                break;
            }
        } else if ch == '\r' {
            // Swallow CRLF; lone CR also ends the record.
            if chars.peek() != Some(&'\n') {
                row.push(std::mem::take(&mut field));
                if row.iter().any(|c| !c.trim().is_empty()) {
                    rows.push(std::mem::take(&mut row));
                } else {
                    row.clear();
                }
                if rows.len() >= MAX_ROWS + 1 {
                    break;
                }
            }
        } else {
            field.push(ch);
        }
    }
    if !field.is_empty() || !row.is_empty() {
        row.push(field);
        if row.iter().any(|c| !c.trim().is_empty()) {
            rows.push(row);
        }
    }
    rows
}

impl ParsedImport {
    fn merge_rows(&mut self, rows: &[Vec<String>]) {
        if rows.len() < 2 {
            return;
        }
        let headers: Vec<String> = rows[0]
            .iter()
            .map(|h| h.trim().trim_start_matches('\u{feff}').to_ascii_lowercase())
            .collect();
        let find = |aliases: &[&str]| -> Option<usize> {
            headers.iter().position(|h| {
                let norm = h.replace(' ', "_");
                aliases.iter().any(|a| *a == h || *a == norm)
            })
        };
        let url_idx = find(&[
            "url", "uri", "link", "origin", "site", "website", "host", "login_uri", "web site",
        ]);
        let title_idx = find(&["title", "name", "bookmark", "label", "page", "account"]);
        let user_idx = find(&[
            "username", "user", "login", "login_username", "email", "user_name", "user name",
            "login name",
        ]);
        let pass_idx = find(&["password", "pass", "login_password", "passwd"]);
        let email_idx = find(&["email", "e-mail", "email_address", "emailaddress"]);
        let phone_idx = find(&["phone", "phone_number", "phone number", "telephone", "mobile", "tel"]);
        let address_idx = find(&[
            "address", "street", "street_address", "address1", "address_line1", "address line 1",
        ]);
        let city_idx = find(&["city", "locality", "town"]);
        let state_idx = find(&["state", "province", "region"]);
        let zip_idx = find(&["zip", "zipcode", "zip_code", "postal_code", "postalcode", "postcode"]);
        let country_idx = find(&["country", "country_name"]);
        let company_idx = find(&["company", "organization", "organisation"]);
        let name_idx = find(&["full_name", "full name", "fullname", "display_name"]);

        let is_password = pass_idx.is_some() && url_idx.is_some();
        let has_profile_hints = email_idx.is_some()
            || phone_idx.is_some()
            || address_idx.is_some()
            || city_idx.is_some()
            || zip_idx.is_some();
        let is_profile = !is_password
            && has_profile_hints
            && (url_idx.is_none()
                || address_idx.is_some()
                || city_idx.is_some()
                || zip_idx.is_some()
                || (email_idx.is_some() && phone_idx.is_some()));
        if !is_password && !is_profile {
            return;
        }
        for row in rows.iter().skip(1).take(MAX_ROWS) {
            if row.iter().all(|c| c.trim().is_empty()) {
                continue;
            }
            let cell = |idx: Option<usize>| -> String {
                idx.and_then(|i| row.get(i))
                    .map(|s| s.trim().to_string())
                    .unwrap_or_default()
            };
            if is_password {
                let Some(url) = normalize_export_url(&cell(url_idx)) else {
                    continue;
                };
                let password = cell(pass_idx);
                if password.is_empty() {
                    continue;
                }
                self.logins.push(VaultLogin {
                    url,
                    username: cell(user_idx),
                    password,
                    title: cell(title_idx),
                });
            } else if is_profile {
                let name_idx_final = title_idx.or(name_idx);
                let profile = VaultProfile {
                    name: cell(name_idx_final),
                    email: cell(email_idx),
                    phone: cell(phone_idx),
                    address: cell(address_idx),
                    city: cell(city_idx),
                    state: cell(state_idx),
                    zip: cell(zip_idx),
                    country: cell(country_idx),
                    company: cell(company_idx),
                };
                if !profile.is_empty() {
                    self.profiles.push(profile);
                }
            }
            if self.total() >= MAX_ROWS {
                break;
            }
        }
    }
}

// ---------------------------------------------------------------------------
// JSON
// ---------------------------------------------------------------------------

fn parse_json(text: &str) -> ParsedImport {
    let mut parsed = ParsedImport::default();
    let Ok(value) = serde_json::from_str::<Value>(text) else {
        return parsed;
    };
    collect_json(&value, 0, &mut parsed);
    parsed
}

fn collect_json(value: &Value, depth: usize, out: &mut ParsedImport) {
    if depth > 4 || out.total() >= MAX_ROWS {
        return;
    }
    match value {
        Value::Array(items) => {
            for item in items {
                if out.total() >= MAX_ROWS {
                    break;
                }
                if item.is_object() {
                    collect_json(item, depth + 1, out);
                }
            }
        }
        Value::Object(map) => {
            // Known containers first.
            for key in ["logins", "passwords", "entries", "items", "accounts", "savedLogins"] {
                if let Some(inner) = map.get(key) {
                    if inner.is_array() {
                        collect_json(inner, depth + 1, out);
                    }
                }
            }
            if let Some(inner) = map.get("profiles").or_else(|| map.get("identities")) {
                if inner.is_array() {
                    collect_json(inner, depth + 1, out);
                }
            }
            // Login object?
            let url = obj_str(map, &["url", "uri", "website", "login_uri", "origin", "site", "host", "loginUrl", "websiteUrl"]);
            let password = obj_str(map, &["password", "pass", "login_password", "passwd"]);
            let username = obj_str(map, &["username", "user", "login", "login_username", "email", "userName"]);
            if let (Some(url_raw), Some(password)) = (url, password) {
                if !password.is_empty() {
                    if let Some(url) = normalize_export_url(&url_raw) {
                        let title = obj_str(map, &["title", "name", "label"]).unwrap_or_default();
                        out.logins.push(VaultLogin {
                            url,
                            username: username.unwrap_or_default(),
                            password,
                            title,
                        });
                    }
                }
            }
            // Profile object?
            let profile = VaultProfile {
                name: obj_str(map, &["name", "full_name", "fullName", "display_name"]).unwrap_or_default(),
                email: obj_str(map, &["email", "email_address", "emailAddress"]).unwrap_or_default(),
                phone: obj_str(map, &["phone", "phone_number", "telephone", "mobile"]).unwrap_or_default(),
                address: obj_str(map, &["address", "street", "address1", "address_line1"]).unwrap_or_default(),
                city: obj_str(map, &["city", "locality", "town"]).unwrap_or_default(),
                state: obj_str(map, &["state", "province", "region"]).unwrap_or_default(),
                zip: obj_str(map, &["zip", "zipcode", "zip_code", "postal_code"]).unwrap_or_default(),
                country: obj_str(map, &["country"]).unwrap_or_default(),
                company: obj_str(map, &["company", "organization", "organisation"]).unwrap_or_default(),
            };
            let contact_like = !profile.email.is_empty()
                || !profile.phone.is_empty()
                || !profile.address.is_empty()
                || !profile.city.is_empty();
            if !profile.is_empty() && contact_like {
                out.profiles.push(profile);
            }
        }
        _ => {}
    }
}

fn obj_str(map: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<String> {
    for key in keys {
        if let Some(value) = map.get(*key) {
            match value {
                Value::String(s) => return Some(s.clone()),
                Value::Number(n) => return Some(n.to_string()),
                _ => {}
            }
        }
    }
    // Case-insensitive fallback.
    for (k, value) in map {
        let lower = k.to_ascii_lowercase();
        if keys.iter().any(|key| key.eq_ignore_ascii_case(&lower)) {
            if let Some(s) = value.as_str() {
                return Some(s.to_string());
            }
        }
    }
    None
}

// ---------------------------------------------------------------------------
// XLSX (first worksheet)
// ---------------------------------------------------------------------------

fn read_u16(bytes: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_le_bytes(bytes.get(at..at + 2)?.try_into().ok()?))
}

fn read_u32(bytes: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(bytes.get(at..at + 4)?.try_into().ok()?))
}

fn has_xlsx_parts(bytes: &[u8]) -> bool {
    !zip_parts(
        bytes,
        &["xl/workbook.xml", "xl/sharedStrings.xml", "xl/worksheets/sheet1.xml"],
    )
    .is_empty()
}

/// Minimal ZIP reader: extracts only the named parts using the central
/// directory, inflating method-8 entries with flate2 and capping expansion.
fn zip_parts(bytes: &[u8], wanted: &[&str]) -> HashMap<String, Vec<u8>> {
    let mut parts = HashMap::new();
    if bytes.len() < 22 {
        return parts;
    }
    let Some(eocd) = (0..=bytes.len() - 22)
        .rev()
        .take(65_557)
        .find(|&i| bytes.get(i..i + 4) == Some(&b"PK\x05\x06"[..]))
    else {
        return parts;
    };
    let Some(count) = read_u16(bytes, eocd + 10) else {
        return parts;
    };
    let Some(mut pos) = read_u32(bytes, eocd + 16).map(|v| v as usize) else {
        return parts;
    };
    let mut total_expanded = 0usize;
    for _ in 0..count.min(512) {
        if bytes.get(pos..pos + 4) != Some(&b"PK\x01\x02"[..]) {
            break;
        }
        let Some(method) = read_u16(bytes, pos + 10) else { break };
        let Some(comp_size) = read_u32(bytes, pos + 20).map(|v| v as usize) else { break };
        let Some(uncomp_size) = read_u32(bytes, pos + 24).map(|v| v as usize) else { break };
        let Some(name_len) = read_u16(bytes, pos + 28).map(|v| v as usize) else { break };
        let Some(extra_len) = read_u16(bytes, pos + 30).map(|v| v as usize) else { break };
        let Some(comment_len) = read_u16(bytes, pos + 32).map(|v| v as usize) else { break };
        let Some(local_off) = read_u32(bytes, pos + 42).map(|v| v as usize) else { break };
        let Some(name_bytes) = bytes.get(pos + 46..pos + 46 + name_len) else { break };
        let name = String::from_utf8_lossy(name_bytes).replace('\\', "/");
        let next = pos + 46 + name_len + extra_len + comment_len;
        if next <= pos || next > bytes.len() {
            break;
        }
        pos = next;
        if !wanted.iter().any(|w| name == *w) {
            continue;
        }
        if uncomp_size > MAX_XML_PART_BYTES || total_expanded.saturating_add(uncomp_size) > MAX_XLSX_EXPANDED_BYTES {
            continue;
        }
        if bytes.get(local_off..local_off + 4) != Some(&b"PK\x03\x04"[..]) {
            continue;
        }
        let Some(ln) = read_u16(bytes, local_off + 26).map(|v| v as usize) else { continue };
        let Some(le) = read_u16(bytes, local_off + 28).map(|v| v as usize) else { continue };
        let data_start = local_off + 30 + ln + le;
        let Some(comp) = bytes.get(data_start..data_start.saturating_add(comp_size)) else { continue };
        let mut out = Vec::new();
        let read_ok = match method {
            0 => {
                out.extend_from_slice(comp);
                out.len() <= MAX_XML_PART_BYTES
            }
            8 => {
                let mut decoder = DeflateDecoder::new(comp).take((MAX_XML_PART_BYTES + 1) as u64);
                decoder.read_to_end(&mut out).is_ok() && out.len() <= MAX_XML_PART_BYTES
            }
            _ => false,
        };
        if !read_ok {
            continue;
        }
        total_expanded = total_expanded.saturating_add(out.len());
        if total_expanded > MAX_XLSX_EXPANDED_BYTES {
            break;
        }
        parts.insert(name, out);
    }
    parts
}

pub fn parse_xlsx(bytes: &[u8]) -> ParsedImport {
    let wanted = [
        "xl/sharedStrings.xml",
        "xl/worksheets/sheet1.xml",
        "xl/worksheets/sheet2.xml",
        "xl/worksheets/sheet3.xml",
        "xl/worksheets/sheet4.xml",
        "xl/worksheets/sheet5.xml",
    ];
    let parts = zip_parts(bytes, &wanted);
    let shared = parts
        .get("xl/sharedStrings.xml")
        .map(|b| parse_shared_strings(&String::from_utf8_lossy(b)))
        .unwrap_or_default();
    let mut sheet_names: Vec<&String> = parts
        .keys()
        .filter(|k| k.starts_with("xl/worksheets/sheet") && k.ends_with(".xml"))
        .collect();
    sheet_names.sort();
    for sheet in sheet_names {
        let xml = String::from_utf8_lossy(&parts[sheet]);
        let rows = parse_worksheet(&xml, &shared);
        let mut parsed = ParsedImport::default();
        parsed.merge_rows(&rows);
        if parsed.total() > 0 {
            return parsed;
        }
    }
    ParsedImport::default()
}

fn decode_xml_entities(text: &str) -> String {
    if !text.contains('&') {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(pos) = rest.find('&') {
        out.push_str(&rest[..pos]);
        let tail = &rest[pos..];
        if let Some(end) = tail.find(';') {
            let entity = &tail[1..end];
            let replacement = match entity {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                _ if entity.starts_with("#x") || entity.starts_with("#X") => {
                    u32::from_str_radix(&entity[2..], 16).ok().and_then(char::from_u32)
                }
                _ if entity.starts_with('#') => {
                    entity[1..].parse::<u32>().ok().and_then(char::from_u32)
                }
                _ => None,
            };
            if let Some(ch) = replacement {
                out.push(ch);
            } else {
                out.push('&');
                out.push_str(entity);
                out.push(';');
            }
            rest = &tail[end + 1..];
        } else {
            out.push_str(tail);
            rest = "";
        }
    }
    out.push_str(rest);
    out
}

/// Strip `<tag ...>...</tag>` blocks (used to drop phonetic `<rPh>` hints).
fn strip_blocks(xml: &str, tag: &str) -> String {
    let open_prefix = format!("<{tag}");
    let close = format!("</{tag}>");
    let mut out = String::with_capacity(xml.len());
    let mut rest = xml;
    while let Some(start) = rest.find(&open_prefix) {
        let after = &rest[start + open_prefix.len()..];
        let Some(tag_end) = after.find('>') else { break };
        out.push_str(&rest[..start]);
        match after[tag_end + 1..].find(&close) {
            Some(close_at) => {
                rest = &after[tag_end + 1 + close_at + close.len()..];
            }
            None => {
                rest = "";
                break;
            }
        }
    }
    out.push_str(rest);
    out
}

fn collect_t_text(xml: &str) -> String {
    let mut out = String::new();
    let mut rest = xml;
    loop {
        let Some(lt) = rest.find('<') else { break };
        let tag_rest = &rest[lt + 1..];
        let Some(gt_rel) = tag_rest.find('>') else { break };
        let tag = &tag_rest[..gt_rel];
        let content_start = lt + 1 + gt_rel + 1;
        let is_t_open = tag == "t" || tag.starts_with("t ") || tag.starts_with("t\t") || tag.starts_with("t\r") || tag.starts_with("t\n");
        if is_t_open && !tag.ends_with('/') {
            let after = &rest[content_start..];
            let close = after.find("</t>").unwrap_or(after.len());
            out.push_str(&decode_xml_entities(&after[..close]));
            rest = &after[(close + 4).min(after.len())..];
        } else {
            rest = &rest[content_start..];
        }
    }
    out
}

fn parse_shared_strings(xml: &str) -> Vec<String> {
    let cleaned = strip_blocks(xml, "rPh");
    let mut out = Vec::new();
    let mut rest = cleaned.as_str();
    while let Some(start) = rest.find("<si") {
        let after = &rest[start + 3..];
        let Some(gt_rel) = after.find('>') else { break };
        // Ignore a stray <silly> style tag (only "si" or "si " attributes).
        let first = after.chars().next().unwrap_or(' ');
        if !(first == '>' || first.is_whitespace()) {
            rest = &rest[start + 3..];
            continue;
        }
        if after[..gt_rel].ends_with('/') {
            out.push(String::new());
            rest = &after[gt_rel + 1..];
            continue;
        }
        let inner = &after[gt_rel + 1..];
        let Some(end) = inner.find("</si>") else { break };
        out.push(collect_t_text(&inner[..end]));
        rest = &inner[end + 5..];
        if out.len() > MAX_ROWS * 4 {
            break;
        }
    }
    out
}

fn column_index_from_ref(reference: &str) -> Option<usize> {
    let mut col = 0usize;
    let mut saw = false;
    for ch in reference.chars() {
        if ch.is_ascii_alphabetic() {
            col = col * 26 + (ch.to_ascii_uppercase() as usize - 'A' as usize + 1);
            saw = true;
        } else if saw {
            break;
        }
    }
    if saw { Some(col - 1) } else { None }
}

fn parse_tag_attr(tag: &str, key: &str) -> Option<String> {
    // Look for key="value" or key='value' inside an element start tag.
    let mut rest = tag;
    while let Some(pos) = rest.find(key) {
        let before_ok = pos == 0
            || rest[..pos]
                .chars()
                .last()
                .map(|c| c.is_whitespace())
                .unwrap_or(true);
        let after = &rest[pos + key.len()..];
        let trimmed = after.trim_start();
        if before_ok && trimmed.starts_with('=') {
            let val = trimmed[1..].trim_start();
            let quote = val.chars().next()?;
            if quote == '"' || quote == '\'' {
                let end = val[1..].find(quote)?;
                return Some(decode_xml_entities(&val[1..1 + end]));
            }
        }
        rest = after;
    }
    None
}

fn find_tag_text(inner: &str, tag: &str) -> Option<String> {
    let open = format!("<{tag}");
    let start = inner.find(&open)?;
    let after = &inner[start + open.len()..];
    let gt = after.find('>')?;
    if after[..gt].ends_with('/') {
        return Some(String::new());
    }
    let content = &after[gt + 1..];
    let close = format!("</{tag}>");
    let end = content.find(&close)?;
    Some(decode_xml_entities(&content[..end]))
}

fn parse_worksheet(xml: &str, shared: &[String]) -> Vec<Vec<String>> {
    let mut rows: Vec<Vec<String>> = Vec::new();
    let mut rest = xml;
    while let Some(start) = rest.find("<row") {
        let after = &rest[start + 4..];
        let Some(gt) = after.find('>') else { break };
        if after[..gt].ends_with('/') {
            rows.push(Vec::new());
            rest = &after[gt + 1..];
            continue;
        }
        let inner = &after[gt + 1..];
        let Some(row_end) = inner.find("</row>") else { break };
        let row_xml = &inner[..row_end];
        rest = &inner[row_end + 6..];
        if rows.len() >= MAX_ROWS + 1 {
            break;
        }
        let mut cells: HashMap<usize, String> = HashMap::new();
        let mut max_col = 0usize;
        let mut next_col = 0usize;
        let mut cell_rest = row_xml;
        while let Some(cstart) = cell_rest.find("<c") {
            let cafter = &cell_rest[cstart + 2..];
            let Some(cfirst) = cafter.chars().next() else { break };
            if !(cfirst == '>' || cfirst.is_whitespace()) {
                cell_rest = &cell_rest[cstart + 2..];
                continue;
            }
            let Some(cgt) = cafter.find('>') else { break };
            let tag = &cafter[..cgt];
            let self_closing = tag.ends_with('/');
            let (content, consumed) = if self_closing {
                ("", cgt + 1)
            } else {
                let body = &cafter[cgt + 1..];
                match body.find("</c>") {
                    Some(end) => (&body[..end], cgt + 1 + end + 4),
                    None => (&body[..], cafter.len()),
                }
            };
            cell_rest = &cafter[consumed.min(cafter.len())..];

            let reference = parse_tag_attr(tag, "r").unwrap_or_default();
            let col = column_index_from_ref(&reference).unwrap_or(next_col);
            next_col = col + 1;
            let cell_type = parse_tag_attr(tag, "t").unwrap_or_default();
            let raw = match cell_type.as_str() {
                "inlineStr" => collect_t_text(content),
                "b" => {
                    if find_tag_text(content, "v").as_deref().map(str::trim) == Some("1") {
                        "TRUE".into()
                    } else {
                        "FALSE".into()
                    }
                }
                _ => {
                    let value = find_tag_text(content, "v").unwrap_or_default();
                    if cell_type == "s" {
                        value
                            .trim()
                            .parse::<usize>()
                            .ok()
                            .and_then(|i| shared.get(i).cloned())
                            .unwrap_or_default()
                    } else {
                        value
                    }
                }
            };
            if !raw.is_empty() {
                max_col = max_col.max(col);
                cells.insert(col, raw);
            }
        }
        if cells.is_empty() {
            rows.push(Vec::new());
        } else {
            let mut row = vec![String::new(); max_col + 1];
            for (col, value) in cells {
                if col < row.len() {
                    row[col] = value;
                }
            }
            rows.push(row);
        }
    }
    rows
}

fn normalize_export_url(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return Some(trimmed.to_string());
    }
    if trimmed.contains("://") {
        return None;
    }
    // Reject bare "javascript:" style pseudo-schemes without a host slash.
    let Some((head, _)) = trimmed.split_once('/') else {
        if trimmed.contains(':') && !trimmed.split(':').next().unwrap_or("").contains('.') {
            // Allow host:port, reject word:something.
            let port = trimmed.split(':').nth(1).unwrap_or("");
            if !port.is_empty() && !port.chars().all(|c| c.is_ascii_digit()) {
                return None;
            }
        }
        return Some(format!("https://{trimmed}"));
    };
    if head.contains(':') && !head.contains('.') {
        return None;
    }
    Some(format!("https://{trimmed}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn chrome_password_csv_imports_logins() {
        let csv = "name,url,username,password,note\n\
                   Example,https://example.com/login,alice,s3cret,\n\
                   \"Quote, Inc.\",https://quote.example/,bob,\"p,w\"\"x\",\n\
                   Bad,javascript:alert(1),eve,nope,\n";
        let parsed = parse_text(csv, "passwords.csv");
        assert_eq!(parsed.logins.len(), 2);
        assert_eq!(parsed.logins[0].url, "https://example.com/login");
        assert_eq!(parsed.logins[0].title, "Example");
        assert_eq!(parsed.logins[0].username, "alice");
        assert_eq!(parsed.logins[0].password, "s3cret");
        assert_eq!(parsed.logins[1].title, "Quote, Inc.");
        assert_eq!(parsed.logins[1].password, "p,w\"x");
    }

    #[test]
    fn firefox_and_tsv_exports_import() {
        let firefox = "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged\n\
                       https://site.example/,user1,pass1,,,guid,1,2,3\n";
        let parsed = parse_text(firefox, "logins.csv");
        assert_eq!(parsed.logins.len(), 1);
        assert_eq!(parsed.logins[0].url, "https://site.example/");
        let tsv = "Title\tURL\tUsername\tPassword\nMail\thttps://mail.example\tme\tpw\n";
        let parsed = parse_text(tsv, "passwords.tsv");
        assert_eq!(parsed.logins.len(), 1);
        assert_eq!(parsed.logins[0].title, "Mail");
        assert_eq!(parsed.logins[0].username, "me");
    }

    #[test]
    fn profile_csv_imports_contact_rows() {
        let csv = "Full Name,Email,Phone,Street,City,State,ZIP,Country,Company\n\
                   Ayush Gupta,a@example.com,+911234,1 Road,Jaipur,RJ,302001,India,Gloam\n";
        let parsed = parse_text(csv, "contacts.csv");
        assert!(parsed.logins.is_empty());
        assert_eq!(parsed.profiles.len(), 1);
        assert_eq!(parsed.profiles[0].name, "Ayush Gupta");
        assert_eq!(parsed.profiles[0].city, "Jaipur");
        assert_eq!(parsed.profiles[0].company, "Gloam");
    }

    #[test]
    fn json_imports_nested_login_exports() {
        let json = r#"{"logins":[
            {"url":"https://one.example","username":"a","password":"p1","name":"One"},
            {"website":"two.example","user":"b","pass":"p2"},
            {"url":"https://missing-pass.example","username":"c"}
        ],"profiles":[{"name":"Ayush","email":"a@example.com"}]}"#;
        let parsed = parse_text(json, "export.json");
        assert_eq!(parsed.logins.len(), 2);
        assert_eq!(parsed.logins[0].title, "One");
        assert_eq!(parsed.logins[1].url, "https://two.example");
        assert_eq!(parsed.profiles.len(), 1);
    }

    // Builds a tiny stored/deflated zip in memory for the XLSX parser test.
    fn crc32(data: &[u8]) -> u32 {
        let mut crc = 0xFFFF_FFFFu32;
        for &byte in data {
            crc ^= byte as u32;
            for _ in 0..8 {
                let mask = (crc & 1).wrapping_neg();
                crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
            }
        }
        !crc
    }

    fn make_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut out = Vec::new();
        let mut central = Vec::new();
        for (name, data) in entries {
            let offset = out.len() as u32;
            let crc = crc32(data);
            let len = data.len() as u32;
            // Local header
            out.extend_from_slice(b"PK\x03\x04");
            out.extend_from_slice(&[20, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
            out.extend_from_slice(&crc.to_le_bytes());
            out.extend_from_slice(&len.to_le_bytes());
            out.extend_from_slice(&len.to_le_bytes());
            out.extend_from_slice(&(name.len() as u16).to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(name.as_bytes());
            out.extend_from_slice(data);
            // Central directory header
            central.extend_from_slice(b"PK\x01\x02");
            central.extend_from_slice(&[20, 0, 20, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
            central.extend_from_slice(&crc.to_le_bytes());
            central.extend_from_slice(&len.to_le_bytes());
            central.extend_from_slice(&len.to_le_bytes());
            central.extend_from_slice(&(name.len() as u16).to_le_bytes());
            central.extend_from_slice(&[0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
            central.extend_from_slice(&offset.to_le_bytes());
            central.extend_from_slice(name.as_bytes());
        }
        let central_offset = out.len() as u32;
        let central_size = central.len() as u32;
        out.extend_from_slice(&central);
        out.extend_from_slice(b"PK\x05\x06");
        out.extend_from_slice(&[0, 0, 0, 0]);
        out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&central_size.to_le_bytes());
        out.extend_from_slice(&central_offset.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out
    }

    #[test]
    fn xlsx_import_reads_shared_strings_and_inline_values() {
        let shared = r#"<?xml version="1.0"?><sst><si><t>Name</t></si><si><t>URL</t></si><si><t>Username</t></si><si><t>Password</t></si><si><r><t>Exam</t></r><r><t>ple</t></r><rPh sb="0" eb="1"><t>ignored</t></rPh></si></sst>"#;
        let sheet = r#"<?xml version="1.0"?><worksheet><sheetData>
            <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row>
            <row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" t="inlineStr"><is><t>https://example.com/</t></is></c><c r="C2"><v>alice</v></c><c r="D2" t="inlineStr"><is><t>p&amp;w</t></is></c></row>
        </sheetData></worksheet>"#;
        let zip = make_zip(&[
            ("xl/sharedStrings.xml", shared.as_bytes()),
            ("xl/worksheets/sheet1.xml", sheet.as_bytes()),
        ]);
        assert!(has_xlsx_parts(&zip));
        let parsed = parse_xlsx(&zip);
        assert_eq!(parsed.logins.len(), 1);
        assert_eq!(parsed.logins[0].title, "Example");
        assert_eq!(parsed.logins[0].url, "https://example.com/");
        assert_eq!(parsed.logins[0].username, "alice");
        assert_eq!(parsed.logins[0].password, "p&w");
    }
}
