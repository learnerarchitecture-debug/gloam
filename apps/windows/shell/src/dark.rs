//! Full dark mode content script for web pages.
//!
//! When "Full dark mode" is enabled, Gloam sets the WebView2 preferred colour
//! scheme to dark (so sites with native dark support switch by themselves) and
//! injects this script to auto-darken light pages that do not support it.
//!
//! The script only touches the top-level document. It checks whether the page
//! already renders dark (or declares a dark colour scheme) before applying a
//! scoped invert + hue-rotate filter, keeping images and video un-inverted.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

/// Executed on every document created in a tab while full dark mode is on.
pub const DARK_SCRIPT: &str = r#"
(function () {
  if (window.top !== window) return;
  var STYLE_ID = "gloam-force-dark-style";
  var ROOT_CLASS = "gloam-force-dark";
  var CSS =
    "html." + ROOT_CLASS + "{filter:invert(1) hue-rotate(180deg)!important;background:#ffffff!important}" +
    "html." + ROOT_CLASS + " img,html." + ROOT_CLASS + " video,html." + ROOT_CLASS + " picture," +
    "html." + ROOT_CLASS + " canvas,html." + ROOT_CLASS + " iframe,html." + ROOT_CLASS + " svg image," +
    "html." + ROOT_CLASS + " [style*=\"background-image\"]{filter:invert(1) hue-rotate(180deg)!important}";

  function parseColor(value) {
    var m = /rgba?\(([^)]+)\)/.exec(value || "");
    if (!m) return null;
    var parts = m[1].split(",").map(function (x) { return parseFloat(x); });
    if (parts.length < 3) return null;
    return { r: parts[0], g: parts[1], b: parts[2], a: parts.length > 3 ? parts[3] : 1 };
  }

  function luminance(c) {
    return (0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b) / 255;
  }

  function declaresDarkScheme() {
    var html = document.documentElement;
    var meta = document.querySelector('meta[name="color-scheme"]');
    var declared = (meta && meta.content ? meta.content : "").toLowerCase();
    var computed = "";
    try { computed = (getComputedStyle(html).colorScheme || "").toLowerCase(); } catch (_) {}
    var all = declared + " " + computed;
    if (!/dark/.test(all)) return false;
    // "light dark" means the site follows the OS/browser preference, which we
    // already set to dark; respect it. Pure "dark" is honoured too.
    return true;
  }

  function pageIsLight() {
    var html = document.documentElement;
    if (!html) return false;
    var bg = null;
    var body = document.body;
    if (body) {
      var bodyBg = parseColor(getComputedStyle(body).backgroundColor);
      if (bodyBg && bodyBg.a > 0.5) bg = bodyBg;
    }
    if (!bg) {
      var htmlBg = parseColor(getComputedStyle(html).backgroundColor);
      if (htmlBg && htmlBg.a > 0.5) bg = htmlBg;
    }
    if (!bg) return true; // transparent root defaults to white in browsers
    return luminance(bg) > 0.5;
  }

  function apply(on) {
    var html = document.documentElement;
    if (!html) return;
    // Strip our own overrides before measuring: the forced dark background
    // would otherwise make a light page look dark on the next re-check and
    // the script would switch itself back off.
    var existing = document.getElementById(STYLE_ID);
    if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
    if (html.classList.contains(ROOT_CLASS)) html.classList.remove(ROOT_CLASS);
    var should = !!on && pageIsLight() && !declaresDarkScheme();
    if (should) {
      var style = document.createElement("style");
      style.id = STYLE_ID;
      style.textContent = CSS;
      (document.head || html).appendChild(style);
      html.classList.add(ROOT_CLASS);
    }
  }

  window.__gloamForceDark = apply;

  function boot() {
    try { apply(true); } catch (_) {}
  }
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot, { once: true });
  } else {
    boot();
  }
  // Many sites paint their layout after load; re-check once.
  setTimeout(boot, 600);
})();
"#;

/// Runs on already-loaded pages when the setting is switched on.
pub const DARK_ENABLE_JS: &str = "try { window.__gloamForceDark && window.__gloamForceDark(true); } catch (_) {}";

/// Runs on already-loaded pages when the setting is switched off.
pub const DARK_DISABLE_JS: &str = "try { window.__gloamForceDark && window.__gloamForceDark(false); } catch (_) {}";
