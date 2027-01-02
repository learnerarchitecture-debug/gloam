/* Gloam Settings page logic · Developed by Ayush Gupta · © 2026 Ayush Gupta */
(function () {
  "use strict";

  const S = window.GLOAM;
  const root = document.documentElement;
  let currentSection = "appearance";
  let updateReleaseSig = "";
  let updateHistorySig = "";

  function $(id) { return document.getElementById(id); }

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

  function toast(message) {
    const el = $("toast");
    if (!el) return;
    el.textContent = message;
    el.classList.add("show");
    clearTimeout(window.__gloamToast);
    window.__gloamToast = setTimeout(function () { el.classList.remove("show"); }, 2000);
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
    document.body.style.background = c.bg;
    document.body.style.color = c.text;
    document.body.classList.toggle("light", !theme.isDark);
    document.body.classList.toggle("no-grid", !S.widgets.grid);
  }

  // ------------------------------------------------------------------ toggles
  const TOGGLES = {
    forceDark: { field: "forceDark", action: "set-force-dark" },
    restoreTabs: { field: "restoreTabs", action: "set-restore-tabs" },
    clock24h: { field: "clock24h", action: "set-clock-24h" },
    shields: { field: "shields", action: "set-shields" },
    cleanUrls: { field: "cleanUrls", action: "set-clean-urls" },
    autofillEnabled: { field: "autofillEnabled", action: "set-autofill-enabled" },
    historyEnabled: { field: "historyEnabled", action: "set-history-enabled" },
    blockPopups: { field: "blockPopups", action: "set-block-popups" },
    sendGpc: { field: "sendGpc", action: "set-send-gpc" },
    autoCheckUpdates: { field: "autoCheckUpdates", action: "set-auto-check-updates" }
  };

  function renderToggles() {
    document.querySelectorAll("[data-toggle]").forEach(function (btn) {
      const def = TOGGLES[btn.dataset.toggle];
      if (!def) return;
      const on = !!S[def.field];
      btn.classList.toggle("on", on);
      btn.setAttribute("aria-checked", on ? "true" : "false");
    });
    const note = $("dark-override-note");
    if (note) {
      note.hidden = !S.darkOverride;
      note.className = "hint";
      note.textContent = S.darkOverride
        ? "Full dark mode is overriding " + (themeById(S.selectedTheme).name) + "."
        : "";
    }
  }

  document.querySelectorAll("[data-toggle]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      const key = btn.dataset.toggle;
      const def = TOGGLES[key];
      if (!def) return;
      const next = !S[def.field];
      S[def.field] = next;
      renderToggles();
      post({ action: def.action, enabled: next });
    });
  });

  // ------------------------------------------------------------------- themes
  function renderThemes() {
    const row = $("themes");
    if (!row) return;
    row.innerHTML = S.themes.map(function (theme) {
      const c = theme.colors;
      const selected = theme.id === S.selectedTheme;
      const badge = selected ? '<span class="theme-badge">selected</span>' : "";
      return '<button class="theme-card' + (selected ? " active" : "") + '" type="button" data-theme="' + esc(theme.id) + '" aria-pressed="' + selected + '">' +
        '<span class="swatch"><i style="background:' + esc(c.bg) + '"></i><i style="background:' + esc(c.accent) + '"></i><i style="background:' + esc(c.surface) + '"></i><i style="background:' + esc(c.accent2) + '"></i></span>' +
        '<span><span class="theme-name">' + esc(theme.name) + badge + '</span><br><span class="theme-blurb">' + esc(theme.blurb) + "</span></span></button>";
    }).join("");
    row.querySelectorAll(".theme-card").forEach(function (btn) {
      btn.addEventListener("click", function () {
        S.selectedTheme = btn.dataset.theme;
        post({ action: "set-theme", value: S.selectedTheme });
        renderThemes();
      });
    });

    const accents = $("accents");
    if (accents) {
      accents.innerHTML = S.accents.map(function (accent) {
        const value = accent.hex || "";
        const active = value === (S.accent || "");
        const style = value ? ' style="--dot:' + esc(value) + '"' : "";
        const cls = value ? "accent-dot" : "accent-dot default-dot";
        return '<button class="' + cls + (active ? " active" : "") + '" type="button"' + style + ' data-accent="' + esc(value) + '" title="' + esc(accent.name) + '" aria-label="' + esc(accent.name) + '"></button>';
      }).join("");
      accents.querySelectorAll(".accent-dot").forEach(function (btn) {
        btn.addEventListener("click", function () {
          S.accent = btn.dataset.accent || "";
          post({ action: "set-accent", value: S.accent });
          renderThemes();
        });
      });
    }
  }

  // ------------------------------------------------------------------ widgets
  const WIDGETS = [
    ["clock", "Clock"],
    ["shields", "Shields"],
    ["note", "Project note"],
    ["phoneNotes", "Phone notes"],
    ["engine", "Search engine"],
    ["calc", "Calculator"],
    ["convert", "Unit converter"],
    ["grid", "Drafting grid"]
  ];

  function renderWidgetToggles() {
    const el = $("widget-toggles");
    if (!el) return;
    el.innerHTML = WIDGETS.map(function (item) {
      const on = !!S.widgets[item[0]];
      return '<button class="toggle' + (on ? " on" : "") + '" type="button" data-widget="' + item[0] + '" aria-pressed="' + on + '">' + (on ? "✓ " : "") + esc(item[1]) + "</button>";
    }).join("");
    el.querySelectorAll(".toggle").forEach(function (btn) {
      btn.addEventListener("click", function () {
        const key = btn.dataset.widget;
        S.widgets[key] = !S.widgets[key];
        post({ action: "toggle-widget", value: key, enabled: S.widgets[key] });
        renderWidgetToggles();
        applyTheme();
      });
    });
  }

  // ------------------------------------------------------------ search engine
  function renderEngines() {
    const grid = $("engine-grid");
    if (grid) {
      grid.innerHTML = S.engines.map(function (engine) {
        const active = engine.id === S.engine;
        return '<button class="engine-card' + (active ? " active" : "") + '" type="button" data-engine="' + esc(engine.id) + '" aria-pressed="' + active + '"><span>' + esc(engine.name) + '</span><span class="dot"></span></button>';
      }).join("");
      grid.querySelectorAll(".engine-card").forEach(function (btn) {
        btn.addEventListener("click", function () {
          S.engine = btn.dataset.engine;
          post({ action: "set-engine", value: S.engine });
          renderEngines();
        });
      });
    }
    const seg = $("search-tab-seg");
    if (seg) {
      seg.querySelectorAll("[data-search-tab]").forEach(function (btn) {
        const active = (btn.dataset.searchTab === "new") === !!S.searchNewTab;
        btn.classList.toggle("active", active);
        btn.setAttribute("aria-pressed", active ? "true" : "false");
      });
    }
  }

  const searchSeg = $("search-tab-seg");
  if (searchSeg) {
    searchSeg.querySelectorAll("[data-search-tab]").forEach(function (btn) {
      btn.addEventListener("click", function () {
        const wantNew = btn.dataset.searchTab === "new";
        S.searchNewTab = wantNew;
        post({ action: "set-search-new-tab", enabled: wantNew });
        renderEngines();
        toast(wantNew ? "Searches will open in a new tab" : "Searches will continue in this tab");
      });
    });
  }

  // ------------------------------------------------------------ custom bangs
  function renderCustomBangs() {
    const list = $("custom-bangs");
    const hint = $("bang-hint");
    const bangs = Array.isArray(S.customBangs) ? S.customBangs : [];
    if (hint) hint.textContent = bangs.length + " custom bang" + (bangs.length === 1 ? "" : "s");
    if (!list) return;
    if (!bangs.length) {
      list.innerHTML = '<div class="sync-empty">No custom bangs yet. Built-in bangs like !archdaily, !sketchup, !revit and !autocad work out of the box.</div>';
      return;
    }
    list.innerHTML = bangs.map(function (b) {
      return '<div class="bang-row"><code class="bang-key">!' + esc(b.keyword) + "</code>" +
        '<span class="bang-info"><strong>' + esc(b.label || b.keyword) + '</strong><span class="hint">' + esc(b.search) + "</span></span>" +
        '<button class="btn ghost" type="button" data-remove-bang="' + esc(b.keyword) + '">Remove</button></div>';
    }).join("");
  }

  function addCustomBang() {
    const keywordEl = $("bang-keyword");
    const labelEl = $("bang-label");
    const searchEl = $("bang-search");
    const keyword = String(keywordEl && keywordEl.value || "").trim().replace(/^!+/, "").toLowerCase();
    const label = String(labelEl && labelEl.value || "").trim();
    const search = String(searchEl && searchEl.value || "").trim().replace(/%s/g, "{q}");
    if (!keyword) { toast("Enter a bang keyword like eigen"); return; }
    if (!/^[a-z0-9_-]+$/.test(keyword)) { toast("Keywords use letters, digits, - and _ only"); return; }
    if (!/^https?:\/\//i.test(search) || search.indexOf("{q}") === -1) {
      toast("Enter an http(s) URL containing {q} or %s");
      return;
    }
    post({ action: "add-custom-bang", keyword: keyword, label: label, search: search });
    if (keywordEl) keywordEl.value = "";
    if (labelEl) labelEl.value = "";
    if (searchEl) searchEl.value = "";
    toast("Custom bang saved");
  }

  const bangAdd = $("bang-add");
  if (bangAdd) bangAdd.addEventListener("click", addCustomBang);
  ["bang-keyword", "bang-label", "bang-search"].forEach(function (id) {
    const input = $(id);
    if (input) input.addEventListener("keydown", function (event) {
      if (event.key === "Enter") { event.preventDefault(); addCustomBang(); }
    });
  });
  const customBangs = $("custom-bangs");
  if (customBangs) customBangs.addEventListener("click", function (event) {
    const btn = event.target.closest("[data-remove-bang]");
    if (!btn) return;
    const keyword = btn.dataset.removeBang;
    S.customBangs = (Array.isArray(S.customBangs) ? S.customBangs : []).filter(function (b) { return b.keyword !== keyword; });
    post({ action: "remove-custom-bang", keyword: keyword });
    renderCustomBangs();
    toast("Custom bang removed");
  });

  // ------------------------------------------------------------------- inputs
  function countFilterRules(text) {
    return String(text || "").split(/\r?\n/).filter(function (line) {
      const t = line.trim();
      return t && t.charAt(0) !== "!" && t.charAt(0) !== "[";
    }).length;
  }

  function renderCustomFilterHint() {
    const custom = $("custom-filters");
    const hint = $("custom-filters-hint");
    if (!custom || !hint) return;
    const n = countFilterRules(custom.value);
    hint.textContent = n + (n === 1 ? " rule" : " rules");
  }

  function renderInputs() {
    const version = $("update-version");
    if (version) version.textContent = "v" + (S.version || "");
    const homepage = $("homepage-input");
    if (homepage && document.activeElement !== homepage) homepage.value = S.homepage || "";
    const zoom = $("zoom-select");
    if (zoom) zoom.value = String(S.defaultZoom || 100);
    const note = $("note-input");
    if (note && document.activeElement !== note && note.value !== (S.note || "")) note.value = S.note || "";
    const count = $("note-count");
    if (count && note) count.textContent = note.value.length + " / 600";
    const custom = $("custom-filters");
    if (custom && document.activeElement !== custom) custom.value = S.customFilters || "";
    renderCustomFilterHint();
  }

  function saveHomepage(value) {
    const text = String(value || "").trim();
    if (text && (/\s/.test(text) || !(/^https?:\/\//i.test(text) || text.indexOf(".") !== -1 || /^localhost(:\d+)?$/i.test(text)))) {
      toast("Enter an address like archdaily.com or https://…");
      return;
    }
    post({ action: "set-homepage", value: text });
    toast(text ? "Home button updated" : "Home button set to the start page");
  }

  const homepageSave = $("homepage-save");
  if (homepageSave) homepageSave.addEventListener("click", function () { saveHomepage($("homepage-input").value); });
  const homepageClear = $("homepage-clear");
  if (homepageClear) homepageClear.addEventListener("click", function () {
    if ($("homepage-input")) $("homepage-input").value = "";
    S.homepage = "";
    post({ action: "set-homepage", value: "" });
    toast("Home button set to the start page");
  });
  const homepageInput = $("homepage-input");
  if (homepageInput) homepageInput.addEventListener("keydown", function (event) {
    if (event.key === "Enter") { event.preventDefault(); saveHomepage(homepageInput.value); }
  });
  const zoom = $("zoom-select");
  if (zoom) zoom.addEventListener("change", function () {
    const value = Number(zoom.value) || 100;
    S.defaultZoom = value;
    post({ action: "set-default-zoom", value: value });
    toast("Default zoom set to " + value + "%");
  });
  const noteInput = $("note-input");
  if (noteInput) {
    noteInput.addEventListener("input", function () {
      const count = $("note-count");
      if (count) count.textContent = noteInput.value.length + " / 600";
    });
    noteInput.addEventListener("blur", function () {
      if (noteInput.value !== (S.note || "")) {
        S.note = noteInput.value;
        post({ action: "set-note", value: noteInput.value });
        toast("Note saved");
      }
    });
  }
  const noteSave = $("note-save");
  if (noteSave) noteSave.addEventListener("click", function () {
    const value = noteInput ? noteInput.value : "";
    S.note = value;
    post({ action: "set-note", value: value });
    toast("Note saved");
  });
  // Custom Gloam Shield rules ("My filters").
  const customFilters = $("custom-filters");
  if (customFilters) customFilters.addEventListener("input", renderCustomFilterHint);
  const customFiltersSave = $("custom-filters-save");
  if (customFiltersSave) customFiltersSave.addEventListener("click", function () {
    const value = customFilters ? customFilters.value : "";
    S.customFilters = value.trim();
    post({ action: "set-custom-filters", value: value });
    const n = countFilterRules(value);
    toast(n ? "Custom rules saved — " + n + (n === 1 ? " rule" : " rules") : "Custom rules cleared");
  });
  const customFiltersClear = $("custom-filters-clear");
  if (customFiltersClear) customFiltersClear.addEventListener("click", function () {
    if (customFilters) customFilters.value = "";
    S.customFilters = "";
    renderCustomFilterHint();
    post({ action: "set-custom-filters", value: "" });
    toast("Custom rules cleared");
  });

  // -------------------------------------------------------------- device sync
  function fmtSyncTime(ts) {
    if (!ts) return "";
    try {
      return new Date(ts * 1000).toLocaleString(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
    } catch (_) { return ""; }
  }

  function copyText(text, okMessage) {
    if (!text) return;
    const done = function () { toast(okMessage || "Copied"); };
    const fallback = function () {
      try {
        const area = document.createElement("textarea");
        area.value = text;
        area.setAttribute("readonly", "");
        area.style.position = "fixed";
        area.style.opacity = "0";
        document.body.appendChild(area);
        area.select();
        const ok = document.execCommand("copy");
        document.body.removeChild(area);
        if (ok) done(); else toast("Select the text and copy it manually");
      } catch (_) { toast("Select the text and copy it manually"); }
    };
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(done).catch(fallback);
      } else {
        fallback();
      }
    } catch (_) { fallback(); }
  }

  function renderSync() {
    const sync = S.sync || {};
    const toggle = $("sync-toggle");
    if (toggle) {
      toggle.classList.toggle("on", !!sync.enabled);
      toggle.setAttribute("aria-checked", sync.enabled ? "true" : "false");
    }
    const status = $("sync-status");
    const running = !!sync.enabled && !!sync.running;
    if (status) {
      status.textContent = !sync.enabled ? "Off" : (sync.error ? "Error" : (running ? "Listening" : "Starting…"));
      status.classList.toggle("ok", running);
      status.classList.toggle("warn", !!sync.error);
    }
    const device = $("sync-device");
    if (device) {
      device.textContent = sync.enabled && running
        ? (sync.deviceName || "Gloam PC") + " · port " + (sync.port || "")
        : (sync.enabled ? "Waiting for a local port" : "Private to your local network");
    }
    const err = $("sync-error");
    if (err) {
      err.hidden = !sync.error;
      err.textContent = sync.error || "";
    }
    const codeEl = $("sync-code");
    const hint = $("sync-code-hint");
    const copyBtn = $("sync-copy-code");
    const regenBtn = $("sync-regenerate");
    const hasCode = !!(sync.enabled && sync.tokenDisplay);
    const pairedList = Array.isArray(sync.pairedDevices) ? sync.pairedDevices : [];
    if (codeEl) {
      codeEl.textContent = hasCode ? sync.tokenDisplay : (sync.enabled ? (pairedList.length ? "Paired" : "No code") : "Off");
      codeEl.classList.toggle("muted", !hasCode);
    }
    if (hint) {
      if (!sync.enabled) hint.textContent = "Enable sync to create a one-time pairing code.";
      else if (hasCode) hint.textContent = pairedList.length
        ? "One-time code for adding another device. It is consumed when used."
        : "Enter this code in the Android app once. It is consumed after pairing.";
      else if (pairedList.length) hint.textContent = "Code used — this PC is paired. Generate a new code only to add another device.";
      else hint.textContent = "No open pairing code. Generate a new code for your phone.";
    }
    if (copyBtn) copyBtn.disabled = !hasCode;
    if (regenBtn) regenBtn.disabled = !sync.enabled;

    const addresses = $("sync-addresses");
    if (addresses) {
      const urls = Array.isArray(sync.urls) ? sync.urls : [];
      if (!sync.enabled) {
        addresses.innerHTML = '<div class="sync-empty">Turn on Local sync server to see the server addresses.</div>';
      } else if (!urls.length) {
        addresses.innerHTML = '<div class="sync-empty">No local address found.</div>';
      } else {
        addresses.innerHTML = urls.map(function (url) {
          const tag = url.indexOf("127.0.0.1") === 0 ? "USB" : "Wi-Fi";
          return '<div class="sync-address-row"><span class="sync-address-tag">' + tag + '</span>' +
            '<code class="sync-address">' + esc(url) + '</code>' +
            '<button class="btn ghost sync-copy" type="button" data-copy="' + esc(url) + '">Copy</button></div>';
        }).join("");
      }
    }

    const paired = $("sync-paired");
    if (paired) {
      if (!pairedList.length) {
        paired.innerHTML = '<div class="sync-empty">No devices paired yet. Enable sync, then pair once with the code above.</div>';
      } else {
        paired.innerHTML = pairedList.map(function (d) {
          const last = d.lastSyncAt
            ? "Last sync " + esc(fmtSyncTime(d.lastSyncAt))
            : "Paired " + esc(fmtSyncTime(d.pairedAt) || "just now") + " · not synced yet";
          return '<div class="sync-paired-row"><span class="sync-device-dot"></span><div>' +
            '<div class="row-title">' + esc(d.name || "Android device") + '</div>' +
            '<div class="hint">' + last + '</div></div></div>';
        }).join("");
      }
    }
    const forget = $("sync-forget");
    if (forget) forget.disabled = !pairedList.length;

    const notes = Array.isArray(S.syncNotes) ? S.syncNotes : [];
    const notesStatus = $("sync-notes-status");
    if (notesStatus) {
      notesStatus.textContent = notes.length
        ? notes.length + (notes.length === 1 ? " note" : " notes") + " synced"
        : "None synced";
      notesStatus.classList.toggle("ok", notes.length > 0);
    }
    const vaultStatus = $("sync-vault-status");
    if (vaultStatus) {
      const vaultLogins = Number(sync.vaultLogins) || 0;
      vaultStatus.textContent = sync.vaultStored
        ? vaultLogins + (vaultLogins === 1 ? " login" : " logins") + " in vault"
        : "Not received";
      vaultStatus.classList.toggle("ok", !!sync.vaultStored);
    }

    // Clipboard + share sync (protocol v3)
    const clipToggle = $("sync-clipboard-toggle");
    if (clipToggle) {
      clipToggle.classList.toggle("on", !!sync.clipboardSync);
      clipToggle.setAttribute("aria-checked", sync.clipboardSync ? "true" : "false");
    }
    const clipPreview = $("clipboard-preview");
    if (clipPreview) {
      clipPreview.textContent = sync.clipboardStored && sync.clipboardPreview
        ? "Latest shared text: " + sync.clipboardPreview
        : "";
    }
    const clipActions = $("clipboard-actions");
    if (clipActions) clipActions.hidden = !sync.clipboardStored;
    const sharesToggle = $("sync-shares-toggle");
    if (sharesToggle) {
      sharesToggle.classList.toggle("on", !!sync.sharesSync);
      sharesToggle.setAttribute("aria-checked", sync.sharesSync ? "true" : "false");
    }
    const shareList = $("share-list");
    if (shareList) {
      const shares = Array.isArray(sync.shares) ? sync.shares : [];
      if (!shares.length) {
        shareList.innerHTML = '<div class="sync-empty">Nothing shared yet. Use the box above, or share from the Gloam Android app.</div>';
      } else {
        shareList.innerHTML = shares.map(function (share) {
          const when = share.createdAt ? fmtSyncTime(share.createdAt / 1000) : "";
          const label = share.title || share.text || share.url || "Shared item";
          const detail = share.url && share.url !== share.text ? share.url : (share.url ? "" : share.text);
          return '<div class="share-row">' +
            '<button class="vault-main" type="button" data-share-open="' + esc(share.id) + '">' +
            '<div class="vault-title">' + esc(label) + '</div>' +
            '<div class="vault-meta">' + esc(detail) + (when ? ' ? ' + esc(when) : '') + '</div></button>' +
            '<button class="icon-btn del" type="button" data-share-remove="' + esc(share.id) + '" title="Remove share" aria-label="Remove share">×</button></div>';
        }).join("");
      }
    }

    const last = $("sync-last");
    if (last) {
      if (sync.lastAt) {
        const b = Number(sync.lastBookmarks) || 0;
        const h = Number(sync.lastHistory) || 0;
        const n = Number(sync.lastNotes) || 0;
        last.textContent = "Last sync from " + (sync.lastDevice || "Android device") + " · " + fmtSyncTime(sync.lastAt) +
          " · added " + b + " bookmark" + (b === 1 ? "" : "s") +
          " and " + h + " history " + (h === 1 ? "entry" : "entries") +
          (n ? " · updated " + n + " note" + (n === 1 ? "" : "s") : "") + ".";
      } else {
        last.textContent = "No device has synced yet.";
      }
    }
  }

  const syncToggle = $("sync-toggle");
  if (syncToggle) syncToggle.addEventListener("click", function () {
    const next = !(S.sync && S.sync.enabled);
    post({ action: "set-sync-enabled", enabled: next });
    toast(next ? "Starting local sync server…" : "Local sync server stopped");
  });
  const syncCopyCode = $("sync-copy-code");
  if (syncCopyCode) syncCopyCode.addEventListener("click", function () {
    const code = S.sync && S.sync.tokenDisplay;
    if (code) copyText(code, "Pairing code copied");
  });
  const syncRegenerate = $("sync-regenerate");
  if (syncRegenerate) syncRegenerate.addEventListener("click", function () {
    arm(syncRegenerate, "Click again for a new code", function () {
      post({ action: "regenerate-sync-code" });
      toast("New one-time pairing code generated");
    });
  });
  const syncAddresses = $("sync-addresses");
  if (syncAddresses) syncAddresses.addEventListener("click", function (event) {
    const btn = event.target.closest("button[data-copy]");
    if (btn) copyText(btn.dataset.copy, "Server address copied");
  });
  const syncForget = $("sync-forget");
  if (syncForget) syncForget.addEventListener("click", function () {
    arm(syncForget, "Click again to forget all devices", function () {
      post({ action: "forget-sync-devices" });
      toast("Paired devices forgotten; new code generated");
    });
  });

  const syncClipboard = $("sync-clipboard-toggle");
  if (syncClipboard) syncClipboard.addEventListener("click", function () {
    const next = !(S.sync && S.sync.clipboardSync);
    post({ action: "set-sync-clipboard", enabled: next });
    toast(next ? "Clipboard sync on ? copies follow at the next sync" : "Clipboard sync off");
  });
  const clipboardCopy = $("clipboard-copy");
  if (clipboardCopy) clipboardCopy.addEventListener("click", function () {
    post({ action: "clipboard-copy" });
    toast("Shared text copied to this PC");
  });
  const syncShares = $("sync-shares-toggle");
  if (syncShares) syncShares.addEventListener("click", function () {
    const next = !(S.sync && S.sync.sharesSync);
    post({ action: "set-sync-shares", enabled: next });
    toast(next ? "Share sync on" : "Share sync off");
  });
  const shareSend = $("share-send");
  if (shareSend) shareSend.addEventListener("click", function () {
    const el = $("share-text");
    const text = String((el && el.value) || "").trim();
    if (!text) { toast("Type something to share first"); return; }
    post({ action: "share-add", text: text });
    if (el) el.value = "";
    toast("Queued for the next sync");
  });
  const shareCurrent = $("share-current");
  if (shareCurrent) shareCurrent.addEventListener("click", function () {
    post({ action: "share-current-tab" });
    toast("Current tab queued for the next sync");
  });
  const shareListEl = $("share-list");
  if (shareListEl) shareListEl.addEventListener("click", function (event) {
    const openBtn = event.target.closest("button[data-share-open]");
    if (openBtn) {
      post({ action: "share-open", id: openBtn.dataset.shareOpen });
      return;
    }
    const removeBtn = event.target.closest("button[data-share-remove]");
    if (removeBtn) {
      arm(removeBtn, "Click again to remove", function () {
        post({ action: "share-remove", id: removeBtn.dataset.shareRemove });
        toast("Share removed");
      });
    }
  });

  // ------------------------------------------------------- passwords vault
  function helloText() {
    const map = {
      available: "Windows Hello is ready (PIN, face or fingerprint).",
      no_device: "No Windows Hello device was found ? a Windows PIN may still work.",
      not_configured: "Set up a Windows Hello PIN in Windows Settings first.",
      policy: "Windows Hello is blocked by policy on this PC.",
      busy: "Windows Hello is busy; try again in a moment.",
      unavailable: "Windows Hello is not available on this PC.",
      checking: "Checking Windows Hello?"
    };
    return map[S.autofillHello] || map.checking;
  }

  let lastVaultNotice = "";
  function renderVault() {
    const hello = $("hello-status");
    if (hello) hello.textContent = helloText();
    const logins = Array.isArray(S.vaultLogins) ? S.vaultLogins : [];
    const counts = $("vault-counts");
    if (counts) {
      counts.textContent = logins.length + (logins.length === 1 ? " login" : " logins") +
        " ? " + (Number(S.vaultProfiles) || 0) + " saved detail entries";
    }
    const list = $("vault-logins");
    if (list) {
      if (!logins.length) {
        list.innerHTML = '<div class="sync-empty">No logins saved yet. Add one above or import a browser export.</div>';
      } else {
        list.innerHTML = logins.map(function (login) {
          const host = hostOf(login.url) || login.url;
          return '<div class="vault-row">' +
            '<div class="vault-main">' +
            '<div class="vault-title">' + esc(login.title || host) + '</div>' +
            '<div class="vault-meta">' + esc(login.username || "(no username)") + ' ? ' + esc(host) + '</div>' +
            '</div>' +
            '<button class="icon-btn del" type="button" data-vault-remove="' + Number(login.index) + '" title="Remove login" aria-label="Remove login">×</button></div>';
        }).join("");
      }
    }
    const notice = $("vault-notice");
    const text = String(S.vaultNotice || "");
    if (notice) {
      notice.hidden = !text;
      notice.textContent = text;
    }
    if (text && text !== lastVaultNotice) {
      toast(text);
      lastVaultNotice = text;
    }
  }

  const vaultList = $("vault-logins");
  if (vaultList) vaultList.addEventListener("click", function (event) {
    const btn = event.target.closest("button[data-vault-remove]");
    if (!btn) return;
    arm(btn, "Click again to remove", function () {
      post({ action: "vault-remove-login", index: Number(btn.dataset.vaultRemove) });
      toast("Login removed");
    });
  });
  const vaultAdd = $("vault-add");
  if (vaultAdd) vaultAdd.addEventListener("click", function () {
    const urlEl = $("vault-url");
    const userEl = $("vault-username");
    const passEl = $("vault-password");
    const url = String((urlEl && urlEl.value) || "").trim();
    const username = String((userEl && userEl.value) || "").trim();
    const password = String((passEl && passEl.value) || "");
    if (!url || !password) { toast("Enter a site URL and password"); return; }
    post({ action: "vault-add-login", url: url, username: username, password: password, title: "" });
    [urlEl, userEl, passEl].forEach(function (el) { if (el) el.value = ""; });
    toast("Saving login?");
  });
  const vaultImport = $("vault-import");
  if (vaultImport) vaultImport.addEventListener("click", function () {
    post({ action: "vault-import" });
  });

  // -------------------------------------------------------------------- stats
  function compact(value) {
    const n = Number(value) || 0;
    if (n >= 1000000) return (n / 1000000).toFixed(1).replace(/\.0$/, "") + "M";
    if (n >= 10000) return (n / 1000).toFixed(1).replace(/\.0$/, "") + "k";
    return n.toLocaleString();
  }

  function renderStats() {
    const set = function (id, text) { const el = $(id); if (el) el.textContent = text; };
    set("stat-blocked-total", compact(S.blockedTotal));
    set("stat-blocked-session", compact(S.blockedSession));
    set("stat-cleaned", compact(S.cleanedTotal));
    set("stat-rules", (Number(S.filterRules) || 0).toLocaleString());
  }

  // ------------------------------------------------------------------ history
  function fmtTime(ts) {
    try {
      return new Date(ts * 1000).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" });
    } catch (_) { return ""; }
  }

  function dayLabel(ts) {
    const d = new Date(ts * 1000);
    const now = new Date();
    const startOf = function (x) { return new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime(); };
    const diff = Math.round((startOf(now) - startOf(d)) / 86400000);
    if (diff === 0) return "Today";
    if (diff === 1) return "Yesterday";
    return d.toLocaleDateString(undefined, { weekday: "short", year: "numeric", month: "short", day: "numeric" });
  }

  function renderHistory() {
    const list = $("history-list");
    if (!list) return;
    const count = $("history-count");
    if (count) count.textContent = String(S.historyTotal || (S.history || []).length || 0);
    const filterEl = $("history-filter");
    const filter = (filterEl && filterEl.value ? filterEl.value : "").trim().toLowerCase();
    const entries = (S.history || []).filter(function (entry) {
      if (!filter) return true;
      return (entry.title || "").toLowerCase().indexOf(filter) !== -1 || (entry.url || "").toLowerCase().indexOf(filter) !== -1;
    });
    if (!entries.length) {
      list.innerHTML = '<div class="empty-state">' +
        (filter
          ? "No history entries match “" + esc(filter) + "”."
          : "No browsing history yet. Visit a page in a normal tab and it will appear here; private tabs are never recorded.") +
        "</div>";
      return;
    }
    let html = "";
    let lastDay = "";
    entries.forEach(function (entry) {
      const day = dayLabel(entry.visitedAt);
      if (day !== lastDay) {
        html += '<div class="history-group">' + esc(day) + "</div>";
        lastDay = day;
      }
      const host = hostOf(entry.url);
      html += '<div class="history-row" data-url="' + esc(entry.url) + '">' +
        '<button class="history-main" type="button" data-history-open="1" title="Open ' + esc(entry.url) + '">' +
          '<div class="history-title">' + esc(entry.title || host || entry.url) + "</div>" +
          '<div class="history-meta">' + esc(host || entry.url) + ' · <span class="time">' + esc(fmtTime(entry.visitedAt)) + "</span> · " + esc(entry.url) + "</div>" +
        "</button>" +
        '<div class="history-actions">' +
          '<button class="icon-btn" type="button" data-history-new="1" title="Open in a new tab" aria-label="Open in a new tab">↗</button>' +
          '<button class="icon-btn del" type="button" data-history-delete="1" title="Remove from history" aria-label="Remove from history">×</button>' +
        "</div></div>";
    });
    list.innerHTML = html;
  }

  const historyList = $("history-list");
  if (historyList) historyList.addEventListener("click", function (event) {
    const btn = event.target.closest("button");
    if (!btn) return;
    const row = btn.closest(".history-row");
    if (!row) return;
    const url = row.dataset.url;
    if (btn.hasAttribute("data-history-open")) {
      post({ action: "history-open", url: url });
    } else if (btn.hasAttribute("data-history-new")) {
      post({ action: "history-open-new", url: url });
    } else if (btn.hasAttribute("data-history-delete")) {
      S.history = (S.history || []).filter(function (entry) { return entry.url !== url; });
      if (S.historyTotal > 0) S.historyTotal -= 1;
      post({ action: "history-delete", url: url });
      renderHistory();
      toast("Removed from history");
    }
  });

  const historyFilter = $("history-filter");
  if (historyFilter) historyFilter.addEventListener("input", renderHistory);

  // -------------------------------------------------------- two-click actions
  function disarm(btn) {
    if (btn.dataset.armed !== "1") return;
    btn.dataset.armed = "";
    btn.classList.remove("armed");
    if (btn.dataset.label) btn.textContent = btn.dataset.label;
    clearTimeout(btn.__gloamArmTimer);
  }

  function arm(btn, label, run) {
    if (btn.dataset.armed === "1") {
      disarm(btn);
      run();
      return;
    }
    btn.dataset.armed = "1";
    btn.dataset.label = btn.textContent;
    btn.textContent = label;
    btn.classList.add("armed");
    clearTimeout(btn.__gloamArmTimer);
    btn.__gloamArmTimer = setTimeout(function () { disarm(btn); }, 4000);
  }

  const historyClear = $("history-clear");
  if (historyClear) historyClear.addEventListener("click", function () {
    arm(historyClear, "Click again to clear all history", function () {
      S.history = [];
      S.historyTotal = 0;
      post({ action: "history-clear" });
      renderHistory();
      toast("Browsing history cleared");
    });
  });

  const clearBrowsing = $("clear-browsing");
  if (clearBrowsing) clearBrowsing.addEventListener("click", function () {
    arm(clearBrowsing, "Click again to clear browsing data", function () {
      S.history = [];
      S.historyTotal = 0;
      post({ action: "clear-browsing-data" });
      renderHistory();
      toast("Clearing history, cookies and cache…");
    });
  });

  const RESET_TEXT = {
    preferences: "Click again to reset preferences",
    bookmarks: "Click again to restore defaults",
    history: "Click again to clear history",
    all: "Click again to reset everything"
  };

  document.querySelectorAll("[data-reset]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      const kind = btn.dataset.reset;
      arm(btn, RESET_TEXT[kind] || "Click again to confirm", function () {
        if (kind === "preferences") { post({ action: "reset-preferences" }); toast("Preferences reset to defaults"); }
        else if (kind === "bookmarks") { post({ action: "restore-bookmarks" }); toast("Default bookmarks restored"); }
        else if (kind === "history") { S.history = []; S.historyTotal = 0; post({ action: "history-clear" }); renderHistory(); toast("Browsing history cleared"); }
        else if (kind === "all") {
          S.history = []; S.historyTotal = 0;
          post({ action: "reset-all" });
          renderHistory();
          toast("Gloam reset to first-run state");
        }
      });
    });
  });

  // ------------------------------------------------------------------ updates
  function nextVersionHint() {
    const c = (S.version || "1.4.0").split(".").map(function (n) { return parseInt(n, 10) || 0; });
    return c[0] + "." + (c[1] + 1) + ".0";
  }

  function fmtReleaseDate(value) {
    if (!value) return "";
    try {
      const d = new Date(value);
      if (isNaN(d.getTime())) return "";
      return d.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" });
    } catch (_) { return ""; }
  }

  function fmtBytes(bytes) {
    const n = Number(bytes) || 0;
    if (n >= 1048576) return (n / 1048576).toFixed(1) + " MB";
    if (n >= 1024) return Math.round(n / 1024) + " KB";
    return n + " B";
  }

  function fmtChecked(ts) {
    if (!ts) return "";
    try {
      return new Date(ts * 1000).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" });
    } catch (_) { return ""; }
  }

  function downloadProgressText(dl, latest) {
    const pct = Math.max(0, Math.min(100, Number(dl.percent) || 0));
    let text = "Downloading " + (dl.fileName || (latest && latest.assetName) || "installer") + " · " + pct + "%";
    if (dl.total) text += " (" + fmtBytes(dl.received) + " of " + fmtBytes(dl.total) + ")";
    return text;
  }

  function renderUpdateRelease(u) {
    const wrap = $("update-release");
    if (!wrap) return;
    const historyBlock = $("update-history-block");
    const historyList = $("update-history");
    const latest = u.latest;
    if (!latest || u.status !== "done") {
      wrap.innerHTML = "";
      updateReleaseSig = "";
      if (historyBlock) historyBlock.hidden = true;
      if (historyList) historyList.innerHTML = "";
      updateHistorySig = "";
      return;
    }
    const dl = u.download || {};
    const state = dl.state || "idle";
    const tag = latest.tag || latest.version || "latest";
    const notes = String(latest.notes || "").trim();
    const sig = [tag, latest.name || "", latest.publishedAt || "",
      latest.hasInstaller ? 1 : 0, latest.assetName || "", state, dl.error || "",
      dl.fileName || "", u.dismissed ? 1 : 0, notes].join("\u0001");
    if (sig !== updateReleaseSig) {
      updateReleaseSig = sig;
      let html = '<div class="update-card idle update-release-card">';
      html += '<div class="release-head"><strong>' + esc(latest.name || tag) + "</strong>" +
        '<span class="hint">' + esc(tag) + (fmtReleaseDate(latest.publishedAt) ? " · " + esc(fmtReleaseDate(latest.publishedAt)) : "") + "</span></div>";
      if (notes) html += '<div class="release-notes-label">What’s new</div><pre class="release-notes">' + esc(notes) + "</pre>";
      if (state === "error" && dl.error) html += '<div class="hint warn update-error">' + esc(dl.error) + "</div>";
      if (u.available && !latest.hasInstaller) {
        html += '<div class="hint update-error">This release does not include a Windows installer (.exe) asset, so Gloam cannot install it automatically.</div>';
      }
      html += '<div class="release-actions">';
      if (u.available && latest.hasInstaller) {
        if (state === "downloading") {
          const pct = Math.max(0, Math.min(100, Number(dl.percent) || 0));
          html += '<div class="update-progress" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="' + pct + '"><span style="width:' + pct + '%"></span></div>' +
            '<span class="hint" id="update-progress-text">' + esc(downloadProgressText(dl, latest)) + "</span>" +
            '<button class="btn" type="button" data-update-action="cancel">Cancel</button>';
        } else if (state === "installing") {
          html += '<span class="hint ok">Installing ' + esc(tag) + " — Gloam will restart automatically…</span>";
        } else if (state === "downloaded") {
          html += '<button class="btn primary" type="button" data-update-action="install">Install update</button>' +
            '<span class="hint ok">Downloaded and verified. Gloam restarts when installed.</span>';
        } else {
          html += '<button class="btn primary" type="button" data-update-action="download-install">Download &amp; install</button>' +
            '<button class="btn" type="button" data-update-action="download">Download only</button>';
        }
      }
      if (u.available && u.dismissed && state !== "installing") {
        html += '<button class="btn ghost" type="button" data-update-action="undismiss">Show update on new tab</button>';
      }
      html += "</div></div>";
      wrap.innerHTML = html;
    } else if (state === "downloading") {
      const pct = Math.max(0, Math.min(100, Number(dl.percent) || 0));
      const bar = wrap.querySelector(".update-progress > span");
      if (bar) bar.style.width = pct + "%";
      const progress = wrap.querySelector(".update-progress");
      if (progress) progress.setAttribute("aria-valuenow", String(pct));
      const text = $("update-progress-text");
      if (text) text.textContent = downloadProgressText(dl, latest);
    }

    const history = Array.isArray(u.history) ? u.history : [];
    const historySig = history.map(function (r) { return [r.tag, r.name, r.publishedAt].join("|"); }).join("\u0001");
    if (historyBlock && historyList) {
      if (history.length) {
        historyBlock.hidden = false;
        if (historySig !== updateHistorySig) {
          updateHistorySig = historySig;
          historyList.innerHTML = history.map(function (r) {
            const d = fmtReleaseDate(r.publishedAt);
            return '<div class="release-item"><span class="tag">' + esc(r.tag || r.name || "release") + '</span><span class="meta">' + esc(r.name || "") + (d ? " · " + esc(d) : "") + "</span></div>";
          }).join("");
        }
      } else {
        historyBlock.hidden = true;
        historyList.innerHTML = "";
        updateHistorySig = "";
      }
    }
  }

  function renderUpdates() {
    const card = $("update-status");
    if (!card) return;
    const u = S.update || {};
    const dl = u.download || {};
    const checkBtn = $("update-check");
    const busy = u.status === "checking" || dl.state === "downloading" || dl.state === "installing";
    if (checkBtn) checkBtn.disabled = busy;
    renderUpdateRelease(u);

    if (u.status === "checking") {
      card.className = "update-card loading";
      card.textContent = "Checking for updates…";
      return;
    }
    if (u.status === "error") {
      card.className = "update-card error";
      card.textContent = u.error || "Could not check for updates. Try again later.";
      return;
    }
    if (u.status !== "done") {
      card.className = "update-card idle";
      card.textContent = u.autoCheck
        ? "Gloam checks for updates automatically when it starts. Press “Check for updates” to check now."
        : "Automatic update checks are off. Press “Check for updates” to look for a newer release.";
      return;
    }
    const latest = u.latest;
    if (!latest) {
      card.className = "update-card idle";
      card.textContent = "No published updates found yet. Press “Check for updates” to try again.";
      return;
    }
    const cur = u.current || S.version || "0.0.0";
    const tag = latest.tag || latest.name || "latest";
    let tone = "ok";
    let text = "Latest public release: " + tag + ".";
    if (u.available) {
      tone = "available";
      if (dl.state === "downloading") {
        text = "Update available: " + tag + " — downloading " + (Number(dl.percent) || 0) + "% (" + fmtBytes(dl.received) + (dl.total ? " of " + fmtBytes(dl.total) : "") + ").";
      } else if (dl.state === "installing") {
        text = "Installing " + tag + " — Gloam will restart automatically.";
      } else if (dl.state === "downloaded") {
        text = "Update " + tag + " is downloaded and verified — you have v" + cur + ".";
      } else if (dl.state === "error") {
        text = "Update " + tag + " is available for v" + cur + ", but the download failed. See the details below.";
      } else {
        text = "Update available: " + tag + " — you have v" + cur + ". Download and install it here or from the new-tab page.";
      }
    } else if (u.relation === "same") {
      text = "Gloam is up to date (v" + cur + "). Latest public release: " + tag + ".";
    } else if (u.relation === "older") {
      text = "You are running v" + cur + ", newer than the latest public release (" + tag + ").";
    } else if (u.relation === "unknown") {
      text = "Latest public release is " + tag + " — you have v" + cur + ".";
    }
    const checked = fmtChecked(u.checkedAt);
    if (checked) text += " Last checked " + checked + ".";
    card.className = "update-card " + tone;
    card.textContent = text;
  }

  const updateCheck = $("update-check");
  if (updateCheck) updateCheck.addEventListener("click", function () {
    post({ action: "check-updates" });
  });

  const updateRelease = $("update-release");
  if (updateRelease) updateRelease.addEventListener("click", function (event) {
    const btn = event.target.closest("[data-update-action]");
    if (!btn) return;
    const u = S.update || {};
    const latest = u.latest || {};
    const action = btn.dataset.updateAction;
    if (action === "download-install") post({ action: "update-download", install: true });
    else if (action === "download") post({ action: "update-download", install: false });
    else if (action === "install") post({ action: "update-install" });
    else if (action === "cancel") post({ action: "update-cancel-download" });
    else if (action === "undismiss") post({ action: "update-undismiss" });
  });

  // --------------------------------------------------------------------- nav
  function setActiveNav(id) {
    currentSection = id;
    document.querySelectorAll("[data-jump]").forEach(function (btn) {
      btn.classList.toggle("active", btn.dataset.jump === id);
    });
  }

  function updateActiveNav() {
    const panels = Array.prototype.slice.call(document.querySelectorAll(".panel[data-section]"));
    if (!panels.length) return;
    let active = panels[0].id;
    for (let i = 0; i < panels.length; i++) {
      const top = panels[i].getBoundingClientRect().top;
      if (top <= 140) active = panels[i].id; else break;
    }
    setActiveNav(active);
  }

  document.querySelectorAll("[data-jump]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      const target = $(btn.dataset.jump);
      if (!target) return;
      setActiveNav(btn.dataset.jump);
      target.scrollIntoView({ behavior: "smooth", block: "start" });
    });
  });
  window.addEventListener("scroll", updateActiveNav, { passive: true });

  // ------------------------------------------------------------------- common
  function renderAll() {
    applyTheme();
    renderThemes();
    renderToggles();
    renderWidgetToggles();
    renderEngines();
    renderCustomBangs();
    renderInputs();
    renderStats();
    renderHistory();
    renderSync();
    renderVault();
    renderUpdates();
  }

  document.querySelectorAll("[data-open-page]").forEach(function (btn) {
    btn.addEventListener("click", function () { post({ action: "open-page", value: btn.dataset.openPage }); });
  });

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

  renderAll();
  renderUpdates();
  updateActiveNav();

  const focus = String(S.focus || "").trim();
  if (focus) {
    const target = $(focus);
    if (target) {
      setTimeout(function () {
        target.scrollIntoView({ block: "start" });
        setActiveNav(focus);
      }, 60);
    }
  }
})();
