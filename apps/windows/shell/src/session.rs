//! Chromium-style "Continue where you left off" session storage.
//!
//! Only normal tabs are saved, in `%LOCALAPPDATA%\Gloam\session.json`. Private
//! tabs are never written to disk and are not restored.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

pub const MAX_SESSION_TABS: usize = 32;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct Session {
    pub urls: Vec<String>,
    pub active: usize,
}

impl Session {
    pub fn path() -> PathBuf {
        crate::theme::Settings::data_dir().join("session.json")
    }

    pub fn load() -> Option<Self> {
        Self::load_from(&Self::path())
    }

    pub fn load_from(path: &Path) -> Option<Self> {
        let text = std::fs::read_to_string(path).ok()?;
        let mut session: Session = serde_json::from_str(&text).ok()?;
        session.urls.retain(|url| is_restorable(url));
        session.urls.truncate(MAX_SESSION_TABS);
        if session.urls.is_empty() {
            return None;
        }
        session.active = session.active.min(session.urls.len() - 1);
        Some(session)
    }

    /// Persist the session. An empty tab list clears the file instead of
    /// storing a useless empty session.
    pub fn save(&self) -> std::io::Result<()> {
        let path = Self::path();
        if self.urls.is_empty() {
            let _ = std::fs::remove_file(path);
            return Ok(());
        }
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let mut session = self.clone();
        session.urls.retain(|url| is_restorable(url));
        session.urls.truncate(MAX_SESSION_TABS);
        if session.urls.is_empty() {
            let _ = std::fs::remove_file(path);
            return Ok(());
        }
        session.active = session.active.min(session.urls.len() - 1);
        let text = serde_json::to_string_pretty(&session)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
        std::fs::write(path, text)
    }

    pub fn clear() {
        let _ = std::fs::remove_file(Self::path());
    }
}

/// URLs that are safe to restore: web pages and Gloam's own internal pages.
pub fn is_restorable(url: &str) -> bool {
    if url.len() > 4096 {
        return false;
    }
    let web = url.starts_with("http://") || url.starts_with("https://");
    let internal = matches!(
        url,
        "gloam://start" | "gloam://recipes" | "gloam://about" | "gloam://settings"
    );
    (web && !url.chars().any(|c| c.is_control())) || internal
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_file(name: &str) -> PathBuf {
        std::env::temp_dir().join(format!(
            "gloam-session-test-{}-{}.json",
            std::process::id(),
            name
        ))
    }

    #[test]
    fn restorable_urls() {
        assert!(is_restorable("https://www.archdaily.com/"));
        assert!(is_restorable("http://localhost:3000/"));
        assert!(is_restorable("gloam://start"));
        assert!(is_restorable("gloam://settings"));
        assert!(!is_restorable("gloam://unknown"));
        assert!(!is_restorable("javascript:alert(1)"));
        assert!(!is_restorable("file:///C:/secret.txt"));
        assert!(!is_restorable(""));
        assert!(!is_restorable(&format!("https://example.com/{}", "a".repeat(5000))));
    }

    #[test]
    fn save_and_load_round_trip() {
        let path = temp_file("roundtrip");
        let _ = std::fs::remove_file(&path);
        let session = Session {
            urls: vec![
                "https://www.dezeen.com/".into(),
                "gloam://start".into(),
                "https://divisare.com/".into(),
            ],
            active: 2,
        };
        session.save_to_for_test(&path).unwrap();
        let loaded = Session::load_from(&path).unwrap();
        assert_eq!(loaded, session);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn load_filters_and_clamps() {
        let path = temp_file("filter");
        let _ = std::fs::remove_file(&path);
        std::fs::write(
            &path,
            r#"{"urls":["https://ok.example/","javascript:alert(1)","gloam://start"],"active":9}"#,
        )
        .unwrap();
        let loaded = Session::load_from(&path).unwrap();
        assert_eq!(loaded.urls, vec!["https://ok.example/", "gloam://start"]);
        assert_eq!(loaded.active, 1);
        std::fs::write(&path, r#"{"urls":["javascript:alert(1)"],"active":0}"#).unwrap();
        assert!(Session::load_from(&path).is_none());
        std::fs::write(&path, "not json").unwrap();
        assert!(Session::load_from(&path).is_none());
        let _ = std::fs::remove_file(&path);
    }

    impl Session {
        fn save_to_for_test(&self, path: &Path) -> std::io::Result<()> {
            let text = serde_json::to_string_pretty(self).unwrap();
            std::fs::write(path, text)
        }
    }
}
