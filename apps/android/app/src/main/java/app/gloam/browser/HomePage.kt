package app.gloam.browser

/**
 * Local Gloam home screens rendered into new tabs via `loadDataWithBaseURL`.
 *
 * Normal tabs get the Blue Hour start page (search, bangs, quick actions and
 * recent bookmarks). Private windows get a visibly different private home screen:
 * violet palette, lock badge, privacy explainer, private search and no
 * bookmarks/history at all. Both render instantly without touching the network.
 *
 * Page actions call the `Gloam` JavaScript bridge registered by MainActivity
 * (see HomeBridge) — and only while the tab is on its home screen.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object HomePage {

    /** Virtual base URL reported by the WebView for local home documents. */
    const val BASE_URL = "https://gloam.local/"

    fun html(private: Boolean, engineName: String, shieldsOn: Boolean, version: String): String =
        if (private) privateHtml(engineName, version) else normalHtml(engineName, shieldsOn, version)

    private fun esc(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private const val LOCK_SVG =
        "<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.9\" " +
            "stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\">" +
            "<rect x=\"4.5\" y=\"10.5\" width=\"15\" height=\"10\" rx=\"2.5\"/>" +
            "<path d=\"M8 10.5V7.6a4 4 0 0 1 8 0v2.9\"/>" +
            "<circle cx=\"12\" cy=\"15.5\" r=\"1.2\" fill=\"currentColor\" stroke=\"none\"/></svg>"

    private const val BANGS =
        "<button class=\"bang\" type=\"button\" data-bang=\"https://www.archdaily.com/\">!archdaily ArchDaily</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://www.dezeen.com/\">!dezeen Dezeen</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://divisare.com/\">!divisare Divisare</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://www.detail.de/en/\">!detail Detail</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://up.codes/\">!codes UpCodes</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://www.bimobject.com/en/\">!bimobject BIMobject</button>" +
            "<button class=\"bang\" type=\"button\" data-bang=\"https://speckle.systems/\">!speckle Speckle</button>"

    private const val SCRIPT = """
<script>
(function () {
  "use strict";
  function bridge() { return window.Gloam || null; }
  function call(name, value) {
    try {
      var b = bridge();
      if (b && typeof b[name] === "function") {
        if (arguments.length > 1) b[name](value); else b[name]();
      }
    } catch (e) {}
  }
  document.querySelectorAll("[data-bang]").forEach(function (btn) {
    btn.addEventListener("click", function () { call("openUrl", btn.getAttribute("data-bang")); });
  });
  var form = document.getElementById("search-form");
  if (form) form.addEventListener("submit", function (event) {
    event.preventDefault();
    var input = document.getElementById("search-input");
    var value = (input && input.value || "").trim();
    if (value) call("openInput", value);
  });
  document.querySelectorAll("[data-action]").forEach(function (btn) {
    btn.addEventListener("click", function () { call("action", btn.getAttribute("data-action")); });
  });
  var grid = document.getElementById("bookmarks");
  if (grid) {
    var items = [];
    try { items = JSON.parse(bridge() && bridge().bookmarks ? bridge().bookmarks() : "[]") || []; }
    catch (e) { items = []; }
    if (!items.length) {
      grid.innerHTML = '<div class="empty">No bookmarks yet. Open the menu and choose \u201CBookmark this page\u201D.</div>';
    } else {
      grid.innerHTML = "";
      items.slice(0, 6).forEach(function (item) {
        var btn = document.createElement("button");
        btn.className = "bookmark";
        btn.type = "button";
        var t = document.createElement("span");
        t.className = "title";
        t.textContent = item.title || item.url || "";
        var h = document.createElement("span");
        h.className = "host";
        h.textContent = item.host || item.url || "";
        btn.appendChild(t);
        btn.appendChild(h);
        btn.addEventListener("click", function () { call("openUrl", item.url); });
        grid.appendChild(btn);
      });
    }
  }
})();
</script>
"""

    private const val WIDGET_CSS = """
.tools { display: grid; gap: 12px; grid-template-columns: 1fr; min-width: 0; }
@media (min-width: 620px) { .tools { grid-template-columns: 1fr 1fr; align-items: start; } }
.widget { border: 1px solid var(--line); background: var(--surface); border-radius: 16px; padding: 14px; min-width: 0; }
.widget-title { margin: 0 0 11px; font-size: 10.5px; letter-spacing: .13em; text-transform: uppercase; color: var(--dim); font-weight: 800; }
.calc-display { background: var(--panel); border: 1px solid var(--line); border-radius: 12px; padding: 12px 13px; text-align: right; font-size: 22px; line-height: 1.2; min-height: 30px; color: var(--text); overflow-x: auto; white-space: nowrap; font-family: ui-monospace, Menlo, Consolas, monospace; }
.calc-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 7px; margin-top: 10px; }
.calc-grid button { border: 1px solid var(--line); background: var(--panel); color: var(--text); border-radius: 11px; min-height: 44px; font-size: 16px; font-weight: 600; padding: 0; }
.calc-grid button:active { border-color: var(--accent); }
.calc-grid button.op { color: var(--accent); }
.calc-grid button.util { color: var(--muted); }
.calc-grid button.eq { background: var(--accent); color: var(--accent-ink); border-color: transparent; font-weight: 800; }
.calc-grid button.zero { grid-column: span 2; }
.conv-field { display: flex; flex-direction: column; gap: 5px; margin-bottom: 9px; min-width: 0; }
.conv-field label { font-size: 9.5px; text-transform: uppercase; letter-spacing: .1em; color: var(--dim); font-weight: 700; }
.conv-field input, .conv-field select { background: var(--panel); border: 1px solid var(--line); color: var(--text); border-radius: 10px; padding: 9px 10px; font-size: 14px; width: 100%; min-width: 0; }
.conv-result { font-family: ui-monospace, Menlo, Consolas, monospace; }
.conv-swap { border: 1px solid var(--line); background: transparent; color: var(--muted); border-radius: 9px; min-height: 34px; font-size: 12px; font-weight: 700; margin-bottom: 9px; width: 100%; }
.conv-swap:active { border-color: var(--accent); color: var(--text); }
"""

    private const val WIDGET_JS = """
<script>
(function () {
  "use strict";
  var display = document.getElementById("calc-display");
  var grid = document.getElementById("calc-grid");
  if (display && grid) {
    var expr = "";
    var layout = [
      ["C","util"],["⌫","util"],["%","op"],["÷","op"],
      ["7",""],["8",""],["9",""],["×","op"],
      ["4",""],["5",""],["6",""],["−","op"],
      ["1",""],["2",""],["3",""],["+","op"],
      ["0","zero"],[".",""],["=","eq"]
    ];
    layout.forEach(function (item) {
      var b = document.createElement("button");
      b.type = "button";
      b.textContent = item[0];
      if (item[1]) b.className = item[1];
      b.addEventListener("click", function () { press(item[0]); });
      grid.appendChild(b);
    });
    function press(k) {
      if (k === "C") expr = "";
      else if (k === "⌫") expr = expr.slice(0, -1);
      else if (k === "=") { var r = evaluate(expr); if (r !== null) expr = fmt(r); }
      else expr += k;
      render();
    }
    function render() { display.textContent = expr === "" ? "0" : expr; }
    function evaluate(e) {
      if (!e) return null;
      var js = e.replace(/×/g, "*").replace(/÷/g, "/").replace(/−/g, "-");
      if (!/^[0-9+\-*/%.() ]+$/.test(js)) return null;
      try {
        var v = Function("return (" + js + ")")();
        if (typeof v === "number" && isFinite(v)) return v;
      } catch (err) {}
      return null;
    }
    function fmt(n) { return String(Math.round(n * 1e10) / 1e10); }
    render();
  }
})();
(function () {
  "use strict";
  var catEl = document.getElementById("conv-cat");
  var valEl = document.getElementById("conv-value");
  var fromEl = document.getElementById("conv-from");
  var toEl = document.getElementById("conv-to");
  var resEl = document.getElementById("conv-result");
  var swapEl = document.getElementById("conv-swap");
  if (!catEl || !valEl || !fromEl || !toEl || !resEl) return;
  var FACTORS = {
    Length: { m:1, km:1000, cm:0.01, mm:0.001, mi:1609.344, yd:0.9144, ft:0.3048, in:0.0254, nmi:1852 },
    Area: { "m²":1, "km²":1000000, "cm²":0.0001, "mm²":0.000001, "mi²":2589988.110336, "yd²":0.83612736, "ft²":0.09290304, "in²":0.00064516, ha:10000, acre:4046.8564224 },
    Mass: { kg:1, g:0.001, mg:0.000001, t:1000, lb:0.45359237, oz:0.028349523125, st:6.35029318 },
    Volume: { L:1, mL:0.001, "m³":1000, gal:3.785411784, qt:0.946352946, pt:0.473176473, cup:0.2365882365, "fl oz":0.0295735295625 },
    Speed: { "m/s":1, "km/h":0.2777777777777778, mph:0.44704, kn:0.5144444444444444 },
    Temperature: { "°C":0, "°F":0, K:0 }
  };
  var NAMES = {
    m:"Meters", km:"Kilometers", cm:"Centimeters", mm:"Millimeters", mi:"Miles", yd:"Yards", ft:"Feet", in:"Inches", nmi:"Nautical miles",
    "m²":"Square meters", "km²":"Square kilometers", "cm²":"Square centimeters", "mm²":"Square millimeters", "mi²":"Square miles", "yd²":"Square yards", "ft²":"Square feet", "in²":"Square inches", ha:"Hectares", acre:"Acres",
    kg:"Kilograms", g:"Grams", mg:"Milligrams", t:"Tonnes (metric)", lb:"Pounds", oz:"Ounces", st:"Stones",
    L:"Liters", mL:"Milliliters", "m³":"Cubic meters", gal:"Gallons (US)", qt:"Quarts (US)", pt:"Pints (US)", cup:"Cups", "fl oz":"Fluid ounces (US)",
    "m/s":"Meters per second", "km/h":"Kilometers per hour", mph:"Miles per hour", kn:"Knots",
    "°C":"Celsius", "°F":"Fahrenheit", K:"Kelvin"
  };
  function tempToBase(v, u) { if (u === "°C") return v; if (u === "°F") return (v - 32) * 5 / 9; return v - 273.15; }
  function baseToTemp(c, u) { if (u === "°C") return c; if (u === "°F") return c * 9 / 5 + 32; return c + 273.15; }
  function fmt(n) { if (!isFinite(n)) return "—"; return String(Math.round(n * 1e8) / 1e8); }
  var cats = Object.keys(FACTORS);
  cats.forEach(function (c) { var o = document.createElement("option"); o.value = c; o.textContent = c; catEl.appendChild(o); });
  function fillUnits(sel, cat) {
    sel.innerHTML = "";
    Object.keys(FACTORS[cat]).forEach(function (u) {
      var o = document.createElement("option");
      o.value = u;
      o.textContent = u + " · " + (NAMES[u] || u);
      sel.appendChild(o);
    });
    if (sel.options.length > 1) sel.selectedIndex = 1;
  }
  function convert() {
    var cat = catEl.value;
    var v = parseFloat(valEl.value);
    if (isNaN(v)) { resEl.value = ""; return; }
    var from = fromEl.value, to = toEl.value, result;
    if (cat === "Temperature") {
      result = baseToTemp(tempToBase(v, from), to);
    } else {
      var f = FACTORS[cat];
      result = v * f[from] / f[to];
    }
    resEl.value = fmt(result) + " " + to;
  }
  catEl.addEventListener("change", function () { fillUnits(fromEl, catEl.value); fillUnits(toEl, catEl.value); convert(); });
  valEl.addEventListener("input", convert);
  fromEl.addEventListener("change", convert);
  toEl.addEventListener("change", convert);
  if (swapEl) swapEl.addEventListener("click", function () { var t = fromEl.value; fromEl.value = toEl.value; toEl.value = t; convert(); });
  fillUnits(fromEl, cats[0]);
  fillUnits(toEl, cats[0]);
  convert();
})();
</script>
"""

    private const val BASE_CSS = """
* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
html, body {
  margin: 0; padding: 0; width: 100%; max-width: 100%; min-height: 100%;
  overflow-x: hidden; -webkit-text-size-adjust: 100%; text-size-adjust: 100%;
}
body {
  font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
  -webkit-font-smoothing: antialiased;
  overflow-wrap: anywhere; word-break: break-word;
}
button, input { font-family: inherit; }
button { cursor: pointer; touch-action: manipulation; }
.grid {
  position: fixed; inset: 0; pointer-events: none;
  background-size: 46px 46px;
  -webkit-mask-image: radial-gradient(120% 80% at 50% 0%, #000 38%, transparent 100%);
  mask-image: radial-gradient(120% 80% at 50% 0%, #000 38%, transparent 100%);
}
main {
  position: relative; width: 100%; max-width: 640px; margin: 0 auto;
  padding: clamp(18px, 5vw, 26px) clamp(14px, 4.5vw, 18px) calc(28px + env(safe-area-inset-bottom, 0px));
  display: flex; flex-direction: column; gap: clamp(13px, 3.8vw, 17px);
  min-width: 0;
}
.topbar {
  display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center;
  gap: 8px 10px; min-width: 0;
}
.brand { display: flex; flex-direction: column; gap: 2px; min-width: 0; flex: 1 1 150px; }
.brand-mark {
  font-size: clamp(26px, 8vw, 30px); line-height: 1; font-weight: 800; letter-spacing: -.05em;
  background: linear-gradient(120deg, var(--accent), var(--accent2));
  -webkit-background-clip: text; background-clip: text; color: transparent;
}
.tagline { color: var(--dim); font-size: 11.5px; line-height: 1.35; }
.pill {
  display: inline-flex; align-items: center; gap: 6px; max-width: 100%; min-width: 0;
  border: 1px solid var(--line); background: var(--surface);
  background: color-mix(in srgb, var(--surface) 82%, transparent);
  color: var(--dim); padding: 6px 11px; border-radius: 999px;
  font-size: 11px; font-weight: 700; white-space: nowrap; flex: 0 1 auto;
  overflow: hidden; text-overflow: ellipsis;
}
.pill svg { width: 12px; height: 12px; flex: 0 0 auto; }
.eyebrow {
  color: var(--accent); font-size: 10.5px; font-weight: 800;
  letter-spacing: .12em; text-transform: uppercase; line-height: 1.4;
}
h1 {
  margin: 5px 0 0; font-size: clamp(25px, 8.5vw, 32px); line-height: 1.08;
  letter-spacing: -.04em; color: var(--text);
}
.sub { margin: 7px 0 0; color: var(--muted); font-size: 13.5px; line-height: 1.55; max-width: 52ch; }
.search {
  display: flex; gap: 8px; align-items: center; width: 100%; min-width: 0;
  border: 1px solid var(--line); background: var(--surface);
  border-radius: 16px; padding: 6px 6px 6px 12px;
  box-shadow: 0 14px 36px rgba(0, 0, 0, .35);
}
.search:focus-within { border-color: var(--accent); }
.search input {
  flex: 1 1 auto; width: 100%; min-width: 0; border: 0; outline: 0; background: transparent;
  color: var(--text); font-size: 16px; padding: 9px 0;
}
.search input::placeholder { color: var(--dim); }
.search button {
  flex: 0 0 auto; border: 0; border-radius: 11px; background: var(--accent); color: var(--accent-ink);
  font-weight: 800; font-size: 12.5px; padding: 11px 13px; min-height: 40px; white-space: nowrap;
}
.bangs { display: flex; flex-wrap: wrap; gap: 7px; min-width: 0; }
.bang {
  max-width: 100%; border: 1px solid var(--line); background: transparent; color: var(--muted);
  border-radius: 999px; padding: 8px 11px; font-size: 11.5px; line-height: 1.25;
  font-family: ui-monospace, Menlo, Consolas, monospace;
}
.bang:active { border-color: var(--accent); color: var(--text); }
.actions { display: flex; flex-wrap: wrap; gap: 8px; min-width: 0; }
.action {
  max-width: 100%; border: 1px solid var(--line); background: var(--surface); color: var(--text);
  border-radius: 12px; padding: 10px 13px; min-height: 40px; font-size: 12.5px; font-weight: 600;
}
.action:active { border-color: var(--accent); }
.section-head {
  display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center;
  gap: 6px 10px; margin-top: 3px;
}
.section-head h2 { margin: 0; font-size: 11px; letter-spacing: .13em; text-transform: uppercase; color: var(--dim); }
.bookmarks { display: grid; grid-template-columns: repeat(auto-fit, minmax(136px, 1fr)); gap: 9px; min-width: 0; }
.bookmark {
  text-align: left; width: 100%; border: 1px solid var(--line); background: var(--surface);
  border-radius: 14px; padding: 11px 12px; color: var(--text);
  display: flex; flex-direction: column; gap: 4px; min-width: 0;
}
.bookmark:active { border-color: var(--accent); }
.bookmark .title { font-size: 13px; font-weight: 700; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bookmark .host { font-size: 10.5px; color: var(--dim); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.empty { border: 1px dashed var(--line); border-radius: 14px; padding: 13px; color: var(--dim); font-size: 12px; line-height: 1.5; }
footer {
  margin-top: 4px; padding-top: 13px; border-top: 1px solid var(--line);
  color: var(--dim); font-size: 11px; line-height: 1.45; display: flex; flex-direction: column; gap: 4px;
}
@media (max-width: 360px) {
  .pill { font-size: 10px; padding: 5px 9px; }
  .search button { padding: 10px 11px; font-size: 12px; }
  .bookmarks { grid-template-columns: 1fr; }
  .action { padding: 9px 11px; font-size: 12px; }
}
@media (max-width: 310px) {
  .search { flex-wrap: wrap; }
  .search button { width: 100%; }
}
"""

    private fun normalHtml(engineName: String, shieldsOn: Boolean, version: String): String {
        val engine = esc(engineName)
        val shieldLabel = if (shieldsOn) "Shields on" else "Shields paused"
        return buildString(18_000) {
            append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n")
            append("<meta name=\"color-scheme\" content=\"dark\">\n")
            append("<title>New tab · Gloam</title>\n<style>\n")
            append(":root { color-scheme: dark; --bg:#070A0F; --surface:#0F1620; --panel:#151F2C; --line:#243041; --text:#E8EDF3; --muted:#A9B6C5; --dim:#7D8A99; --accent:#5BA8FF; --accent-ink:#06111E; --accent2:#7C5CFF; --private:#9CA3FF; }\n")
            append(BASE_CSS)
            append("""
body { background: radial-gradient(120% 55% at 12% 0%, rgba(124,92,255,.20), transparent 62%), radial-gradient(100% 50% at 90% 0%, rgba(91,168,255,.15), transparent 62%), var(--bg); color: var(--text); }
.grid { background-image: linear-gradient(rgba(91,168,255,.065) 1px, transparent 1px), linear-gradient(90deg, rgba(91,168,255,.065) 1px, transparent 1px); }
""".trimIndent())
            append(WIDGET_CSS)
            append("\n</style>\n</head>\n<body>\n<div class=\"grid\"></div>\n<main>\n")
            append("<header class=\"topbar\">\n")
            append("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">The quiet browser. Built for architecture.</span></div>\n")
            append("  <span class=\"pill\">Blue Hour · New tab</span>\n")
            append("</header>\n")
            append("<section>\n")
            append("  <div class=\"eyebrow\">New tab · $engine</div>\n")
            append("  <h1>Where are we looking today?</h1>\n")
            append("  <p class=\"sub\">Search the web or architecture bangs, or pick up where you left off.</p>\n")
            append("</section>\n")
            append("<form class=\"search\" id=\"search-form\" autocomplete=\"off\">\n")
            append("  <input id=\"search-input\" placeholder=\"Search or enter address\" aria-label=\"Search or enter address\" enterkeyhint=\"go\">\n")
            append("  <button type=\"submit\">Search</button>\n")
            append("</form>\n")
            append("<div class=\"bangs\">\n  $BANGS\n</div>\n")
            append("<div class=\"actions\">\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"bookmarks\">Bookmarks</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"history\">History</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"import\">Import data</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"sync\">Sync with Windows</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"settings\">Settings</button>\n")
            append("</div>\n")
            append("<div class=\"tools\">\n")
            append("  <div class=\"widget\">\n")
            append("    <div class=\"widget-title\">Calculator</div>\n")
            append("    <div class=\"calc-display\" id=\"calc-display\">0</div>\n")
            append("    <div class=\"calc-grid\" id=\"calc-grid\"></div>\n")
            append("  </div>\n")
            append("  <div class=\"widget\">\n")
            append("    <div class=\"widget-title\">Unit converter</div>\n")
            append("    <div class=\"conv-field\"><label>Category</label><select id=\"conv-cat\"></select></div>\n")
            append("    <div class=\"conv-field\"><label>Value</label><input id=\"conv-value\" type=\"number\" inputmode=\"decimal\" value=\"1\"></div>\n")
            append("    <div class=\"conv-field\"><label>From</label><select id=\"conv-from\"></select></div>\n")
            append("    <div class=\"conv-field\"><label>To</label><select id=\"conv-to\"></select></div>\n")
            append("    <button class=\"conv-swap\" id=\"conv-swap\" type=\"button\">Swap units</button>\n")
            append("    <div class=\"conv-field\"><label>Result</label><input id=\"conv-result\" class=\"conv-result\" readonly></div>\n")
            append("  </div>\n")
            append("</div>\n")
            append("<div class=\"section-head\"><h2>Bookmarks</h2><span class=\"pill\">$shieldLabel</span></div>\n")
            append("<div class=\"bookmarks\" id=\"bookmarks\"></div>\n")
            append("<footer>\n")
            append("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n")
            append("  <span>Gloam v${esc(version)} · The quiet browser. Built for architecture.</span>\n")
            append("</footer>\n</main>\n")
            append(SCRIPT)
            append(WIDGET_JS)
            append("</body>\n</html>\n")
        }
    }

    private fun privateHtml(engineName: String, version: String): String {
        val engine = esc(engineName)
        return buildString(16_000) {
            append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n")
            append("<meta name=\"color-scheme\" content=\"dark\">\n")
            append("<title>Private window · Gloam</title>\n<style>\n")
            append(":root { color-scheme: dark; --bg:#0A0C1A; --surface:#141830; --panel:#1B2040; --line:#333B6B; --text:#EEF0FF; --muted:#B4B9E0; --dim:#8E95C4; --accent:#9CA3FF; --accent-ink:#0B1020; --accent2:#5BA8FF; --private:#9CA3FF; }\n")
            append(BASE_CSS)
            append("""
body { background: radial-gradient(120% 58% at 16% 0%, rgba(156,163,255,.24), transparent 64%), radial-gradient(95% 48% at 88% 0%, rgba(91,168,255,.12), transparent 62%), var(--bg); color: var(--text); }
.grid { background-image: linear-gradient(rgba(156,163,255,.075) 1px, transparent 1px), linear-gradient(90deg, rgba(156,163,255,.075) 1px, transparent 1px); }
.brand-mark { background: linear-gradient(120deg, var(--private), var(--accent2)); -webkit-background-clip: text; background-clip: text; color: transparent; }
.eyebrow { color: var(--private); }
.pill {
  border-color: var(--private); background: var(--surface);
  border-color: color-mix(in srgb, var(--private) 52%, var(--line));
  background: color-mix(in srgb, var(--private) 13%, var(--surface));
  color: var(--private);
}
.hero { display: flex; flex-direction: column; align-items: flex-start; gap: 13px; padding-top: 2px; min-width: 0; }
.lock {
  width: 56px; height: 56px; border-radius: 18px; display: grid; place-items: center; flex: 0 0 auto;
  background: var(--surface);
  background: color-mix(in srgb, var(--private) 16%, var(--surface));
  border: 1px solid var(--private);
  border-color: color-mix(in srgb, var(--private) 55%, var(--line));
  color: var(--private);
  box-shadow: 0 16px 44px rgba(156, 163, 255, .22);
}
.lock svg { width: 27px; height: 27px; display: block; }
h1 { font-size: clamp(28px, 9vw, 36px); letter-spacing: -.045em; }
.lede { margin: 0; color: var(--muted); font-size: 13.5px; line-height: 1.6; max-width: 560px; }
.search { border-color: color-mix(in srgb, var(--private) 36%, var(--line)); }
.search:focus-within { border-color: var(--private); }
.search button { background: var(--private); color: var(--accent-ink); }
.bang:active { border-color: var(--private); }
.cards { display: grid; gap: 9px; }
.card {
  border: 1px solid var(--private);
  border-color: color-mix(in srgb, var(--private) 28%, var(--line));
  background: var(--surface);
  background: color-mix(in srgb, var(--private) 6%, var(--surface));
  border-radius: 15px; padding: 13px 14px; display: flex; flex-direction: column; gap: 5px;
}
.card h2 { margin: 0; font-size: 10.5px; letter-spacing: .13em; text-transform: uppercase; color: var(--private); font-weight: 800; }
.card p { margin: 0; color: var(--muted); font-size: 12.5px; line-height: 1.55; }
.action {
  border-color: var(--private);
  border-color: color-mix(in srgb, var(--private) 30%, var(--line));
  background: var(--surface);
  background: color-mix(in srgb, var(--private) 7%, var(--surface));
}
.action:active { border-color: var(--private); }
footer { border-top-color: color-mix(in srgb, var(--private) 26%, var(--line)); }
""".trimIndent())
            append("\n</style>\n</head>\n<body>\n<div class=\"grid\"></div>\n<main>\n")
            append("<header class=\"topbar\">\n")
            append("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">The quiet browser. Built for architecture.</span></div>\n")
            append("  <span class=\"pill\">$LOCK_SVG Private window</span>\n")
            append("</header>\n")
            append("<section class=\"hero\">\n")
            append("  <div class=\"lock\">$LOCK_SVG</div>\n")
            append("  <div class=\"eyebrow\">Private window · $engine</div>\n")
            append("  <h1>Off the record.</h1>\n")
            append("  <p class=\"lede\">Pages you open in this window stay out of your history, bookmarks and sync. This home screen is private-only — no bookmarks or recent history are shown here.</p>\n")
            append("</section>\n")
            append("<form class=\"search\" id=\"search-form\" autocomplete=\"off\">\n")
            append("  <input id=\"search-input\" placeholder=\"Search privately or enter address\" aria-label=\"Search privately or enter address\" enterkeyhint=\"go\">\n")
            append("  <button type=\"submit\">Search privately</button>\n")
            append("</form>\n")
            append("<div class=\"bangs\">\n  $BANGS\n</div>\n")
            append("<section class=\"cards\" aria-label=\"Private window details\">\n")
            append("  <article class=\"card\"><h2>Not in history</h2><p>Private window visits are never recorded and never appear in history.</p></article>\n")
            append("  <article class=\"card\"><h2>Never synced</h2><p>Bookmarks and history sync with Windows skips private windows entirely — they are never recorded or synced.</p></article>\n")
            append("  <article class=\"card\"><h2>Kept apart</h2><p>Private windows keep no on-disk cache and no form data, and their chrome is tinted violet so they are easy to tell apart.</p></article>\n")
            append("</section>\n")
            append("<div class=\"actions\">\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"newwindow\">Open a normal window</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"settings\">Privacy &amp; settings</button>\n")
            append("  <button class=\"action\" type=\"button\" data-action=\"about\">About Gloam</button>\n")
            append("</div>\n")
            append("<footer>\n")
            append("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n")
            append("  <span>Gloam v${esc(version)} · Private window · not recorded · never synced</span>\n")
            append("</footer>\n</main>\n")
            append(SCRIPT)
            append("</body>\n</html>\n")
        }
    }
}
