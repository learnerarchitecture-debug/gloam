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

    /** Legacy signature: default widgets, built-in bangs, no sun strip. */
    fun html(private: Boolean, engineName: String, shieldsOn: Boolean, version: String): String =
        html(private, engineName, shieldsOn, version, HomeConfig(), Bangs.BUILT_IN, null, "")

    /**
     * Full v1.4 signature: [home] drives widget order/visibility and the quick
     * actions, [bangs] the search chips (built-in + custom), and [sun] the
     * offline sun/blue-hour strip for [sunCity] (null hides it / private mode).
     */
    fun html(
        private: Boolean,
        engineName: String,
        shieldsOn: Boolean,
        version: String,
        home: HomeConfig,
        bangs: List<Bang>,
        sun: SunTimes?,
        sunCity: String
    ): String = if (private) {
        privateHtml(engineName, version, bangs)
    } else {
        normalHtml(engineName, shieldsOn, version, home, bangs, sun, sunCity)
    }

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

    /** Search-bang chips: tapping one prefills the home search with !keyword. */
    private fun bangChips(bangs: List<Bang>): String = buildString {
        for (b in bangs) {
            val kw = esc(b.keyword)
            append("<button class=\"bang\" type=\"button\" data-bangkw=\"$kw\">!$kw ${esc(b.label)}</button>")
        }
    }

    /** Quick-action buttons from the user's home configuration. */
    private fun actionButtons(actions: List<String>): String = buildString {
        for (id in actions) {
            val label = HomeConfig.ACTION_LABELS[id] ?: id
            append("<button class=\"action\" type=\"button\" data-action=\"$id\">${esc(label)}</button>")
        }
    }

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
  function searchInput() { return document.getElementById("search-input"); }
  document.querySelectorAll("[data-bangkw]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      var input = searchInput();
      if (!input) return;
      input.value = "!" + btn.getAttribute("data-bangkw") + " ";
      input.focus();
      try { input.setSelectionRange(input.value.length, input.value.length); } catch (e) {}
    });
  });
  var suggestBox = document.getElementById("search-suggest");
  var suggestTimer = null;
  function hideSuggest() {
    if (suggestBox) { suggestBox.hidden = true; suggestBox.innerHTML = ""; }
  }
  function renderSuggest() {
    var input = searchInput();
    if (!input || !suggestBox) return;
    var raw = (input.value || "").trim();
    if (!raw) { hideSuggest(); return; }
    var items = [];
    try { items = JSON.parse(bridge() && bridge().suggest ? bridge().suggest(raw) : "[]") || []; }
    catch (e) { items = []; }
    if (!items.length) { hideSuggest(); return; }
    suggestBox.innerHTML = "";
    items.forEach(function (item) {
      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "suggest-row" + (item.search ? " suggest-search" : "");
      var main = document.createElement("span");
      main.className = "suggest-label";
      main.textContent = item.label || "";
      var sub = document.createElement("span");
      sub.className = "suggest-detail";
      sub.textContent = item.detail || "";
      btn.appendChild(main);
      btn.appendChild(sub);
      btn.addEventListener("click", function () {
        hideSuggest();
        call("openInput", item.value || raw);
      });
      suggestBox.appendChild(btn);
    });
    suggestBox.hidden = false;
  }
  var suggestInput = searchInput();
  if (suggestInput) {
    suggestInput.addEventListener("input", function () {
      if (suggestTimer) clearTimeout(suggestTimer);
      suggestTimer = setTimeout(renderSuggest, 60);
    });
    suggestInput.addEventListener("blur", function () { setTimeout(hideSuggest, 180); });
  }
  var form = document.getElementById("search-form");
  if (form) form.addEventListener("submit", function (event) {
    event.preventDefault();
    hideSuggest();
    var input = searchInput();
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
  // Notes pinboard widget (normal home only).
  function renderNotes() {
    var list = document.getElementById("notes-list");
    if (!list) return;
    var items = [];
    try { items = JSON.parse(bridge() && bridge().notes ? bridge().notes() : "[]") || []; }
    catch (e) { items = []; }
    list.innerHTML = "";
    if (!items.length) {
      list.innerHTML = '<div class="empty">No notes yet. Jot something down above.</div>';
      return;
    }
    items.slice(0, 6).forEach(function (item) {
      var row = document.createElement("div");
      row.className = "note-row";
      var text = document.createElement("span");
      text.className = "note-text";
      text.textContent = item.text || "";
      var del = document.createElement("button");
      del.className = "note-del";
      del.type = "button";
      del.textContent = "\u2715";
      del.setAttribute("aria-label", "Delete note");
      del.addEventListener("click", function () {
        call("deleteNote", item.id);
        setTimeout(renderNotes, 120);
      });
      row.appendChild(text);
      row.appendChild(del);
      if (item.url) {
        row.addEventListener("click", function () { call("openUrl", item.url); });
      }
      list.appendChild(row);
    });
  }
  window.__gloamRefreshNotes = renderNotes;
  var notesForm = document.getElementById("notes-form");
  if (notesForm) {
    notesForm.addEventListener("submit", function (event) {
      event.preventDefault();
      var input = document.getElementById("notes-input");
      var value = (input && input.value || "").trim();
      if (!value) return;
      call("addNote", value);
      input.value = "";
      setTimeout(renderNotes, 120);
    });
    renderNotes();
  }
  // Reading-list preview widget (normal home only).
  var readingList = document.getElementById("reading-list");
  if (readingList) {
    var saved = [];
    try { saved = JSON.parse(bridge() && bridge().reading ? bridge().reading() : "[]") || []; }
    catch (e) { saved = []; }
    if (!saved.length) {
      readingList.innerHTML = '<div class="empty">Nothing saved for later yet. Use Save for later from the menu on any article.</div>';
    } else {
      saved.forEach(function (item) {
        var btn = document.createElement("button");
        btn.className = "bookmark";
        btn.type = "button";
        var t = document.createElement("span");
        t.className = "title";
        t.textContent = item.title || item.url || "";
        var h = document.createElement("span");
        h.className = "host";
        h.textContent = (item.wordCount || 0) + " words \u00B7 saved offline";
        btn.appendChild(t);
        btn.appendChild(h);
        btn.addEventListener("click", function () { call("openReading", item.id); });
        readingList.appendChild(btn);
      });
    }
  }
})();
</script>
"""

    private const val WIDGET_CSS = """
.tools-head { margin-top: 6px; }
.tools-head .head-stack { display: flex; flex-direction: column; gap: 3px; }
.tools-head h2 { font-family: var(--display); font-size: 18px; font-weight: 700; letter-spacing: -.025em; color: var(--text); text-transform: none; }
.tools { display: grid; gap: 14px; grid-template-columns: 1fr; min-width: 0; }
@media (min-width: 620px) { .tools { grid-template-columns: 1fr 1fr; align-items: start; } }
.widget {
  position: relative; isolation: isolate; overflow: hidden; min-width: 0;
  border: 1px solid var(--line); border-radius: 20px;
  background: linear-gradient(180deg, var(--elevated) 0%, var(--surface) 100%);
  padding: 16px; box-shadow: 0 18px 44px rgba(0,0,0,.38), inset 0 1px 0 rgba(255,255,255,.035);
}
.widget::before {
  content: ""; position: absolute; inset: 0; z-index: -1; pointer-events: none;
  background: radial-gradient(120% 70% at 100% 0%, rgba(91,168,255,.14), transparent 58%),
              radial-gradient(80% 60% at 0% 100%, rgba(124,92,255,.10), transparent 60%);
}
.widget.conv::before {
  background: radial-gradient(120% 70% at 0% 0%, rgba(124,92,255,.16), transparent 58%),
              radial-gradient(80% 60% at 100% 100%, rgba(91,168,255,.08), transparent 60%);
}
.widget-head { display: flex; align-items: center; gap: 11px; margin-bottom: 13px; }
.widget-icon {
  width: 36px; height: 36px; flex: 0 0 36px; display: grid; place-items: center;
  border-radius: 12px; color: var(--accent);
  background: linear-gradient(145deg, rgba(91,168,255,.22), rgba(124,92,255,.14));
  border: 1px solid rgba(91,168,255,.34); box-shadow: inset 0 1px 0 rgba(255,255,255,.08);
}
.widget-icon svg { width: 18px; height: 18px; display: block; }
.conv .widget-icon {
  color: var(--accent2);
  background: linear-gradient(145deg, rgba(124,92,255,.24), rgba(91,168,255,.12));
  border-color: rgba(124,92,255,.38);
}
.widget-titles { display: flex; flex-direction: column; gap: 2px; min-width: 0; flex: 1 1 auto; }
.widget-kicker { font-family: var(--display); font-size: 14.5px; font-weight: 700; letter-spacing: -.01em; color: var(--text); }
.widget-sub { font-size: 10.5px; color: var(--dim); line-height: 1.3; }
.widget-badge {
  flex: 0 0 auto; font-family: var(--mono); font-size: 10px; font-weight: 700; letter-spacing: .1em;
  color: var(--dim); border: 1px solid var(--line); background: rgba(7,10,15,.4);
  border-radius: 999px; padding: 4px 8px;
}
.screen-label { display: block; font-family: var(--mono); font-size: 9px; font-weight: 700; letter-spacing: .14em; text-transform: uppercase; color: var(--dim); }
.calc-screen {
  border: 1px solid var(--line-strong); border-radius: 16px; padding: 11px 13px 13px;
  background: linear-gradient(180deg, var(--elevated-high), var(--elevated));
  box-shadow: inset 0 1px 0 rgba(255,255,255,.045);
}
.calc-display {
  margin-top: 5px; min-height: 36px; text-align: right; color: var(--text);
  font-family: var(--mono); font-size: clamp(24px, 7vw, 30px); font-weight: 600; line-height: 1.2;
  letter-spacing: -.02em; overflow-x: auto; white-space: nowrap; scrollbar-width: none;
}
.calc-display::-webkit-scrollbar { display: none; }
.calc-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-top: 12px; }
.calc-grid button {
  min-height: 48px; padding: 0; border-radius: 14px; border: 1px solid var(--line);
  background: linear-gradient(180deg, var(--elevated-high), var(--elevated));
  color: var(--text); font-family: var(--display); font-size: 17px; font-weight: 600; line-height: 1;
  box-shadow: 0 3px 10px rgba(0,0,0,.22), inset 0 1px 0 rgba(255,255,255,.05);
  transition: transform .08s ease, border-color .15s ease, background .15s ease, color .15s ease;
}
.calc-grid button:active { transform: scale(.955); border-color: var(--accent); }
.calc-grid button.util { color: var(--warning); background: var(--surface); font-size: 15px; }
.calc-grid button.op {
  color: var(--accent); border-color: rgba(91,168,255,.34);
  background: linear-gradient(180deg, rgba(91,168,255,.16), rgba(91,168,255,.06));
}
.calc-grid button.op:active { background: rgba(91,168,255,.24); border-color: var(--accent); }
.calc-grid button.eq {
  color: var(--accent-ink); border-color: transparent;
  background: linear-gradient(135deg, var(--accent), var(--accent2));
  box-shadow: 0 12px 24px rgba(91,168,255,.28);
  font-weight: 800;
}
.calc-grid button.zero { grid-column: span 2; }
.conv-cats {
  display: flex; flex-wrap: nowrap; gap: 7px; overflow-x: auto; padding: 1px 1px 4px;
  margin-bottom: 10px; scrollbar-width: none; -webkit-overflow-scrolling: touch;
}
.conv-cats::-webkit-scrollbar { display: none; }
.cat-pill {
  flex: 0 0 auto; border: 1px solid var(--line); background: rgba(7,10,15,.32); color: var(--muted);
  border-radius: 999px; padding: 7px 12px; min-height: 34px;
  font-family: var(--mono); font-size: 10.5px; font-weight: 700; letter-spacing: .02em; white-space: nowrap;
  transition: background .15s ease, color .15s ease, border-color .15s ease;
}
.cat-pill.active {
  color: var(--accent-ink); border-color: transparent;
  background: linear-gradient(135deg, var(--accent), #8BC0FF);
  box-shadow: 0 8px 18px rgba(91,168,255,.26);
}
.conv-field { display: flex; flex-direction: column; gap: 5px; margin-bottom: 10px; min-width: 0; }
.conv-field label { font-family: var(--mono); font-size: 9px; font-weight: 700; text-transform: uppercase; letter-spacing: .13em; color: var(--dim); }
.conv-field input, .conv-field select {
  width: 100%; min-width: 0; border: 1px solid var(--line-strong); border-radius: 14px;
  background: linear-gradient(180deg, var(--elevated-high), var(--elevated));
  color: var(--text); padding: 11px 12px; font-size: 14px; font-family: var(--body); font-weight: 500;
  box-shadow: inset 0 1px 0 rgba(255,255,255,.04);
}
.conv-value-field input { font-family: var(--mono); font-size: 18px; font-weight: 600; letter-spacing: -.01em; }
.conv-field input:focus, .conv-field select:focus { outline: none; border-color: var(--accent); box-shadow: 0 0 0 3px rgba(91,168,255,.16); }
.select-wrap { position: relative; }
.select-wrap select { appearance: none; -webkit-appearance: none; padding-right: 28px; }
.select-wrap::after {
  content: ""; position: absolute; right: 12px; top: 50%; width: 6px; height: 6px; pointer-events: none;
  border-right: 1.6px solid var(--dim); border-bottom: 1.6px solid var(--dim);
  transform: translateY(-70%) rotate(45deg);
}
.conv-grid { display: grid; grid-template-columns: minmax(0, 1fr) 40px minmax(0, 1fr); align-items: end; gap: 8px; }
.conv-grid .conv-field { margin-bottom: 10px; }
.conv-swap {
  width: 40px; height: 40px; margin-bottom: 10px; padding: 0; display: grid; place-items: center;
  border-radius: 14px; border: 1px solid rgba(124,92,255,.38); color: var(--accent2);
  background: linear-gradient(180deg, rgba(124,92,255,.20), rgba(124,92,255,.08));
  box-shadow: inset 0 1px 0 rgba(255,255,255,.06);
}
.conv-swap svg { width: 17px; height: 17px; display: block; }
.conv-swap:active { transform: scale(.94); border-color: var(--accent2); }
.conv-result-card {
  border: 1px solid rgba(91,168,255,.32); border-radius: 16px; padding: 11px 13px 12px;
  background: linear-gradient(150deg, rgba(91,168,255,.14), rgba(124,92,255,.10) 55%, rgba(15,22,32,.2)), var(--elevated);
  box-shadow: inset 0 1px 0 rgba(255,255,255,.05);
}
.conv-result-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.conv-result-unit {
  font-family: var(--mono); font-size: 10px; font-weight: 700; color: var(--accent);
  border: 1px solid rgba(91,168,255,.34); background: rgba(91,168,255,.12);
  border-radius: 999px; padding: 3px 8px; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.conv-result {
  width: 100%; margin-top: 6px; border: 0; outline: 0; background: transparent; padding: 0;
  color: var(--text); font-family: var(--mono); font-size: clamp(20px, 5.6vw, 24px); font-weight: 700;
  letter-spacing: -.02em; line-height: 1.25;
}
.conv-formula { margin-top: 5px; color: var(--dim); font-family: var(--mono); font-size: 10px; line-height: 1.4; min-height: 14px; }
@media (max-width: 360px) {
  .widget { padding: 13px; border-radius: 18px; }
  .calc-grid { gap: 6px; }
  .calc-grid button { min-height: 44px; font-size: 15.5px; }
  .conv-grid { grid-template-columns: minmax(0, 1fr) 34px minmax(0, 1fr); gap: 6px; }
  .conv-swap { width: 34px; height: 38px; }
}
"""

    /** v1.4 widget styles: notes pinboard, reading preview, sun strip. */
    private const val FEATURE_CSS = """
.notes-form { display: flex; gap: 8px; margin-bottom: 11px; }
.notes-form input {
  flex: 1 1 auto; min-width: 0; border: 1px solid var(--line-strong); border-radius: 13px;
  background: linear-gradient(180deg, var(--elevated-high), var(--elevated));
  color: var(--text); padding: 10px 12px; font-size: 13.5px; font-family: var(--body); font-weight: 500;
}
.notes-form input:focus { outline: none; border-color: var(--accent); box-shadow: 0 0 0 3px rgba(91,168,255,.16); }
.notes-form button {
  flex: 0 0 auto; border: 0; border-radius: 11px; background: var(--accent); color: var(--accent-ink);
  font-weight: 800; font-size: 12px; padding: 10px 13px; min-height: 40px;
}
.note-row {
  display: flex; align-items: center; gap: 9px; border: 1px solid var(--line);
  background: rgba(7,10,15,.3); border-radius: 12px; padding: 9px 11px; margin-bottom: 7px; min-width: 0;
}
.note-row:active { border-color: var(--accent); }
.note-text {
  flex: 1 1 auto; min-width: 0; color: var(--text); font-size: 12.5px; line-height: 1.45;
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden;
  white-space: pre-line; overflow-wrap: anywhere;
}
.note-del {
  flex: 0 0 auto; width: 26px; height: 26px; display: grid; place-items: center;
  border: 1px solid var(--line); border-radius: 999px; background: transparent;
  color: var(--dim); font-size: 11px; line-height: 1; padding: 0;
}
.note-del:active { border-color: #FF5C7A; color: #FF5C7A; }
.sun-strip { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 3px; scrollbar-width: none; }
.sun-strip::-webkit-scrollbar { display: none; }
.sun-cell {
  flex: 1 0 auto; min-width: 86px; text-align: center; border: 1px solid var(--line);
  border-radius: 14px; padding: 11px 9px; background: rgba(7,10,15,.3);
}
.sun-cell .sun-label {
  display: block; font-family: var(--mono); font-size: 9px; font-weight: 700;
  letter-spacing: .13em; text-transform: uppercase; color: var(--dim); margin-bottom: 5px;
}
.sun-cell .sun-time {
  display: block; font-family: var(--mono); font-size: 15px; font-weight: 700;
  color: var(--text); letter-spacing: -.01em;
}
.sun-cell.dawn .sun-time { color: var(--warning); }
.sun-cell.noon .sun-time { color: var(--accent); }
.sun-cell.dusk .sun-time { color: var(--accent2); }
.sun-city { margin-top: 9px; font-size: 10.5px; color: var(--dim); font-family: var(--mono); }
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
      ["C","util","C"],["\u232B","util","back"],["%","op","%"],["\u00F7","op","\u00F7"],
      ["7","","7"],["8","","8"],["9","","9"],["\u00D7","op","\u00D7"],
      ["4","","4"],["5","","5"],["6","","6"],["\u2212","op","-"],
      ["1","","1"],["2","","2"],["3","","3"],["+","op","+"],
      ["0","zero","0"],[".","","."],["=","eq","="]
    ];
    layout.forEach(function (item) {
      var b = document.createElement("button");
      b.type = "button";
      b.textContent = item[0];
      if (item[1]) b.className = item[1];
      b.addEventListener("click", function () { press(item[2]); });
      grid.appendChild(b);
    });
    function press(k) {
      if (k === "C") expr = "";
      else if (k === "back") expr = expr.slice(0, -1);
      else if (k === "=") { var r = evaluate(expr); if (r !== null) expr = fmt(r); }
      else expr += k;
      render();
    }
    function render() {
      display.textContent = expr === "" ? "0" : expr.replace(/-/g, "\u2212");
    }
    function evaluate(e) {
      if (!e) return null;
      var js = e.replace(/\u00D7/g, "*").replace(/\u00F7/g, "/").replace(/\u2212/g, "-");
      if (!/^[0-9+\-*/%.() ]+$/.test(js)) return null;
      try {
        var v = Function("return (" + js + ")")();
        if (typeof v === "number" && isFinite(v)) return v;
      } catch (err) {}
      return null;
    }
    function fmt(n) { return String(Math.round(n * 1e10) / 1e10); }
    render();
    document.addEventListener("keydown", function (ev) {
      var tag = (ev.target && ev.target.tagName || "").toLowerCase();
      if (tag === "input" || tag === "select" || tag === "textarea") return;
      if (ev.ctrlKey || ev.metaKey || ev.altKey) return;
      var k = ev.key;
      var action = null;
      if (/^[0-9]$/.test(k) || k === "." || k === "+" || k === "-" || k === "%" || k === "(" || k === ")") action = k;
      else if (k === "*" || k === "x" || k === "X") action = "\u00D7";
      else if (k === "/") action = "\u00F7";
      else if (k === "Enter" || k === "=") action = "=";
      else if (k === "Backspace") action = "back";
      else if (k === "Escape" || k === "Delete") action = "C";
      if (action !== null) { ev.preventDefault(); press(action); }
    });
  }
})();
(function () {
  "use strict";
  var catEl = document.getElementById("conv-cat");
  var catsEl = document.getElementById("conv-cats");
  var valEl = document.getElementById("conv-value");
  var fromEl = document.getElementById("conv-from");
  var toEl = document.getElementById("conv-to");
  var resEl = document.getElementById("conv-result");
  var unitEl = document.getElementById("conv-result-unit");
  var formulaEl = document.getElementById("conv-formula");
  var swapEl = document.getElementById("conv-swap");
  if (!catEl || !catsEl || !valEl || !fromEl || !toEl || !resEl) return;
  var FACTORS = {
    Length: { m:1, km:1000, cm:0.01, mm:0.001, mi:1609.344, yd:0.9144, ft:0.3048, "in":0.0254, nmi:1852 },
    Area: { "m\u00B2":1, "km\u00B2":1000000, "cm\u00B2":0.0001, "mm\u00B2":0.000001, "mi\u00B2":2589988.110336, "yd\u00B2":0.83612736, "ft\u00B2":0.09290304, "in\u00B2":0.00064516, ha:10000, acre:4046.8564224 },
    Mass: { kg:1, g:0.001, mg:0.000001, t:1000, lb:0.45359237, oz:0.028349523125, st:6.35029318 },
    Volume: { L:1, mL:0.001, "m\u00B3":1000, gal:3.785411784, qt:0.946352946, pt:0.473176473, cup:0.2365882365, "fl oz":0.0295735295625 },
    Speed: { "m/s":1, "km/h":0.2777777777777778, mph:0.44704, kn:0.5144444444444444 },
    Temperature: { "\u00B0C":0, "\u00B0F":0, K:0 }
  };
  var NAMES = {
    m:"Meters", km:"Kilometers", cm:"Centimeters", mm:"Millimeters", mi:"Miles", yd:"Yards", ft:"Feet", "in":"Inches", nmi:"Nautical miles",
    "m\u00B2":"Square meters", "km\u00B2":"Square kilometers", "cm\u00B2":"Square centimeters", "mm\u00B2":"Square millimeters",
    "mi\u00B2":"Square miles", "yd\u00B2":"Square yards", "ft\u00B2":"Square feet", "in\u00B2":"Square inches", ha:"Hectares", acre:"Acres",
    kg:"Kilograms", g:"Grams", mg:"Milligrams", t:"Tonnes (metric)", lb:"Pounds", oz:"Ounces", st:"Stones",
    L:"Liters", mL:"Milliliters", "m\u00B3":"Cubic meters", gal:"Gallons (US)", qt:"Quarts (US)", pt:"Pints (US)", cup:"Cups", "fl oz":"Fluid ounces (US)",
    "m/s":"Meters per second", "km/h":"Kilometers per hour", mph:"Miles per hour", kn:"Knots",
    "\u00B0C":"Celsius", "\u00B0F":"Fahrenheit", K:"Kelvin"
  };
  var DEFAULTS = {
    Length: ["m", "ft"],
    Area: ["m\u00B2", "ft\u00B2"],
    Mass: ["kg", "lb"],
    Volume: ["L", "gal"],
    Speed: ["km/h", "mph"],
    Temperature: ["\u00B0C", "\u00B0F"]
  };
  function tempToBase(v, u) { if (u === "\u00B0C") return v; if (u === "\u00B0F") return (v - 32) * 5 / 9; return v - 273.15; }
  function baseToTemp(c, u) { if (u === "\u00B0C") return c; if (u === "\u00B0F") return c * 9 / 5 + 32; return c + 273.15; }
  function fmt(n) { if (!isFinite(n)) return "-"; return String(Math.round(n * 1e8) / 1e8); }
  var cats = Object.keys(FACTORS);
  cats.forEach(function (c) {
    var b = document.createElement("button");
    b.type = "button";
    b.className = "cat-pill";
    b.textContent = c;
    b.setAttribute("data-cat", c);
    b.setAttribute("role", "tab");
    b.addEventListener("click", function () { selectCategory(c); });
    catsEl.appendChild(b);
  });
  function markActive(cat) {
    var nodes = catsEl.querySelectorAll(".cat-pill");
    for (var i = 0; i < nodes.length; i++) {
      var on = nodes[i].getAttribute("data-cat") === cat;
      nodes[i].className = on ? "cat-pill active" : "cat-pill";
      nodes[i].setAttribute("aria-selected", on ? "true" : "false");
    }
  }
  function fillUnits(sel, cat, wanted) {
    sel.innerHTML = "";
    Object.keys(FACTORS[cat]).forEach(function (u) {
      var o = document.createElement("option");
      o.value = u;
      o.textContent = u + " \u00B7 " + (NAMES[u] || u);
      sel.appendChild(o);
    });
    if (wanted && FACTORS[cat][wanted] !== undefined) sel.value = wanted;
    else if (sel.options.length > 1) sel.selectedIndex = 1;
  }
  function selectCategory(cat) {
    if (!FACTORS[cat]) return;
    catEl.value = cat;
    var defs = DEFAULTS[cat] || [];
    fillUnits(fromEl, cat, defs[0]);
    fillUnits(toEl, cat, defs[1]);
    markActive(cat);
    convert();
  }
  function convert() {
    var cat = catEl.value;
    var v = parseFloat(valEl.value);
    if (isNaN(v)) {
      resEl.value = "\u2014";
      if (unitEl) unitEl.textContent = "";
      if (formulaEl) formulaEl.textContent = "Enter a value to convert.";
      return;
    }
    var from = fromEl.value, to = toEl.value, result;
    if (cat === "Temperature") {
      result = baseToTemp(tempToBase(v, from), to);
    } else {
      var f = FACTORS[cat];
      result = v * f[from] / f[to];
    }
    var text = fmt(result);
    resEl.value = text;
    if (unitEl) unitEl.textContent = to;
    if (formulaEl) formulaEl.textContent = fmt(v) + " " + from + " = " + text + " " + to;
  }
  catEl.addEventListener("change", function () { selectCategory(catEl.value); });
  valEl.addEventListener("input", convert);
  fromEl.addEventListener("change", convert);
  toEl.addEventListener("change", convert);
  if (swapEl) swapEl.addEventListener("click", function () {
    var t = fromEl.value;
    fromEl.value = toEl.value;
    toEl.value = t;
    convert();
  });
  selectCategory(catEl.value || "Length");
})();
</script>
"""

    private const val BASE_CSS = """
@font-face { font-family: "Sora"; src: url("https://gloam.local/fonts/sora.ttf") format("truetype"); font-weight: 100 900; font-style: normal; font-display: swap; }
@font-face { font-family: "Inter"; src: url("https://gloam.local/fonts/inter.ttf") format("truetype"); font-weight: 100 900; font-style: normal; font-display: swap; }
@font-face { font-family: "JetBrains Mono"; src: url("https://gloam.local/fonts/jetbrains_mono.ttf") format("truetype"); font-weight: 100 900; font-style: normal; font-display: swap; }
* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
html, body {
  margin: 0; padding: 0; width: 100%; max-width: 100%; min-height: 100%;
  overflow-x: hidden; -webkit-text-size-adjust: 100%; text-size-adjust: 100%;
}
body {
  font-family: var(--body, "Inter", system-ui, -apple-system, "Segoe UI", Roboto, sans-serif);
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
  font-family: var(--display, "Sora", system-ui, sans-serif);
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
  font-family: var(--mono, ui-monospace, Menlo, Consolas, monospace);
  font-size: 10.5px; font-weight: 700; white-space: nowrap; flex: 0 1 auto;
  overflow: hidden; text-overflow: ellipsis;
}
.pill svg { width: 12px; height: 12px; flex: 0 0 auto; }
.eyebrow {
  color: var(--accent); font-size: 10.5px; font-weight: 800;
  font-family: var(--mono, ui-monospace, Menlo, Consolas, monospace);
  letter-spacing: .12em; text-transform: uppercase; line-height: 1.4;
}
h1 {
  margin: 5px 0 0; font-family: var(--display, "Sora", system-ui, sans-serif);
  font-size: clamp(25px, 8.5vw, 32px); line-height: 1.08;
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
.suggest {
  display: flex; flex-direction: column; gap: 4px; margin-top: -6px; padding: 6px;
  border: 1px solid var(--line); border-radius: 16px; background: var(--surface);
  box-shadow: 0 14px 36px rgba(0, 0, 0, .35); min-width: 0;
}
.suggest[hidden] { display: none; }
.suggest-row {
  display: flex; flex-direction: column; gap: 2px; width: 100%; text-align: left; min-width: 0;
  border: 0; border-radius: 11px; background: transparent; color: var(--text);
  padding: 9px 11px; font-family: inherit;
}
.suggest-row:active { background: var(--panel); }
.suggest-label { font-size: 13.5px; font-weight: 650; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 100%; }
.suggest-detail { font-size: 11px; color: var(--dim); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 100%; }
.suggest-search .suggest-label { color: var(--accent); }
.bangs { display: flex; flex-wrap: wrap; gap: 7px; min-width: 0; }
.bang {
  max-width: 100%; border: 1px solid var(--line); background: transparent; color: var(--muted);
  border-radius: 999px; padding: 8px 11px; font-size: 11.5px; line-height: 1.25;
  font-family: var(--mono, ui-monospace, Menlo, Consolas, monospace);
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
.section-head h2 { margin: 0; font-family: var(--mono, ui-monospace, Menlo, Consolas, monospace); font-size: 11px; letter-spacing: .13em; text-transform: uppercase; color: var(--dim); }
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

    private fun normalHtml(
        engineName: String,
        shieldsOn: Boolean,
        version: String,
        home: HomeConfig,
        bangs: List<Bang>,
        sun: SunTimes?,
        sunCity: String
    ): String {
        val engine = esc(engineName)
        val shieldLabel = if (shieldsOn) "Shields on" else "Shields paused"
        val visibleWidgets = home.widgets.filter { it !in home.hidden }
        return buildString(22_000) {
            append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n")
            append("<meta name=\"color-scheme\" content=\"dark\">\n")
            append("<title>New tab · Gloam</title>\n<style>\n")
            append(":root { color-scheme: dark; --bg:#070A0F; --surface:#0F1620; --panel:#151F2C; --elevated:#151F2C; --elevated-high:#1B2838; --line:#243041; --line-strong:#33465E; --text:#E8EDF3; --muted:#A9B6C5; --dim:#7D8A99; --accent:#5BA8FF; --accent-ink:#06111E; --accent2:#7C5CFF; --private:#9CA3FF; --signal:#3DDC97; --warning:#FFB454; --display:\"Sora\", system-ui, sans-serif; --body:\"Inter\", system-ui, sans-serif; --mono:\"JetBrains Mono\", ui-monospace, Menlo, Consolas, monospace; }\n")
            append(BASE_CSS)
            append("""
body { background: radial-gradient(120% 55% at 12% 0%, rgba(124,92,255,.20), transparent 62%), radial-gradient(100% 50% at 90% 0%, rgba(91,168,255,.15), transparent 62%), var(--bg); color: var(--text); }
.grid { background-image: linear-gradient(rgba(91,168,255,.065) 1px, transparent 1px), linear-gradient(90deg, rgba(91,168,255,.065) 1px, transparent 1px); }
""".trimIndent())
            append(WIDGET_CSS)
            append(FEATURE_CSS)
            append("\n</style>\n</head>\n<body>\n<div class=\"grid\"></div>\n<main>\n")
            append("<section>\n")
            append("  <div class=\"eyebrow\">New tab · $engine</div>\n")
            append("  <h1>Where are we looking today?</h1>\n")
            append("  <p class=\"sub\">Search the web or architecture bangs, or pick up where you left off.</p>\n")
            append("</section>\n")
            append("<form class=\"search\" id=\"search-form\" autocomplete=\"off\">\n")
            append("  <input id=\"search-input\" placeholder=\"Search or enter address\" aria-label=\"Search or enter address\" enterkeyhint=\"go\">\n")
            append("  <button type=\"submit\">Search</button>\n")
            append("</form>\n")
            append("<div class=\"suggest\" id=\"search-suggest\" hidden></div>\n")
            append("<div class=\"bangs\">\n  ${bangChips(bangs)}\n</div>\n")
            append("<div class=\"actions\">\n  ${actionButtons(home.actions)}\n</div>\n")
            for (id in visibleWidgets) {
                when (id) {
                    HomeConfig.W_NOTES -> append(notesSection())
                    HomeConfig.W_TOOLS -> append(toolsSection())
                    HomeConfig.W_READING -> append(readingSection())
                    HomeConfig.W_SUN -> if (sun != null) append(sunSection(sun, sunCity))
                    HomeConfig.W_BOOKMARKS -> append(bookmarksSection(shieldLabel))
                }
            }
            append("<footer>\n")
            append("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n")
            append("  <span>Gloam v${esc(version)} · The quiet browser. Built for architecture.</span>\n")
            append("</footer>\n</main>\n")
            append(SCRIPT)
            append(WIDGET_JS)
            append("</body>\n</html>\n")
        }
    }

    /** Notes pinboard widget (quick notes synced with Windows). */
    private fun notesSection(): String = buildString {
        append("<div class=\"section-head\"><h2>Notes</h2><span class=\"pill\">Pinboard &middot; syncs with Windows</span></div>\n")
        append("<section class=\"widget\" aria-label=\"Notes pinboard\">\n")
        append("  <form class=\"notes-form\" id=\"notes-form\" autocomplete=\"off\">\n")
        append("    <input id=\"notes-input\" placeholder=\"Jot something down…\" aria-label=\"New note\" enterkeyhint=\"done\">\n")
        append("    <button type=\"submit\">Add</button>\n")
        append("  </form>\n")
        append("  <div id=\"notes-list\"></div>\n")
        append("</section>\n")
    }

    /** Calculator + unit converter tools widget (unchanged markup). */
    private fun toolsSection(): String = buildString {
        append("<div class=\"section-head tools-head\"><div class=\"head-stack\"><span class=\"eyebrow\">Tools</span><h2>Quick utility</h2></div><span class=\"pill\">On-device &middot; works offline</span></div>\n")
        append("<div class=\"tools\">\n")
        append("  <section class=\"widget calc\" aria-label=\"Calculator\">\n")
        append("    <header class=\"widget-head\">\n")
        append("      <span class=\"widget-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.9\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect x=\"5\" y=\"2.8\" width=\"14\" height=\"18.4\" rx=\"3\"/><path d=\"M8.5 7h7\"/><path d=\"M8.5 11.5h.01M12 11.5h.01M15.5 11.5h.01M8.5 15h.01M12 15h.01M15.5 15h.01M8.5 18.2h.01M12 18.2h.01M15.5 18.2h.01\"/></svg></span>\n")
        append("      <div class=\"widget-titles\"><span class=\"widget-kicker\">Calculator</span><span class=\"widget-sub\">Instant arithmetic &middot; keyboard ready</span></div>\n")
        append("      <span class=\"widget-badge\">01</span>\n")
        append("    </header>\n")
        append("    <div class=\"calc-screen\"><span class=\"screen-label\">Expression</span><div class=\"calc-display\" id=\"calc-display\">0</div></div>\n")
        append("    <div class=\"calc-grid\" id=\"calc-grid\"></div>\n")
        append("  </section>\n")
        append("  <section class=\"widget conv\" aria-label=\"Unit converter\">\n")
        append("    <header class=\"widget-head\">\n")
        append("      <span class=\"widget-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.9\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 8h14\"/><path d=\"M14.5 4.5 18 8l-3.5 3.5\"/><path d=\"M20 16H6\"/><path d=\"M9.5 12.5 6 16l3.5 3.5\"/></svg></span>\n")
        append("      <div class=\"widget-titles\"><span class=\"widget-kicker\">Unit converter</span><span class=\"widget-sub\">Length, area, mass, volume, speed, temperature</span></div>\n")
        append("      <span class=\"widget-badge\">02</span>\n")
        append("    </header>\n")
        append("    <div class=\"conv-cats\" id=\"conv-cats\" role=\"tablist\" aria-label=\"Conversion category\"></div>\n")
        append("    <input id=\"conv-cat\" type=\"hidden\" value=\"Length\">\n")
        append("    <div class=\"conv-field conv-value-field\"><label for=\"conv-value\">Value</label><input id=\"conv-value\" type=\"number\" inputmode=\"decimal\" step=\"any\" value=\"1\" autocomplete=\"off\"></div>\n")
        append("    <div class=\"conv-grid\">\n")
        append("      <div class=\"conv-field\"><label for=\"conv-from\">From</label><div class=\"select-wrap\"><select id=\"conv-from\"></select></div></div>\n")
        append("      <button class=\"conv-swap\" id=\"conv-swap\" type=\"button\" aria-label=\"Swap units\" title=\"Swap units\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M7 4 3.5 7.5 7 11\"/><path d=\"M3.5 7.5h13\"/><path d=\"M17 13l3.5 3.5L17 20\"/><path d=\"M20.5 16.5h-13\"/></svg></button>\n")
        append("      <div class=\"conv-field\"><label for=\"conv-to\">To</label><div class=\"select-wrap\"><select id=\"conv-to\"></select></div></div>\n")
        append("    </div>\n")
        append("    <div class=\"conv-result-card\"><div class=\"conv-result-top\"><span class=\"screen-label\">Result</span><span class=\"conv-result-unit\" id=\"conv-result-unit\"></span></div><input id=\"conv-result\" class=\"conv-result\" readonly aria-label=\"Converted result\"><div class=\"conv-formula\" id=\"conv-formula\"></div></div>\n")
        append("  </section>\n")
        append("</div>\n")
    }

    /** Reading-list preview widget (saved-for-later articles). */
    private fun readingSection(): String = buildString {
        append("<div class=\"section-head\"><h2>Reading list</h2><span class=\"pill\">Saved offline</span></div>\n")
        append("<div class=\"bookmarks\" id=\"reading-list\"></div>\n")
    }

    /** Offline sun & blue-hour strip computed from latitude/longitude. */
    private fun sunSection(sun: SunTimes, city: String): String = buildString {
        append("<div class=\"section-head\"><h2>Sun &amp; blue hour</h2><span class=\"pill\">Computed offline</span></div>\n")
        append("<section class=\"widget\" aria-label=\"Sun and blue hour\">\n")
        append("  <div class=\"sun-strip\">\n")
        append("    <div class=\"sun-cell dawn\"><span class=\"sun-label\">Blue dawn</span><span class=\"sun-time\">${SunCalc.formatMinutes(sun.civilDawn)}</span></div>\n")
        append("    <div class=\"sun-cell\"><span class=\"sun-label\">Sunrise</span><span class=\"sun-time\">${SunCalc.formatMinutes(sun.sunrise)}</span></div>\n")
        append("    <div class=\"sun-cell noon\"><span class=\"sun-label\">Noon</span><span class=\"sun-time\">${SunCalc.formatMinutes(sun.solarNoon)}</span></div>\n")
        append("    <div class=\"sun-cell\"><span class=\"sun-label\">Sunset</span><span class=\"sun-time\">${SunCalc.formatMinutes(sun.sunset)}</span></div>\n")
        append("    <div class=\"sun-cell dusk\"><span class=\"sun-label\">Blue dusk</span><span class=\"sun-time\">${SunCalc.formatMinutes(sun.civilDusk)}</span></div>\n")
        append("  </div>\n")
        append("  <div class=\"sun-city\">${esc(city)} · no network, no sensors — pure astronomy on this device</div>\n")
        append("</section>\n")
    }

    /** Bookmarks grid with the Shields status pill. */
    private fun bookmarksSection(shieldLabel: String): String = buildString {
        append("<div class=\"section-head\"><h2>Bookmarks</h2><span class=\"pill\">$shieldLabel</span></div>\n")
        append("<div class=\"bookmarks\" id=\"bookmarks\"></div>\n")
    }

    private fun privateHtml(engineName: String, version: String, bangs: List<Bang>): String {
        val engine = esc(engineName)
        return buildString(16_000) {
            append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n")
            append("<meta name=\"color-scheme\" content=\"dark\">\n")
            append("<title>Private window · Gloam</title>\n<style>\n")
            append(":root { color-scheme: dark; --bg:#0A0C1A; --surface:#141830; --panel:#1B2040; --elevated:#1B2040; --elevated-high:#232A52; --line:#333B6B; --line-strong:#46508C; --text:#EEF0FF; --muted:#B4B9E0; --dim:#8E95C4; --accent:#9CA3FF; --accent-ink:#0B1020; --accent2:#5BA8FF; --private:#9CA3FF; --display:\"Sora\", system-ui, sans-serif; --body:\"Inter\", system-ui, sans-serif; --mono:\"JetBrains Mono\", ui-monospace, Menlo, Consolas, monospace; }\n")
            append(BASE_CSS)
            append("""
body { background: radial-gradient(120% 58% at 16% 0%, rgba(156,163,255,.24), transparent 64%), radial-gradient(95% 48% at 88% 0%, rgba(91,168,255,.12), transparent 62%), var(--bg); color: var(--text); }
.grid { background-image: linear-gradient(rgba(156,163,255,.075) 1px, transparent 1px), linear-gradient(90deg, rgba(156,163,255,.075) 1px, transparent 1px); }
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
            append("<div class=\"suggest\" id=\"search-suggest\" hidden></div>\n")
            append("<div class=\"bangs\">\n  ${bangChips(bangs)}\n</div>\n")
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
