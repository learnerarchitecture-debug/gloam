package app.gloam.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the in-page autofill helper injected into normal web pages.
 *
 * Security model (v1.5.0):
 *  - The document only ever receives labels + opaque option ids. Passwords and
 *    saved profile values stay in the native process.
 *  - Tapping a suggestion calls [Bridge.request], which verifies the tab's
 *    current host and asks for Android biometric confirmation. Only after the
 *    biometric succeeds does MainActivity evaluate [fillScript] with the one
 *    selected credential; nothing is ever autofilled silently.
 *  - Private tabs/windows never get the bridge or the helper, forms are never
 *    submitted automatically, and the fill only runs after an explicit tap.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object Autofill {

    private const val HOST_ID = "__gloam_autofill_host__"

    data class Option(val id: String, val kind: String, val index: Int, val label: String)

    /** Builds the option list (labels only — never secrets). */
    fun options(url: String, logins: List<Vault.Login>, profiles: List<Vault.Profile>): JSONArray {
        val arr = JSONArray()
        for ((i, login) in logins.take(4).withIndex()) {
            arr.put(
                JSONObject()
                    .put("id", "login:$i")
                    .put("kind", "login")
                    .put("index", i)
                    .put("label", "Fill " + login.username.ifBlank { "saved login" })
            )
        }
        for ((i, profile) in profiles.take(3).withIndex()) {
            val label = profile.name.ifBlank { profile.email }.ifBlank { "contact details" }
            arr.put(
                JSONObject()
                    .put("id", "profile:$i")
                    .put("kind", "profile")
                    .put("index", i)
                    .put("label", "Fill $label")
            )
        }
        return arr
    }

    /** Resolves an option id against the credentials captured for this page. */
    fun resolve(
        id: String,
        logins: List<Vault.Login>,
        profiles: List<Vault.Profile>
    ): Option? {
        val kind = id.substringBefore(':', "")
        val index = id.substringAfter(':', "").toIntOrNull() ?: return null
        return when (kind) {
            "login" -> {
                val login = logins.take(4).getOrNull(index) ?: return null
                Option(id, kind, index, login.username.ifBlank { "saved login" })
            }
            "profile" -> {
                val profile = profiles.take(3).getOrNull(index) ?: return null
                val label = profile.name.ifBlank { profile.email }.ifBlank { "contact details" }
                Option(id, kind, index, label)
            }
            else -> null
        }
    }

    /**
     * In-page helper with labels/ids only. Registers `__gloamAutofillFill` so
     * the native side can deliver the selected credential after verification.
     */
    fun scriptFor(url: String, logins: List<Vault.Login>, profiles: List<Vault.Profile>): String? {
        if (logins.isEmpty() && profiles.isEmpty()) return null
        val payload = JSONObject()
            .put("url", url)
            .put("options", options(url, logins, profiles))
            .toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        return BAR_SCRIPT.replace("__PAYLOAD__", payload).replace("__HOST_ID__", HOST_ID)
    }

    /**
     * Fill command evaluated only after biometric success. Carries just the
     * single selected login or profile.
     */
    fun fillScript(id: String, logins: List<Vault.Login>, profiles: List<Vault.Profile>): String? {
        val option = resolve(id, logins, profiles) ?: return null
        val payload = JSONObject()
        when (option.kind) {
            "login" -> {
                val login = logins[option.index]
                payload.put(
                    "login",
                    JSONObject()
                        .put("username", login.username)
                        .put("password", login.password)
                )
            }
            "profile" -> {
                val p = profiles[option.index]
                payload.put(
                    "profile",
                    JSONObject()
                        .put("name", p.name)
                        .put("email", p.email)
                        .put("phone", p.phone)
                        .put("address", p.address)
                        .put("city", p.city)
                        .put("state", p.state)
                        .put("zip", p.zip)
                        .put("country", p.country)
                        .put("company", p.company)
                )
            }
            else -> return null
        }
        val encoded = payload.toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        return FILL_SCRIPT.replace("__PAYLOAD__", encoded).replace("__HOST_ID__", HOST_ID)
    }

    /** JavaScript interface exposed to normal tabs as `GloamAutofill`. */
    internal class Bridge(
        private val activity: MainActivity,
        private val tab: MainActivity.Tab,
        private val pageUrl: String,
        private val logins: List<Vault.Login>,
        private val profiles: List<Vault.Profile>
    ) {
        @android.webkit.JavascriptInterface
        fun request(id: String?) {
            val optionId = id?.trim().orEmpty()
            if (optionId.isEmpty()) return
            activity.runOnUiThread {
                activity.handleAutofillRequest(tab, pageUrl, logins, profiles, optionId)
            }
        }
    }

    private val BAR_SCRIPT = """
(function () {
  try {
    var data = __PAYLOAD__;
    var HOST_ID = "__HOST_ID__";
    var old = document.getElementById(HOST_ID);
    if (old && old.parentNode) old.parentNode.removeChild(old);

    function isVisible(el) {
      if (!el || el.disabled || el.readOnly) return false;
      var tag = el.tagName;
      if (tag === "INPUT" && (el.type || "").toLowerCase() === "hidden") return false;
      var rect = el.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return false;
      var style = window.getComputedStyle(el);
      return style.display !== "none" && style.visibility !== "hidden" && style.opacity !== "0";
    }

    function inputs() {
      return Array.prototype.slice.call(document.querySelectorAll("input, textarea")).filter(isVisible);
    }

    function isPassword(el) {
      return el.tagName === "INPUT" && (el.type || "").toLowerCase() === "password";
    }

    function hintOf(el) {
      return [
        el.name || "",
        el.id || "",
        el.getAttribute("autocomplete") || "",
        el.getAttribute("placeholder") || "",
        el.getAttribute("aria-label") || "",
        el.type || "",
        el.className && typeof el.className === "string" ? el.className : ""
      ].join(" ").toLowerCase();
    }

    function fire(el) {
      try { el.dispatchEvent(new Event("input", { bubbles: true })); } catch (e) {}
      try { el.dispatchEvent(new Event("change", { bubbles: true })); } catch (e) {}
      try { el.dispatchEvent(new Event("blur", { bubbles: true })); } catch (e) {}
    }

    function setValue(el, value) {
      try {
        var proto = el.tagName === "TEXTAREA" ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, "value");
        if (desc && desc.set) desc.set.call(el, value); else el.value = value;
      } catch (e) {
        try { el.value = value; } catch (e2) {}
      }
      fire(el);
    }

    function removeHost() {
      var host = document.getElementById(HOST_ID);
      if (host && host.parentNode) host.parentNode.removeChild(host);
    }

    function findUserField(pw) {
      var scope = pw.form || document;
      var list = Array.prototype.slice.call(scope.querySelectorAll("input")).filter(isVisible).filter(function (el) {
        var t = (el.type || "text").toLowerCase();
        return t === "text" || t === "email" || t === "tel" || t === "number" || t === "";
      });
      if (!list.length) return null;
      var userish = list.filter(function (el) {
        return /user|email|e-mail|login|account|phone|mobile|tel/.test(hintOf(el));
      });
      var before = function (arr) {
        return arr.filter(function (el) {
          try { return !!(el.compareDocumentPosition(pw) & Node.DOCUMENT_POSITION_FOLLOWING); }
          catch (e) { return false; }
        });
      };
      var ub = before(userish);
      if (ub.length) return ub[ub.length - 1];
      var ab = before(list);
      if (ab.length) return ab[ab.length - 1];
      return userish[0] || list[0];
    }

    function fillLogin(login) {
      var pws = inputs().filter(isPassword);
      if (!pws.length) return false;
      var pw = pws[0];
      var user = findUserField(pw);
      if (user && login.username) setValue(user, login.username);
      setValue(pw, login.password);
      return true;
    }

    function classifyField(el) {
      var ac = (el.getAttribute("autocomplete") || "").toLowerCase();
      var h = hintOf(el);
      if (/search|query|coupon|promo|newsletter|otp|one.?time|captcha/.test(h)) return "";
      if (ac.indexOf("given-name") >= 0) return "firstName";
      if (ac.indexOf("family-name") >= 0) return "lastName";
      if (ac.indexOf("email") >= 0 || /e-?mail/.test(h)) return "email";
      if (ac.indexOf("tel") >= 0 || /\b(phone|mobile|telephone|tel)\b/.test(h)) return "phone";
      if (ac.indexOf("organization") >= 0 || /company|organi[sz]ation|employer/.test(h)) return "company";
      if (ac.indexOf("street-address") >= 0 || ac.indexOf("address-line1") >= 0 || /\b(address|street|address1)\b/.test(h)) return "address";
      if (ac.indexOf("address-level2") >= 0 || /\b(city|town|locality)\b/.test(h)) return "city";
      if (ac.indexOf("address-level1") >= 0 || /\b(state|province|region)\b/.test(h)) return "state";
      if (ac.indexOf("postal-code") >= 0 || /\b(zip|zipcode|postal|postcode)\b/.test(h)) return "zip";
      if (ac.indexOf("country") >= 0 || /\bcountry\b/.test(h)) return "country";
      if (ac.indexOf("name") >= 0 || /full.?name|your.?name|^name$/.test(h)) return "name";
      if (ac.indexOf("username") >= 0) return "";
      return "";
    }

    function profileValue(profile, kind) {
      var name = (profile.name || "").trim();
      var parts = name.split(/\s+/).filter(Boolean);
      switch (kind) {
        case "firstName": return parts.length ? parts[0] : name;
        case "lastName": return parts.length > 1 ? parts.slice(1).join(" ") : "";
        case "name": return name;
        case "email": return profile.email || "";
        case "phone": return profile.phone || "";
        case "address": return profile.address || "";
        case "city": return profile.city || "";
        case "state": return profile.state || "";
        case "zip": return profile.zip || "";
        case "country": return profile.country || "";
        case "company": return profile.company || "";
        default: return "";
      }
    }

    function findProfileFields(profile) {
      var matched = [];
      var kinds = {};
      var seen = {};
      inputs().forEach(function (el) {
        if (el.tagName !== "INPUT" && el.tagName !== "TEXTAREA") return;
        if (isPassword(el)) return;
        if (el.tagName === "INPUT") {
          var t = (el.type || "text").toLowerCase();
          if (["checkbox", "radio", "submit", "button", "file", "image", "hidden"].indexOf(t) >= 0) return;
          if (t === "search") return;
        }
        var kind = classifyField(el);
        if (!kind) return;
        seen[kind] = true;
        if (!profile) return;
        var value = profileValue(profile, kind);
        if (!value) return;
        matched.push({ el: el, value: value, kind: kind });
      });
      if (!profile) return Object.keys(seen);
      return Object.keys(kinds).length >= 0 ? matched : matched;
    }

    function fillableProfileKinds() {
      var kinds = {};
      inputs().forEach(function (el) {
        if (el.tagName !== "INPUT" && el.tagName !== "TEXTAREA") return;
        if (isPassword(el)) return;
        if (el.tagName === "INPUT") {
          var t = (el.type || "text").toLowerCase();
          if (["checkbox", "radio", "submit", "button", "file", "image", "hidden"].indexOf(t) >= 0) return;
          if (t === "search") return;
        }
        var kind = classifyField(el);
        if (kind) kinds[kind] = true;
      });
      return Object.keys(kinds).length;
    }

    window.__gloamAutofillFill = function (payload) {
      try {
        if (!payload) return;
        if (payload.login) fillLogin(payload.login);
        if (payload.profile) {
          var matched = [];
          var p = payload.profile;
          inputs().forEach(function (el) {
            if (el.tagName !== "INPUT" && el.tagName !== "TEXTAREA") return;
            if (isPassword(el)) return;
            if (el.tagName === "INPUT") {
              var t = (el.type || "text").toLowerCase();
              if (["checkbox", "radio", "submit", "button", "file", "image", "hidden", "search"].indexOf(t) >= 0) return;
            }
            var kind = classifyField(el);
            if (!kind) return;
            var value = profileValue(p, kind);
            if (value) matched.push({ el: el, value: value });
          });
          matched.forEach(function (f) { setValue(f.el, f.value); });
        }
      } catch (e) {}
      removeHost();
    };

    var plan = [];
    var options = data.options || [];
    var hasPasswords = inputs().filter(isPassword).length > 0;
    var profileKinds = fillableProfileKinds();
    options.forEach(function (opt) {
      if (opt.kind === "login" && hasPasswords) plan.push(opt);
      if (opt.kind === "profile" && profileKinds >= 2) plan.push(opt);
    });
    if (!plan.length) return;

    var host = document.createElement("div");
    host.id = HOST_ID;
    host.style.cssText = "all: initial; position: fixed; left: 0; right: 0; bottom: 0; z-index: 2147483647; pointer-events: none;";
    var root = host.attachShadow ? host.attachShadow({ mode: "closed" }) : host;

    var style = document.createElement("style");
    style.textContent = [
      ".wrap { pointer-events: auto; margin: 10px 10px calc(10px + env(safe-area-inset-bottom, 0px));",
      "  background: #0F1620; border: 1px solid #2A3B52; border-radius: 16px; color: #E8EDF3;",
      "  box-shadow: 0 16px 44px rgba(0,0,0,.55); padding: 12px;",
      "  font-family: system-ui, -apple-system, Roboto, sans-serif; font-size: 13px; line-height: 1.4; }",
      ".head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 9px; }",
      ".brand { color: #5BA8FF; font-size: 10px; font-weight: 800; letter-spacing: .14em; text-transform: uppercase; }",
      ".close { all: unset; cursor: pointer; color: #A9B6C5; font-size: 18px; line-height: 1; padding: 2px 6px; border-radius: 8px; }",
      ".close:active { background: #1E2B3C; }",
      ".row { display: flex; flex-wrap: wrap; gap: 8px; }",
      ".fill { all: unset; cursor: pointer; box-sizing: border-box; border: 1px solid #354F6C;",
      "  background: #151F2C; color: #E8EDF3; border-radius: 10px; padding: 9px 12px;",
      "  font-size: 13px; font-weight: 600; max-width: 100%; overflow-wrap: anywhere; }",
      ".fill:active { border-color: #9CA3FF; background: #1D2A3D; }",
      ".hint { color: #7D8A99; font-size: 10.5px; margin-top: 8px; }"
    ].join("");
    root.appendChild(style);

    var wrap = document.createElement("div");
    wrap.className = "wrap";

    var head = document.createElement("div");
    head.className = "head";
    var brand = document.createElement("span");
    brand.className = "brand";
    brand.textContent = "Gloam autofill";
    var close = document.createElement("button");
    close.className = "close";
    close.type = "button";
    close.setAttribute("aria-label", "Dismiss autofill");
    close.textContent = "\u00D7";
    close.addEventListener("click", removeHost);
    head.appendChild(brand);
    head.appendChild(close);
    wrap.appendChild(head);

    var hint = document.createElement("div");
    hint.className = "hint";
    hint.textContent = "Encrypted on this device \u00B7 verify with biometrics to fill";

    var row = document.createElement("div");
    row.className = "row";
    plan.forEach(function (item) {
      var btn = document.createElement("button");
      btn.className = "fill";
      btn.type = "button";
      btn.textContent = item.label;
      btn.addEventListener("click", function () {
        var bridge = window.GloamAutofill;
        if (!bridge || typeof bridge.request !== "function") { removeHost(); return; }
        try {
          Array.prototype.forEach.call(row.querySelectorAll("button"), function (b) { b.disabled = true; b.style.opacity = "0.6"; });
          hint.textContent = "Waiting for biometric verification\u2026";
          bridge.request(item.id);
        } catch (e) { removeHost(); }
      });
      row.appendChild(btn);
    });
    wrap.appendChild(row);
    wrap.appendChild(hint);

    root.appendChild(wrap);
    (document.body || document.documentElement).appendChild(host);
  } catch (e) {}
})();
"""

    private val FILL_SCRIPT = """
(function () {
  try {
    var payload = __PAYLOAD__;
    var HOST_ID = "__HOST_ID__";
    if (typeof window.__gloamAutofillFill === "function") {
      window.__gloamAutofillFill(payload);
    } else {
      var old = document.getElementById(HOST_ID);
      if (old && old.parentNode) old.parentNode.removeChild(old);
    }
  } catch (e) {}
})();
"""
}
