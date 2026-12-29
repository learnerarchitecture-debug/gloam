//! Gloam ad/tracker filtering engine.
//!
//! Wraps Brave's open-source `adblock-rust` engine (Adblock Plus filter
//! syntax, `adblock` crate, MPL-2.0) with Gloam's bundled filter suite,
//! scriptlet resources and a small decision API used by the browser shell:
//!
//! - network blocking / `$removeparam` rewrites via [`FilterEngine::check`];
//! - URL-specific cosmetic hiding, `:style()` actions and scriptlet injection
//!   via [`FilterEngine::cosmetic_plan`];
//! - generic class/id hiding via [`FilterEngine::generic_css`];
//! - followed, in the community tradition of uBlock Origin and Brave, by
//!   EasyList, EasyPrivacy, uBlock Origin's filter lists, Peter Lowe's list
//!   and Brave's scriptlet resource bundle.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::collections::HashSet;
use std::fmt;

use adblock::cosmetic_filter_cache::ProceduralOrActionFilter;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::resources::Resource;
use adblock::Engine;

/// Bundled Gloam Base filter list (ABP syntax): first-party-safe core rules.
pub const BASE_FILTER_LIST: &str = include_str!("../../../../lists/gloam-base.txt");
/// EasyList (easylist.to) — general ad blocking subscription.
pub const EASYLIST: &str = include_str!("../../../../lists/easylist.txt");
/// EasyPrivacy (easylist.to) — tracking / analytics subscription.
pub const EASYPRIVACY: &str = include_str!("../../../../lists/easyprivacy.txt");
/// uBlock Origin "filters" list (uAssets, GPL-3.0).
pub const UBO_FILTERS: &str = include_str!("../../../../lists/ublock-filters.txt");
/// uBlock Origin "filters – Privacy" list (uAssets, GPL-3.0).
pub const UBO_PRIVACY: &str = include_str!("../../../../lists/ublock-privacy.txt");
/// Peter Lowe's Ad and tracking server list (pgl.yoyo.org).
pub const PETER_LOWE_LIST: &str = include_str!("../../../../lists/peter-lowe.txt");
/// Scriptlet + redirect resources for `##+js(...)` and `$redirect` rules,
/// from Brave's `adblock-rust` data (`brave-resources.json`).
pub const RESOURCE_BUNDLE: &str = include_str!("../../../../lists/brave-resources.json");

/// Third-party community lists bundled alongside Gloam Base.
pub const COMMUNITY_LISTS: &[(&str, &str)] = &[
    ("EasyList", EASYLIST),
    ("EasyPrivacy", EASYPRIVACY),
    ("uBlock Origin filters", UBO_FILTERS),
    ("uBlock Origin privacy", UBO_PRIVACY),
    ("Peter Lowe's list", PETER_LOWE_LIST),
];

/// Label used for the complete built-in suite.
pub const BUNDLED_LABEL: &str = "Gloam Shield";

/// Resource kind for a request, matching the WebView2 request contexts.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ResourceKind {
    Document,
    Stylesheet,
    Image,
    Media,
    Font,
    Script,
    XmlHttpRequest,
    Fetch,
    Websocket,
    Other,
}

impl ResourceKind {
    /// Map a WebView2 / Chromium resource type name to a filter kind.
    pub fn from_name(name: &str) -> Self {
        match name.trim().to_ascii_lowercase().as_str() {
            "document" | "main_frame" | "sub_frame" | "subdocument" | "iframe" => Self::Document,
            "stylesheet" | "css" => Self::Stylesheet,
            "image" | "imageset" | "images" => Self::Image,
            "media" | "video" | "audio" => Self::Media,
            "font" => Self::Font,
            "script" | "javascript" => Self::Script,
            "xmlhttprequest" | "xhr" => Self::XmlHttpRequest,
            "fetch" => Self::Fetch,
            "websocket" | "ws" => Self::Websocket,
            _ => Self::Other,
        }
    }

    /// Name understood by `adblock-rust`'s `Request::new`.
    pub fn adblock_type(self) -> &'static str {
        match self {
            Self::Document => "document",
            Self::Stylesheet => "stylesheet",
            Self::Image => "image",
            Self::Media => "media",
            Self::Font => "font",
            Self::Script => "script",
            Self::XmlHttpRequest => "xhr",
            // Fetch is part of the same "xmlhttprequest" request type in
            // ABP/uBO filter semantics; adblock-rust uses a separate `fetch`
            // type that maps to FROM_OTHER, which would skip `$xhr` rules and
            // `$removeparam` rewrites on fetch() calls.
            Self::Fetch => "xhr",
            Self::Websocket => "websocket",
            Self::Other => "other",
        }
    }
}

/// Body served in place of a blocked request by a `$redirect` rule (for
/// example a frozen IMA SDK stub or a 1x1 transparent GIF).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RedirectPayload {
    /// MIME type from the bundled resource (`application/javascript`, `image/gif`, …).
    pub content_type: String,
    /// Decoded response body.
    pub body: Vec<u8>,
}

/// What the filter engine decided for a single request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FilterDecision {
    /// Request should be blocked and never reach the network.
    pub blocked: bool,
    /// Filter rule that matched (best-effort, for the "why blocked" log).
    pub rule: Option<String>,
    /// Optional stub body to serve instead of the blocked request, from a
    /// `$redirect` / `$redirect-rule` filter.
    pub redirect: Option<RedirectPayload>,
    /// Optional rewritten URL suggested by a `$removeparam`-style rule.
    pub rewritten_url: Option<String>,
}

impl FilterDecision {
    fn allow() -> Self {
        Self {
            blocked: false,
            rule: None,
            redirect: None,
            rewritten_url: None,
        }
    }
}

/// Cosmetic work for one URL, computed from the bundled filter lists.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct CosmeticPlan {
    /// CSS rules hiding URL-specific elements and applying `:style()` actions.
    pub hide_css: String,
    /// Scriptlet code to inject into the page for this URL.
    pub script: String,
    /// Generic selectors excepted on this page; pass to [`FilterEngine::generic_css`].
    pub exceptions: HashSet<String>,
    /// When set, the page opted out of generic cosmetic filtering.
    pub generichide: bool,
}

impl CosmeticPlan {
    /// True when there is no CSS and no scriptlet to apply.
    pub fn is_empty(&self) -> bool {
        self.hide_css.is_empty() && self.script.is_empty()
    }
}

/// Errors constructing a filter engine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FilterError {
    EmptyRules,
    InvalidResources,
}

impl fmt::Display for FilterError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::EmptyRules => write!(f, "filter rule set is empty"),
            Self::InvalidResources => write!(f, "bundled scriptlet resources could not be parsed"),
        }
    }
}

impl std::error::Error for FilterError {}

/// Native Gloam ad/tracker filter engine, backed by `adblock-rust`.
///
/// With `adblock`'s default `single-thread` feature this type is intentionally
/// `!Send` / `!Sync`: construct and query it on the browser UI thread.
pub struct FilterEngine {
    inner: Engine,
    rule_list_count: usize,
    label: String,
}

impl FilterEngine {
    /// Build an engine from the given ABP filter-list texts, registering the
    /// bundled scriptlet resources so `##+js(...)` rules can inject.
    fn build(lists: &[&str], label: String) -> Result<Self, FilterError> {
        let mut set = FilterSet::new(true);
        let mut rule_list_count = 0usize;
        for text in lists {
            rule_list_count += text.lines().filter(|l| !is_comment_or_blank(l)).count();
            set.add_filter_list((*text).to_string(), ParseOptions::default());
        }
        if rule_list_count == 0 {
            return Err(FilterError::EmptyRules);
        }
        let mut inner = Engine::new_with_filter_set(set);
        let resources: Vec<Resource> =
            serde_json::from_str(RESOURCE_BUNDLE).map_err(|_| FilterError::InvalidResources)?;
        inner.use_resources(resources);
        Ok(Self {
            inner,
            rule_list_count,
            label,
        })
    }

    /// Build an engine from ABP filter text alone (no bundled lists), with the
    /// bundled scriptlet resources available. Debug info is retained so
    /// matches can report the rule that caused a block.
    pub fn new(rules: &str) -> Result<Self, FilterError> {
        if !rules.lines().any(|l| !is_comment_or_blank(l)) {
            return Err(FilterError::EmptyRules);
        }
        Self::build(&[rules], "custom".into())
    }

    /// Build an engine from the bundled Gloam Base list plus the full
    /// community suite (EasyList, EasyPrivacy, uBlock Origin filters/privacy,
    /// Peter Lowe) and optional extra filter-list text.
    pub fn with_base_and_extra(extra: &str) -> Result<Self, FilterError> {
        let mut lists: Vec<&str> = Vec::with_capacity(8);
        lists.push(BASE_FILTER_LIST);
        for (_, text) in COMMUNITY_LISTS {
            lists.push(text);
        }
        let custom = !extra.trim().is_empty();
        if custom {
            lists.push(extra);
        }
        let label = if custom {
            format!("{BUNDLED_LABEL} + custom")
        } else {
            BUNDLED_LABEL.to_string()
        };
        Self::build(&lists, label)
    }

    /// Evaluate a request. `source_url` is the page that initiated it; pass the
    /// request URL itself for top-level document navigations so the engine sees
    /// them as first-party.
    pub fn check(
        &self,
        url: &str,
        source_url: &str,
        resource: ResourceKind,
        method: &str,
    ) -> FilterDecision {
        if !(url.starts_with("http://")
            || url.starts_with("https://")
            || url.starts_with("ws://")
            || url.starts_with("wss://"))
        {
            return FilterDecision::allow();
        }
        let method = if method.trim().is_empty() {
            "GET"
        } else {
            method.trim()
        };
        let request = match Request::new(url, source_url, resource.adblock_type(), method) {
            Ok(request) => request,
            Err(_) => return FilterDecision::allow(),
        };
        let result = self.inner.check_network_request(&request);
        let blocked = result.should_block();
        let rule = result
            .filter
            .as_ref()
            .map(|f| f.raw_line.clone().unwrap_or_else(|| f.to_string()));
        FilterDecision {
            blocked,
            rule: if blocked { rule } else { None },
            redirect: if blocked {
                result.redirect.as_deref().and_then(parse_redirect_data_url)
            } else {
                None
            },
            rewritten_url: result.rewritten_url,
        }
    }

    /// Convenience helper returning only whether the request is blocked.
    pub fn should_block(&self, url: &str, source_url: &str, resource: ResourceKind) -> bool {
        self.check(url, source_url, resource, "GET").blocked
    }

    /// Compute the URL-specific cosmetic plan (hide selectors, style actions
    /// and scriptlets) for a page URL. Only call for http(s) URLs.
    pub fn cosmetic_plan(&self, url: &str) -> CosmeticPlan {
        let resources = self.inner.url_cosmetic_resources(url);
        let mut hide_css = selectors_to_css(resources.hide_selectors.iter());
        for raw in &resources.procedural_actions {
            let Ok(filter) = serde_json::from_str::<ProceduralOrActionFilter>(raw) else {
                continue;
            };
            if let Some((selector, style)) = filter.as_css() {
                let selector = selector.trim();
                if selector.is_empty() {
                    continue;
                }
                hide_css.push_str(selector);
                hide_css.push_str(" { ");
                hide_css.push_str(style.trim().trim_end_matches(';'));
                hide_css.push_str("; }\n");
            }
        }
        CosmeticPlan {
            hide_css,
            script: resources.injected_script,
            exceptions: resources.exceptions,
            generichide: resources.generichide,
        }
    }

    /// Return CSS hiding generic class/id filter matches for the page's newly
    /// observed classes and ids. Pass `plan.exceptions` from
    /// [`FilterEngine::cosmetic_plan`] so unhide rules are honoured.
    pub fn generic_css(
        &self,
        classes: &[String],
        ids: &[String],
        exceptions: &HashSet<String>,
    ) -> String {
        if classes.is_empty() && ids.is_empty() {
            return String::new();
        }
        let selectors = self.inner.hidden_class_id_selectors(
            classes.iter().map(|s| s.as_str()),
            ids.iter().map(|s| s.as_str()),
            exceptions,
        );
        selectors_to_css(selectors.iter())
    }

    /// Number of parsed rule lines loaded from the bundled / supplied lists.
    pub fn rule_count(&self) -> usize {
        self.rule_list_count
    }

    /// Human-readable label for the loaded list(s).
    pub fn label(&self) -> &str {
        &self.label
    }
}

/// Decode the `data:<mime>;base64,<payload>` URL that `adblock-rust` returns
/// for `$redirect` resources.
fn parse_redirect_data_url(url: &str) -> Option<RedirectPayload> {
    use base64::Engine as _;
    let rest = url.strip_prefix("data:")?;
    let (meta, payload) = rest.split_once(',')?;
    let is_base64 = meta.ends_with(";base64");
    let mime = meta.strip_suffix(";base64").unwrap_or(meta);
    let content_type = if mime.is_empty() {
        "application/octet-stream".to_string()
    } else {
        mime.split(';').next().unwrap_or(mime).to_string()
    };
    if !is_base64 {
        return Some(RedirectPayload {
            content_type,
            body: payload.as_bytes().to_vec(),
        });
    }
    let body = base64::engine::general_purpose::STANDARD
        .decode(payload)
        .ok()?;
    Some(RedirectPayload { content_type, body })
}

fn selectors_to_css<'a>(selectors: impl IntoIterator<Item = &'a String>) -> String {
    let mut css = String::new();
    for selector in selectors {
        let selector = selector.trim();
        if selector.is_empty() {
            continue;
        }
        css.push_str(selector);
        css.push_str(" { display: none !important; }\n");
    }
    css
}

fn is_comment_or_blank(line: &str) -> bool {
    let t = line.trim();
    t.is_empty() || t.starts_with('!') || t.starts_with('[')
}

#[cfg(test)]
mod tests {
    use super::*;

    fn base(extra: &str) -> FilterEngine {
        // Base-only engine keeps the unit tests fast; the full bundled suite is
        // exercised once in `full_bundle_loads_community_lists_and_resources`.
        let mut lists = vec![BASE_FILTER_LIST];
        if !extra.is_empty() {
            lists.push(extra);
        }
        FilterEngine::build(&lists, "Gloam Base".into()).unwrap()
    }

    fn engine() -> FilterEngine {
        base("")
    }

    #[test]
    fn base_list_parses_with_meaningful_rule_count() {
        let e = engine();
        assert!(e.rule_count() > 80, "rule count = {}", e.rule_count());
        assert_eq!(e.label(), "Gloam Base");
    }

    #[test]
    fn blocks_major_ad_and_tracker_hosts() {
        let e = engine();
        for url in [
            "https://doubleclick.net/ads.js",
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.google-analytics.com/analytics.js",
            "https://www.googletagmanager.com/gtm.js?id=GTM-ABC",
            "https://connect.facebook.net/en_US/sdk.js",
            "https://static.hotjar.com/c/hotjar-123.js",
            "https://cdn.taboola.com/libtrc/example/loader.js",
            "https://tr.snapchat.com/p",
        ] {
            let d = e.check(url, "https://architecture.example/article", ResourceKind::Script, "GET");
            assert!(d.blocked, "expected blocked: {url}");
            assert!(d.rule.is_some(), "blocked request should carry a rule: {url}");
        }
    }

    #[test]
    fn blocks_youtube_ad_endpoints() {
        let e = engine();
        let ads = e.check(
            "https://www.youtube.com/api/stats/ads?ver=2",
            "https://www.youtube.com/watch?v=abc",
            ResourceKind::XmlHttpRequest,
            "POST",
        );
        assert!(ads.blocked);
        let midroll = e.check(
            "https://www.youtube.com/get_midroll_info?ei=abc",
            "https://www.youtube.com/watch?v=abc",
            ResourceKind::XmlHttpRequest,
            "GET",
        );
        assert!(midroll.blocked);
    }

    #[test]
    fn allows_normal_sites_and_first_party_requests() {
        let e = engine();
        for (url, source) in [
            ("https://example.com/", "https://example.com/"),
            ("https://www.archdaily.com/", "https://www.archdaily.com/"),
            ("https://www.archdaily.com/static/app.js", "https://www.archdaily.com/"),
            ("https://images.example.org/photo.jpg", "https://images.example.org/"),
            ("https://localhost:3000/api", "http://localhost:3000/"),
            ("http://127.0.0.1:8080/", "http://127.0.0.1:8080/"),
        ] {
            let kind = if url.ends_with(".js") {
                ResourceKind::Script
            } else if url.contains("localhost") || url.contains("127.0.0.1") {
                ResourceKind::Document
            } else {
                ResourceKind::Document
            };
            let d = e.check(url, source, kind, "GET");
            assert!(!d.blocked, "expected allowed: {url} (rule: {:?})", d.rule);
        }
    }

    #[test]
    fn third_party_rule_does_not_block_top_level_navigation() {
        let e = engine();
        // doubleclick has a `$third-party` rule; a top-level load passes the
        // URL as its own source, so it is first-party and stays allowed.
        let d = e.check(
            "https://doubleclick.net/",
            "https://doubleclick.net/",
            ResourceKind::Document,
            "GET",
        );
        assert!(!d.blocked, "top-level navigation should not be blocked by a third-party ad rule");
    }

    #[test]
    fn honors_exception_rules() {
        let extra = "@@||tracker.example/allowed.js$script\n||tracker.example^$third-party\n";
        let e = base(extra);
        let blocked = e.check(
            "https://tracker.example/ad.js",
            "https://site.example/",
            ResourceKind::Script,
            "GET",
        );
        assert!(blocked.blocked);
        let allowed = e.check(
            "https://tracker.example/allowed.js",
            "https://site.example/",
            ResourceKind::Script,
            "GET",
        );
        assert!(!allowed.blocked, "exception rule should allow the script");
    }

    #[test]
    fn image_tracking_pixels_are_blocked() {
        let e = engine();
        let d = e.check(
            "https://cdn.example.com/pixel.gif?id=123",
            "https://news.example/story",
            ResourceKind::Image,
            "GET",
        );
        assert!(d.blocked);
    }

    #[test]
    fn resource_kind_names_map_to_adblock_types() {
        assert_eq!(ResourceKind::from_name("XHR"), ResourceKind::XmlHttpRequest);
        assert_eq!(ResourceKind::from_name("fetch"), ResourceKind::Fetch);
        // fetch() shares the XHR filter type so `$xhr` rules and
        // `$removeparam` rewrites apply to it (as in uBlock Origin).
        assert_eq!(ResourceKind::from_name("fetch").adblock_type(), "xhr");
        assert_eq!(ResourceKind::from_name("stylesheet").adblock_type(), "stylesheet");
        assert_eq!(ResourceKind::from_name("iframe"), ResourceKind::Document);
        assert_eq!(ResourceKind::from_name("weird").adblock_type(), "other");
    }

    #[test]
    fn rejects_empty_rule_set() {
        assert!(matches!(FilterEngine::new("   \n! only comment\n"), Err(FilterError::EmptyRules)));
    }

    #[test]
    fn non_http_schemes_are_never_blocked() {
        let e = engine();
        for url in ["about:blank", "data:text/html,hi", "chrome://settings", "file:///C:/a.html"] {
            let d = e.check(url, "", ResourceKind::Other, "GET");
            assert!(!d.blocked, "{url}");
        }
    }

    #[test]
    fn full_bundle_loads_community_lists_and_resources() {
        let e = FilterEngine::with_base_and_extra("").unwrap();
        assert_eq!(e.label(), BUNDLED_LABEL);
        assert!(
            e.rule_count() > 140_000,
            "expected the full community suite, got {} rules",
            e.rule_count()
        );

        // tremorhub.com is in EasyList, not in Gloam Base.
        let d = e.check(
            "https://tremorhub.com/ad/tag.js",
            "https://news.example/story",
            ResourceKind::Script,
            "GET",
        );
        assert!(d.blocked, "EasyList rule should block tremorhub");
        let plain = base("").check(
            "https://tremorhub.com/ad/tag.js",
            "https://news.example/story",
            ResourceKind::Script,
            "GET",
        );
        assert!(!plain.blocked, "sanity: base list alone should not carry tremorhub");

        // Specific cosmetic rule from EasyList.
        let forbes = e.cosmetic_plan("https://www.forbes.com/");
        assert!(
            forbes.hide_css.contains("#article-stream-1"),
            "EasyList cosmetic rule missing (got {} bytes)",
            forbes.hide_css.len()
        );

        // Generic class rule from EasyList, resolved on demand.
        let css = e.generic_css(&["ad-wrapper".into()], &[], &HashSet::new());
        assert!(css.contains(".ad-wrapper"), "expected generic EasyList rule, got {css:?}");

        // A normal first-party script on a regular site stays allowed.
        let ok = e.check(
            "https://www.archdaily.com/static/app.js",
            "https://www.archdaily.com/",
            ResourceKind::Script,
            "GET",
        );
        assert!(!ok.blocked, "first-party script unexpectedly blocked: {:?}", ok.rule);
    }

    #[test]
    fn custom_rules_layer_on_top_of_bundled_suite() {
        let extra = "example.com##.gloam-custom-ad\n||custom-ads.example^$removeparam=uid\n";
        let e = FilterEngine::with_base_and_extra(extra).unwrap();
        assert_eq!(e.label(), "Gloam Shield + custom");
        let plan = e.cosmetic_plan("https://example.com/page");
        assert!(plan.hide_css.contains(".gloam-custom-ad"));

        let d = e.check(
            "https://custom-ads.example/pixel?uid=abc&keep=1",
            "https://example.com/",
            ResourceKind::Fetch,
            "GET",
        );
        assert!(!d.blocked);
        let rewritten = d.rewritten_url.expect("custom removeparam should rewrite fetch");
        assert!(
            rewritten.contains("keep=1") && !rewritten.contains("uid="),
            "unexpected rewrite: {rewritten}"
        );

        // The bundled suite remains active alongside custom rules.
        let bundled = e.check(
            "https://tremorhub.com/ad/tag.js",
            "https://news.example/story",
            ResourceKind::Script,
            "GET",
        );
        assert!(bundled.blocked, "bundled EasyList rule should still block tremorhub");
    }

    #[test]
    fn cosmetic_hide_selectors_and_scriptlets_are_produced() {
        let rules = "example.com##.gloam-ad\nexample.com##+js(set-constant, gloamTestValue, true)\n";
        let e = FilterEngine::new(rules).unwrap();

        let plan = e.cosmetic_plan("https://example.com/page");
        assert!(plan.hide_css.contains(".gloam-ad"), "hide css: {}", plan.hide_css);
        assert!(
            plan.script.contains("setConstant") && plan.script.contains("gloamTestValue"),
            "scriptlet missing from bundled resources: {:?}",
            plan.script.chars().take(160).collect::<String>()
        );

        let other = e.cosmetic_plan("https://unrelated.example/");
        assert!(other.is_empty(), "rules must stay scoped to example.com");
    }

    #[test]
    fn generic_cosmetic_rules_follow_unhide_exceptions() {
        let rules = "##.gloam-generic-ad\nexample.com#@#.gloam-generic-ad\n";
        let e = FilterEngine::new(rules).unwrap();
        let plan = e.cosmetic_plan("https://example.com/");
        let css = e.generic_css(&["gloam-generic-ad".into()], &[], &plan.exceptions);
        assert!(css.is_empty(), "unhide exception should suppress generic rule, got {css:?}");

        let other = e.cosmetic_plan("https://unrelated.example/");
        let css = e.generic_css(&["gloam-generic-ad".into()], &[], &other.exceptions);
        assert!(css.contains(".gloam-generic-ad"), "generic rule missing: {css:?}");
    }

    #[test]
    fn removeparam_rewrites_tracking_urls() {
        let e = FilterEngine::new("||tracker.example/pixel$removeparam=uid\n").unwrap();
        let d = e.check(
            "https://tracker.example/pixel?uid=abc123&page=2",
            "https://site.example/",
            ResourceKind::XmlHttpRequest,
            "GET",
        );
        assert!(!d.blocked, "removeparam should not block the request");
        let rewritten = d.rewritten_url.expect("expected a rewritten URL");
        assert!(rewritten.contains("page=2"), "rewritten URL lost useful params: {rewritten}");
        assert!(!rewritten.contains("uid="), "tracking param survived: {rewritten}");

        // fetch() shares the XHR request type in ABP/uBO semantics.
        let f = e.check(
            "https://tracker.example/pixel?uid=abc123&page=2",
            "https://site.example/",
            ResourceKind::Fetch,
            "GET",
        );
        let rewritten = f.rewritten_url.expect("fetch should be rewritten");
        assert!(!rewritten.contains("uid="), "fetch tracking param survived: {rewritten}");
    }

    #[test]
    fn redirect_rules_serve_stub_resources() {
        let e = FilterEngine::new("||ads.example/ad.js$script,redirect=noop.js\n").unwrap();
        let d = e.check(
            "https://ads.example/ad.js",
            "https://site.example/",
            ResourceKind::Script,
            "GET",
        );
        assert!(d.blocked, "redirect rules still block the original request");
        let redirect = d.redirect.expect("expected a redirect payload");
        assert_eq!(redirect.content_type, "application/javascript");
        let body = String::from_utf8(redirect.body).unwrap();
        assert!(!body.is_empty(), "stub body should not be empty");

        // A `$redirect-rule` only applies alongside a blocking rule; on its
        // own the request must pass through untouched.
        let only_rule = FilterEngine::new("||ads.example/ad.js$redirect-rule=noop.js\n").unwrap();
        let d = only_rule.check(
            "https://ads.example/ad.js",
            "https://site.example/",
            ResourceKind::Script,
            "GET",
        );
        assert!(!d.blocked);
        assert!(d.redirect.is_none());
    }

    #[test]
    fn bundled_resources_cover_common_scriptlets() {
        for name in [
            "set-constant",
            "abort-current-script",
            "prevent-fetch",
            "json-prune",
            "remove-node-text",
            "nowebrtc",
            "set-cookie",
            "set-local-storage-item",
        ] {
            let rules = format!("example.com##+js({name})\n");
            let e = FilterEngine::new(&rules).unwrap();
            let plan = e.cosmetic_plan("https://example.com/");
            assert!(
                !plan.script.is_empty(),
                "bundled resources did not resolve scriptlet `{name}`"
            );
        }
    }
}
