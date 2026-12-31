(function () {
  "use strict";
  if (window.__gloamShieldAgent) return;
  window.__gloamShieldAgent = true;
  if (location.protocol !== "http:" && location.protocol !== "https:") return;

  var STYLE_ID = "__gloam_shield_style";
  var applied = false;
  var retries = 0;

  function bridgeCss() {
    var bridge = window.__GloamShield;
    if (!bridge || typeof bridge.css !== "function") return null;
    try {
      return bridge.css(location.href) || "";
    } catch (e) {
      return null;
    }
  }

  function mount(css) {
    if (!css) return true;
    var root = document.head || document.documentElement;
    if (!root) return false;
    var el = document.getElementById(STYLE_ID);
    if (!el) {
      el = document.createElement("style");
      el.id = STYLE_ID;
      el.textContent = css;
      root.appendChild(el);
    } else if (el.textContent !== css) {
      el.textContent = css;
    }
    applied = true;
    return true;
  }

  function inject() {
    var css = bridgeCss();
    if (css === null) return false;
    if (!css) {
      applied = true;
      return true;
    }
    if (mount(css)) return true;
    var mo = new MutationObserver(function () {
      try {
        if (mount(css)) mo.disconnect();
      } catch (e) {
        mo.disconnect();
      }
    });
    mo.observe(document.documentElement || document, { childList: true, subtree: true });
    return true;
  }

  if (!inject()) {
    var timer = setInterval(function () {
      if (inject() || ++retries > 120) clearInterval(timer);
    }, 25);
    document.addEventListener(
      "DOMContentLoaded",
      function () {
        inject();
      },
      { once: true }
    );
  }

  // Keep the hiding stylesheet in place if a page script removes it.
  setInterval(function () {
    if (!applied) {
      inject();
      return;
    }
    if (document.getElementById(STYLE_ID)) return;
    var css = bridgeCss();
    if (css) mount(css);
  }, 1500);
})();
