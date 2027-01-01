//! Gloam URL core — omnibox input resolution, tracking-parameter cleaning,
//! search engines and architecture bangs.
//!
//! This crate is shared by the Windows shell (through the C ABI at the bottom
//! of this file) and is intended for the Android shell / future Chromium
//! components as well.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::ffi::{CStr, CString};
use std::os::raw::c_char;

/// Default search engine used when the caller passes an empty/unknown engine.
pub const DEFAULT_ENGINE: &str = "google";

// ---------------------------------------------------------------------------
// Query parameter tracking rules
// ---------------------------------------------------------------------------

const TRACKING_PREFIXES: &[&str] = &[
    "utm_", "mc_", "hsa_", "mtm_", "pk_", "_hs", "oly_", "vero_", "sc_",
];
const TRACKING_KEYS: &[&str] = &[
    "fbclid",
    "gclid",
    "gbraid",
    "wbraid",
    "dclid",
    "msclkid",
    "igshid",
    "yclid",
    "twclid",
    "ttclid",
    "li_fat_id",
    "s_cid",
    "spm",
    "scm",
    "ref_src",
    "ref_url",
    "si",
    "ved",
    "ei",
    "rb_clickid",
    "wickedid",
    "_ga",
    "_gl",
    "mkt_tok",
    "trk",
    "trkcampaign",
    "igshid",
    "share_id",
    "at_medium",
    "at_campaign",
    "at_custom1",
    "at_custom2",
    "at_custom3",
    "at_custom4",
];

fn is_tracking_key(key: &str) -> bool {
    let lower = key.to_ascii_lowercase();
    TRACKING_KEYS.contains(&lower.as_str()) || TRACKING_PREFIXES.iter().any(|p| lower.starts_with(p))
}

/// Remove known tracking parameters from an HTTP(S) URL.
///
/// Functional parameters, fragment identifiers and non-HTTP schemes are kept.
/// If nothing is removed the original (trimmed) string is returned verbatim,
/// so signed URLs with no tracking parameters are not re-encoded.
pub fn clean_url(input: &str) -> String {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let Ok(mut parsed) = url::Url::parse(trimmed) else {
        return trimmed.to_string();
    };
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return trimmed.to_string();
    }

    let pairs: Vec<(String, String)> = parsed
        .query_pairs()
        .map(|(k, v)| (k.into_owned(), v.into_owned()))
        .collect();
    if pairs.is_empty() {
        return trimmed.to_string();
    }

    let kept: Vec<(String, String)> = pairs
        .iter()
        .filter(|(k, _)| !is_tracking_key(k))
        .cloned()
        .collect();
    if kept.len() == pairs.len() {
        return trimmed.to_string();
    }

    if kept.is_empty() {
        parsed.set_query(None);
    } else {
        let mut serializer = parsed.query_pairs_mut();
        serializer.clear();
        for (k, v) in &kept {
            serializer.append_pair(k, v);
        }
    }
    parsed.to_string()
}

// ---------------------------------------------------------------------------
// Search engines and bangs
// ---------------------------------------------------------------------------

fn engine_prefix(engine: &str) -> &'static str {
    match engine.trim().to_ascii_lowercase().as_str() {
        "google" | "g" => "https://www.google.com/search?q=",
        "bing" | "b" => "https://www.bing.com/search?q=",
        "duckduckgo" | "ddg" | "d" => "https://duckduckgo.com/?q=",
        "brave" | "brave-search" => "https://search.brave.com/search?q=",
        "startpage" => "https://www.startpage.com/sp/search?query=",
        "wikipedia" | "wiki" | "w" => "https://en.wikipedia.org/w/index.php?search=",
        _ => "https://www.google.com/search?q=",
    }
}

fn encode_query(query: &str) -> String {
    url::form_urlencoded::byte_serialize(query.as_bytes()).collect()
}

/// Architecture / reference bangs. Site-scoped queries go through DuckDuckGo
/// so a single stable search endpoint works without scraping each site.
fn bang_search(bang: &str) -> Option<(&'static str, &'static str)> {
    // (search URL prefix with already-encoded site scope, home URL when the query is empty)
    Some(match bang {
        "g" | "google" => ("https://www.google.com/search?q=", "https://www.google.com/"),
        "b" | "bing" => ("https://www.bing.com/search?q=", "https://www.bing.com/"),
        "d" | "ddg" | "duckduckgo" => ("https://duckduckgo.com/?q=", "https://duckduckgo.com/"),
        "brave" => ("https://search.brave.com/search?q=", "https://search.brave.com/"),
        "w" | "wiki" | "wikipedia" => (
            "https://en.wikipedia.org/w/index.php?search=",
            "https://en.wikipedia.org/",
        ),
        "arch" | "archdaily" => (
            "https://duckduckgo.com/?q=site%3Aarchdaily.com+",
            "https://www.archdaily.com/",
        ),
        "dezeen" => (
            "https://duckduckgo.com/?q=site%3Adezeen.com+",
            "https://www.dezeen.com/",
        ),
        "divisare" => (
            "https://duckduckgo.com/?q=site%3Adivisare.com+",
            "https://divisare.com/",
        ),
        "detail" => (
            "https://duckduckgo.com/?q=site%3Adetail.de+",
            "https://www.detail.de/",
        ),
        "bimobject" => (
            "https://duckduckgo.com/?q=site%3Abimobject.com+",
            "https://www.bimobject.com/",
        ),
        "speckle" => (
            "https://duckduckgo.com/?q=site%3Aspeckle.systems+",
            "https://speckle.systems/",
        ),
        "codes" => (
            "https://duckduckgo.com/?q=site%3Aup.codes+",
            "https://up.codes/",
        ),
        "sketchup" | "su" => (
            "https://help.sketchup.com/en/search?search=",
            "https://help.sketchup.com/en",
        ),
        "revit" => (
            "https://help.autodesk.com/view/RVT/2024/ENU/?query=",
            "https://help.autodesk.com/view/RVT/2024/ENU/",
        ),
        "autocad" | "acad" => (
            "https://help.autodesk.com/view/ACD/2024/ENU/?query=",
            "https://help.autodesk.com/view/ACD/2024/ENU/",
        ),
        _ => return None,
    })
}

/// Resolve a `!bang` or `!bang query` input against the built-in bangs and a
/// list of user-defined bangs. Custom entries are `(keyword, template, home)`
/// where the template is an HTTP(S) URL containing `{q}` (or `%s`).
pub fn resolve_known_bang(
    input: &str,
    customs: &[(String, String, String)],
) -> Option<String> {
    let text = input.trim();
    let rest = text.strip_prefix('!')?;
    let mut split = rest.splitn(2, char::is_whitespace);
    let bang = split.next().unwrap_or("").to_ascii_lowercase();
    if bang.is_empty() {
        return None;
    }
    let query = split.next().unwrap_or("").trim();
    if let Some((prefix, home)) = bang_search(&bang) {
        if query.is_empty() {
            return Some(home.to_string());
        }
        return Some(format!("{prefix}{}", encode_query(query)));
    }
    for (keyword, template, home) in customs {
        if !keyword.eq_ignore_ascii_case(&bang) {
            continue;
        }
        let template = template.trim().replace("%s", "{q}");
        let lower = template.to_ascii_lowercase();
        if !(lower.starts_with("http://") || lower.starts_with("https://"))
            || !template.contains("{q}")
        {
            continue;
        }
        if query.is_empty() {
            let home = home.trim();
            if home.starts_with("http://") || home.starts_with("https://") {
                return Some(home.to_string());
            }
            return Some(template.replace("{q}", ""));
        }
        return Some(template.replace("{q}", &encode_query(query)));
    }
    None
}

fn looks_like_domain(text: &str) -> bool {
    if text.is_empty() || text.chars().any(char::is_whitespace) {
        return false;
    }
    if text.contains('@') {
        return false;
    }
    let authority = text
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("")
        .split(':')
        .next()
        .unwrap_or("");
    if authority.is_empty() || !authority.contains('.') {
        return false;
    }
    if authority.starts_with('.') || authority.ends_with('.') || authority.contains("..") {
        return false;
    }
    authority
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '.')
}

fn is_ipv4_like(host: &str) -> bool {
    let mut parts = 0;
    for part in host.split('.') {
        parts += 1;
        if part.is_empty() || part.len() > 3 || !part.chars().all(|c| c.is_ascii_digit()) {
            return false;
        }
    }
    parts == 4
}

fn is_local_host(text: &str) -> bool {
    let lower = text.to_ascii_lowercase();
    lower.starts_with("localhost")
        || lower.starts_with("127.0.0.1")
        || lower.starts_with("[::1]")
        || is_ipv4_like(text.split(['/', '?', '#']).next().unwrap_or("").split(':').next().unwrap_or(""))
}

/// Resolve raw omnibox text into a URL.
///
/// Order: bangs → scheme URLs → local hosts/IPs → bare domains → search.
/// Returns an empty string when there is nothing to open (blank input or a
/// bang with no query and no home page).
pub fn resolve_input(input: &str, engine: &str) -> String {
    resolve_input_opts(input, engine, true)
}

/// Like [`resolve_input`], with an explicit switch for tracking-parameter
/// cleaning (Gloam's "Clean tracking parameters" setting). With `clean` set
/// to `false`, URLs are returned exactly as typed (scheme added for bare
/// domains / local hosts).
pub fn resolve_input_opts(input: &str, engine: &str, clean: bool) -> String {
    resolve_input_with_bangs(input, engine, clean, &[])
}

/// Like [`resolve_input_opts`], also resolving user-defined `!keyword` bangs.
/// Built-in bangs win over custom entries with the same keyword.
pub fn resolve_input_with_bangs(
    input: &str,
    engine: &str,
    clean: bool,
    customs: &[(String, String, String)],
) -> String {
    let text = input.trim();
    if text.is_empty() {
        return String::new();
    }

    // 1. Bangs, e.g. `!archdaily brutalism`, `!g rust async` or a custom bang.
    if text.starts_with('!') {
        if let Some(url) = resolve_known_bang(text, customs) {
            return url;
        }
        // Unknown bang: fall through and search the whole text.
    }

    let lower = text.to_ascii_lowercase();

    // 2. Explicit http(s) URL
    if lower.starts_with("http://") || lower.starts_with("https://") {
        if url::Url::parse(text).is_ok() {
            return if clean { clean_url(text) } else { text.to_string() };
        }
        return format!("{}{}", engine_prefix(engine), encode_query(text));
    }

    // 3. Localhost / loopback / IPv4 → http (these are usually local dev servers)
    if is_local_host(text) {
        let candidate = format!("http://{text}");
        if url::Url::parse(&candidate).is_ok() {
            return if clean { clean_url(&candidate) } else { candidate };
        }
    }

    // 4. Bare domain (example.com, docs.rs/path, sub.domain.co:8080)
    if looks_like_domain(text) {
        let candidate = format!("https://{text}");
        if url::Url::parse(&candidate).is_ok() {
            return if clean { clean_url(&candidate) } else { candidate };
        }
    }

    // 5. Search via the chosen engine
    format!("{}{}", engine_prefix(engine), encode_query(text))
}

// ---------------------------------------------------------------------------
// C ABI for the Windows shell
// ---------------------------------------------------------------------------

unsafe fn cstr_to_str<'a>(ptr: *const c_char) -> &'a str {
    if ptr.is_null() {
        return "";
    }
    CStr::from_ptr(ptr).to_str().unwrap_or("")
}

fn to_c_string(value: String) -> *mut c_char {
    CString::new(value)
        .map(CString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

/// Resolve omnibox text. Returns a heap-allocated UTF-8 string that must be
/// released with [`gloam_free_string`]. Never returns null for valid inputs.
#[no_mangle]
pub extern "C" fn gloam_resolve_input(input: *const c_char, engine: *const c_char) -> *mut c_char {
    let input = unsafe { cstr_to_str(input) };
    let engine = unsafe { cstr_to_str(engine) };
    let engine = if engine.is_empty() { DEFAULT_ENGINE } else { engine };
    to_c_string(resolve_input(input, engine))
}

/// Strip tracking parameters from a URL. Returns a heap-allocated UTF-8 string.
#[no_mangle]
pub extern "C" fn gloam_clean_url(url: *const c_char) -> *mut c_char {
    let url = unsafe { cstr_to_str(url) };
    to_c_string(clean_url(url))
}

/// Release a string returned by this library.
#[no_mangle]
pub extern "C" fn gloam_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        unsafe {
            drop(CString::from_raw(ptr));
        }
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strips_tracking_params_and_keeps_functional_ones() {
        let out = clean_url(
            "https://example.com/watch?v=abc123&utm_source=news&fbclid=xyz&t=42s&gclid=q#t=10",
        );
        assert_eq!(out, "https://example.com/watch?v=abc123&t=42s#t=10");
    }

    #[test]
    fn removes_query_when_only_tracking_params() {
        assert_eq!(
            clean_url("https://example.com/page?utm_medium=email&utm_campaign=x&igshid=1"),
            "https://example.com/page"
        );
    }

    #[test]
    fn leaves_clean_urls_verbatim() {
        let original = "https://example.com/a?x=1&y=hello%20world#frag";
        assert_eq!(clean_url(original), original);
    }

    #[test]
    fn leaves_non_http_schemes_alone() {
        assert_eq!(clean_url("mailto:a@example.com?utm_source=x"), "mailto:a@example.com?utm_source=x");
    }

    #[test]
    fn bare_domain_gets_https() {
        assert_eq!(resolve_input("example.com", ""), "https://example.com");
        assert_eq!(resolve_input("example.com/path?utm_source=x", ""), "https://example.com/path");
    }

    #[test]
    fn explicit_url_is_cleaned() {
        assert_eq!(
            resolve_input("  https://example.com/?utm_source=news&q=rust  ", ""),
            "https://example.com/?q=rust"
        );
        assert_eq!(
            resolve_input("HTTPS://Example.com/Path", ""),
            "HTTPS://Example.com/Path"
        );
    }

    #[test]
    fn localhost_and_ips_use_http() {
        assert_eq!(resolve_input("localhost:3000", ""), "http://localhost:3000");
        assert_eq!(resolve_input("127.0.0.1:8080/status", ""), "http://127.0.0.1:8080/status");
        assert_eq!(resolve_input("[::1]:5173", ""), "http://[::1]:5173");
    }

    #[test]
    fn plain_text_becomes_search_query() {
        assert_eq!(
            resolve_input("carlo scarpa brion cemetery", ""),
            "https://www.google.com/search?q=carlo+scarpa+brion+cemetery"
        );
        assert_eq!(
            resolve_input("carlo scarpa", "duckduckgo"),
            "https://duckduckgo.com/?q=carlo+scarpa"
        );
        assert_eq!(
            resolve_input("carlo scarpa", "google"),
            "https://www.google.com/search?q=carlo+scarpa"
        );
        assert_eq!(
            resolve_input("carlo scarpa", "bing"),
            "https://www.bing.com/search?q=carlo+scarpa"
        );
    }

    #[test]
    fn email_address_searches_instead_of_navigating() {
        assert!(resolve_input("someone@example.com", "").starts_with("https://www.google.com/search?q="));
    }

    #[test]
    fn bangs_route_to_engines_and_architecture_sites() {
        assert_eq!(
            resolve_input("!g glulam beams", ""),
            "https://www.google.com/search?q=glulam+beams"
        );
        assert_eq!(
            resolve_input("!archdaily brutalism", ""),
            "https://duckduckgo.com/?q=site%3Aarchdaily.com+brutalism"
        );
        assert_eq!(
            resolve_input("!dezeen venice", "google"),
            "https://duckduckgo.com/?q=site%3Adezeen.com+venice"
        );
        assert_eq!(resolve_input("!archdaily", ""), "https://www.archdaily.com/");
        assert_eq!(resolve_input("!bimobject window", ""), "https://duckduckgo.com/?q=site%3Abimobject.com+window");
        assert_eq!(resolve_input("!codes egress width", ""), "https://duckduckgo.com/?q=site%3Aup.codes+egress+width");
        // Unknown bang falls back to a normal web search.
        assert!(resolve_input("!nope something", "").starts_with("https://www.google.com/search?q="));
    }

    #[test]
    fn reference_bangs_for_sketchup_revit_and_autocad() {
        assert_eq!(
            resolve_input("!sketchup components", ""),
            "https://help.sketchup.com/en/search?search=components"
        );
        assert_eq!(resolve_input("!su", ""), "https://help.sketchup.com/en");
        assert_eq!(
            resolve_input("!revit schedules", ""),
            "https://help.autodesk.com/view/RVT/2024/ENU/?query=schedules"
        );
        assert_eq!(
            resolve_input("!autocad lisp", ""),
            "https://help.autodesk.com/view/ACD/2024/ENU/?query=lisp"
        );
        assert_eq!(
            resolve_input("!acad", ""),
            "https://help.autodesk.com/view/ACD/2024/ENU/"
        );
    }

    #[test]
    fn custom_bangs_resolve_with_query_and_home() {
        let customs = vec![(
            "eigen".to_string(),
            "https://example.com/search?q={q}".to_string(),
            "https://example.com/".to_string(),
        )];
        assert_eq!(
            resolve_input_with_bangs("!eigen mass timber", "", true, &customs),
            "https://example.com/search?q=mass+timber"
        );
        assert_eq!(
            resolve_input_with_bangs("!EIGEN", "", true, &customs),
            "https://example.com/"
        );
        // Built-in bangs still win and unknown bangs fall back to search.
        assert_eq!(
            resolve_input_with_bangs("!g glulam", "", true, &customs),
            "https://www.google.com/search?q=glulam"
        );
        assert!(resolve_input_with_bangs("!unknown x", "", true, &customs)
            .starts_with("https://www.google.com/search?q="));
        // Invalid custom templates are ignored.
        let bad = vec![(
            "bad".to_string(),
            "javascript:alert(1)".to_string(),
            String::new(),
        )];
        assert!(resolve_input_with_bangs("!bad x", "", true, &bad)
            .starts_with("https://www.google.com/search?q="));
    }

    #[test]
    fn clean_toggle_keeps_tracking_params_when_disabled() {
        assert_eq!(
            resolve_input_opts("https://example.com/?utm_source=news&q=rust", "", false),
            "https://example.com/?utm_source=news&q=rust"
        );
        assert_eq!(
            resolve_input_opts("example.com/path?utm_source=x", "", false),
            "https://example.com/path?utm_source=x"
        );
        assert_eq!(
            resolve_input_opts("example.com/path?utm_source=x", "", true),
            "https://example.com/path"
        );
        // Queries still resolve to the selected engine either way.
        assert_eq!(
            resolve_input_opts("carlo scarpa", "brave", false),
            "https://search.brave.com/search?q=carlo+scarpa"
        );
    }

    #[test]
    fn empty_input_returns_empty() {
        assert_eq!(resolve_input("   ", ""), "");
    }

    #[test]
    fn ffi_round_trip() {
        let input = CString::new("example.com/?utm_source=test").unwrap();
        let engine = CString::new("duckduckgo").unwrap();
        let ptr = gloam_resolve_input(input.as_ptr(), engine.as_ptr());
        assert!(!ptr.is_null());
        let out = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_string();
        gloam_free_string(ptr);
        assert_eq!(out, "https://example.com/");

        let url = CString::new("https://example.com/?utm_campaign=x&a=1").unwrap();
        let ptr = gloam_clean_url(url.as_ptr());
        let out = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_string();
        gloam_free_string(ptr);
        assert_eq!(out, "https://example.com/?a=1");

        // Null inputs must be tolerated safely.
        let ptr = gloam_resolve_input(std::ptr::null(), std::ptr::null());
        assert!(!ptr.is_null());
        let out = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_string();
        gloam_free_string(ptr);
        assert_eq!(out, "");
        gloam_free_string(std::ptr::null_mut());
    }
}
