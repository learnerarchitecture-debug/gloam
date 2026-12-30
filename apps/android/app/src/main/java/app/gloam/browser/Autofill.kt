package app.gloam.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the small in-page autofill helper injected into normal web pages.
 *
 * The helper runs in an isolated Shadow DOM bar at the bottom of the page and
 * only fills fields after the user taps a suggestion. It never submits forms
 * and is never injected into private tabs/windows (MainActivity checks that
 * before calling). System password managers / Android autofill remain
 * available on WebView fields independently.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object Autofill {

    private const val HOST_ID = "__gloam_autofill_host__"

    fun scriptFor(url: String, logins: List<Vault.Login>, profiles: List<Vault.Profile>): String? {
        if (logins.isEmpty() && profiles.isEmpty()) return null
        val loginArr = JSONArray()
        for (login in logins.take(4)) {
            loginArr.put(
                JSONObject()
                    .put("username", login.username)
                    .put("password", login.password)
                    .put("title", login.title)
                    .put("url", login.url)
            )
        }
        val profileArr = JSONArray()
        for (profile in profiles.take(3)) {
            profileArr.put(
                JSONObject()
                    .put("name", profile.name)
                    .put("email", profile.email)
                    .put("phone", profile.phone)
                    .put("address", profile.address)
                    .put("city", profile.city)
                    .put("state", profile.state)
                    .put("zip", profile.zip)
                    .put("country", profile.country)
                    .put("company", profile.company)
            )
        }
        val payload = JSONObject()
            .put("url", url)
            .put("logins", loginArr)
            .put("profiles", profileArr)
            .toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        return SCRIPT.replace("__PAYLOAD__", payload).replace("__HOST_ID__", HOST_ID)
    }

    private val SCRIPT = """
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
        var value = profileValue(profile, kind);
        if (!value) return;
        matched.push({ el: el, value: value, kind: kind });
        kinds[kind] = true;
      });
      return Object.keys(kinds).length >= 2 ? matched : [];
    }

    var plan = [];
    var pws = inputs().filter(isPassword);
    if (pws.length && data.logins && data.logins.length) {
      data.logins.forEach(function (login) {
        plan.push({
          label: "Fill " + (login.username || "saved login"),
          apply: function () { fillLogin(login); }
        });
      });
    }
    (data.profiles || []).forEach(function (profile) {
      var fields = findProfileFields(profile);
      if (fields.length) {
        plan.push({
          label: "Fill " + (profile.name || profile.email || "contact details"),
          apply: function () { fields.forEach(function (f) { setValue(f.el, f.value); }); }
        });
      }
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
    close.addEventListener("click", function () {
      if (host.parentNode) host.parentNode.removeChild(host);
    });
    head.appendChild(brand);
    head.appendChild(close);
    wrap.appendChild(head);

    var row = document.createElement("div");
    row.className = "row";
    plan.forEach(function (item) {
      var btn = document.createElement("button");
      btn.className = "fill";
      btn.type = "button";
      btn.textContent = item.label;
      btn.addEventListener("click", function () {
        try { item.apply(); } catch (e) {}
        if (host.parentNode) host.parentNode.removeChild(host);
      });
      row.appendChild(btn);
    });
    wrap.appendChild(row);

    var hint = document.createElement("div");
    hint.className = "hint";
    hint.textContent = "Encrypted on this device \u00B7 tap to fill, nothing is submitted automatically";
    wrap.appendChild(hint);

    root.appendChild(wrap);
    (document.body || document.documentElement).appendChild(host);
  } catch (e) {}
})();
"""
}
