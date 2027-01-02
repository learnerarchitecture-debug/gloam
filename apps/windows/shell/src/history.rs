//! Local browsing history for Gloam.
//!
//! History is stored as JSON in `%LOCALAPPDATA%\Gloam\history.json`, never
//! leaves the device, and is never recorded from private tabs.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

pub const MAX_HISTORY: usize = 1000;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct HistoryEntry {
    pub url: String,
    pub title: String,
    /// Unix timestamp in seconds.
    pub visited_at: u64,
}

/// Newest-first list of visited pages. One entry per URL: revisiting a URL
/// moves it back to the top with a fresh timestamp.
#[derive(Debug, Clone)]
pub struct History {
    entries: Vec<HistoryEntry>,
    limit: usize,
}

impl History {
    pub fn new(limit: usize) -> Self {
        Self {
            entries: Vec::new(),
            limit: limit.max(1),
        }
    }

    pub fn path() -> PathBuf {
        crate::theme::Settings::data_dir().join("history.json")
    }

    pub fn load() -> Self {
        Self::load_from(&Self::path(), MAX_HISTORY)
    }

    pub fn load_from(path: &Path, limit: usize) -> Self {
        let mut history = Self::new(limit);
        let Ok(text) = std::fs::read_to_string(path) else {
            return history;
        };
        let Ok(entries) = serde_json::from_str::<Vec<HistoryEntry>>(&text) else {
            return history;
        };
        let mut seen = HashSet::new();
        history.entries = entries
            .into_iter()
            .filter(|entry| is_trackable_url(&entry.url))
            .filter(|entry| seen.insert(entry.url.clone()))
            .take(history.limit)
            .collect();
        history
    }

    pub fn save(&self) -> std::io::Result<()> {
        self.save_to(&Self::path())
    }

    pub fn save_to(&self, path: &Path) -> std::io::Result<()> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let text = serde_json::to_string_pretty(&self.entries)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
        std::fs::write(path, text)
    }

    /// Record a visit. Returns `false` (and changes nothing) for non-HTTP(S)
    /// URLs such as internal pages or `about:blank`.
    pub fn record(&mut self, url: &str, title: &str, now: u64) -> bool {
        if !is_trackable_url(url) {
            return false;
        }
        let title = clean_title(title, url);
        self.entries.retain(|entry| entry.url != url);
        self.entries.insert(
            0,
            HistoryEntry {
                url: url.to_string(),
                title,
                visited_at: now,
            },
        );
        self.entries.truncate(self.limit);
        true
    }

    /// Update the stored title for an existing entry (titles often arrive
    /// after `NavigationCompleted`). Returns `true` when something changed.
    pub fn update_title(&mut self, url: &str, title: &str) -> bool {
        let title = clean_title(title, url);
        if let Some(entry) = self.entries.iter_mut().find(|entry| entry.url == url) {
            if !title.is_empty() && entry.title != title {
                entry.title = title;
                return true;
            }
        }
        false
    }

    pub fn remove_url(&mut self, url: &str) -> bool {
        let before = self.entries.len();
        self.entries.retain(|entry| entry.url != url);
        self.entries.len() != before
    }

    pub fn clear(&mut self) -> bool {
        let had_entries = !self.entries.is_empty();
        self.entries.clear();
        had_entries
    }

    /// Merge entries received from a paired device (Android -> Windows sync).
    /// Only HTTP(S) URLs are accepted, duplicates collapse to the newest visit
    /// and the newest `limit` entries are kept. Returns how many new URLs made
    /// it into the merged list.
    pub fn merge_entries(&mut self, incoming: &[HistoryEntry]) -> usize {
        if incoming.is_empty() {
            return 0;
        }
        let before: HashSet<String> = self.entries.iter().map(|e| e.url.clone()).collect();
        let mut merged: Vec<HistoryEntry> = Vec::with_capacity(self.entries.len() + incoming.len());
        for entry in self.entries.drain(..).chain(
            incoming
                .iter()
                .filter(|entry| is_trackable_url(&entry.url))
                .map(|entry| HistoryEntry {
                    url: entry.url.clone(),
                    title: clean_title(&entry.title, &entry.url),
                    visited_at: entry.visited_at,
                }),
        ) {
            if let Some(existing) = merged.iter_mut().find(|e| e.url == entry.url) {
                if entry.visited_at > existing.visited_at {
                    *existing = entry;
                } else if entry.visited_at == existing.visited_at
                    && entry.title != existing.title
                    && !entry.title.is_empty()
                {
                    existing.title = entry.title;
                }
            } else {
                merged.push(entry);
            }
        }
        merged.sort_by(|a, b| {
            b.visited_at
                .cmp(&a.visited_at)
                .then_with(|| a.url.cmp(&b.url))
        });
        merged.truncate(self.limit);
        self.entries = merged;
        self.entries
            .iter()
            .filter(|entry| !before.contains(&entry.url))
            .count()
    }

    /// History matches for the omnibox / start-page suggestions. Every
    /// whitespace-separated token must appear in the title or URL (case
    /// insensitive); prefix and word-boundary matches rank above plain
    /// substrings, and newer visits win ties. Never called for private tabs.
    pub fn suggest(&self, query: &str, limit: usize) -> Vec<HistoryEntry> {
        let q = query.trim().to_lowercase();
        if q.is_empty() || limit == 0 {
            return Vec::new();
        }
        let tokens: Vec<&str> = q.split_whitespace().filter(|t| !t.is_empty()).collect();
        if tokens.is_empty() {
            return Vec::new();
        }
        let mut scored: Vec<(u32, usize, &HistoryEntry)> = Vec::new();
        for (idx, entry) in self.entries.iter().enumerate() {
            let title = entry.title.to_lowercase();
            let url = entry.url.to_lowercase();
            let host = crate::theme::host_of(&entry.url).to_lowercase();
            if !tokens
                .iter()
                .all(|token| title.contains(token) || url.contains(token))
            {
                continue;
            }
            let mut score = 1u32;
            if title.starts_with(&q) || host.starts_with(&q) || url.starts_with(&q) {
                score += 6;
            }
            if host == q || title == q {
                score += 4;
            }
            if tokens.iter().all(|token| {
                title.split(|c: char| !c.is_alphanumeric()).any(|w| w.starts_with(token))
                    || host.split('.').any(|w| w.starts_with(token))
                    || url.contains(&format!("{token}."))
            }) {
                score += 3;
            }
            if title.contains(&q) || host.contains(&q) {
                score += 2;
            }
            scored.push((score, idx, entry));
        }
        scored.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
        scored
            .into_iter()
            .take(limit)
            .map(|(_, _, entry)| entry.clone())
            .collect()
    }

    pub fn entries(&self) -> &[HistoryEntry] {
        &self.entries
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn recent(&self, max: usize) -> &[HistoryEntry] {
        let count = self.entries.len().min(max);
        &self.entries[..count]
    }
}

pub fn is_trackable_url(url: &str) -> bool {
    url.starts_with("http://") || url.starts_with("https://")
}

pub fn clean_title(title: &str, url: &str) -> String {
    let trimmed = title.trim();
    let mut value = if trimmed.is_empty() || trimmed == "about:blank" {
        crate::theme::host_of(url)
    } else {
        trimmed.to_string()
    };
    if value.chars().count() > 120 {
        value = value.chars().take(117).collect::<String>();
        value.push('…');
    }
    value
}

pub fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_file(name: &str) -> PathBuf {
        std::env::temp_dir().join(format!(
            "gloam-history-test-{}-{}.json",
            std::process::id(),
            name
        ))
    }

    #[test]
    fn record_is_newest_first_and_dedupes_by_url() {
        let mut history = History::new(10);
        assert!(history.record("https://www.dezeen.com/", "Dezeen", 100));
        assert!(history.record("https://divisare.com/", "", 200));
        assert!(history.record("https://www.dezeen.com/", "Dezeen — architecture", 300));
        assert_eq!(history.len(), 2);
        assert_eq!(history.entries()[0].url, "https://www.dezeen.com/");
        assert_eq!(history.entries()[0].title, "Dezeen — architecture");
        assert_eq!(history.entries()[0].visited_at, 300);
        assert_eq!(history.entries()[1].title, "divisare.com");
    }

    #[test]
    fn ignores_internal_and_non_http_urls() {
        let mut history = History::new(10);
        assert!(!history.record("gloam://start", "New Tab", 1));
        assert!(!history.record("about:blank", "", 1));
        assert!(!history.record("javascript:alert(1)", "", 1));
        assert!(history.is_empty());
    }

    #[test]
    fn update_title_changes_existing_entry_only() {
        let mut history = History::new(10);
        history.record("https://up.codes/", "", 50);
        assert_eq!(history.entries()[0].title, "up.codes");
        assert!(history.update_title("https://up.codes/", "UpCodes — Codes"));
        assert_eq!(history.entries()[0].title, "UpCodes — Codes");
        assert!(!history.update_title("https://missing.example/", "Nope"));
    }

    #[test]
    fn remove_and_clear() {
        let mut history = History::new(10);
        history.record("https://a.example/", "A", 1);
        history.record("https://b.example/", "B", 2);
        assert!(history.remove_url("https://a.example/"));
        assert!(!history.remove_url("https://a.example/"));
        assert_eq!(history.len(), 1);
        assert!(history.clear());
        assert!(!history.clear());
        assert!(history.is_empty());
    }

    #[test]
    fn limit_is_enforced() {
        let mut history = History::new(3);
        for i in 0..6 {
            history.record(&format!("https://site{i}.example/"), "Site", i as u64);
        }
        assert_eq!(history.len(), 3);
        assert_eq!(history.entries()[0].url, "https://site5.example/");
        assert_eq!(history.entries()[2].url, "https://site3.example/");
    }

    #[test]
    fn save_and_load_round_trip() {
        let path = temp_file("roundtrip");
        let _ = std::fs::remove_file(&path);
        let mut history = History::new(10);
        history.record("https://www.archdaily.com/", "ArchDaily", 42);
        history.record("https://bimobject.com/", "BIMobject", 43);
        history.save_to(&path).unwrap();
        let loaded = History::load_from(&path, 10);
        assert_eq!(loaded.entries(), history.entries());
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn corrupt_or_missing_files_are_tolerated() {
        let path = temp_file("corrupt");
        let _ = std::fs::remove_file(&path);
        assert!(History::load_from(&path, 10).is_empty());
        std::fs::write(&path, "{not json").unwrap();
        assert!(History::load_from(&path, 10).is_empty());
        std::fs::write(
            &path,
            r#"[{"url":"gloam://start","title":"x","visitedAt":1},{"url":"https://ok.example/","title":"Ok","visitedAt":2},{"url":"https://ok.example/","title":"Dup","visitedAt":3}]"#,
        )
        .unwrap();
        let loaded = History::load_from(&path, 10);
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded.entries()[0].title, "Ok");
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn merge_entries_keeps_newest_and_counts_new_urls() {
        let mut history = History::new(4);
        history.record("https://local.example/", "Local", 100);
        let added = history.merge_entries(&[
            HistoryEntry {
                url: "https://phone.example/a".into(),
                title: "Phone A".into(),
                visited_at: 300,
            },
            HistoryEntry {
                url: "https://local.example/".into(),
                title: "Local older".into(),
                visited_at: 50,
            },
            HistoryEntry {
                url: "https://phone.example/b".into(),
                title: "Phone B".into(),
                visited_at: 200,
            },
            HistoryEntry {
                url: "gloam://start".into(),
                title: "Internal".into(),
                visited_at: 400,
            },
            HistoryEntry {
                url: "https://phone.example/c".into(),
                title: "Phone C".into(),
                visited_at: 250,
            },
            HistoryEntry {
                url: "https://phone.example/d".into(),
                title: "Phone D".into(),
                visited_at: 150,
            },
        ]);
        // The older local entry is pushed out by four newer phone entries.
        assert_eq!(added, 4);
        assert_eq!(history.len(), 4);
        assert_eq!(history.entries()[0].url, "https://phone.example/a");
        assert_eq!(history.entries()[1].url, "https://phone.example/c");
        assert_eq!(history.entries()[2].url, "https://phone.example/b");
        assert_eq!(history.entries()[3].url, "https://phone.example/d");

        let added_again = history.merge_entries(&[HistoryEntry {
            url: "https://local.example/".into(),
            title: "Local newer".into(),
            visited_at: 500,
        }]);
        // The local URL had fallen out of the capped list, so it counts as new.
        assert_eq!(added_again, 1);
        assert_eq!(history.len(), 4);
        assert_eq!(history.entries()[0].url, "https://local.example/");
        assert_eq!(history.entries()[0].title, "Local newer");
        assert_eq!(history.entries()[3].url, "https://phone.example/b");
    }
    #[test]
    fn suggest_matches_tokens_and_ranks_prefixes() {
        let mut history = History::new(20);
        history.record("https://www.archdaily.com/", "ArchDaily", 10);
        history.record("https://www.dezeen.com/architecture/", "Dezeen Architecture", 20);
        history.record("https://example.com/arch", "An archive of things", 30);
        history.record("https://news.example.com/", "Daily news", 40);
        let hits = history.suggest("arch", 10);
        assert_eq!(hits.len(), 3);
        // "ArchDaily" and the "architecture" host rank ahead of the plain substring.
        assert_eq!(hits[0].title, "ArchDaily");
        assert!(hits.iter().any(|e| e.url.contains("example.com/arch")));
        // Multi-token: every token must match.
        let hits = history.suggest("dezeen architecture", 10);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].title, "Dezeen Architecture");
        assert!(history.suggest("zzz-nothing", 5).is_empty());
        assert!(history.suggest("   ", 5).is_empty());
        assert!(history.suggest("arch", 0).is_empty());
    }

    #[test]
    fn suggest_respects_limit() {
        let mut history = History::new(100);
        for i in 0..20 {
            history.record(&format!("https://arch{i}.example/"), &format!("Arch {i}"), 100 - i);
        }
        assert_eq!(history.suggest("arch", 5).len(), 5);
    }

}
