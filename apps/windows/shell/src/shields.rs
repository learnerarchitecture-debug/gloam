//! Document-start content scripts for Gloam Shields.
//!
//! [`COSMETIC_AGENT`] runs at document-start on every http(s) top-level page
//! while Shields are enabled. It bridges element hiding to the native filter
//! engine (`gloam-filter`, backed by `adblock-rust`):
//!
//! - the agent announces itself with `cosmetic-hello`; the host computes the
//!   URL-specific cosmetic plan (hide selectors, `:style()` actions and
//!   scriptlets from EasyList / EasyPrivacy / uBlock Origin / Gloam Base) and
//!   injects the CSS and scriptlet code via `ExecuteScript`;
//! - a `MutationObserver` reports newly seen class names and ids (bounded,
//!   token-checked) as `cosmetic-scan`; the host resolves generic rules with
//!   `FilterEngine::generic_css` and appends the resulting CSS;
//! - the style element is re-asserted once a second in case page scripts
//!   remove it.
//!
//! The YouTube in-player ad blocker ([`crate::youtube::YOUTUBE_SCRIPT`]) is
//! installed as part of the same document-start registration and exits
//! immediately on non-YouTube hosts.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::sync::OnceLock;

/// Generic cosmetic-filtering bridge (top frame, http/https only).
pub const COSMETIC_AGENT: &str = r##"
(function () {
  'use strict';
  try {
    if (window.top !== window) return;
    var proto = location.protocol;
    if (proto !== 'http:' && proto !== 'https:') return;
    var wv = window.chrome && window.chrome.webview;
    if (!wv || typeof wv.postMessage !== 'function') return;
    if (window.__gloamCosmetic) return;

    var STYLE_ID = 'gloam-cosmetic-style';
    var TOKEN_RE = /^[A-Za-z0-9_-]{1,80}$/;
    var baseCss = '';
    var genericCss = '';
    var seenClass = Object.create(null);
    var seenId = Object.create(null);
    var queueClass = [];
    var queueId = [];
    var flushTimer = 0;
    var scanTimer = 0;

    function post(msg) {
      try { wv.postMessage(JSON.stringify(msg)); } catch (e) {}
    }

    function ensureStyle() {
      try {
        var host = document.head || document.documentElement;
        if (!host) return null;
        var el = document.getElementById(STYLE_ID);
        if (!el) {
          el = document.createElement('style');
          el.id = STYLE_ID;
          el.setAttribute('data-gloam', 'cosmetic');
          host.appendChild(el);
        }
        return el;
      } catch (e) { return null; }
    }

    function render() {
      var el = ensureStyle();
      if (!el) return;
      var css = baseCss + (genericCss ? '\n' + genericCss : '');
      if (el.textContent !== css) el.textContent = css;
    }

    window.__gloamCosmetic = {
      setBase: function (css) {
        baseCss = typeof css === 'string' ? css : '';
        render();
      },
      addGeneric: function (css) {
        if (typeof css !== 'string' || !css) return;
        genericCss += (genericCss ? '\n' : '') + css;
        render();
      },
      render: render
    };

    function collect(el) {
      if (!el || el.nodeType !== 1) return;
      var id = el.id;
      if (typeof id === 'string' && id.length && !seenId[id] && TOKEN_RE.test(id)) {
        seenId[id] = true;
        queueId.push(id);
      }
      var cls = el.classList;
      if (cls && cls.length) {
        for (var i = 0; i < cls.length; i++) {
          var c = cls[i];
          if (c && !seenClass[c] && TOKEN_RE.test(c)) {
            seenClass[c] = true;
            queueClass.push(c);
          }
        }
      }
    }

    function collectSubtree(root, cap) {
      if (!root) return;
      var limit = cap || 400;
      if (root.nodeType === 1) collect(root);
      if (!root.querySelectorAll) return;
      var nodes = root.querySelectorAll('[class],[id]');
      var n = Math.min(nodes.length, limit);
      for (var i = 0; i < n; i++) collect(nodes[i]);
    }

    function flush() {
      flushTimer = 0;
      if (!queueClass.length && !queueId.length) return;
      var classes = queueClass.splice(0, 500);
      var ids = queueId.splice(0, 200);
      post({ gloam: 'cosmetic-scan', classes: classes, ids: ids });
      if (queueClass.length || queueId.length) scheduleFlush();
    }

    function scheduleFlush() {
      if (flushTimer) return;
      flushTimer = setTimeout(flush, 100);
    }

    function fullScan() {
      scanTimer = 0;
      try { collectSubtree(document.documentElement, 3000); } catch (e) {}
      scheduleFlush();
    }

    function scheduleScan() {
      if (scanTimer) return;
      scanTimer = setTimeout(fullScan, 150);
    }

    function startObserving() {
      try {
        render();
        collectSubtree(document.documentElement, 3000);
        scheduleFlush();
        if (!document.documentElement) return;
        var obs = new MutationObserver(function (mutations) {
          try {
            for (var i = 0; i < mutations.length; i++) {
              var m = mutations[i];
              if (m.type === 'attributes') {
                collect(m.target);
                continue;
              }
              var added = m.addedNodes;
              for (var j = 0; j < added.length; j++) {
                var n = added[j];
                if (n.nodeType === 1) collectSubtree(n, 120);
              }
            }
          } catch (e) {}
          scheduleFlush();
        });
        obs.observe(document.documentElement, {
          subtree: true,
          childList: true,
          attributes: true,
          attributeFilter: ['class', 'id']
        });
      } catch (e) {}
    }

    if (document.documentElement) {
      startObserving();
    } else {
      document.addEventListener('readystatechange', function onState() {
        if (document.documentElement) {
          document.removeEventListener('readystatechange', onState);
          startObserving();
        }
      });
    }

    post({ gloam: 'cosmetic-hello' });

    function onReady() {
      try {
        render();
        scheduleScan();
      } catch (e) {}
      post({ gloam: 'cosmetic-ready' });
    }
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', onReady, { once: true });
    } else {
      onReady();
    }

    // Keep our stylesheet present even if page scripts rebuild <head>.
    setInterval(function () {
      try {
        if (baseCss || genericCss) render();
      } catch (e) {}
    }, 1000);
  } catch (e) {}
})();
"##;

/// The full Shields document-start script: cosmetic agent + YouTube ad block.
pub fn script() -> &'static str {
    static SCRIPT: OnceLock<String> = OnceLock::new();
    SCRIPT.get_or_init(|| {
        format!(
            "{}\n;\n{}\n",
            COSMETIC_AGENT,
            crate::youtube::YOUTUBE_SCRIPT
        )
    })
    .as_str()
}
