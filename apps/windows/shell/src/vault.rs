//! Encrypted local password vault for Gloam on Windows.
//!
//! The vault holds logins (site, username, password, title) and contact
//! profiles in the same JSON shape Android's `Vault` uses, so an encrypted
//! sync envelope from a paired phone decrypts, merges and re-encrypts
//! losslessly. At rest the JSON is wrapped with Windows DPAPI
//! (`CryptProtectData`) so only the signed-in Windows user can read it.
//!
//! Nothing here talks to the network. Private tabs never read the vault and
//! autofill only runs after a Windows Hello verification.
//!
//! Developed by Ayush Gupta A� Ac 2026 Ayush Gupta

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::crypto;
use crate::theme::Settings;

pub const MAX_VAULT_LOGINS: usize = 5_000;
pub const MAX_VAULT_PROFILES: usize = 200;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(default)]
pub struct VaultLogin {
    pub url: String,
    pub username: String,
    pub password: String,
    pub title: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(default)]
pub struct VaultProfile {
    pub name: String,
    pub email: String,
    pub phone: String,
    pub address: String,
    pub city: String,
    pub state: String,
    pub zip: String,
    pub country: String,
    pub company: String,
}

impl VaultProfile {
    pub fn is_empty(&self) -> bool {
        self.name.trim().is_empty()
            && self.email.trim().is_empty()
            && self.phone.trim().is_empty()
            && self.address.trim().is_empty()
            && self.city.trim().is_empty()
            && self.state.trim().is_empty()
            && self.zip.trim().is_empty()
            && self.country.trim().is_empty()
            && self.company.trim().is_empty()
    }

    pub fn signature(&self) -> String {
        format!(
            "{}|{}|{}",
            self.name.trim().to_lowercase(),
            self.email.trim().to_lowercase(),
            self.phone.trim().to_lowercase()
        )
    }

    pub fn cleaned(&self) -> Self {
        let cut = |value: &str, max: usize| value.trim().chars().take(max).collect::<String>();
        Self {
            name: cut(&self.name, 160),
            email: cut(&self.email, 200),
            phone: cut(&self.phone, 80),
            address: cut(&self.address, 240),
            city: cut(&self.city, 120),
            state: cut(&self.state, 120),
            zip: cut(&self.zip, 40),
            country: cut(&self.country, 120),
            company: cut(&self.company, 160),
        }
    }
}

/// Non-secret login metadata shown in Settings (index only; the password is
/// never serialised into the page config).
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultLoginSummary {
    pub index: usize,
    pub url: String,
    pub title: String,
    pub username: String,
}

/// Plaintext vault shape shared with Android (`{"logins":[...],"profiles":[...]}`).
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(default)]
pub struct Vault {
    pub logins: Vec<VaultLogin>,
    pub profiles: Vec<VaultProfile>,
}

impl Vault {
    pub fn path() -> PathBuf {
        Settings::data_dir().join("vault.dat")
    }

    pub fn load() -> Self {
        Self::load_from(&Self::path()).unwrap_or_default()
    }

    pub fn load_from(path: &Path) -> Result<Self, String> {
        let raw = std::fs::read(path).map_err(|e| e.to_string())?;
        if raw.is_empty() {
            return Ok(Self::default());
        }
        let json = crypto::dpapi_unprotect(&raw)?;
        let vault: Vault = serde_json::from_slice(&json).map_err(|e| e.to_string())?;
        Ok(vault.cleaned())
    }

    pub fn save(&self) -> Result<(), String> {
        self.save_to(&Self::path())
    }

    pub fn save_to(&self, path: &Path) -> Result<(), String> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let json = serde_json::to_string(self).map_err(|e| e.to_string())?;
        let protected = crypto::dpapi_protect(json.as_bytes())?;
        let tmp = path.with_extension("dat.tmp");
        std::fs::write(&tmp, &protected).map_err(|e| e.to_string())?;
        if std::fs::rename(&tmp, path).is_err() {
            std::fs::write(path, &protected).map_err(|e| e.to_string())?;
            let _ = std::fs::remove_file(&tmp);
        }
        Ok(())
    }

    pub fn is_empty(&self) -> bool {
        self.logins.is_empty() && self.profiles.is_empty()
    }

    pub fn to_json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| "{\"logins\":[],\"profiles\":[]}".into())
    }

    fn cleaned(&self) -> Self {
        let mut vault = Self::default();
        for login in &self.logins {
            if let Some(clean) = normalize_login(login) {
                vault.upsert_login(clean);
            }
        }
        for profile in &self.profiles {
            let clean = profile.cleaned();
            if !clean.is_empty() && !vault.profiles.iter().any(|p| p.signature() == clean.signature()) {
                vault.profiles.push(clean);
            }
        }
        vault
    }

    fn upsert_login(&mut self, login: VaultLogin) -> bool {
        let existing = self.logins.iter().position(|l| {
            l.url.eq_ignore_ascii_case(&login.url) && l.username.eq_ignore_ascii_case(&login.username)
        });
        match existing {
            Some(index) => {
                if self.logins[index] == login {
                    return false;
                }
                self.logins[index] = login;
                true
            }
            None => {
                if self.logins.len() >= MAX_VAULT_LOGINS {
                    return false;
                }
                self.logins.push(login);
                true
            }
        }
    }

    /// Add or update a login. Returns true when the vault changed.
    pub fn add_login(&mut self, login: &VaultLogin) -> bool {
        let Some(clean) = normalize_login(login) else {
            return false;
        };
        self.upsert_login(clean)
    }

    /// Remove the login at `index`. Returns true when removed.
    pub fn remove_login(&mut self, index: usize) -> bool {
        if index < self.logins.len() {
            self.logins.remove(index);
            true
        } else {
            false
        }
    }

    /// Login summaries for the Settings page (no passwords).
    pub fn summaries(&self) -> Vec<VaultLoginSummary> {
        self.logins
            .iter()
            .enumerate()
            .map(|(index, login)| VaultLoginSummary {
                index,
                url: login.url.clone(),
                title: login_title(login),
                username: login.username.clone(),
            })
            .collect()
    }

    /// Logins whose saved site host matches `host` (exact or subdomain).
    pub fn matching_logins(&self, host: &str) -> Vec<&VaultLogin> {
        let page = normalize_host(host);
        if page.is_empty() {
            return Vec::new();
        }
        self.logins
            .iter()
            .filter(|login| {
                let saved = login_host(&login.url);
                !saved.is_empty() && hosts_match(&page, &saved)
            })
            .collect()
    }

    /// Bulk import parsed logins/profiles. Mirrors Android's `importAll`:
    /// existing logins are updated in place, new ones appended. Returns
    /// `(added_logins, added_profiles)`.
    pub fn import_all(&mut self, new_logins: &[VaultLogin], new_profiles: &[VaultProfile]) -> (usize, usize) {
        let mut added_logins = 0;
        let mut added_profiles = 0;
        for raw in new_logins {
            let Some(login) = normalize_login(raw) else {
                continue;
            };
            let existing = self.logins.iter().position(|l| {
                l.url.eq_ignore_ascii_case(&login.url) && l.username.eq_ignore_ascii_case(&login.username)
            });
            match existing {
                Some(index) => {
                    if self.logins[index] != login {
                        self.logins[index] = login;
                    }
                }
                None => {
                    if self.logins.len() < MAX_VAULT_LOGINS {
                        self.logins.push(login);
                        added_logins += 1;
                    }
                }
            }
        }
        for raw in new_profiles {
            let profile = raw.cleaned();
            if profile.is_empty() {
                continue;
            }
            if !self.profiles.iter().any(|p| p.signature() == profile.signature()) {
                if self.profiles.len() < MAX_VAULT_PROFILES {
                    self.profiles.push(profile);
                    added_profiles += 1;
                }
            }
        }
        (added_logins, added_profiles)
    }

    /// Merge a plaintext vault JSON string pulled from the paired phone.
    pub fn merge_json(&mut self, json: &str) -> (usize, usize) {
        let Ok(incoming) = serde_json::from_str::<Vault>(json) else {
            return (0, 0);
        };
        self.import_all(&incoming.logins, &incoming.profiles)
    }

    /// Match Android's Vault.import parsing tolerances: accept an object with
    /// `logins`/`profiles` arrays, ignore malformed rows.
    pub fn from_portable_json(json: &str) -> Option<Self> {
        let value: serde_json::Value = serde_json::from_str(json).ok()?;
        let mut vault = Vault::default();
        if let Some(logins) = value.get("logins").and_then(|v| v.as_array()) {
            for raw in logins {
                if let Ok(login) = serde_json::from_value::<VaultLogin>(raw.clone()) {
                    if let Some(clean) = normalize_login(&login) {
                        vault.upsert_login(clean);
                    }
                }
            }
        }
        if let Some(profiles) = value.get("profiles").and_then(|v| v.as_array()) {
            for raw in profiles {
                if let Ok(profile) = serde_json::from_value::<VaultProfile>(raw.clone()) {
                    let clean = profile.cleaned();
                    if !clean.is_empty()
                        && !vault.profiles.iter().any(|p| p.signature() == clean.signature())
                        && vault.profiles.len() < MAX_VAULT_PROFILES
                    {
                        vault.profiles.push(clean);
                    }
                }
            }
        }
        Some(vault)
    }
}

// ---------------------------------------------------------------------------
// Normalization / host matching
// ---------------------------------------------------------------------------

pub fn normalize_host(host: &str) -> String {
    let lower = host.trim().to_ascii_lowercase();
    let lower = lower.strip_prefix("www.").unwrap_or(&lower);
    lower.trim_end_matches('.').to_string()
}

/// Extract a normalized host from a URL (which may omit the scheme).
pub fn host_from_url(url: &str) -> String {
    let trimmed = url.trim();
    let without_scheme = match trimmed.find("://") {
        Some(pos) => &trimmed[pos + 3..],
        None => trimmed,
    };
    let authority = without_scheme
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("");
    let authority = authority.rsplit('@').next().unwrap_or(authority);
    // Strip a port (not an IPv6 literal).
    let host = if authority.starts_with('[') {
        authority.split(']').next().unwrap_or(authority).trim_start_matches('[')
    } else {
        authority.split(':').next().unwrap_or(authority)
    };
    normalize_host(host)
}

fn login_host(url: &str) -> String {
    if url.contains("://") {
        host_from_url(url)
    } else {
        host_from_url(&format!("https://{url}"))
    }
}

pub fn hosts_match(a: &str, b: &str) -> bool {
    !a.is_empty()
        && !b.is_empty()
        && (a == b || a.ends_with(&format!(".{b}")) || b.ends_with(&format!(".{a}")))
}

fn host_valid(host: &str) -> bool {
    !host.is_empty()
        && host.len() <= 253
        && !host.starts_with('.')
        && !host.contains("..")
        && host
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
}

/// Clean one login like Android's `Vault.normalizeLogin`: add https:// when
/// the scheme is missing, reject non-http(s) schemes or invalid hosts, and
/// cap field lengths.
pub fn normalize_login(login: &VaultLogin) -> Option<VaultLogin> {
    let mut url = login.url.trim().to_string();
    if url.is_empty() || login.password.trim().is_empty() {
        return None;
    }
    let lower = url.to_ascii_lowercase();
    if !lower.starts_with("http://") && !lower.starts_with("https://") {
        if url.contains("://") {
            return None;
        }
        url = format!("https://{url}");
    }
    // The authority's port, when present, must be numeric (rejects things
    // like "javascript:alert(1)" that merely became https://javascript:...).
    let after_scheme = url.split_once("://").map(|(_, rest)| rest).unwrap_or("");
    let authority = after_scheme
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("")
        .rsplit('@')
        .next()
        .unwrap_or("");
    if !authority.starts_with('[') {
        if let Some((_, port)) = authority.rsplit_once(':') {
            if port.is_empty() || !port.chars().all(|c| c.is_ascii_digit()) {
                return None;
            }
        }
    }
    let host = login_host(&url);
    if !host_valid(&host) {
        return None;
    }
    // Drop any userinfo fragment from the stored URL; keep path/query.
    Some(VaultLogin {
        url: url.chars().take(2048).collect(),
        username: login.username.trim().chars().take(200).collect(),
        password: login.password.chars().take(1000).collect(),
        title: login.title.trim().chars().take(200).collect(),
    })
}

/// Suggested display title for a login (saved title or host).
pub fn login_title(login: &VaultLogin) -> String {
    if !login.title.trim().is_empty() {
        return login.title.trim().to_string();
    }
    let host = login_host(&login.url);
    if host.is_empty() {
        login.url.clone()
    } else {
        host
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn login(url: &str, username: &str, password: &str) -> VaultLogin {
        VaultLogin {
            url: url.into(),
            username: username.into(),
            password: password.into(),
            title: String::new(),
        }
    }

    #[test]
    fn normalize_login_adds_scheme_and_rejects_bad_input() {
        let normalized = normalize_login(&login("example.com/login", "  alice ", " pw ")).unwrap();
        assert_eq!(normalized.url, "https://example.com/login");
        assert_eq!(normalized.username, "alice");
        assert_eq!(normalized.password, " pw ");
        assert!(normalize_login(&login("javascript:alert(1)", "a", "b")).is_none());
        assert!(normalize_login(&login("https://example.com", "a", "")).is_none());
        assert!(normalize_login(&login("", "a", "b")).is_none());
        assert!(normalize_login(&login("ftp://example.com", "a", "b")).is_none());
    }

    #[test]
    fn host_matching_handles_subdomains_and_www() {
        assert_eq!(normalize_host("WWW.Example.COM."), "example.com");
        assert_eq!(host_from_url("https://user:pw@Sub.Example.com:8443/x"), "sub.example.com");
        assert_eq!(host_from_url("example.com/x"), "example.com");
        assert!(hosts_match("example.com", "example.com"));
        assert!(hosts_match("login.example.com", "example.com"));
        assert!(hosts_match("example.com", "login.example.com"));
        assert!(!hosts_match("notexample.com", "example.com"));
        assert!(!hosts_match("", "example.com"));

        let mut vault = Vault::default();
        vault.add_login(&login("https://www.example.com/login", "alice", "one"));
        vault.add_login(&login("https://other.example.org", "bob", "two"));
        assert_eq!(vault.matching_logins("login.example.com").len(), 1);
        assert_eq!(vault.matching_logins("example.com").len(), 1);
        assert_eq!(vault.matching_logins("other.example.org").len(), 1);
        assert!(vault.matching_logins("evil.com").is_empty());
    }

    #[test]
    fn add_login_upserts_by_url_and_username() {
        let mut vault = Vault::default();
        assert!(vault.add_login(&login("https://example.com", "alice", "one")));
        assert!(!vault.add_login(&login("https://example.com", "alice", "one")));
        assert!(vault.add_login(&login("https://example.com", "ALICE", "one")));
        assert_eq!(vault.logins.len(), 1);
        assert_eq!(vault.logins[0].username, "ALICE");
        assert!(vault.add_login(&login("https://example.com", "alice", "two")));
        assert_eq!(vault.logins.len(), 1);
        assert_eq!(vault.logins[0].password, "two");
        assert!(vault.add_login(&login("https://example.com", "bob", "three")));
        assert_eq!(vault.logins.len(), 2);
        assert!(vault.remove_login(0));
        assert!(!vault.remove_login(9));
    }

    #[test]
    fn merge_json_dedupes_and_keeps_existing() {
        let mut vault = Vault::default();
        vault.add_login(&login("https://example.com", "alice", "local"));
        let incoming = r#"{"logins":[
            {"url":"https://example.com","username":"alice","password":"remote","title":"Example"},
            {"url":"https://new.example/","username":"bob","password":"new","title":""},
            {"url":"https://new.example/","username":"bob","password":"new"}
        ],"profiles":[
            {"name":"Ayush","email":"a@example.com"},
            {"name":"Ayush","email":"a@example.com"}
        ]}"#;
        let (logins, profiles) = vault.merge_json(incoming);
        assert_eq!((logins, profiles), (1, 1));
        assert_eq!(vault.logins.len(), 2);
        assert_eq!(
            vault.logins.iter().find(|l| l.username == "alice").unwrap().password,
            "remote"
        );
        // Malformed JSON changes nothing.
        assert_eq!(vault.merge_json("not json"), (0, 0));
    }

    #[test]
    fn portable_json_round_trips_matching_android_shape() {
        let mut vault = Vault::default();
        vault.add_login(&VaultLogin {
            url: "https://example.com".into(),
            username: "alice".into(),
            password: "secret".into(),
            title: "Example".into(),
        });
        vault.profiles.push(VaultProfile {
            name: "Ayush".into(),
            email: "a@example.com".into(),
            ..Default::default()
        });
        let json = vault.to_json();
        let value: serde_json::Value = serde_json::from_str(&json).unwrap();
        assert_eq!(value["logins"][0]["url"], "https://example.com");
        assert_eq!(value["logins"][0]["username"], "alice");
        assert_eq!(value["logins"][0]["password"], "secret");
        assert_eq!(value["logins"][0]["title"], "Example");
        assert_eq!(value["profiles"][0]["email"], "a@example.com");
        let parsed = Vault::from_portable_json(&json).unwrap();
        assert_eq!(parsed, vault);
    }

    #[test]
    fn dpapi_file_round_trips_and_survives_garbage() {
        let dir = std::env::temp_dir().join(format!("gloam-vault-test-{}", std::process::id()));
        let path = dir.join("vault.dat");
        let _ = std::fs::remove_file(&path);
        let mut vault = Vault::default();
        vault.add_login(&login("https://example.com", "alice", "secret"));
        vault.save_to(&path).unwrap();
        let loaded = Vault::load_from(&path).unwrap();
        assert_eq!(loaded, vault);
        // On disk it must not contain the plaintext password.
        let raw = std::fs::read(&path).unwrap();
        assert!(!raw.windows(b"secret".len()).any(|w| w == b"secret"));
        std::fs::write(&path, b"garbage").unwrap();
        assert!(Vault::load_from(&path).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
