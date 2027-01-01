package app.gloam.browser

import org.json.JSONObject

/**
 * WebView-side scripts and documents for the v1.4 feature set: readable
 * article extraction, element picker, media sniffer and the live Reader view
 * with typography controls, TTS and highlighting.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object FeatureWeb {

    /** Extract the main article as a JSON string (title, byline, excerpt, content, wordCount). */
    const val EXTRACT_JS = """
(function () {
  try {
    function txt(el) { return ((el && el.innerText) || '').replace(/\u00a0/g, ' '); }
    var best = null, bestScore = 0;
    var nodes = document.querySelectorAll('article, main, [role="main"], section, div');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var raw = txt(el).trim();
      if (raw.length < 300) continue;
      var links = el.querySelectorAll('a').length;
      var score = raw.length / (links + 1);
      if (score > bestScore) { bestScore = score; best = el; }
    }
    var root = best || document.body;
    var paras = txt(root).split(/\n+/).map(function (p) {
      return p.replace(/\s+/g, ' ').trim();
    }).filter(function (p) { return p.length > 30; });
    if (!paras.length) {
      var whole = txt(document.body).replace(/\s+/g, ' ').trim();
      if (whole) paras = [whole.slice(0, 24000)];
    }
    var title = (document.title || '').trim();
    if (!title) {
      var h1 = document.querySelector('article h1, main h1, h1');
      if (h1) title = (h1.innerText || '').trim();
    }
    var byline = '';
    var meta = document.querySelector('meta[name="author"], meta[property="article:author"], meta[name="byl"], meta[property="og:site_name"]');
    if (meta && meta.content) byline = String(meta.content).trim().slice(0, 160);
    var content = paras.join('\n').slice(0, 240000);
    var words = content.split(/\s+/).filter(Boolean).length;
    return JSON.stringify({
      title: title.slice(0, 240),
      byline: byline,
      excerpt: (paras[0] || '').slice(0, 300),
      content: content,
      wordCount: words
    });
  } catch (e) {
    return JSON.stringify({ title: document.title || '', byline: '', excerpt: '', content: '', wordCount: 0 });
  }
})();
"""

    /** Element picker: highlight on touch, hide on tap, report the CSS selector to Gloam. */
    const val ZAPPER_JS = """
(function () {
  if (window.__gloamZapperActive) { try { window.__gloamZapperCleanup(); } catch (e) {} }
  window.__gloamZapperActive = true;
  var last = null;
  var banner = document.createElement('div');
  banner.id = '__gloam_zapper_banner';
  banner.style.cssText = 'position:fixed;left:12px;right:12px;bottom:16px;z-index:2147483647;display:flex;align-items:center;gap:10px;padding:10px 12px;border-radius:14px;background:#0F1620;color:#E8EDF3;font:600 13px system-ui,sans-serif;border:1px solid #33465E;box-shadow:0 14px 34px rgba(0,0,0,.5)';
  var label = document.createElement('span');
  label.textContent = 'Tap an element to hide it';
  label.style.cssText = 'flex:1;min-width:0';
  var cancel = document.createElement('button');
  cancel.type = 'button';
  cancel.textContent = 'Cancel';
  cancel.style.cssText = 'border:1px solid #33465E;background:#151F2C;color:#5BA8FF;border-radius:999px;padding:7px 12px;font:700 12px system-ui,sans-serif';
  banner.appendChild(label);
  banner.appendChild(cancel);
  function mark(el) {
    try {
      if (last && last.style) { last.style.outline = last.__gloamPrevOutline || ''; last.style.outlineOffset = last.__gloamPrevOffset || ''; }
    } catch (e) {}
    last = el && el.nodeType === 1 ? el : null;
    if (last && last !== banner && last !== document.body && last !== document.documentElement) {
      last.__gloamPrevOutline = last.style.outline;
      last.__gloamPrevOffset = last.style.outlineOffset;
      last.style.outline = '2px solid #5BA8FF';
      last.style.outlineOffset = '-2px';
    }
  }
  function selectorFor(el) {
    var parts = [];
    var node = el;
    while (node && node.nodeType === 1 && node !== document.documentElement) {
      var tag = node.tagName.toLowerCase();
      if (node.id) {
        var safeId = String(node.id).replace(/[^A-Za-z0-9_-]/g, '$&');
        parts.unshift(tag + '#' + safeId);
        break;
      }
      var idx = 1;
      var sib = node;
      while ((sib = sib.previousElementSibling)) {
        if (sib.tagName === node.tagName) idx++;
      }
      parts.unshift(tag + ':nth-of-type(' + idx + ')');
      node = node.parentElement;
    }
    return parts.join(' > ');
  }
  function onMove(ev) {
    var t = ev.target;
    if (t === banner || (banner.contains && banner.contains(t))) return;
    mark(t);
  }
  function onClick(ev) {
    var t = ev.target;
    if (t === banner || (banner.contains && banner.contains(t))) return;
    ev.preventDefault();
    ev.stopPropagation();
    ev.stopImmediatePropagation();
    var el = t && t.nodeType === 1 ? t : null;
    if (!el || el === document.body || el === document.documentElement) return;
    var sel = selectorFor(el);
    try { el.style.setProperty('display', 'none', 'important'); } catch (e) {}
    cleanup();
    try { if (window.__GloamZapper) window.__GloamZapper.pick(sel); } catch (e) {}
  }
  function onCancel(ev) {
    ev.preventDefault();
    ev.stopPropagation();
    ev.stopImmediatePropagation();
    cleanup();
    try { if (window.__GloamZapper) window.__GloamZapper.cancel(); } catch (e) {}
  }
  function cleanup() {
    try { mark(null); } catch (e) {}
    try { banner.remove(); } catch (e) {}
    try { document.removeEventListener('touchstart', onMove, true); } catch (e) {}
    try { document.removeEventListener('mouseover', onMove, true); } catch (e) {}
    try { document.removeEventListener('click', onClick, true); } catch (e) {}
    try { cancel.removeEventListener('click', onCancel, true); } catch (e) {}
    window.__gloamZapperActive = false;
    window.__gloamZapperCleanup = null;
  }
  window.__gloamZapperCleanup = cleanup;
  cancel.addEventListener('click', onCancel, true);
  document.addEventListener('touchstart', onMove, true);
  document.addEventListener('mouseover', onMove, true);
  document.addEventListener('click', onClick, true);
  try { (document.body || document.documentElement).appendChild(banner); } catch (e) {}
})();
"""

    /** Scan the page for video/audio/media URLs and return a JSON array string. */
    const val MEDIA_JS = """
(function () {
  try {
    var out = [], seen = {};
    var re = /\.(mp4|m3u8|webm|mov|mkv|mp3|m4a|ogg|wav|flac|aac|opus|ts)(\?|#|$)/i;
    function kindOf(u) {
      if (/\.(mp3|m4a|ogg|wav|flac|aac|opus)(\?|#|$)/i.test(u)) return 'audio';
      if (/\.(mp4|m3u8|webm|mov|mkv|ts)(\?|#|$)/i.test(u)) return 'video';
      return 'media';
    }
    function add(u, kind) {
      try {
        if (!u) return;
        var a = new URL(u, document.baseURI);
        if (a.protocol !== 'http:' && a.protocol !== 'https:') return;
        var href = a.href;
        if (seen[href]) return;
        if (!kind && !re.test(href)) return;
        seen[href] = 1;
        out.push({ url: href, kind: kind || kindOf(href) });
      } catch (e) {}
    }
    var nodes = document.querySelectorAll('video, audio, source');
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      add(n.currentSrc || n.src || '', '');
      var tag = (n.tagName || '').toLowerCase();
      if (tag === 'video') add('', ''); else if (tag === 'audio') {}
    }
    var vids = document.querySelectorAll('video');
    for (var v = 0; v < vids.length; v++) {
      var srcs = v.querySelectorAll('source');
      for (var s = 0; s < srcs.length; s++) add(srcs[s].src || '', 'video');
    }
    var auds = document.querySelectorAll('audio');
    for (var a = 0; a < auds.length; a++) {
      var asrcs = a.querySelectorAll('source');
      for (var b = 0; b < asrcs.length; b++) add(asrcs[b].src || '', 'audio');
    }
    var links = document.querySelectorAll('a[href]');
    for (var l = 0; l < links.length; l++) {
      var href = links[l].href || '';
      if (re.test(href)) add(href, '');
    }
    try {
      var entries = performance.getEntriesByType('resource') || [];
      for (var r = 0; r < entries.length; r++) {
        var e = entries[r];
        if (e.initiatorType === 'video' || e.initiatorType === 'audio') add(e.name, e.initiatorType);
        else if (re.test(e.name || '')) add(e.name, '');
      }
    } catch (e) {}
    return JSON.stringify(out.slice(0, 80));
  } catch (e) { return '[]'; }
})();
"""

    fun quote(value: String): String = JSONObject.quote(value)

    fun fontLabel(cfg: ReaderConfig): String = when (cfg.font) {
        "sans" -> "Sans"
        "mono" -> "Mono"
        else -> "Serif"
    }

    fun themeLabel(cfg: ReaderConfig): String = when (cfg.theme) {
        "paper" -> "Paper"
        "sepia" -> "Sepia"
        "slate" -> "Slate"
        else -> "Night"
    }

    fun speedLabel(cfg: ReaderConfig): String {
        val value = cfg.ttsSpeed
        return if (value == value.toInt().toFloat()) "${value.toInt()}\u00D7" else "${value}\u00D7"
    }

    private fun boldCondensed(value: String): String =
        if (value == "sans") "Sans" else if (value == "mono") "Mono" else "Serif"

    /** Complete stylesheet for the live reader view, driven by [ReaderConfig]. */
    fun readerCss(cfg: ReaderConfig): String = buildString(2400) {
        append(":root{")
        append(cfg.cssVars())
        append("}")
        append("*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}")
        append("html{scroll-behavior:smooth}")
        append("body{margin:0;background:var(--bg);color:var(--fg);font-family:var(--font);-webkit-font-smoothing:antialiased;overflow-wrap:anywhere}")
        append("#rbar{position:fixed;top:0;left:0;right:0;z-index:10;display:flex;gap:6px;align-items:center;padding:8px 10px;background:var(--bg);border-bottom:1px solid var(--line);overflow-x:auto;white-space:nowrap;scrollbar-width:none}")
        append("#rbar::-webkit-scrollbar{display:none}")
        append(".rbtn{flex:0 0 auto;border:1px solid var(--line);background:var(--panel);color:var(--fg);border-radius:999px;padding:7px 11px;min-height:34px;font:600 11.5px -apple-system,'Segoe UI',Roboto,sans-serif;line-height:1.2}")
        append(".rbtn:active,.rbtn.on{border-color:var(--accent);color:var(--accent)}")
        append(".rprimary{color:var(--accent);border-color:var(--accent)}")
        append("main{max-width:720px;margin:0 auto;padding:72px 20px 84px}")
        append(".kicker{font-family:ui-monospace,Menlo,Consolas,monospace;font-size:10.5px;font-weight:700;letter-spacing:.14em;text-transform:uppercase;color:var(--accent)}")
        append("h1{font-size:clamp(25px,7vw,34px);line-height:1.18;letter-spacing:-.025em;margin:12px 0 10px}")
        append(".meta{color:var(--muted);font-size:12.5px;line-height:1.5;margin-bottom:24px}")
        append("article p{font-size:var(--size);line-height:1.78;margin:0 0 1.2em}")
        append("article p::selection{background:rgba(91,168,255,.35)}")
        append("hr{border:0;border-top:1px solid var(--line);margin:26px 0 16px}")
        append(".foot{color:var(--muted);font-size:11.5px;line-height:1.5}")
        append("@media print{#rbar{display:none}main{padding-top:20px}}")
    }

    /** Live reader document injected into the page (keeps the tab's original URL). */
    fun readerHtml(item: ReadingItem, cfg: ReaderConfig, private: Boolean): String {
        val title = ReaderPage.escape(item.title.ifBlank { ShieldDisplay.hostOf(item.url) })
        val meta = listOf(item.byline, ShieldDisplay.hostOf(item.url), "${item.wordCount} words")
            .filter { it.isNotBlank() }.joinToString(" · ")
        val paras = ReaderPage.paragraphs(item.content).joinToString("\n") { "<p>" + ReaderPage.escape(it) + "</p>" }
        val style = if (private) "display:none" else ""
        return buildString(item.content.length + 6000) {
            append("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\">")
            append("<title>$title</title><style id=\"reader-style\">")
            append(readerCss(cfg))
            append("</style></head><body>")
            append("<header id=\"rbar\">")
            append("<button class=\"rbtn rprimary\" type=\"button\" data-act=\"exit\">Done</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"smaller\">A\u2212</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"bigger\">A+</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"font\" id=\"rFont\">${fontLabel(cfg)}</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"theme\" id=\"rTheme\">${themeLabel(cfg)}</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"speed\" id=\"rSpeed\">${speedLabel(cfg)}</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"speak\" id=\"rSpeak\">Read aloud</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"highlight\" id=\"rHighlight\" style=\"$style\">Highlight</button>")
            append("<button class=\"rbtn\" type=\"button\" data-act=\"archive\" id=\"rArchive\" style=\"$style\">Save offline</button>")
            append("</header><main>")
            append("<div class=\"kicker\">Reader mode · Gloam</div>")
            append("<h1>$title</h1>")
            if (meta.isNotBlank()) append("<div class=\"meta\">${ReaderPage.escape(meta)}</div>")
            append("<article>$paras</article>")
            append("<hr><div class=\"foot\">Reader mode keeps the text, drops the noise. Typography, themes and read-aloud work offline on this device.</div>")
            append("</main><script>")
            append("(function(){")
            append("function send(a){try{if(window.GloamReader)GloamReader.action(a);}catch(e){}}")
            append("document.querySelectorAll('[data-act]').forEach(function(b){b.addEventListener('click',function(ev){ev.preventDefault();var a=b.getAttribute('data-act');if(a==='highlight'){var s='';try{s=String(window.getSelection()||'').trim();}catch(e){}try{if(window.GloamReader)GloamReader.highlight(s);}catch(e){}}else{send(a);}});});")
            append("window.__gloamReaderApply=function(css,font,theme,speed,canSave){var st=document.getElementById('reader-style');if(st)st.textContent=css;var f=document.getElementById('rFont');if(f)f.textContent=font;var t=document.getElementById('rTheme');if(t)t.textContent=theme;var sp=document.getElementById('rSpeed');if(sp)sp.textContent=speed;var ar=document.getElementById('rArchive');if(ar)ar.style.display=canSave?'':'none';var hi=document.getElementById('rHighlight');if(hi)hi.style.display=canSave?'':'none';};")
            append("window.__gloamReaderSpeak=function(on){var b=document.getElementById('rSpeak');if(b){b.textContent=on?'Stop reading':'Read aloud';if(on)b.classList.add('on');else b.classList.remove('on');}};")
            append("})();")
            append("</script></body></html>")
        }
    }

    /** JS that refreshes the live reader stylesheet + toolbar labels after a config change. */
    fun readerApplyJs(cfg: ReaderConfig, canSave: Boolean): String =
        "window.__gloamReaderApply && window.__gloamReaderApply(" +
            quote(readerCss(cfg)) + "," +
            quote(fontLabel(cfg)) + "," +
            quote(themeLabel(cfg)) + "," +
            quote(speedLabel(cfg)) + "," +
            (if (canSave) "true" else "false") + ");"
}
