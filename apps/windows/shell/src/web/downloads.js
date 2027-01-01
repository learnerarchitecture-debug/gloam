(function () {
  "use strict";

  const S = window.GLOAM || {};
  const list = document.getElementById("dl-list");
  const summary = document.getElementById("dl-summary");
  const openFolder = document.getElementById("dl-open-folder");
  const clearFinished = document.getElementById("dl-clear-finished");

  function post(msg) {
    try {
      if (window.chrome && window.chrome.webview) {
        window.chrome.webview.postMessage(JSON.stringify(msg));
      }
    } catch (_) {}
  }

  function esc(value) {
    return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
    });
  }

  function fmtBytes(bytes) {
    const n = Number(bytes) || 0;
    if (n <= 0) return "0 B";
    if (n < 1024) return n + " B";
    const kb = n / 1024;
    if (kb < 1024) return (kb < 10 ? kb.toFixed(1) : Math.round(kb)) + " KB";
    const mb = kb / 1024;
    if (mb < 1024) return mb.toFixed(mb < 10 ? 2 : 1) + " MB";
    const gb = mb / 1024;
    return gb.toFixed(gb < 10 ? 2 : 1) + " GB";
  }

  function fmtSpeed(bytesPerSecond) {
    const n = Number(bytesPerSecond) || 0;
    if (n <= 0) return "";
    return fmtBytes(n) + "/s";
  }

  function fmtEta(seconds) {
    const s = Number(seconds) || 0;
    if (s <= 0) return "";
    if (s < 60) return Math.round(s) + "s";
    if (s < 3600) {
      const m = Math.floor(s / 60);
      const rem = Math.round(s % 60);
      return m + "m " + rem + "s";
    }
    const h = Math.floor(s / 3600);
    const m = Math.round((s % 3600) / 60);
    return h + "h " + m + "m";
  }

  function statusLabel(status) {
    switch (status) {
      case "running": return "Downloading";
      case "queued": return "Queued";
      case "paused": return "Paused";
      case "done": return "Done";
      case "failed": return "Failed";
      default: return String(status || "Unknown");
    }
  }

  function actionButton(action, label, id, extraClass) {
    return '<button type="button" class="dl-btn ' + (extraClass || "") +
      '" data-dl-action="' + esc(action) + '" data-id="' + esc(id) + '">' + esc(label) + "</button>";
  }

  function riskBadge(d) {
    const risk = String(d.risk || "safe");
    if (risk === "dangerous") {
      return '<span class="dl-risk dangerous" title="Executable, script or installer file type">' +
        "&#9888; Dangerous</span>";
    }
    if (risk === "caution") {
      return '<span class="dl-risk caution" title="Archive or macro document">' +
        "&#9888; Caution</span>";
    }
    return "";
  }

  function riskNote(d) {
    const risk = String(d.risk || "safe");
    if (risk === "dangerous" && d.doubleExtension) {
      return '<div class="dl-risk-note dangerous">&#9888; This file has two extensions ' +
        '(like .pdf.exe) — a common malware disguise. Only keep it if you trust the source.</div>';
    }
    if (risk === "dangerous") {
      return '<div class="dl-risk-note dangerous">&#9888; Executable, script or installer files ' +
        'can run code and harm your device. Only keep files from sources you trust.</div>';
    }
    if (risk === "caution") {
      return '<div class="dl-risk-note caution">&#9888; Archives and macro documents can carry ' +
        'anything. Scan the contents before opening.</div>';
    }
    return "";
  }

  function hostOf(url) {
    try {
      const text = String(url || "");
      if (!text) return "";
      const match = text.match(/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\/([^\/?#]+)/);
      if (!match) return "";
      const authority = match[1].split("@").pop() || "";
      if (authority.startsWith("[")) {
        const end = authority.indexOf("]");
        return (end > 0 ? authority.slice(1, end) : authority).toLowerCase();
      }
      return authority.split(":")[0].toLowerCase();
    } catch (_) {
      return "";
    }
  }

  function sourceRow(label, host, pageTitle, url) {
    const displayHost = host || hostOf(url) || "unknown source";
    const title = pageTitle
      ? '<b>' + esc(pageTitle) + "</b>"
      : "<b>" + esc(displayHost) + "</b>";
    const urlLine = url ? '<div class="url">' + esc(url) + "</div>" : "";
    return '<div class="label">' + esc(label) + '</div><div class="value">' + title + urlLine + "</div>";
  }

  function row(d) {
    const status = String(d.status || "");
    const total = Number(d.total) || 0;
    const received = Number(d.received) || 0;
    let pct = Number(d.percent);
    if (!isFinite(pct)) {
      pct = total > 0 ? Math.min(100, Math.floor((received * 100) / total)) : 0;
    }
    pct = Math.max(0, Math.min(100, Math.round(pct)));
    const running = status === "running" || status === "queued";
    const showPct = total > 0 || status === "done" || status === "running";

    const metrics = [];
    if (total > 0) {
      metrics.push("<span><strong>" + esc(fmtBytes(received)) + "</strong> of " + esc(fmtBytes(total)) + "</span>");
    } else if (received > 0) {
      metrics.push("<span><strong>" + esc(fmtBytes(received)) + "</strong> downloaded</span>");
    } else {
      metrics.push("<span>Starting…</span>");
    }
    if (status === "running" && Number(d.speed) > 0) {
      metrics.push("<span class=\"dot\"></span><span><strong>" + esc(fmtSpeed(d.speed)) + "</strong></span>");
    }
    if (status === "running" && Number(d.etaSeconds) > 0) {
      metrics.push("<span class=\"dot\"></span><span>" + esc(fmtEta(d.etaSeconds)) + " left</span>");
    }
    if (status === "running" && Number(d.connections) > 1) {
      metrics.push("<span class=\"dot\"></span><span>" + esc(Number(d.connections)) + " connections</span>");
    }
    if (status === "paused") {
      metrics.push("<span class=\"dot\"></span><span>Resume to continue</span>");
    }

    const sourceUrl = d.pageUrl || d.url || "";
    const sourceHost = d.sourceHost || hostOf(sourceUrl) || "unknown source";
    let detail = "";
    detail += sourceRow(d.pageUrl ? "From page" : "Source", sourceHost, d.pageTitle, sourceUrl);
    if (d.pageUrl && d.url && d.pageUrl !== d.url) {
      detail += sourceRow("File URL", d.host || hostOf(d.url), "", d.url);
    }
    if (d.folder) {
      detail += '<div class="label">Saved to</div><div class="value">' + esc(d.path || d.folder) + "</div>";
    }

    let actions = "";
    if (status === "running" || status === "queued") {
      actions += actionButton("pause", "Pause", d.id);
      actions += actionButton("cancel", "Cancel", d.id, "danger");
    } else if (status === "paused") {
      actions += actionButton("resume", "Resume", d.id, "primary");
      actions += actionButton("cancel", "Cancel", d.id, "danger");
    } else if (status === "done") {
      actions += actionButton("open", "Open file", d.id, "primary");
      actions += actionButton("folder", "Show in folder", d.id);
      actions += actionButton("remove", "Remove from list", d.id, "danger");
    } else if (status === "failed") {
      actions += actionButton("resume", "Retry", d.id, "primary");
      actions += actionButton("remove", "Remove from list", d.id, "danger");
    }

    const error = status === "failed" && d.error
      ? '<div class="dl-error">' + esc(d.error) + "</div>"
      : "";
    const risk = riskNote(d);

    return '<article class="dl-card ' + esc(status) + '" data-id="' + esc(d.id) + '">' +
      '<div class="dl-top">' +
        '<div class="dl-glyph" aria-hidden="true">' + (status === "done" ? "✓" : status === "failed" ? "!" : "↓") + "</div>" +
        '<div class="dl-heading">' +
          '<div class="dl-name">' + esc(d.fileName || "download") + "</div>" +
          '<div class="dl-statusline"><span class="dl-badge ' + esc(status) + '">' +
            esc(statusLabel(status)) + (running && pct > 0 ? " · " + esc(pct) + "%" : "") +
          "</span>" + riskBadge(d) + "</div>" +
        "</div>" +
        '<div class="dl-pct">' + (showPct ? esc(pct) + "%" : "") + "</div>" +
      "</div>" +
      '<div class="dl-bar" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="' +
        esc(pct) + '"><span style="width:' + esc(pct) + '%"></span></div>' +
      '<div class="dl-metrics">' + metrics.join("") + "</div>" +
      '<div class="dl-detail">' + detail + "</div>" +
      risk +
      error +
      '<div class="dl-actions">' + actions + "</div>" +
      "</article>";
  }

  function render() {
    const items = Array.isArray(S.downloads) ? S.downloads : [];
    let active = 0;
    let done = 0;
    let failed = 0;
    let speed = 0;
    items.forEach(function (d) {
      if (d.status === "running" || d.status === "queued") {
        active += 1;
        speed += Number(d.speed) || 0;
      } else if (d.status === "done") {
        done += 1;
      } else if (d.status === "failed") {
        failed += 1;
      }
    });

    const parts = [];
    parts.push(active > 0 ? active + " active" : "No active downloads");
    if (active > 0 && speed > 0) parts.push(fmtSpeed(speed));
    if (done > 0) parts.push(done + " completed");
    if (failed > 0) parts.push(failed + " failed");
    if (summary) summary.textContent = parts.join(" · ");

    if (clearFinished) {
      clearFinished.disabled = !(done > 0 || failed > 0);
      clearFinished.style.opacity = clearFinished.disabled ? ".5" : "1";
    }

    if (!list) return;
    if (S.private) {
      list.innerHTML = '<div class="dl-empty"><strong>Private downloads stay private</strong>' +
        "<span>Downloads started in private tabs are never recorded, listed or synced. Open the Downloads page in a normal tab to see saved files.</span></div>";
      return;
    }
    if (!items.length) {
      list.innerHTML = '<div class="dl-empty"><strong>No downloads yet</strong>' +
        "<span>When you download a file in a normal tab, Gloam fetches it locally with parallel connections when the server allows it, blocks ads on the page, and shows its live progress and source here.</span></div>";
      return;
    }
    list.innerHTML = items.map(row).join("");
  }

  if (list) {
    list.addEventListener("click", function (event) {
      const target = event.target;
      if (!target || !target.closest) return;
      const btn = target.closest("[data-dl-action]");
      if (!btn) return;
      const action = btn.getAttribute("data-dl-action");
      const id = Number(btn.getAttribute("data-id"));
      post({ action: "download-" + action, id: id });
    });
  }

  if (openFolder) {
    openFolder.addEventListener("click", function () {
      post({ action: "download-folder" });
    });
  }
  if (clearFinished) {
    clearFinished.addEventListener("click", function () {
      post({ action: "download-clear" });
    });
  }

  document.querySelectorAll("[data-open-page]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      post({ action: "open-page", value: btn.dataset.openPage });
    });
  });

  window.gloamSetConfig = function (next) {
    Object.assign(S, next || {});
    render();
  };

  if (window.chrome && window.chrome.webview) {
    window.chrome.webview.addEventListener("message", function (event) {
      const data = event.data;
      if (data && data.type === "gloam-config") {
        window.gloamSetConfig(data.config || {});
      }
    });
  }

  render();
})();
