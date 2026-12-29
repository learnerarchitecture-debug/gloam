//! Live recipe runtime for the Windows shell.
//!
//! Loads the shipped example recipes and evaluates browser events through the
//! shared `gloam-recipes` engine. Matched actions are applied by the app; this
//! module owns the engine, timestamps and the explain log shown on `gloam://recipes`.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use gloam_recipes::{Engine, Event, RuntimeContext, SimulationResult};
use serde::Serialize;

const AUTO_HIBERNATE: &str = include_str!("../../../../core/recipes/examples/auto-hibernate.toml");
const CLIPBOARD_CLEAN_URL: &str = include_str!("../../../../core/recipes/examples/clipboard-clean-url.toml");
const DOWNLOAD_QUARANTINE: &str = include_str!("../../../../core/recipes/examples/download-quarantine.toml");
const FINANCE_AUTO_PRIVATE: &str = include_str!("../../../../core/recipes/examples/finance-auto-private.toml");
const LEAK_FAILOVER: &str = include_str!("../../../../core/recipes/examples/leak-failover.toml");
const PUBLIC_WIFI_STRICT: &str = include_str!("../../../../core/recipes/examples/public-wifi-strict.toml");

pub const EMBEDDED_RECIPE_SOURCES: &[&str] = &[
    AUTO_HIBERNATE,
    CLIPBOARD_CLEAN_URL,
    DOWNLOAD_QUARANTINE,
    FINANCE_AUTO_PRIVATE,
    LEAK_FAILOVER,
    PUBLIC_WIFI_STRICT,
];

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LoggedAction {
    pub describe: String,
    pub applied: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LoggedMatch {
    pub recipe_id: String,
    pub name: String,
    pub actions: Vec<LoggedAction>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RecipeLogEntry {
    pub seq: u64,
    pub time: String,
    pub event: String,
    pub context: String,
    pub matched: Vec<LoggedMatch>,
    pub note: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RecipeCard {
    pub id: String,
    pub name: String,
    pub description: String,
    pub enabled: bool,
    pub priority: i32,
    pub triggers: Vec<String>,
    pub conditions: Vec<String>,
    pub actions: Vec<String>,
    pub capabilities: Vec<String>,
}

pub struct RecipeRuntime {
    engine: Engine,
    log: Vec<RecipeLogEntry>,
    next_seq: u64,
}

impl RecipeRuntime {
    pub fn load() -> Self {
        let mut recipes = Vec::new();
        for source in EMBEDDED_RECIPE_SOURCES {
            match Engine::from_toml_str(source) {
                Ok(engine) => recipes.extend(engine.recipes().iter().cloned()),
                Err(err) => eprintln!("Gloam: skipping invalid embedded recipe: {err}"),
            }
        }
        let engine = Engine::from_recipes(recipes).unwrap_or_else(|_| Engine::from_recipes(Vec::new()).expect("empty engine"));
        Self {
            engine,
            log: Vec::new(),
            next_seq: 1,
        }
    }

    pub fn recipe_count(&self) -> usize {
        self.engine.recipes().len()
    }

    pub fn log_count(&self) -> usize {
        self.log.len()
    }

    pub fn recipes(&self) -> &[gloam_recipes::Recipe] {
        self.engine.recipes()
    }

    pub fn log(&self) -> &[RecipeLogEntry] {
        &self.log
    }

    pub fn evaluate(&self, event: &Event, host: Option<&str>, url: Option<&str>, is_private: bool) -> Vec<SimulationResult> {
        let mut ctx = RuntimeContext::new(event.clone());
        ctx.host = host.map(str::to_string);
        ctx.url = url.map(str::to_string);
        ctx.is_private = Some(is_private);
        self.engine.matching(&ctx)
    }

    pub fn record_startup(&mut self) {
        let event = Event::Startup;
        let matched = self.evaluate(&event, None, None, false);
        let note = if matched.is_empty() {
            format!("Loaded {} embedded recipes; no startup action needed.", self.recipe_count())
        } else {
            String::new()
        };
        self.record(&event, None, None, false, &matched, &note);
    }

    pub fn record(
        &mut self,
        event: &Event,
        host: Option<&str>,
        url: Option<&str>,
        is_private: bool,
        matched: &[SimulationResult],
        note: &str,
    ) {
        let event_desc = serde_json::to_string(event).unwrap_or_else(|_| "event".to_string());
        let context = format!(
            "host={} · url={} · private={}",
            host.unwrap_or("-"),
            url.unwrap_or("-"),
            is_private
        );
        let logged = matched
            .iter()
            .map(|result| LoggedMatch {
                recipe_id: result.recipe_id.clone(),
                name: result.name.clone(),
                actions: result
                    .actions
                    .iter()
                    .map(|action| LoggedAction {
                        describe: action.describe(),
                        applied: is_action_wired(action),
                    })
                    .collect(),
            })
            .collect();
        self.log.push(RecipeLogEntry {
            seq: self.next_seq,
            time: local_timestamp(),
            event: event_desc,
            context,
            matched: logged,
            note: note.to_string(),
        });
        self.next_seq += 1;
        if self.log.len() > 60 {
            let drain = self.log.len() - 60;
            self.log.drain(0..drain);
        }
    }

    pub fn recipe_cards(&self) -> Vec<RecipeCard> {
        self.engine
            .recipes()
            .iter()
            .map(|recipe| RecipeCard {
                id: recipe.id.clone(),
                name: recipe.name.clone(),
                description: recipe.description.clone(),
                enabled: recipe.enabled,
                priority: recipe.priority,
                triggers: recipe.triggers.iter().map(|t| t.describe()).collect(),
                conditions: recipe.conditions.iter().map(|c| c.describe()).collect(),
                actions: recipe.actions.iter().map(|a| a.describe()).collect(),
                capabilities: recipe.capabilities.iter().map(|c| c.to_string()).collect(),
            })
            .collect()
    }
}

fn is_action_wired(action: &gloam_recipes::Action) -> bool {
    use gloam_recipes::Action;
    matches!(action, Action::OpenPrivate | Action::SetShields { .. } | Action::Notify { .. })
}

fn local_timestamp() -> String {
    // SAFETY: GetLocalTime is a pure read of the current local time.
    let t = unsafe { windows::Win32::System::SystemInformation::GetLocalTime() };
    format!(
        "{:02}:{:02}:{:02}",
        t.wHour as u8,
        t.wMinute as u8,
        t.wSecond as u8
    )
}