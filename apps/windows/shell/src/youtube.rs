//! YouTube ad blocking content script (document-start, MAIN world).
//!
//! Network rules alone cannot remove YouTube's in-player ads: the player
//! receives ad metadata inside its own JSON responses and streams the ad from
//! the same CDN as the video. Gloam therefore injects this script at
//! document-start on every tab while Shields are enabled (it returns
//! immediately on non-YouTube hosts) and, for non-Premium viewers:
//!
//! 1. strips ad metadata (`adPlacements`, `adSlots`, `playerAds`,
//!    `adBreakHeartbeatParams`, …) from `ytInitialPlayerResponse`,
//!    `ytInitialData`, `JSON.parse`, `fetch` and `XMLHttpRequest` responses
//!    before YouTube's player code reads them;
//! 2. prunes promoted slots from search / browse responses;
//! 3. asks YouTube for its ad-free preview response up front: outgoing
//!    InnerTube request bodies are tagged with the `eafg` client marker and
//!    watch playback requests (`/player` with `attestationRequest`) carry
//!    `params: "eAFgAQ"` (the uBlock Origin quick-fixes technique). The server
//!    then assigns no ad slots and no SABR backoff, so playback starts
//!    immediately instead of waiting out the fake-buffering delay;
//! 4. hides ad slots and the anti-adblock dialog with CSS;
//! 5. backstops anything that still reaches the player: auto-skips ad breaks
//!    (mute + seek) and dismisses the "Ad blockers are not allowed" wall;
//! 6. handles YouTube's SABR streaming backoff using Brave's
//!    `brave-yt-sabr-fix.js` technique: patches the `backoffTimeMs` wait and,
//!    when the page's embedded player response still carries a backoff, forces
//!    one fresh SABR session with `loadVideoById` (which now takes the ad-free
//!    request shape).
//!
//! Techniques follow uBlock Origin's uAssets quick fixes (`eafg` marker,
//! `eAFgAQ` preview params, `trusted-edit-inbound-object`, `nano-stb`;
//! GPL-3.0) and Brave's `brave-yt-sabr-fix.js` (brave/adblock-resources,
//! MPL-2.0).
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

/// Executed on every document created in a tab while Shields are enabled.
pub const YOUTUBE_SCRIPT: &str = r##"
(function () {
  'use strict';

  var host = location.hostname || '';
  if (!/(^|\.)youtube\.com$|(^|\.)youtube-nocookie\.com$/.test(host)) return;

  var AD_FIELDS = [
    'adPlacements',
    'adSlots',
    'playerAds',
    'adBreakParams',
    'adBreakHeartbeatParams',
    'adInferredBlockingStatus'
  ];

  // -------------------------------------------------------------------------
  // 1. Strip ad metadata from player payloads
  // -------------------------------------------------------------------------
  function stripAds(obj) {
    if (!obj || typeof obj !== 'object') return false;
    var stripped = false;
    for (var i = 0; i < AD_FIELDS.length; i++) {
      var field = AD_FIELDS[i];
      if (field in obj) {
        try {
          delete obj[field];
          stripped = true;
        } catch (e) {}
      }
    }
    return stripped;
  }

  // Top-level response, nested `playerResponse` and the array form used by
  // /youtubei/v1/get_watch ([{ playerResponse }, { ... }]).
  function stripOne(obj) {
    var stripped = stripAds(obj);
    if (obj.playerResponse && typeof obj.playerResponse === 'object') {
      if (stripAds(obj.playerResponse)) stripped = true;
    }
    return stripped;
  }

  function stripPlayerData(json) {
    if (!json || typeof json !== 'object') return false;
    if (Array.isArray(json)) {
      var any = false;
      for (var i = 0; i < json.length && i < 32; i++) {
        var item = json[i];
        if (item && typeof item === 'object' && !Array.isArray(item) && stripOne(item)) any = true;
      }
      return any;
    }
    return stripOne(json);
  }

  // The ad-free preview response (asked for via `params: "eAFgAQ"`) marks
  // itself as a muted preview. Drop that flag so the user's own volume stays.
  function clearMuteOnStart(json) {
    if (!json || typeof json !== 'object') return false;
    var changed = false;
    var top = Array.isArray(json) ? json : [json];
    for (var i = 0; i < top.length && i < 32; i++) {
      var item = top[i];
      if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
      var candidates = [item, item.playerResponse];
      for (var j = 0; j < candidates.length; j++) {
        var pr = candidates[j];
        if (!pr || typeof pr !== 'object') continue;
        var audio = pr.playerConfig && pr.playerConfig.audioConfig;
        if (audio && typeof audio === 'object' && 'muteOnStart' in audio) {
          try {
            delete audio.muteOnStart;
            changed = true;
          } catch (e) {}
        }
      }
    }
    return changed;
  }

  // Remove promoted slots from search results / browse feeds before render.
  function pruneAdList(list) {
    if (!Array.isArray(list)) return false;
    var removed = false;
    for (var i = list.length - 1; i >= 0; i--) {
      var item = list[i];
      if (!item || typeof item !== 'object') continue;
      var isAd =
        item.promotedSparklesTextSearchRenderer ||
        item.searchPyvRenderer ||
        item.adSlotRenderer ||
        item.promotedSparkleRenderer ||
        item.displayAdRenderer ||
        (item.richItemRenderer && item.richItemRenderer.content && item.richItemRenderer.content.adSlotRenderer) ||
        (item.richSectionRenderer && item.richSectionRenderer.content &&
          item.richSectionRenderer.content.richShelfRenderer &&
          item.richSectionRenderer.content.richShelfRenderer.contents &&
          item.richSectionRenderer.content.richShelfRenderer.contents.some &&
          item.richSectionRenderer.content.richShelfRenderer.contents.some(function (c) {
            return c && c.richItemRenderer && c.richItemRenderer.content && c.richItemRenderer.content.adSlotRenderer;
          }));
      if (isAd) {
        list.splice(i, 1);
        removed = true;
      }
    }
    return removed;
  }

  function stripResponseAds(data) {
    if (!data || typeof data !== 'object') return;
    try {
      var contents =
        (data.contents &&
          data.contents.twoColumnSearchResultsRenderer &&
          data.contents.twoColumnSearchResultsRenderer.primaryContents &&
          data.contents.twoColumnSearchResultsRenderer.primaryContents.sectionListRenderer &&
          data.contents.twoColumnSearchResultsRenderer.primaryContents.sectionListRenderer.contents) ||
        (data.contents &&
          data.contents.twoColumnBrowseResultsRenderer &&
          data.contents.twoColumnBrowseResultsRenderer.tabs &&
          data.contents.twoColumnBrowseResultsRenderer.tabs[0] &&
          data.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer &&
          data.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer.content &&
          data.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.richGridRenderer &&
          data.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.richGridRenderer.contents);
      if (contents) pruneAdList(contents);
      // Search continuation pages append through onResponseReceivedCommands.
      if (Array.isArray(data.onResponseReceivedCommands)) {
        for (var c = 0; c < data.onResponseReceivedCommands.length; c++) {
          var cmd = data.onResponseReceivedCommands[c];
          var append = cmd && cmd.appendContinuationItemsAction && cmd.appendContinuationItemsAction.continuationItems;
          if (append) pruneAdList(append);
        }
      }
    } catch (e) {}
  }

  // -------------------------------------------------------------------------
  // 2. Intercept the inline page globals before YouTube's player reads them
  // -------------------------------------------------------------------------
  function defineStrippedGlobal(name, isData) {
    var value;
    try {
      Object.defineProperty(window, name, {
        configurable: true,
        enumerable: true,
        get: function () {
          return value;
        },
        set: function (next) {
          try {
            if (next && typeof next === 'object') {
              stripPlayerData(next);
              clearMuteOnStart(next);
              if (isData) stripResponseAds(next);
            }
          } catch (e) {}
          value = next;
        }
      });
    } catch (e) {}
  }
  defineStrippedGlobal('ytInitialPlayerResponse', false);
  defineStrippedGlobal('ytInitialData', true);

  // -------------------------------------------------------------------------
  // 3. Ask YouTube for the ad-free preview response (request shaping)
  //
  // uBlock Origin's quick-fixes technique for YouTube's server-side ad
  // injection: tag the InnerTube client with the `eafg` marker and attach
  // `params: "eAFgAQ"` to watch playback requests. The server then skips ad
  // slot assignment and the SABR fake-buffering backoff for that session.
  // Requests are edited on a structuredClone so the page's own objects are
  // never mutated.
  // -------------------------------------------------------------------------
  var CLIENT_MARKER = 'eafg';
  var AD_FREE_PARAMS = 'eAFgAQ';

  function addClientMarker(ua) {
    var base = ua.replace(/^(Mozilla\/5\.0 \([^)]+)/, function (all, inner) {
      return inner.replace(/; (channel|oaeb|eafg|yahi|yaf4|inline)\b/g, '');
    });
    var m = base.match(/^(Mozilla\/5\.0 \([^)]+)/);
    return m ? base.replace(m[0], m[0] + '; ' + CLIENT_MARKER) : base;
  }

  function shapeRequestBody(o) {
    var changed = false;
    if (!o || typeof o !== 'object') return false;
    if (o.context && o.context.client && typeof o.context.client.userAgent === 'string') {
      var client = o.context.client;
      var nextUa = addClientMarker(client.userAgent);
      if (nextUa !== client.userAgent) {
        client.userAgent = nextUa;
        changed = true;
      }
      var isWatch = 'attestationRequest' in o;
      var isEmbedConfig = 'serializedThirdPartyEmbedConfig' in o;
      var isEmbedContext = !!(o.context.thirdParty && o.context.thirdParty.embeddedPlayerContext);
      if (isWatch || isEmbedConfig || isEmbedContext) {
        var cpc = o.playbackContext && o.playbackContext.contentPlaybackContext;
        if (cpc && typeof cpc.referer === 'string' && cpc.referer.indexOf('#reloadxhr') === -1) {
          cpc.referer += '#reloadxhr';
          changed = true;
        }
      }
      // Ad-free preview params: watch playback requests and embed configs.
      if ((isWatch || isEmbedConfig) && o.params !== AD_FREE_PARAMS) {
        o.params = AD_FREE_PARAMS;
        changed = true;
      }
    }
    // /get_watch nests the player request; its context is the top-level one.
    if (o.playerRequest && typeof o.playerRequest === 'object') {
      if (shapeRequestBody(o.playerRequest)) changed = true;
    }
    return changed;
  }

  function rewriteStringifyArg(args) {
    var first = args[0];
    if (!first || typeof first !== 'object' || Array.isArray(first)) return;
    if (!(first.context && first.context.client && typeof first.context.client.userAgent === 'string')) return;
    if (isPremium()) return;
    var clone = structuredClone(first);
    if (shapeRequestBody(clone)) args[0] = clone;
  }

  try {
    var nativeStringify = JSON.stringify;
    JSON.stringify = new Proxy(nativeStringify, {
      apply: function (target, self, args) {
        try {
          rewriteStringifyArg(args);
        } catch (e) {}
        return Reflect.apply(target, self, args);
      }
    });
  } catch (e) {}

  // Mirror the marker into ytcfg's client context, like uBO's inline-script
  // replacement does, so helpers that read ytcfg directly stay consistent.
  function syncYtcfgClient() {
    try {
      if (isPremium()) return;
      var ctx = window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.INNERTUBE_CONTEXT;
      var client = ctx && ctx.client;
      if (!client || typeof client.userAgent !== 'string') return;
      var next = addClientMarker(client.userAgent);
      if (next !== client.userAgent) client.userAgent = next;
    } catch (e) {}
  }
  var ytcfgTimer = setInterval(syncYtcfgClient, 25);
  setTimeout(function () {
    clearInterval(ytcfgTimer);
  }, 60000);

  // -------------------------------------------------------------------------
  // 4. SABR backoff handling (uBO nano-stb + Brave's brave-yt-sabr-fix)
  // -------------------------------------------------------------------------
  var isWww = host === 'www.youtube.com';
  var isTv = location.pathname.indexOf('/tv') === 0;

  // uBO nano-stb: YouTube parks a 17 s delay timer on pages it suspects of
  // ad blocking; run it right away instead.
  (function () {
    try {
      var nativeSetTimeout = window.setTimeout;
      window.setTimeout = new Proxy(nativeSetTimeout, {
        apply: function (target, self, args) {
          try {
            if (args[1] === 17000 && typeof args[0] === 'function' &&
                Function.prototype.toString.call(args[0]).indexOf('[native code]') !== -1) {
              args[1] = 17;
            }
          } catch (e) {}
          return Reflect.apply(target, self, args);
        }
      });
    } catch (e) {}
  })();

  var premiumCached = null;
  function isPremium() {
    if (premiumCached !== null) return premiumCached;
    try {
      var logo = window.ytInitialData && window.ytInitialData.topbar &&
        window.ytInitialData.topbar.desktopTopbarRenderer &&
        window.ytInitialData.topbar.desktopTopbarRenderer.logo &&
        window.ytInitialData.topbar.desktopTopbarRenderer.logo.topbarLogoRenderer &&
        window.ytInitialData.topbar.desktopTopbarRenderer.logo.topbarLogoRenderer.iconImage &&
        window.ytInitialData.topbar.desktopTopbarRenderer.logo.topbarLogoRenderer.iconImage.iconType;
      if (logo === 'YOUTUBE_PREMIUM_LOGO') return (premiumCached = true);
    } catch (e) {}
    var masthead = document.getElementById('masthead');
    if (masthead && masthead.getAttribute('logo-type') === 'YOUTUBE_PREMIUM_LOGO') return (premiumCached = true);
    var a = document.querySelector('a#logo[title]');
    if (!a) return false; // DOM not ready yet — don't cache
    premiumCached = /premium/i.test(a.getAttribute('title') || '');
    return premiumCached;
  }

  function currentVideoId() {
    try {
      var v = new URL(window.location.href).searchParams.get('v');
      if (v) return v;
    } catch (e) {}
    var m = location.pathname.match(/^\/embed\/([\w-]{11})/);
    return m ? m[1] : null;
  }

  function startSeconds(player) {
    try {
      var pr = player.getPlayerResponse && player.getPlayerResponse();
      var s = pr && pr.playerConfig && pr.playerConfig.playbackStartConfig &&
        pr.playerConfig.playbackStartConfig.startSeconds;
      if (s) return Number(s) || 0;
    } catch (e) {}
    var t = '';
    try {
      t = new URL(window.location.href).searchParams.get('t') || '';
    } catch (e) {}
    if (/^\d+s?$/.test(t)) return parseInt(t, 10);
    var m = t.match(/^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$/);
    return m ? (+m[1] || 0) * 3600 + (+m[2] || 0) * 60 + (+m[3] || 0) : 0;
  }

  function restorePlaylist(player) {
    if (location.href.indexOf('list=') === -1 || (player.getPlaylistId && player.getPlaylistId())) return;
    var mgr = document.querySelector('yt-playlist-manager');
    var data = mgr && mgr.getPlaylistData && mgr.getPlaylistData();
    if (!data) return;
    try {
      if (mgr.setPlaylistData) mgr.setPlaylistData(data);
      if (mgr.setPlayerPlaybackControlData) mgr.setPlayerPlaybackControlData({ playlistPanelRenderer: data });
    } catch (e) {}
  }

  // Force a fresh SABR session. Called from the SABR interceptor when the
  // embedded player response's real backoff blocks initial playback. The new
  // /player request goes through the request shaping above (eafg + eAFgAQ),
  // so the fresh session has no ad slot and no backoff. Guarded per video
  // (one reload each, so a session that still backs off falls back to
  // patching rather than looping) and skipped once playback has started — a
  // no-ad video has no backoff, and a mid-playback backoff is normal pacing.
  var reloadedVid = null;

  function forceFreshSession(vid) {
    if (isPremium()) return;
    vid = vid || currentVideoId();
    if (!vid || vid === reloadedVid) return;
    var video = document.querySelector('video');
    if (video && video.currentTime > 1) return;
    var player = document.querySelector('#movie_player');
    if (!player || !player.cancelPlayback || !player.loadVideoById) return;
    reloadedVid = vid;

    try {
      player.cancelPlayback();
    } catch (e) {}

    var realLoad = player.loadVideoById.bind(player);
    player.loadVideoById = function () {};
    setTimeout(function () {
      player.loadVideoById = realLoad;
      try {
        realLoad(vid, startSeconds(player));
      } catch (e) {}
      setTimeout(function () {
        try {
          if (player.playVideo) player.playVideo();
        } catch (e) {}
      }, 400);
      setTimeout(function () {
        try {
          restorePlaylist(player);
        } catch (e) {}
      }, 900);
    }, 1000);
  }

  // Stall watchdog: the main video sits at its start with nothing buffered
  // (an unpatchable backoff). One-shot per video via forceFreshSession.
  if (isWww) {
    var stallSince = 0;
    var stallVid = null;
    setInterval(function () {
      try {
        var vid = currentVideoId();
        var player = document.querySelector('#movie_player');
        var video = player && player.querySelector('video.html5-main-video');
        if (!vid || !video || document.hidden ||
            player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting')) {
          stallSince = 0;
          return;
        }
        var state = player.getPlayerState && player.getPlayerState();
        var start = startSeconds(player);
        var b = video.buffered;
        var ahead = b.length ? b.end(b.length - 1) - video.currentTime : 0;
        var stuck = (state === 3 || (state === -1 && !video.paused)) &&
          video.readyState < 3 && ahead < 0.1 && video.currentTime - start < 0.5;
        if (!stuck || vid !== stallVid) {
          stallVid = vid;
          stallSince = stuck ? Date.now() : 0;
          return;
        }
        if (!stallSince) {
          stallSince = Date.now();
          return;
        }
        if (Date.now() - stallSince >= 4000) {
          stallSince = 0;
          forceFreshSession(vid);
        }
      } catch (e) {}
    }, 500);
  }

  // SABR stream: tee small control messages, patch backoffTimeMs (protobuf
  // field 4, tag 0x20) and force a fresh session when a real backoff shows up.
  function readStream(reader, earlyExitThreshold) {
    var chunks = [];
    var total = 0;
    return reader.read().then(function pump(result) {
      if (result.done) {
        var merged = new Uint8Array(total);
        for (var i = 0, off = 0; i < chunks.length; off += chunks[i].length, i++) {
          merged.set(chunks[i], off);
        }
        return merged;
      }
      chunks.push(result.value);
      total += result.value.length;
      if (earlyExitThreshold && total >= earlyExitThreshold) {
        try {
          reader.cancel();
        } catch (e) {}
        return null;
      }
      return reader.read().then(pump);
    });
  }

  function patchBackoffField(bytes) {
    var patched = false;
    for (var i = 0; i < bytes.length - 2; i++) {
      if (bytes[i] !== 0x20) continue;
      var val = 0;
      var shift = 0;
      var end = i + 1;
      while (end < bytes.length && shift < 35) {
        val |= (bytes[end] & 0x7f) << shift;
        if (!(bytes[end] & 0x80)) {
          end++;
          break;
        }
        shift += 7;
        end++;
      }
      if (val > 500 && val < 100000) {
        var target = 50 + Math.floor(Math.random() * 100);
        var pos = i + 1;
        var remaining = target;
        while (pos < end - 1) {
          bytes[pos++] = (remaining & 0x7f) | 0x80;
          remaining >>>= 7;
        }
        bytes[pos] = remaining & 0x7f;
        patched = true;
      }
    }
    return patched;
  }

  // -------------------------------------------------------------------------
  // 5. Intercept fetch() — InnerTube JSON responses and SABR streams
  // -------------------------------------------------------------------------
  var nativeFetch = window.fetch;
  var API_RE = /\/youtubei\/v1\/(?:player|next|get_watch|browse|search|playlist|guide|resolve_url|reel\/[a-z_]+)(?:[/?]|$)/;

  function rebuildJson(response, json) {
    var headers;
    try {
      headers = new Headers(response.headers);
      headers.delete('content-length');
      headers.delete('content-encoding');
      headers.delete('transfer-encoding');
    } catch (e) {
      headers = response.headers;
    }
    var out = new Response(JSON.stringify(json), {
      status: response.status,
      statusText: response.statusText,
      headers: headers
    });
    try {
      Object.defineProperty(out, 'url', { value: response.url, configurable: true });
    } catch (e) {}
    return out;
  }

  if (typeof nativeFetch === 'function') {
    window.fetch = function (input, init) {
      var url = '';
      try {
        url = typeof input === 'string' ? input : (input && input.url) || '';
      } catch (e) {}

      if (isWww && !isTv && !isPremium() && url.indexOf('googlevideo.com') !== -1 && url.indexOf('sabr=1') !== -1) {
        var sabrPromise = nativeFetch.apply(this, arguments);
        return sabrPromise.then(function (response) {
          if (!response || !response.ok || !response.body) return response;
          var pass, scan, reinit;
          try {
            var teed = response.body.tee();
            pass = teed[0];
            scan = teed[1];
            reinit = { status: response.status, statusText: response.statusText, headers: response.headers };
          } catch (e) {
            return response;
          }
          return readStream(scan.getReader(), 1000).then(function (bytes) {
            var out;
            if (bytes === null) {
              // Media chunk: stream straight through to the player.
              out = new Response(pass, reinit);
            } else {
              // Small control message: patch any backoffTimeMs and, if one
              // was blocking initial playback, force one fresh session.
              if (patchBackoffField(bytes)) forceFreshSession();
              out = new Response(bytes, reinit);
            }
            try {
              Object.defineProperty(out, 'url', { value: response.url, configurable: true });
              Object.defineProperty(out, 'type', { value: response.type, configurable: true });
            } catch (e) {}
            return out;
          });
        });
      }

      var pending = nativeFetch.apply(this, arguments);
      if (!API_RE.test(url)) return pending;
      return pending.then(function (response) {
        try {
          if (!response || !response.ok) return response;
          return response.clone().json().then(function (json) {
            var modified = stripPlayerData(json);
            var unmuted = clearMuteOnStart(json);
            stripResponseAds(json);
            if (!modified && !unmuted) return response;
            return rebuildJson(response, json);
          }).catch(function () {
            return response;
          });
        } catch (e) {
          return response;
        }
      });
    };
  }

  // -------------------------------------------------------------------------
  // 6. Intercept XMLHttpRequest for InnerTube endpoints
  // -------------------------------------------------------------------------
  var xhrOpen = XMLHttpRequest.prototype.open;
  var xhrSend = XMLHttpRequest.prototype.send;

  XMLHttpRequest.prototype.open = function (method, url) {
    try {
      this.__gloamUrl = String(url);
    } catch (e) {}
    return xhrOpen.apply(this, arguments);
  };

  XMLHttpRequest.prototype.send = function () {
    var xhr = this;
    try {
      var url = xhr.__gloamUrl || '';
      if (API_RE.test(url)) {
        xhr.addEventListener('readystatechange', function () {
          if (xhr.readyState !== 4) return;
          try {
            var rt = xhr.responseType;
            if (rt && rt !== 'text' && rt !== 'json') return;
            var json = rt === 'json' ? xhr.response : JSON.parse(xhr.responseText);
            var modified = stripPlayerData(json);
            var unmuted = clearMuteOnStart(json);
            if (modified) stripResponseAds(json);
            if (modified || unmuted) {
              var text = JSON.stringify(json);
              Object.defineProperty(xhr, 'responseText', { value: text, configurable: true });
              Object.defineProperty(xhr, 'response', { value: rt === 'json' ? json : text, configurable: true });
            }
          } catch (e) {}
        });
      }
    } catch (e) {}
    return xhrSend.apply(this, arguments);
  };

  // -------------------------------------------------------------------------
  // 7. Catch-all JSON.parse hook (covers every parse path in the page)
  // -------------------------------------------------------------------------
  var nativeParse = JSON.parse;
  JSON.parse = function () {
    var result = nativeParse.apply(this, arguments);
    try {
      if (result && typeof result === 'object') {
        stripPlayerData(result);
        clearMuteOnStart(result);
      }
    } catch (e) {}
    return result;
  };

  // -------------------------------------------------------------------------
  // 8. CSS: hide ad slots, feed ads and the anti-adblock dialog
  // -------------------------------------------------------------------------
  var CSS = [
    '.ytp-ad-overlay-container,', '.ytp-ad-overlay-slot,', '.ytp-ad-module,', '.ytp-ad-image-overlay,',
    '.ytp-ad-text-overlay,', '.ytp-ad-player-overlay,', '.ytp-ad-player-overlay-layout,', '.ytp-ad-action-interstitial,',
    '.ytp-ad-survey,', '.ytp-ad-progress-list,',
    'ytd-ad-slot-renderer,', 'ytd-banner-promo-renderer,', 'ytd-in-feed-ad-layout-renderer,',
    'ytd-promoted-sparkles-text-search-renderer,', 'ytd-promoted-sparkles-web-renderer,', 'ytd-display-ad-renderer,',
    'ytd-promoted-video-renderer,', 'ytd-search-pyv-renderer,', 'ytd-video-masthead-ad-v3-renderer,',
    'ytd-primetime-promo-renderer,', 'ytd-companion-slot-renderer,', 'ytd-action-companion-ad-renderer,',
    'ytd-statement-banner-renderer,', 'ytd-merch-shelf-renderer,', 'ytd-brand-video-shelf-renderer,',
    'ytd-brand-video-singleton-renderer,', 'ytd-player-legacy-desktop-watch-ads-renderer,', '#masthead-ad,', '#player-ads,',
    '#panels > ytd-engagement-panel-section-list-renderer[target-id="engagement-panel-ads"],',
    'ytmusic-mealbar-promo-renderer,', 'ytmusic-player-page #mealbar-promo-renderer,',
    'tp-yt-paper-dialog.ytd-popup-container > ytd-enforcement-dialog-view-model,',
    'ytd-enforcement-message-view-model,', 'ytd-enforcement-dialog-view-model,',
    'tp-yt-paper-dialog:has(ytd-enforcement-message-view-model),', 'tp-yt-paper-dialog:has(ytd-enforcement-dialog-view-model),',
    'ytd-notification-action-renderer,', 'yt-notification-action-renderer,', '.ytp-ad-skip-button-container,', '.ytp-ad-text',
    '{ display: none !important; }',
    'ytd-popup-container > tp-yt-paper-dialog:has(yt-upsell-dialog-renderer) { display: none !important; }'
  ].join(' ');

  function injectCss() {
    if (document.getElementById('gloam-yt-css')) return;
    var style = document.createElement('style');
    style.id = 'gloam-yt-css';
    style.textContent = CSS;
    var parent = document.head || document.documentElement;
    if (parent) parent.appendChild(style);
  }
  try {
    injectCss();
  } catch (e) {}
  document.addEventListener('DOMContentLoaded', injectCss, { once: true });

  // -------------------------------------------------------------------------
  // 9. Backstop: auto-skip residual ads and dismiss the enforcement wall
  // -------------------------------------------------------------------------
  var savedRate = null;
  var savedMuted = null;

  function skipAdIfPresent() {
    var player = document.querySelector('.html5-video-player');
    var video = document.querySelector('video.html5-main-video');
    var isAd = player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'));
    if (isAd && video) {
      if (savedRate === null) {
        savedRate = video.playbackRate;
        savedMuted = video.muted;
      }
      video.muted = true;
      if (video.playbackRate !== 16) video.playbackRate = 16;
      if (video.duration && isFinite(video.duration)) {
        try {
          video.currentTime = video.duration;
        } catch (e) {}
      }
    } else if (savedRate !== null && video) {
      video.playbackRate = savedRate;
      if (savedMuted !== null) video.muted = savedMuted;
      savedRate = null;
      savedMuted = null;
    }

    var skipBtn = document.querySelector('.ytp-skip-ad-button') ||
      document.querySelector('.ytp-ad-skip-button-modern') ||
      document.querySelector('.ytp-ad-skip-button') ||
      document.querySelector('[id^="skip-button"]');
    if (skipBtn) {
      try {
        skipBtn.click();
      } catch (e) {}
    }

    var closeBtn = document.querySelector('.ytp-ad-overlay-close-button') ||
      document.querySelector('.ytp-ad-overlay-close-container');
    if (closeBtn) {
      try {
        closeBtn.click();
      } catch (e) {}
    }
  }

  function dismissEnforcementWall() {
    var wall = document.querySelector('ytd-enforcement-message-view-model, ytd-enforcement-dialog-view-model');
    if (!wall) return;
    try {
      var dialog = wall.closest('tp-yt-paper-dialog') || wall;
      if (dialog && dialog.parentNode) dialog.parentNode.removeChild(dialog);
    } catch (e) {}
    try {
      var backdrops = document.querySelectorAll('tp-yt-iron-overlay-backdrop');
      for (var i = 0; i < backdrops.length; i++) {
        if (backdrops[i].parentNode) backdrops[i].parentNode.removeChild(backdrops[i]);
      }
    } catch (e) {}
    try {
      if (document.body) document.body.style.removeProperty('overflow');
      document.documentElement.style.removeProperty('overflow');
      var app = document.querySelector('ytd-app');
      if (app) app.removeAttribute('scrolling');
    } catch (e) {}
    try {
      var video = document.querySelector('video.html5-main-video') || document.querySelector('video');
      if (video && video.paused && video.play) {
        var p = video.play();
        if (p && p.catch) p.catch(function () {});
      }
    } catch (e) {}
  }

  setInterval(function () {
    try {
      skipAdIfPresent();
    } catch (e) {}
    try {
      dismissEnforcementWall();
    } catch (e) {}
    try {
      injectCss();
    } catch (e) {}
  }, 500);
})();
"##;
