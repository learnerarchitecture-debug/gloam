//! Password autofill bridge for Gloam on Windows.
//!
//! The page-side script (`PAGE_SCRIPT`) runs on normal tabs only (it is never
//! installed in private tabs) and shows a small Gloam chip when a password
//! form is present and the local vault has a matching login. Clicking the
//! chip asks the host for a fill; the host verifies the user with Windows
//! Hello (`UserConsentVerifier`) before anything leaves the vault, and only
//! the credential matching the current site's host is ever sent to the page.
//!
//! The host never trusts the page: the site host is always re-read from the
//! tab's own URL, private tabs are excluded, and prompts are rate-limited.
//!
//! Developed by Ayush Gupta — © 2026 Ayush Gupta

use std::sync::Mutex;

/// Message shown in the Windows Hello verification prompt.
pub const VERIFY_MESSAGE: &str = "Verify it's you to autofill your Gloam password";

/// A completed Windows Hello verification waiting to be applied on the UI
/// thread. Only ever carries the tab id, the host re-read at request time,
/// the (optional) username hint and the outcome key — never a password.
pub struct PendingVerification {
    pub tab_id: u64,
    pub host: String,
    pub username_hint: String,
    pub request_id: u64,
    pub outcome: String,
}

static RESULTS: Mutex<Vec<PendingVerification>> = Mutex::new(Vec::new());

/// Called from the Windows Hello worker thread; the UI thread drains the
/// queue after the wake-up message it posts.
pub fn push_result(result: PendingVerification) {
    if let Ok(mut queue) = RESULTS.lock() {
        queue.push(result);
    }
}

pub fn take_results() -> Vec<PendingVerification> {
    RESULTS.lock().map(|mut queue| std::mem::take(&mut *queue)).unwrap_or_default()
}

/// Latest Windows Hello availability key, set from the availability-check
/// worker thread and drained by the UI thread.
static HELLO_STATUS: Mutex<Option<String>> = Mutex::new(None);

pub fn push_hello_status(status: String) {
    if let Ok(mut slot) = HELLO_STATUS.lock() {
        *slot = Some(status);
    }
}

pub fn take_hello_status() -> Option<String> {
    HELLO_STATUS.lock().ok().and_then(|mut slot| slot.take())
}

/// Build the fill script for a verified credential. The username/password
/// are JSON-encoded by the caller, so quotes/newlines can never break out.
pub fn fill_script(username: &str, password: &str) -> String {
    let user_json = serde_json::to_string(username).unwrap_or_else(|_| "\"\"".into());
    let pass_json = serde_json::to_string(password).unwrap_or_else(|_| "\"\"".into());
    format!(
        r#"(function(){{try{{
var user={user_json};
var pass={pass_json};
function visible(el){{
  if(!el||el.disabled||el.readOnly)return false;
  var s=window.getComputedStyle?window.getComputedStyle(el):null;
  if(s&&(s.display==='none'||s.visibility==='hidden'))return false;
  var r=el.getBoundingClientRect?el.getBoundingClientRect():null;
  return !r||r.width>0||r.height>0;
}}
var fields=Array.prototype.slice.call(document.querySelectorAll('input[type="password"]')).filter(visible);
if(!fields.length)return;
var target=(document.activeElement&&document.activeElement.type==='password')?document.activeElement:fields[0];
var scope=target.form||document;
function setVal(el,val){{
  try{{
    var desc=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');
    if(desc&&desc.set)desc.set.call(el,val);else el.value=val;
  }}catch(e){{el.value=val;}}
  el.dispatchEvent(new Event('input',{{bubbles:true}}));
  el.dispatchEvent(new Event('change',{{bubbles:true}}));
}}
if(user){{
  var inputs=scope.querySelectorAll('input');
  for(var i=0;i<inputs.length;i++){{
    var el=inputs[i];
    var type=(el.getAttribute('type')||'text').toLowerCase();
    if(type!=='text'&&type!=='email'&&type!=='tel'&&type!=='url')continue;
    if(!visible(el))continue;
    setVal(el,user);
    break;
  }}
}}
setVal(target,pass);
target.focus();
}}catch(e){{}}}})();"#,
        user_json = user_json,
        pass_json = pass_json,
    )
}

/// The content script installed on normal tabs at document creation. It
/// never touches saved credentials itself: it only asks the host whether a
/// login exists for this site, shows a chip when one does, and triggers the
/// Windows Hello-gated fill flow. All host replies are validated by shape.
pub const PAGE_SCRIPT: &str = r#"(function () {
  if (window.__gloamAutofillLoaded) return;
  window.__gloamAutofillLoaded = true;
  if (window.top !== window) return;

  var meta = { available: false };
  var pendingRequest = null;
  var nextRequestId = 0;
  var chipHost = null;
  var chip = null;
  var statusTimer = 0;
  var lastQuery = 0;

  function visible(el) {
    if (!el || el.disabled || el.readOnly) return false;
    var s = window.getComputedStyle ? window.getComputedStyle(el) : null;
    if (s && (s.display === 'none' || s.visibility === 'hidden')) return false;
    var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
    return !r || r.width > 0 || r.height > 0;
  }

  function passwordField() {
    var list = document.querySelectorAll('input[type="password"]');
    for (var i = 0; i < list.length; i++) {
      if (visible(list[i])) return list[i];
    }
    return null;
  }

  function usernameHint(field) {
    var scope = field.form || document;
    var inputs = scope.querySelectorAll('input');
    for (var i = 0; i < inputs.length; i++) {
      var el = inputs[i];
      var type = (el.getAttribute('type') || 'text').toLowerCase();
      if (type !== 'text' && type !== 'email' && type !== 'tel' && type !== 'url') continue;
      if (el === field || !visible(el)) continue;
      if (el.value && el.value.length <= 120) return el.value;
    }
    return '';
  }

  function ensureChip() {
    if (chipHost && document.documentElement.contains(chipHost)) return;
    chipHost = document.createElement('div');
    chipHost.setAttribute('data-gloam-autofill', '1');
    chipHost.style.cssText = 'all:initial;position:fixed;right:16px;bottom:16px;z-index:2147483646;';
    var shadow = chipHost.attachShadow({ mode: 'closed' });
    var style = document.createElement('style');
    style.textContent =
      '.chip{display:flex;align-items:center;gap:8px;padding:9px 14px;border-radius:999px;' +
      'border:1px solid rgba(91,168,255,.45);background:rgba(11,17,25,.94);color:#E8EDF3;' +
      'font:600 12.5px "Segoe UI",system-ui,sans-serif;cursor:pointer;user-select:none;' +
      'box-shadow:0 6px 22px rgba(0,0,0,.45);}' +
      '.chip:hover{border-color:#5BA8FF;}' +
      '.chip .dot{width:8px;height:8px;border-radius:50%;background:#5BA8FF;flex:none;}' +
      '.chip.busy .dot{background:#FFC24B;}' +
      '.chip.done .dot{background:#3DDC97;}' +
      '.chip.err .dot{background:#FF5C7A;}';
    shadow.appendChild(style);
    chip = document.createElement('button');
    chip.className = 'chip';
    chip.type = 'button';
    chip.innerHTML = '<span class="dot"></span><span class="label">Gloam: fill password</span>';
    chip.addEventListener('click', onClick);
    shadow.appendChild(chip);
    (document.body || document.documentElement).appendChild(chipHost);
  }

  function hideChip() {
    if (chipHost && chipHost.parentNode) chipHost.parentNode.removeChild(chipHost);
    chipHost = null;
    chip = null;
  }

  function setChip(text, tone) {
    ensureChip();
    if (!chip) return;
    var label = chip.querySelector('.label');
    if (label) label.textContent = text;
    chip.className = 'chip' + (tone ? ' ' + tone : '');
  }

  function post(msg) {
    try {
      if (window.chrome && window.chrome.webview) window.chrome.webview.postMessage(JSON.stringify(msg));
    } catch (e) {}
  }

  function queryHost() {
    var now = Date.now();
    if (now - lastQuery < 800) return;
    lastQuery = now;
    post({ gloam: 'autofill-query' });
  }

  function onClick() {
    if (!meta.available || pendingRequest) return;
    var field = passwordField();
    nextRequestId = (nextRequestId % 1000000) + 1;
    pendingRequest = nextRequestId;
    setChip('Verifying\u2026', 'busy');
    post({
      gloam: 'autofill-request',
      requestId: pendingRequest,
      usernameHint: field ? usernameHint(field) : ''
    });
  }

  function scan() {
    if (document.fullscreenElement) { hideChip(); return; }
    var field = passwordField();
    if (!field) { hideChip(); return; }
    if (!meta.available) { hideChip(); return; }
    setChip('Gloam: fill password', '');
  }

  function handleData(data) {
    if (!data) return;
    if (data.type === 'gloam-autofill-meta') {
      meta.available = !!data.available;
      scan();
      return;
    }
    if (data.type === 'gloam-autofill-status' && data.requestId === pendingRequest) {
      pendingRequest = null;
      if (data.status === 'filled') setChip('Filled', 'done');
      else if (data.status === 'cancelled') setChip('Verification cancelled', 'err');
      else if (data.status === 'retries') setChip('Too many attempts', 'err');
      else if (data.status === 'no_login') setChip('No login saved for this site', 'err');
      else setChip('Autofill failed', 'err');
      clearTimeout(statusTimer);
      statusTimer = setTimeout(hideChip, 2600);
    }
  }

  window.addEventListener('message', function (event) {
    var data = event.data;
    if (typeof data === 'string') {
      try { data = JSON.parse(data); } catch (e) { return; }
    }
    handleData(data);
  }, true);

  document.addEventListener('fullscreenchange', function () { scan(); }, true);
  document.addEventListener('focusin', function (e) {
    var t = e.target;
    if (t && t.tagName === 'INPUT' && (t.getAttribute('type') || '').toLowerCase() === 'password') {
      queryHost();
      scan();
    }
  }, true);

  function start() {
    queryHost();
    scan();
  }

  var mutationTimer = 0;
  var observer = new MutationObserver(function () {
    clearTimeout(mutationTimer);
    mutationTimer = setTimeout(scan, 400);
  });

  function watchBody() {
    if (document.body) {
      observer.observe(document.body, { childList: true, subtree: true });
      start();
    } else {
      setTimeout(watchBody, 300);
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () { start(); }, { once: true });
  }
  watchBody();
})();"#;