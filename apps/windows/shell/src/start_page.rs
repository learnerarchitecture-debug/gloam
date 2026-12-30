//! The `gloam://start` new-tab page: search, widgets and bookmark arrangement.
//!
//! Theme, accent, widget, search-engine, history and privacy controls live in
//! `gloam://settings` (see `settings_page.rs`); the start page links there.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use crate::pages::{base_styles, html_escape, json_for_script, PageConfig};

fn start_styles() -> &'static str {
    r##"
    .private-banner {
      display: flex; align-items: center; gap: 10px; padding: 11px 14px; border-radius: 14px;
      border: 1px solid color-mix(in srgb, var(--private, #9CA3FF) 55%, var(--line, #243041));
      background: color-mix(in srgb, var(--private, #9CA3FF) 12%, var(--surface, #0F1620));
      color: var(--text, #E8EDF3); font-size: 13px;
    }
    .private-banner strong { color: var(--private, #9CA3FF); }
    .settings-banner {
      display: flex; justify-content: space-between; align-items: center; gap: 16px; flex-wrap: wrap;
      border: 1px solid var(--line, #243041); background: color-mix(in srgb, var(--surface, #0F1620) 82%, transparent);
      border-radius: 16px; padding: 14px 16px;
    }
    .settings-banner p { margin: 0; color: var(--muted, #7D8A99); font-size: 12.5px; }
    .settings-banner strong { color: var(--text, #E8EDF3); }
    .banner-actions { display: flex; gap: 8px; flex-wrap: wrap; }
    .update-banner {
      display: grid; gap: 10px; padding: 15px 17px; border-radius: 18px;
      border: 1px solid color-mix(in srgb, var(--accent, #7C5CFF) 62%, var(--line, #243041));
      background: color-mix(in srgb, var(--accent, #7C5CFF) 11%, var(--surface, #0F1620));
    }
    .update-banner[hidden] { display: none !important; }
    .update-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
    .update-head h2 { margin: 0; font-size: 18px; letter-spacing: -.01em; }
    .update-badge {
      font-size: 10.5px; font-weight: 700; letter-spacing: .12em; text-transform: uppercase;
      color: var(--accent-ink, #fff); background: var(--accent, #7C5CFF);
      border-radius: 999px; padding: 4px 9px;
    }
    .update-sub { color: var(--muted, #7D8A99); font-size: 12.5px; }
    .update-notes-label {
      font-size: 10.5px; font-weight: 700; letter-spacing: .1em; text-transform: uppercase;
      color: var(--muted, #7D8A99);
    }
    .update-notes {
      margin: 0; padding: 10px 12px; border-radius: 12px;
      border: 1px solid var(--line, #243041);
      background: color-mix(in srgb, var(--bg, #070A0F) 55%, transparent);
      font-size: 12.5px; line-height: 1.55; color: var(--text, #E8EDF3);
      white-space: pre-wrap; overflow-wrap: anywhere; max-height: 190px; overflow: auto;
    }
    .update-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
    .update-btn {
      border: 1px solid var(--line, #243041); background: transparent; color: var(--text, #E8EDF3);
      font: inherit; font-size: 12.5px; font-weight: 600; padding: 8px 13px;
      border-radius: 10px; cursor: pointer;
    }
    .update-btn:hover { border-color: var(--accent, #7C5CFF); }
    .update-btn.primary { background: var(--accent, #7C5CFF); border-color: var(--accent, #7C5CFF); color: var(--accent-ink, #fff); }
    .update-btn:disabled { opacity: .55; cursor: default; }
    .update-progress {
      flex: 1 1 180px; min-width: 120px; height: 8px; border-radius: 999px; overflow: hidden;
      background: color-mix(in srgb, var(--line, #243041) 70%, transparent);
    }
    .update-progress > span { display: block; height: 100%; width: 0; background: var(--accent, #7C5CFF); transition: width .18s ease; }
    .update-error { color: var(--accent2, #FF5C7A); font-size: 12.5px; }
    .widget[hidden] { display: none !important; }
    "##
}

fn shared_script() -> &'static str {
    r##"
    (function () {
      "use strict";
      const S = window.GLOAM;
      const root = document.documentElement;
      let dragIndex = null;
      let clockTimer = null;

      function post(msg) {
        try {
          if (window.chrome && window.chrome.webview) window.chrome.webview.postMessage(JSON.stringify(msg));
        } catch (_) {}
      }

      function esc(value) {
        return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
          return ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" })[c];
        });
      }

      function hostOf(url) {
        try { return new URL(url).hostname.replace(/^www\./, ""); } catch (_) { return ""; }
      }

      function luminance(hex) {
        const clean = String(hex || "").replace("#", "");
        if (clean.length !== 6) return 0;
        const r = parseInt(clean.slice(0, 2), 16) / 255;
        const g = parseInt(clean.slice(2, 4), 16) / 255;
        const b = parseInt(clean.slice(4, 6), 16) / 255;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
      }

      function themeById(id) {
        return S.themes.find(function (t) { return t.id === id; }) || S.themes[0];
      }

      function applyTheme() {
        const theme = themeById(S.themeId || S.theme.id);
        const c = theme.colors;
        const accent = S.accent || c.accent;
        const ink = luminance(accent) > 0.3 ? "#0B1119" : "#FFFFFF";
        const vars = {
          "--bg": c.bg,
          "--chrome": c.chrome,
          "--toolbar": c.toolbar,
          "--surface": c.surface,
          "--panel": c.panel,
          "--line": c.line,
          "--text": c.text,
          "--muted": c.muted,
          "--accent": accent,
          "--accent-ink": ink,
          "--accent2": c.accent2,
          "--signal": c.signal,
          "--blueprint": c.blueprint,
          "--private": c.private,
          "--grid": theme.isDark ? "rgba(91,168,255,.07)" : "rgba(44,91,138,.09)"
        };
        Object.keys(vars).forEach(function (key) { root.style.setProperty(key, vars[key]); });
        root.style.colorScheme = theme.isDark ? "dark" : "light";
        document.body.classList.toggle("light", !theme.isDark);
        document.body.classList.toggle("no-grid", !S.widgets.grid);
      }

      function toast(message) {
        const el = document.getElementById("toast");
        if (!el) return;
        el.textContent = message;
        el.classList.add("show");
        clearTimeout(window.__gloamToast);
        window.__gloamToast = setTimeout(function () { el.classList.remove("show"); }, 1800);
      }

      function renderBangs() {
        const el = document.getElementById("bangs");
        if (!el) return;
        const chips = [
          ["!archdaily", "ArchDaily", "https://www.archdaily.com/"],
          ["!dezeen", "Dezeen", "https://www.dezeen.com/"],
          ["!divisare", "Divisare", "https://divisare.com/"],
          ["!detail", "Detail", "https://www.detail.de/en/"],
          ["!codes", "UpCodes", "https://up.codes/"],
          ["!bimobject", "BIMobject", "https://www.bimobject.com/en/"],
          ["!speckle", "Speckle", "https://speckle.systems/"]
        ];
        el.innerHTML = chips.map(function (chip) {
          return '<button class="bang" type="button" data-url="' + esc(chip[2]) + '" title="Open ' + esc(chip[1]) + ' — type a query in the bar for ' + esc(chip[0]) + '">' + esc(chip[0]) + " " + esc(chip[1]) + "</button>";
        }).join("");
        el.querySelectorAll(".bang").forEach(function (btn) {
          btn.addEventListener("click", function () { post({ action: "open", value: btn.dataset.url }); });
        });
      }

      function clockText(now) {
        const h = now.getHours();
        const m = String(now.getMinutes()).padStart(2, "0");
        if (S.clock24h) return String(h).padStart(2, "0") + ":" + m;
        const h12 = h % 12 === 0 ? 12 : h % 12;
        return String(h12).padStart(2, "0") + ":" + m + " " + (h >= 12 ? "PM" : "AM");
      }

      function paintClock() {
        const el = document.getElementById("clock-widget");
        if (!el || el.hidden) return;
        const now = new Date();
        const h = now.getHours();
        const phase = h < 5 ? "After Hours" : h < 8 ? "Blue Hour" : h < 17 ? "Daylight" : h < 20 ? "Blue Hour" : "After Hours";
        const date = now.toLocaleDateString(undefined, { weekday: "long", month: "short", day: "numeric" });
        if (!document.getElementById("clock-time")) {
          el.innerHTML =
            '<div class="card-row"><h2>Local time</h2><span class="small" id="clock-phase"></span></div>' +
            '<div class="big time" id="clock-time"></div>' +
            '<div class="small" id="clock-date"></div>';
        }
        document.getElementById("clock-phase").textContent = phase;
        document.getElementById("clock-time").textContent = clockText(now);
        document.getElementById("clock-date").textContent = date + " · stays on this device";
        if (!clockTimer) clockTimer = setInterval(paintClock, 15000);
      }

      function renderClock() {
        const el = document.getElementById("clock-widget");
        if (!el) return;
        el.hidden = !S.widgets.clock;
        if (S.widgets.clock) paintClock();
      }

      function renderShields() {
        const el = document.getElementById("shields-widget");
        if (!el) return;
        el.hidden = !S.widgets.shields;
        if (!S.widgets.shields) return;
        el.innerHTML =
          '<div class="card-row"><h2>Shields</h2><span class="small ' + (S.shields ? "status-on" : "status-off") + '">' + (S.shields ? "on" : "paused") + "</span></div>" +
          '<div class="big">' + esc(S.blockedTotal.toLocaleString()) + "</div>" +
          '<div class="small">blocked in total · ' + esc(S.blockedSession.toLocaleString()) + " this session · " + esc(S.filterRules.toLocaleString()) + " Gloam Shield rules</div>" +
          '<button class="mini-btn" id="toggle-shields" type="button">' + (S.shields ? "Pause shields" : "Enable shields") + "</button>";
        document.getElementById("toggle-shields").addEventListener("click", function () {
          S.shields = !S.shields;
          renderShields();
          post({ action: "toggle-shields" });
        });
      }

      function renderNote() {
        const el = document.getElementById("note-widget");
        if (!el) return;
        el.hidden = !S.widgets.note;
        if (!S.widgets.note) return;
        let input = document.getElementById("note-input");
        if (!input) {
          el.innerHTML =
            '<h2>Project note</h2>' +
            '<textarea class="note-input" id="note-input" maxlength="600" placeholder="Pin a project thought, client note, or reference..."></textarea>' +
            '<div class="small">Saved locally on this device.</div>';
          input = document.getElementById("note-input");
          input.addEventListener("change", function () {
            S.note = input.value;
            post({ action: "set-note", value: input.value });
            toast("Note saved locally");
          });
        }
        if (document.activeElement !== input && input.value !== (S.note || "")) input.value = S.note || "";
      }

      function renderEngine() {
        const el = document.getElementById("engine-widget");
        if (!el) return;
        el.hidden = !S.widgets.engine;
        if (!S.widgets.engine) return;
        const options = S.engines.map(function (engine) {
          return '<option value="' + esc(engine.id) + '"' + (engine.id === S.engine ? " selected" : "") + ">" + esc(engine.name) + "</option>";
        }).join("");
        el.innerHTML = '<h2>Search engine</h2><select class="engine-select" id="engine-select">' + options + '</select><div class="small">Used by the omnibox and the search bar. More options in Settings.</div>';
        document.getElementById("engine-select").addEventListener("change", function (event) {
          S.engine = event.target.value;
          post({ action: "set-engine", value: S.engine });
        });
      }

      function renderWidgets() {
        renderClock();
        renderShields();
        renderNote();
        renderEngine();
      }

      function persistBookmarks() {
        post({ action: "set-bookmarks", bookmarks: S.bookmarks });
      }

      function moveBookmark(index, delta) {
        const next = index + delta;
        if (next < 0 || next >= S.bookmarks.length) return;
        const item = S.bookmarks.splice(index, 1)[0];
        S.bookmarks.splice(next, 0, item);
        persistBookmarks();
        renderBookmarks();
        toast("Bookmarks arranged");
      }

      function renderBookmarks() {
        const grid = document.getElementById("bookmarks-grid");
        if (!grid) return;
        if (!S.bookmarks.length) {
          grid.innerHTML = '<div class="empty-state">No bookmarks yet. Add a reference below, or use the star in the toolbar while browsing.</div>';
        } else {
          grid.innerHTML = S.bookmarks.map(function (bookmark, index) {
            const host = hostOf(bookmark.url);
            const number = String(index + 1).padStart(2, "0");
            return '<article class="bookmark-card" draggable="true" data-index="' + index + '" tabindex="0" role="link" aria-label="Open ' + esc(bookmark.title) + '">' +
              '<div class="bookmark-index">' + esc(number) + "</div>" +
              '<div class="bookmark-title">' + esc(bookmark.title) + "</div>" +
              '<div class="bookmark-host">' + esc(host || bookmark.url) + "</div>" +
              '<div class="bookmark-actions">' +
              '<button class="icon-btn" type="button" data-move="-1" title="Move earlier" aria-label="Move earlier">‹</button>' +
              '<button class="icon-btn" type="button" data-move="1" title="Move later" aria-label="Move later">›</button>' +
              '<button class="icon-btn remove" type="button" data-remove="1" title="Remove bookmark" aria-label="Remove bookmark">×</button>' +
              "</div></article>";
          }).join("");
        }

        grid.querySelectorAll(".bookmark-card").forEach(function (card) {
          const index = Number(card.dataset.index);
          card.addEventListener("click", function (event) {
            if (event.target.closest("button")) return;
            post({ action: "open", value: S.bookmarks[index].url });
          });
          card.addEventListener("keydown", function (event) {
            if (event.key === "Enter" || event.key === " ") {
              event.preventDefault();
              post({ action: "open", value: S.bookmarks[index].url });
            }
          });
          card.addEventListener("dragstart", function () {
            dragIndex = index;
            card.classList.add("dragging");
          });
          card.addEventListener("dragend", function () {
            dragIndex = null;
            card.classList.remove("dragging");
            grid.querySelectorAll(".drag-over").forEach(function (el) { el.classList.remove("drag-over"); });
          });
          card.addEventListener("dragover", function (event) {
            event.preventDefault();
            card.classList.add("drag-over");
          });
          card.addEventListener("dragleave", function () { card.classList.remove("drag-over"); });
          card.addEventListener("drop", function (event) {
            event.preventDefault();
            card.classList.remove("drag-over");
            if (dragIndex == null || dragIndex === index) return;
            const item = S.bookmarks.splice(dragIndex, 1)[0];
            S.bookmarks.splice(index, 0, item);
            dragIndex = null;
            persistBookmarks();
            renderBookmarks();
            toast("Bookmarks arranged");
          });
          card.querySelectorAll("[data-move]").forEach(function (btn) {
            btn.addEventListener("click", function (event) {
              event.stopPropagation();
              moveBookmark(index, Number(btn.dataset.move));
            });
          });
          card.querySelectorAll("[data-remove]").forEach(function (btn) {
            btn.addEventListener("click", function (event) {
              event.stopPropagation();
              S.bookmarks.splice(index, 1);
              persistBookmarks();
              renderBookmarks();
              toast("Bookmark removed");
            });
          });
        });

        const form = document.getElementById("add-bookmark");
        if (form) {
          form.onsubmit = function (event) {
            event.preventDefault();
            const title = document.getElementById("bookmark-title").value.trim();
            const url = document.getElementById("bookmark-url").value.trim();
            if (!url) { toast("Add a URL first"); return; }
            post({ action: "add-bookmark", title: title, url: url });
            document.getElementById("bookmark-url").value = "";
            toast("Bookmark saved locally");
          };
        }
      }

      let updateBannerSig = "";

      function fmtReleaseDate(value) {
        if (!value) return "";
        const d = new Date(value);
        if (isNaN(d.getTime())) return "";
        return d.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" });
      }

      function renderUpdate() {
        const el = document.getElementById("update-banner");
        if (!el) return;
        const u = S.update || {};
        const latest = u.latest;
        if (!latest || !u.available || u.dismissed) {
          el.hidden = true;
          el.innerHTML = "";
          updateBannerSig = "";
          return;
        }
        const dl = u.download || {};
        const state = dl.state || "idle";
        const tag = latest.tag || ("v" + latest.version);
        const version = latest.version || tag;
        const notes = String(latest.notes || "").trim();
        const sig = [tag, version, latest.name || "", latest.publishedAt || "",
          latest.hasInstaller ? 1 : 0, state, dl.error || "", dl.fileName || "", notes].join("\u0001");
        if (sig !== updateBannerSig) {
          updateBannerSig = sig;
          const meta = [];
          const released = fmtReleaseDate(latest.publishedAt);
          if (released) meta.push("Released " + released);
          if (u.current) meta.push("You have v" + u.current);
          let html = '<div class="update-head"><span class="update-badge">Update available</span>' +
            "<h2>Gloam " + esc(version) + "</h2>" +
            (meta.length ? '<span class="update-sub">' + esc(meta.join(" · ")) + "</span>" : "") + "</div>";
          if (notes) {
            html += '<div class="update-notes-label">What’s new</div><pre class="update-notes">' + esc(notes) + "</pre>";
          }
          html += '<div class="update-actions">';
          if (state === "downloading") {
            const pct = Math.max(0, Math.min(100, Number(dl.percent) || 0));
            html += '<div class="update-progress" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="' + pct + '"><span style="width:' + pct + '%"></span></div>' +
              '<span class="update-sub" id="update-progress-text">Downloading ' + esc(dl.fileName || latest.assetName || "installer") + " · " + pct + "%</span>" +
              '<button class="update-btn" type="button" data-update-action="cancel">Cancel</button>';
          } else if (state === "installing") {
            html += '<span class="update-sub">Installing Gloam ' + esc(version) + " — Gloam will restart automatically…</span>";
          } else if (state === "downloaded") {
            html += '<button class="update-btn primary" type="button" data-update-action="install">Install update</button>' +
              '<span class="update-sub">Downloaded and verified. Gloam restarts when installed.</span>';
          } else {
            if (latest.hasInstaller) {
              html += '<button class="update-btn primary" type="button" data-update-action="download-install">Download &amp; install</button>';
            } else {
              html += '<span class="update-sub">This release has no Windows installer attached.</span>';
            }
            if (state === "error" && dl.error) {
              html += '<span class="update-error">' + esc(dl.error) + "</span>";
            }
          }
          html += '<button class="update-btn" type="button" data-update-action="later">Later</button></div>';
          el.innerHTML = html;
          el.hidden = false;
        } else if (state === "downloading") {
          const pct = Math.max(0, Math.min(100, Number(dl.percent) || 0));
          const bar = el.querySelector(".update-progress > span");
          if (bar) bar.style.width = pct + "%";
          const progress = el.querySelector(".update-progress");
          if (progress) progress.setAttribute("aria-valuenow", String(pct));
          const text = document.getElementById("update-progress-text");
          if (text) {
            let label = "Downloading " + (dl.fileName || latest.assetName || "installer") + " · " + pct + "%";
            if (dl.total) {
              const mb = function (n) { return (Number(n) / 1048576).toFixed(1) + " MB"; };
              label += " (" + mb(dl.received) + " of " + mb(dl.total) + ")";
            }
            text.textContent = label;
          }
        }
      }

      const updateBanner = document.getElementById("update-banner");
      if (updateBanner) updateBanner.addEventListener("click", function (event) {
        const btn = event.target.closest("[data-update-action]");
        if (!btn) return;
        const u = S.update || {};
        const latest = u.latest || {};
        const action = btn.dataset.updateAction;
        if (action === "download-install") post({ action: "update-download", install: true });
        else if (action === "install") post({ action: "update-install" });
        else if (action === "cancel") post({ action: "update-cancel-download" });
        else if (action === "later") post({ action: "update-dismiss", tag: latest.tag || "" });
      });

      function renderAll() {
        applyTheme();
        renderBangs();
        renderWidgets();
        renderBookmarks();
        renderUpdate();
      }

      window.gloamSetConfig = function (next) {
        Object.assign(S, next || {});
        renderAll();
      };

      if (window.chrome && window.chrome.webview) {
        window.chrome.webview.addEventListener("message", function (event) {
          const data = event.data;
          if (data && data.type === "gloam-config") window.gloamSetConfig(data.config || {});
        });
      }

      const form = document.getElementById("search-form");
      if (form) {
        form.addEventListener("submit", function (event) {
          event.preventDefault();
          const input = document.getElementById("search-input");
          const value = input.value.trim();
          if (value) post({ action: "navigate", value: value });
        });
      }
      document.querySelectorAll("[data-open-page]").forEach(function (btn) {
        btn.addEventListener("click", function () { post({ action: "open-page", value: btn.dataset.openPage }); });
      });

      renderAll();
    })();
    "##
}

pub fn start_page(config: &PageConfig) -> String {
    let cfg = json_for_script(config);
    let c = &config.theme.colors;
    let mut out = String::with_capacity(30_000);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>New tab · Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(start_styles());
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!(
        "<body style=\"background:{};color:{}\">\n",
        html_escape(&c.bg),
        html_escape(&c.text)
    ));
    out.push_str("<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main>\n");
    out.push_str("<header class=\"topbar\">\n");
    out.push_str("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">The quiet browser. Built for architecture.</span></div>\n");
    out.push_str("  <div class=\"top-actions\">");
    if config.private {
        out.push_str("<span class=\"pill private-pill\">Private tab</span>");
    }
    out.push_str("<button class=\"pill\" type=\"button\" data-open-page=\"settings\">Settings</button>");
    out.push_str("<button class=\"pill\" type=\"button\" data-open-page=\"recipes\">Recipes</button>");
    out.push_str("<button class=\"pill\" type=\"button\" data-open-page=\"about\">About</button>");
    out.push_str("  </div>\n</header>\n");

    if config.private {
        out.push_str("<div class=\"private-banner\"><strong>Private tab</strong><span>History, cookies and site data from this tab are not saved · separate InPrivate profile</span></div>\n");
    }

    out.push_str("<section class=\"update-banner\" id=\"update-banner\" aria-live=\"polite\" hidden></section>\n");

    out.push_str("<section class=\"hero\">\n");
    out.push_str("  <div class=\"eyebrow\">");
    out.push_str(&format!("New tab · {} · developed by Ayush Gupta", html_escape(config.theme.name)));
    out.push_str("</div>\n");
    out.push_str("  <h1>Where are we looking today?</h1>\n");
    out.push_str("  <form class=\"searchbar\" id=\"search-form\" autocomplete=\"off\">\n");
    out.push_str("    <span class=\"search-glyph\">⌕</span>\n");
    out.push_str("    <input id=\"search-input\" placeholder=\"Search, type a site, or try !archdaily brutalism\" aria-label=\"Search or enter address\">\n");
    out.push_str("    <button type=\"submit\">Search</button>\n");
    out.push_str("  </form>\n");
    out.push_str("  <div class=\"bangs\" id=\"bangs\"></div>\n</section>\n");

    out.push_str("<section class=\"widgets\" aria-label=\"Widgets\">\n");
    out.push_str("  <article class=\"card widget\" id=\"clock-widget\"></article>\n");
    out.push_str("  <article class=\"card widget\" id=\"shields-widget\"></article>\n");
    out.push_str("  <article class=\"card widget\" id=\"note-widget\"></article>\n");
    out.push_str("  <article class=\"card widget\" id=\"engine-widget\"></article>\n");
    out.push_str("</section>\n");

    out.push_str("<section class=\"settings-banner\">\n");
    out.push_str("  <p><strong>Make Gloam yours.</strong> Themes, full dark mode, widgets, search engine, history and privacy live in Settings.</p>\n");
    out.push_str("  <div class=\"banner-actions\"><button class=\"pill\" type=\"button\" data-open-page=\"appearance\">Appearance</button><button class=\"pill\" type=\"button\" data-open-page=\"history\">History</button><button class=\"pill\" type=\"button\" data-open-page=\"updates\">Updates</button></div>\n");
    out.push_str("</section>\n");

    out.push_str("<section class=\"section\" id=\"bookmarks\">\n");
    out.push_str("  <div class=\"section-head\"><div><h2>Bookmarks</h2><p>Drag to rearrange, or use the arrows. Click a card to open it.</p></div></div>\n");
    out.push_str("  <div class=\"bookmark-grid\" id=\"bookmarks-grid\"></div>\n");
    out.push_str("  <form class=\"add-bookmark\" id=\"add-bookmark\" autocomplete=\"off\">\n");
    out.push_str("    <input id=\"bookmark-title\" placeholder=\"Title (optional)\" aria-label=\"Bookmark title\">\n");
    out.push_str("    <input id=\"bookmark-url\" placeholder=\"archdaily.com or https://...\" aria-label=\"Bookmark URL\">\n");
    out.push_str("    <button type=\"submit\">Add</button>\n");
    out.push_str("  </form>\n</section>\n");

    out.push_str("<footer>\n");
    out.push_str("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n");
    out.push_str(&format!(
        "  <span>Gloam v{} · adblock-rust (MPL-2.0) · Chromium WebView2</span>\n",
        html_escape(&config.version)
    ));
    out.push_str("</footer>\n</main>\n<div class=\"toast\" id=\"toast\" role=\"status\" aria-live=\"polite\"></div>\n");
    out.push_str("<script>window.GLOAM = ");
    out.push_str(&cfg);
    out.push_str(";</script>\n<script>");
    out.push_str(shared_script());
    out.push_str("</script>\n</body>\n</html>\n");
    out
}

fn private_styles() -> &'static str {
    r##"
    body.private-home { background: color-mix(in srgb, var(--private, #9CA3FF) 9%, var(--bg, #070A0F)); }
    body.private-home .grid-bg {
      background-image:
        linear-gradient(color-mix(in srgb, var(--private, #9CA3FF) 8%, transparent) 1px, transparent 1px),
        linear-gradient(90deg, color-mix(in srgb, var(--private, #9CA3FF) 8%, transparent) 1px, transparent 1px);
    }
    body.private-home .glow {
      background:
        radial-gradient(58% 62% at 24% 6%, color-mix(in srgb, var(--private, #9CA3FF) 26%, transparent), transparent 72%),
        radial-gradient(46% 56% at 82% 2%, color-mix(in srgb, var(--blueprint, #5BA8FF) 14%, transparent), transparent 70%);
    }
    .private-home .brand-mark { background: linear-gradient(120deg, var(--private, #9CA3FF), var(--blueprint, #5BA8FF)); -webkit-background-clip: text; background-clip: text; color: transparent; }
    .private-home .eyebrow { color: var(--private, #9CA3FF); }
    .private-badge {
      display: inline-flex; align-items: center; gap: 7px;
      border: 1px solid color-mix(in srgb, var(--private, #9CA3FF) 55%, var(--line, #243041));
      background: color-mix(in srgb, var(--private, #9CA3FF) 13%, var(--surface, #0F1620));
      color: var(--private, #9CA3FF); border-radius: 999px; padding: 7px 12px;
      font-size: 12px; font-weight: 700; letter-spacing: .02em;
    }
    .private-badge svg { width: 13px; height: 13px; display: block; }
    .private-hero { display: flex; flex-direction: column; align-items: flex-start; gap: 14px; padding: 6px 0 2px; }
    .private-lock {
      width: 60px; height: 60px; border-radius: 19px; display: grid; place-items: center;
      background: color-mix(in srgb, var(--private, #9CA3FF) 16%, var(--surface, #0F1620));
      border: 1px solid color-mix(in srgb, var(--private, #9CA3FF) 55%, var(--line, #243041));
      color: var(--private, #9CA3FF);
      box-shadow: 0 18px 50px color-mix(in srgb, var(--private, #9CA3FF) 20%, transparent);
    }
    .private-lock svg { width: 29px; height: 29px; display: block; }
    .private-hero h1 { margin: 0; font-size: clamp(34px, 5vw, 56px); line-height: 1.02; letter-spacing: -.045em; }
    .private-lede { margin: 0; max-width: 720px; color: var(--muted, #7D8A99); font-size: 15px; line-height: 1.62; }
    .private-search { width: 100%; max-width: 840px; margin-top: 4px; border-color: color-mix(in srgb, var(--private, #9CA3FF) 35%, var(--line, #243041)); }
    .private-search:focus-within { border-color: var(--private, #9CA3FF); }
    .private-search button { background: var(--private, #9CA3FF); color: #0B1119; }
    .private-home .bang:hover { border-color: var(--private, #9CA3FF); }
    .private-home button.pill:hover { border-color: color-mix(in srgb, var(--private, #9CA3FF) 55%, var(--line, #243041)); }
    .private-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 12px; }
    .private-card {
      border: 1px solid color-mix(in srgb, var(--private, #9CA3FF) 28%, var(--line, #243041));
      background: color-mix(in srgb, var(--private, #9CA3FF) 6%, var(--surface, #0F1620));
      border-radius: 16px; padding: 15px 16px; display: flex; flex-direction: column; gap: 7px;
    }
    .private-card h2 { margin: 0; font-size: 11.5px; letter-spacing: .13em; text-transform: uppercase; color: var(--private, #9CA3FF); font-weight: 700; }
    .private-card p { margin: 0; color: var(--muted, #7D8A99); font-size: 13px; line-height: 1.55; }
    .private-actions { display: flex; flex-wrap: wrap; gap: 8px; }
    .private-home footer { border-top-color: color-mix(in srgb, var(--private, #9CA3FF) 24%, var(--line, #243041)); }
    "##
}

const LOCK_SVG: &str = r##"<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="4.5" y="10.5" width="15" height="10" rx="2.5"/><path d="M8 10.5V7.6a4 4 0 0 1 8 0v2.9"/><circle cx="12" cy="15.5" r="1.2" fill="currentColor" stroke="none"/></svg>"##;

/// Dedicated private-tab start page. Deliberately different from the normal
/// start page: private-tinted Blue Hour palette, a lock hero and privacy
/// explainer, private search with architecture bangs, and no bookmarks,
/// widgets, notes, history or update banner.
pub fn private_start_page(config: &PageConfig) -> String {
    let c = &config.theme.colors;
    let mut out = String::with_capacity(14_000);
    out.push_str("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    out.push_str("<title>Private tab · Gloam</title>\n<style>");
    out.push_str(base_styles());
    out.push_str(private_styles());
    out.push_str(&format!(
        ":root{{--bg:{};--chrome:{};--toolbar:{};--surface:{};--panel:{};--line:{};--text:{};--muted:{};--accent:{};--accent-ink:#FFFFFF;--accent2:{};--signal:{};--blueprint:{};--private:{};}}",
        html_escape(&c.bg),
        html_escape(&c.chrome),
        html_escape(&c.toolbar),
        html_escape(&c.surface),
        html_escape(&c.panel),
        html_escape(&c.line),
        html_escape(&c.text),
        html_escape(&c.muted),
        html_escape(&c.accent),
        html_escape(&c.accent2),
        html_escape(&c.signal),
        html_escape(&c.blueprint),
        html_escape(&c.private),
    ));
    out.push_str("</style>\n</head>\n");
    out.push_str(&format!(
        "<body class=\"private-home\">\n<div class=\"glow\"></div><div class=\"grid-bg\"></div>\n<main>\n"
    ));

    out.push_str("<header class=\"topbar\">\n");
    out.push_str("  <div class=\"brand\"><span class=\"brand-mark\">gloam</span><span class=\"tagline\">The quiet browser. Built for architecture.</span></div>\n");
    out.push_str(&format!(
        "  <div class=\"top-actions\"><span class=\"private-badge\">{} Private tab</span><button class=\"pill\" type=\"button\" data-open-page=\"settings\">Settings</button><button class=\"pill\" type=\"button\" data-open-page=\"about\">About</button></div>\n",
        LOCK_SVG
    ));
    out.push_str("</header>\n");

    out.push_str("<section class=\"private-hero\">\n");
    out.push_str(&format!("  <div class=\"private-lock\">{}</div>\n", LOCK_SVG));
    out.push_str(&format!(
        "  <div class=\"eyebrow\">Private tab · {} · separate InPrivate profile</div>\n",
        html_escape(&config.theme.name)
    ));
    out.push_str("  <h1>Off the record.</h1>\n");
    out.push_str("  <p class=\"private-lede\">Pages you open in this tab stay out of your history, bookmarks, sync and new-tab page. Cookies and site data live only in this private InPrivate profile and are discarded when the tab closes.</p>\n");
    out.push_str("  <form class=\"searchbar private-search\" id=\"search-form\" autocomplete=\"off\">\n");
    out.push_str("    <span class=\"search-glyph\">⌕</span>\n");
    out.push_str("    <input id=\"search-input\" placeholder=\"Search privately, type a site, or try !archdaily brutalism\" aria-label=\"Search privately or enter address\">\n");
    out.push_str("    <button type=\"submit\">Search privately</button>\n");
    out.push_str("  </form>\n");
    out.push_str("  <div class=\"bangs\" id=\"bangs\"></div>\n");
    out.push_str("</section>\n");

    out.push_str("<section class=\"private-grid\" aria-label=\"Private tab details\">\n");
    out.push_str("  <article class=\"private-card\"><h2>Not in history</h2><p>Private tab visits are never written to history and never appear as suggestions.</p></article>\n");
    out.push_str("  <article class=\"private-card\"><h2>Never synced</h2><p>Bookmarks and history sync with your phone skips private tabs entirely. They are never recorded or synced.</p></article>\n");
    out.push_str("  <article class=\"private-card\"><h2>InPrivate profile</h2><p>A separate WebView2 InPrivate profile keeps this tab's cookies, cache and site data apart from normal tabs.</p></article>\n");
    out.push_str("</section>\n");

    out.push_str("<section class=\"private-actions\">\n");
    out.push_str("  <button class=\"pill\" type=\"button\" data-open-page=\"privacy\">Privacy &amp; shields</button>\n");
    out.push_str("  <button class=\"pill\" type=\"button\" data-open-page=\"sync\">Device sync</button>\n");
    out.push_str("  <button class=\"pill\" type=\"button\" data-open-page=\"settings\">Settings</button>\n");
    out.push_str("  <button class=\"pill\" type=\"button\" data-open-page=\"about\">About Gloam</button>\n");
    out.push_str("</section>\n");

    out.push_str("<footer>\n");
    out.push_str("  <span>Developed by Ayush Gupta · © 2026 Ayush Gupta</span>\n");
    out.push_str(&format!(
        "  <span>Gloam v{} · Private tab · not saved · never synced</span>\n",
        html_escape(&config.version)
    ));
    out.push_str("</footer>\n</main>\n");
    out.push_str("<script>");
    out.push_str(private_script());
    out.push_str("</script>\n</body>\n</html>\n");
    out
}

fn private_script() -> &'static str {
    r##"
    (function () {
      "use strict";
      function post(msg) {
        try {
          if (window.chrome && window.chrome.webview) window.chrome.webview.postMessage(JSON.stringify(msg));
        } catch (_) {}
      }
      function esc(value) {
        return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
          return ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" })[c];
        });
      }
      const bangs = document.getElementById("bangs");
      if (bangs) {
        const chips = [
          ["!archdaily", "ArchDaily", "https://www.archdaily.com/"],
          ["!dezeen", "Dezeen", "https://www.dezeen.com/"],
          ["!divisare", "Divisare", "https://divisare.com/"],
          ["!detail", "Detail", "https://www.detail.de/en/"],
          ["!codes", "UpCodes", "https://up.codes/"],
          ["!bimobject", "BIMobject", "https://www.bimobject.com/en/"],
          ["!speckle", "Speckle", "https://speckle.systems/"]
        ];
        bangs.innerHTML = chips.map(function (chip) {
          return '<button class="bang" type="button" data-url="' + esc(chip[2]) + '" title="Open ' + esc(chip[1]) + ' privately">' + esc(chip[0]) + " " + esc(chip[1]) + "</button>";
        }).join("");
        bangs.querySelectorAll(".bang").forEach(function (btn) {
          btn.addEventListener("click", function () { post({ action: "open", value: btn.dataset.url }); });
        });
      }
      const form = document.getElementById("search-form");
      if (form) {
        form.addEventListener("submit", function (event) {
          event.preventDefault();
          const input = document.getElementById("search-input");
          const value = input.value.trim();
          if (value) post({ action: "navigate", value: value });
        });
      }
      document.querySelectorAll("[data-open-page]").forEach(function (btn) {
        btn.addEventListener("click", function () { post({ action: "open-page", value: btn.dataset.openPage }); });
      });
    })();
    "##
}
