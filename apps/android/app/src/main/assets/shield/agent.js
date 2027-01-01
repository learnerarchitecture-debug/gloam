(function () {
  "use strict";
  if (window.__gloamShieldAgent) return;
  window.__gloamShieldAgent = true;
  if (location.protocol !== "http:" && location.protocol !== "https:") return;

  var STYLE_ID = "__gloam_shield_style";
  var applied = false;
  var retries = 0;

  function bridge() {
    return window.__GloamShield || null;
  }

  function bridgeCss() {
    var b = bridge();
    if (!b || typeof b.css !== "function") return null;
    try {
      return b.css(location.href) || "";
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

  // ------------------------------------------------------------ scriptlets
  //
  // A deliberately small, audited interpreter for the scriptlet families used
  // by the bundled filter lists. Filter arguments are treated as data only:
  // nothing here calls eval/new Function on page or filter content.

  function safe(fn) {
    try { fn(); } catch (e) {}
  }

  function toRegex(source, flags) {
    if (source === undefined || source === null || source === "") return null;
    try { return new RegExp(String(source), flags || ""); } catch (e) { return null; }
  }

  function matches(value, pattern) {
    if (!pattern) return true;
    if (pattern.re === undefined) pattern.re = toRegex(pattern.src, pattern.flags);
    if (!pattern.re) return false;
    pattern.re.lastIndex = 0;
    return pattern.re.test(String(value));
  }

  function pat(raw, flags) {
    var s = raw === undefined || raw === null ? "" : String(raw);
    return { src: s, flags: flags || "", re: null };
  }

  function chain(root, raw) {
    var path = String(raw || "").split(".");
    var obj = root;
    for (var i = 0; i < path.length - 1; i++) {
      if (!obj) return null;
      var part = path[i];
      if (!(part in obj)) {
        try { obj[part] = {}; } catch (e) { return null; }
      }
      obj = obj[part];
      if (!obj || (typeof obj !== "object" && typeof obj !== "function")) return null;
    }
    return { owner: obj, key: path[path.length - 1] };
  }

  function defineTrap(raw, getter, setter) {
    var parts = String(raw || "").split("|");
    for (var i = 0; i < parts.length; i++) {
      var target = chain(window, parts[i]);
      if (!target) continue;
      var desc = { configurable: true };
      if (getter) desc.get = getter;
      if (setter) desc.set = setter;
      try {
        if (!getter && !setter) desc.value = undefined;
        Object.defineProperty(target.owner, target.key, desc);
      } catch (e) {}
    }
  }

  function constantValue(raw) {
    var s = String(raw === undefined ? "" : raw);
    if (s === "true") return true;
    if (s === "false") return false;
    if (s === "null") return null;
    if (s === "undefined") return undefined;
    if (s === "noopFunc") return function () {};
    if (s === "emptyStr") return "";
    if (s === "emptyArr") return [];
    if (s === "emptyObj") return {};
    if (s === "noopPromiseResolve") return Promise.resolve();
    if (s === "noopPromiseReject") return Promise.reject();
    if (/^-?\d+(\.\d+)?$/.test(s)) return Number(s);
    if ((s.charAt(0) === "{" && s.charAt(s.length - 1) === "}") ||
        (s.charAt(0) === "[" && s.charAt(s.length - 1) === "]")) {
      try { return JSON.parse(s); } catch (e) {}
    }
    return s;
  }

  function scriptletSet(args) {
    safe(function () {
      var value = constantValue(args[1]);
      var chainRaw = String(args[0] || "").split("|");
      for (var i = 0; i < chainRaw.length; i++) {
        var target = chain(window, chainRaw[i]);
        if (!target) continue;
        try {
          Object.defineProperty(target.owner, target.key, {
            configurable: false,
            get: function () { return value; },
            set: function () {}
          });
        } catch (e) {}
      }
    });
  }

  function scriptletAbortRead(args) {
    safe(function () {
      defineTrap(args[0], function () {
        throw new ReferenceError("Gloam Shield");
      }, undefined);
    });
  }

  function scriptletAbortWrite(args) {
    safe(function () {
      defineTrap(args[0], function () { return undefined; }, function () {
        throw new TypeError("Gloam Shield");
      });
    });
  }

  function scriptletAbortCurrentScript(args) {
    safe(function () {
      var needle = pat(args[1] || "", "i");
      var chainRaw = String(args[0] || "document.currentScript");
      var target = chain(window, chainRaw);
      if (!target) return;
      var current;
      try { current = target.owner[target.key]; } catch (e) {}
      try {
        Object.defineProperty(target.owner, target.key, {
          configurable: true,
          get: function () { return current; },
          set: function (v) {
            var text = "";
            try {
              if (v && (typeof v === "function")) text = Function.prototype.toString.call(v);
              else if (v && v.src) text = String(v.src);
              else text = String(v && v.textContent || v || "");
            } catch (e) {}
            if (!args[1] || matches(text, needle)) {
              current = undefined;
              throw new ReferenceError("Gloam Shield");
            }
            current = v;
          }
        });
      } catch (e) {}
    });
  }

  function scriptletAddEventListener(args) {
    safe(function () {
      var type = pat(args[0] || "", "i");
      var handler = pat(args[1] || "", "i");
      var orig = EventTarget.prototype.addEventListener;
      if (orig.__gloam) return;
      var wrapped = function (t, listener, options) {
        var blocked = !args[0] || matches(t, type);
        if (blocked && args[1] && listener) {
          var src = "";
          try { src = Function.prototype.toString.call(listener); } catch (e) {}
          blocked = matches(src, handler);
        } else if (blocked && args[1]) {
          blocked = false;
        }
        if (blocked) return;
        return orig.call(this, t, listener, options);
      };
      wrapped.__gloam = true;
      EventTarget.prototype.addEventListener = wrapped;
    });
  }

  function scriptletNoTimer(args, name) {
    safe(function () {
      var orig = window[name];
      if (typeof orig !== "function" || orig.__gloam) return;
      var body = pat(args[0] || "", "i");
      var delay = args[1] ? pat(args[1], "") : null;
      var wrapped = function (fn, ms) {
        var text = "";
        try { text = typeof fn === "function" ? Function.prototype.toString.call(fn) : String(fn); } catch (e) {}
        if (matches(text, body) && (!delay || matches(ms, delay))) return 0;
        return orig.apply(window, arguments);
      };
      wrapped.__gloam = true;
      window[name] = wrapped;
    });
  }

  function scriptletPreventWindowOpen(args) {
    safe(function () {
      var pattern = pat(args[0] || "", "i");
      var orig = window.open;
      if (typeof orig !== "function" || orig.__gloam) return;
      var wrapped = function (url) {
        if (!args[0] || matches(url || "", pattern)) {
          return { closed: true, close: function () {}, focus: function () {}, blur: function () {}, postMessage: function () {} };
        }
        return orig.apply(window, arguments);
      };
      wrapped.__gloam = true;
      window.open = wrapped;
    });
  }

  function scriptletNoWebRtc() {
    safe(function () {
      var names = ["RTCPeerConnection", "webkitRTCPeerConnection", "mozRTCPeerConnection", "RTCDataChannel"];
      for (var i = 0; i < names.length; i++) {
        try {
          if (names[i] in window) {
            Object.defineProperty(window, names[i], { configurable: true, value: undefined, writable: false });
          }
        } catch (e) {}
      }
    });
  }

  function scriptletNoFetch(args) {
    safe(function () {
      var orig = window.fetch;
      if (typeof orig !== "function" || orig.__gloam) return;
      var pattern = pat(args[0] || "", "i");
      var wrapped = function (input) {
        var url = "";
        try { url = typeof input === "string" ? input : (input && input.url) || ""; } catch (e) {}
        if (!args[0] || matches(url, pattern)) {
          return Promise.resolve(new Response("", { status: 204, statusText: "Blocked by Gloam Shield" }));
        }
        return orig.apply(window, arguments);
      };
      wrapped.__gloam = true;
      window.fetch = wrapped;
    });
  }

  function scriptletNoXhr(args) {
    safe(function () {
      var orig = XMLHttpRequest.prototype.open;
      if (orig.__gloam) return;
      var pattern = pat(args[0] || "", "i");
      var wrapped = function (method, url) {
        if (!args[0] || matches(url || "", pattern)) {
          try { this.__gloamBlocked = true; } catch (e) {}
          return orig.call(this, method, "about:blank");
        }
        return orig.apply(this, arguments);
      };
      wrapped.__gloam = true;
      XMLHttpRequest.prototype.open = wrapped;
      var send = XMLHttpRequest.prototype.send;
      if (send && !send.__gloam) {
        var wrappedSend = function () {
          if (this.__gloamBlocked) return;
          return send.apply(this, arguments);
        };
        wrappedSend.__gloam = true;
        XMLHttpRequest.prototype.send = wrappedSend;
      }
    });
  }

  function scriptletCookie(args) {
    safe(function () {
      var pattern = pat(args[0] || "", "i");
      var parts = String(document.cookie || "").split(";");
      for (var i = 0; i < parts.length; i++) {
        var name = parts[i].split("=")[0].trim();
        if (!name) continue;
        if (!args[0] || matches(name, pattern)) {
          var paths = ["/", location.pathname];
          for (var j = 0; j < paths.length; j++) {
            document.cookie = name + "=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=" + paths[j];
          }
          var host = location.hostname;
          while (host && host.indexOf(".") >= 0) {
            document.cookie = name + "=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/; domain=" + host;
            host = host.substring(host.indexOf(".") + 1);
          }
        }
      }
    });
  }

  function scriptletStorage(args, storageName) {
    safe(function () {
      var storage = window[storageName];
      if (!storage) return;
      var key = String(args[0] || "");
      if (!key) return;
      var value = args.length > 1 ? String(args[1]) : "";
      if (value === "$remove$") storage.removeItem(key);
      else storage.setItem(key, value);
    });
  }

  function scriptletRemoveClass(args) {
    safe(function () {
      var selector = String(args[0] || "").trim();
      var classRe = toRegex(args[1] || "", "");
      var attr = String(args[2] || "class").trim() || "class";
      var sel = selector || "*";
      function clean(el) {
        if (!el || !el.getAttribute) return;
        var value = el.getAttribute(attr);
        if (!value) return;
        var next = value.split(/\s+/).filter(function (c) {
          return c && !(classRe && classRe.test(c));
        }).join(" ");
        if (next !== value) el.setAttribute(attr, next);
      }
      function scan() {
        try {
          var list = document.querySelectorAll(sel);
          for (var i = 0; i < list.length; i++) clean(list[i]);
        } catch (e) {}
      }
      scan();
      var start = function () {
        scan();
        var mo = new MutationObserver(function (records) {
          for (var i = 0; i < records.length; i++) {
            var r = records[i];
            if (r.type === "attributes") clean(r.target);
            var added = r.addedNodes || [];
            for (var j = 0; j < added.length; j++) {
              var n = added[j];
              if (n.nodeType === 1) {
                clean(n);
                try {
                  var kids = n.querySelectorAll(sel);
                  for (var k = 0; k < kids.length; k++) clean(kids[k]);
                } catch (e) {}
              }
            }
          }
        });
        try { mo.observe(document.documentElement || document, { subtree: true, childList: true, attributes: true, attributeFilter: [attr] }); } catch (e) {}
      };
      if (document.documentElement) start();
      else document.addEventListener("DOMContentLoaded", start, { once: true });
    });
  }

  function scriptletRemoveAttr(args) {
    safe(function () {
      var selector = String(args[0] || "").trim();
      var attrRe = toRegex(args[1] || "", "");
      if (!selector || !attrRe) return;
      function clean(el) {
        try {
          var attrs = Array.prototype.slice.call(el.attributes || []);
          for (var i = 0; i < attrs.length; i++) {
            if (attrRe.test(attrs[i].name)) el.removeAttribute(attrs[i].name);
          }
        } catch (e) {}
      }
      function scan() {
        try {
          var list = document.querySelectorAll(selector);
          for (var i = 0; i < list.length; i++) clean(list[i]);
        } catch (e) {}
      }
      scan();
      var start = function () {
        scan();
        var mo = new MutationObserver(function (records) {
          for (var i = 0; i < records.length; i++) {
            var r = records[i];
            if (r.type === "attributes") clean(r.target);
            var added = r.addedNodes || [];
            for (var j = 0; j < added.length; j++) {
              var n = added[j];
              if (n.nodeType === 1) {
                clean(n);
                try {
                  var kids = n.querySelectorAll(selector);
                  for (var k = 0; k < kids.length; k++) clean(kids[k]);
                } catch (e) {}
              }
            }
          }
        });
        try { mo.observe(document.documentElement || document, { subtree: true, childList: true, attributes: true }); } catch (e) {}
      };
      if (document.documentElement) start();
      else document.addEventListener("DOMContentLoaded", start, { once: true });
    });
  }

  function scriptletRemoveNodeText(args) {
    safe(function () {
      var selector = String(args[0] || "").trim() || "*";
      var pattern = pat(args[1] || "", "i");
      function scan() {
        try {
          var nodes = document.querySelectorAll(selector);
          for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            var text = el.textContent || "";
            if (args[1] && matches(text, pattern)) {
              if (el.parentNode && el.tagName !== "BODY" && el.tagName !== "HTML") el.parentNode.removeChild(el);
            } else {
              for (var c = el.firstChild; c; c = c.nextSibling) {
                if (c.nodeType === 3 && matches(c.nodeValue || "", pattern)) c.nodeValue = "";
              }
            }
          }
        } catch (e) {}
      }
      if (document.documentElement) scan();
      document.addEventListener("DOMContentLoaded", scan, { once: true });
    });
  }

  function scriptletJsonPrune(args) {
    safe(function () {
      var props = String(args[0] || "").split(/\s+/).filter(Boolean);
      if (!props.length) return;
      var orig = JSON.parse;
      if (orig.__gloam) return;
      function prune(value, depth) {
        if (!value || typeof value !== "object" || depth > 7) return value;
        if (Array.isArray(value)) {
          for (var i = 0; i < value.length; i++) prune(value[i], depth + 1);
          return value;
        }
        for (var j = 0; j < props.length; j++) {
          if (props[j] in value) {
            try { delete value[props[j]]; } catch (e) {}
          }
        }
        for (var k in value) {
          try { prune(value[k], depth + 1); } catch (e) {}
        }
        return value;
      }
      var wrapped = function (text, reviver) {
        var out = orig.call(JSON, text, reviver);
        try { return prune(out, 0); } catch (e) { return out; }
      };
      wrapped.__gloam = true;
      JSON.parse = wrapped;
    });
  }

  function scriptletNoEval() {
    safe(function () {
      window.eval = function () { return undefined; };
    });
  }

  var RUNNERS = {
    "set": scriptletSet,
    "set-constant": scriptletSet,
    "aopr": scriptletAbortRead,
    "abort-on-property-read": scriptletAbortRead,
    "aopw": scriptletAbortWrite,
    "abort-on-property-write": scriptletAbortWrite,
    "aost": scriptletAbortWrite,
    "abort-on-stack-trace": scriptletAbortWrite,
    "acs": scriptletAbortCurrentScript,
    "abort-current-script": scriptletAbortCurrentScript,
    "aeld": scriptletAddEventListener,
    "prevent-addEventListener": scriptletAddEventListener,
    "addEventListener-defuser": scriptletAddEventListener,
    "nostif": function (a) { scriptletNoTimer(a, "setTimeout"); },
    "no-setTimeout-if": function (a) { scriptletNoTimer(a, "setTimeout"); },
    "prevent-setTimeout": function (a) { scriptletNoTimer(a, "setTimeout"); },
    "nosiif": function (a) { scriptletNoTimer(a, "setInterval"); },
    "no-setInterval-if": function (a) { scriptletNoTimer(a, "setInterval"); },
    "prevent-setInterval": function (a) { scriptletNoTimer(a, "setInterval"); },
    "nowoif": scriptletPreventWindowOpen,
    "prevent-window-open": scriptletPreventWindowOpen,
    "nowebrtc": scriptletNoWebRtc,
    "no-fetch-if": scriptletNoFetch,
    "prevent-fetch": scriptletNoFetch,
    "no-xhr-if": scriptletNoXhr,
    "prevent-xhr": scriptletNoXhr,
    "remove-cookie": scriptletCookie,
    "cookie-remover": scriptletCookie,
    "set-local-storage-item": function (a) { scriptletStorage(a, "localStorage"); },
    "set-session-storage-item": function (a) { scriptletStorage(a, "sessionStorage"); },
    "rc": scriptletRemoveClass,
    "remove-class": scriptletRemoveClass,
    "ra": scriptletRemoveAttr,
    "remove-attr": scriptletRemoveAttr,
    "rmnt": scriptletRemoveNodeText,
    "remove-node-text": scriptletRemoveNodeText,
    "json-prune": scriptletJsonPrune,
    "noeval": scriptletNoEval,
    "popads-dummy": function () {
      safe(function () {
        window.popads = { popads: {}, popunder: {}, onPopPop: function () {}, onPopUnderPop: function () {} };
      });
    }
  };

  function runScriptlets() {
    var b = bridge();
    if (!b || typeof b.scriptlets !== "function") return;
    var list;
    try { list = JSON.parse(b.scriptlets(location.href) || "[]"); } catch (e) { return; }
    if (!list || !list.length) return;
    for (var i = 0; i < list.length && i < 48; i++) {
      var item = list[i];
      if (!item || !item.n) continue;
      var fn = RUNNERS[String(item.n).toLowerCase()];
      if (typeof fn !== "function") continue;
      var args = item.a || [];
      safe(function () { fn(args); });
    }
  }

  runScriptlets();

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
