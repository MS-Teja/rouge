// Injected at document start into every frame (including cross-origin iframes, where embedded
// players usually live). Reports video manifests and media URLs to the app via `zbSniffer`.
(function () {
  if (window.__zbSniffer || typeof zbSniffer === 'undefined') return;
  window.__zbSniffer = true;

  var seen = {};
  var isTop = (function () { try { return window.top === window.self; } catch (e) { return false; } })();
  function abs(u) { try { return new URL(String(u), location.href).href; } catch (e) { return null; } }
  // `text`: the manifest body the page already downloaded, so the app can label the stream (quality, live,
  // length) without requesting it again. Re-requesting can use up single-use / rate-limited stream tokens.
  function send(url, kind, mime, text) {
    if (!url || !/^https?:/i.test(url) || seen[url]) return;
    seen[url] = 1;
    var msg = { u: url, k: kind, m: mime || '', top: isTop, f: location.href };
    if (text) msg.t = String(text).slice(0, 262144);
    try { zbSniffer.postMessage(JSON.stringify(msg)); } catch (e) {}
  }
  var MANIFEST_EXT = /\.(m3u8|mpd)(\?|#|$)/i;
  var MEDIA_EXT = /\.(m3u8|mpd|mp4|m4v|mkv|webm|mov)(\?|#|$)/i;
  var SUB_EXT = /\.(vtt|srt)(\?|#|$)/i;
  function mimeFromType(ct) {
    ct = (ct || '').toLowerCase();
    if (ct.indexOf('mpegurl') >= 0) return 'application/x-mpegURL';
    if (ct.indexOf('dash+xml') >= 0) return 'application/dash+xml';
    if (ct.indexOf('video/') === 0) return ct.split(';')[0];
    return '';
  }
  function mimeFromBody(text) {
    if (!text) return '';
    var head = text.slice(0, 1024).replace(/^﻿/, '').trim();
    if (head.indexOf('#EXTM3U') === 0) return 'application/x-mpegURL';
    if (head.indexOf('<MPD') >= 0 || (head.indexOf('<?xml') === 0 && head.indexOf('urn:mpeg:dash') >= 0)) return 'application/dash+xml';
    return '';
  }
  // Only peek at small text-like responses; never at video bytes.
  function worthPeeking(url, ct, len) {
    if (MEDIA_EXT.test(url) || SUB_EXT.test(url)) return false;
    if (len && len > 2 * 1024 * 1024) return false;
    ct = (ct || '').toLowerCase();
    if (/javascript|css|html|json|image\/|audio\/|font|wasm/.test(ct)) return false;
    return ct === '' || ct.indexOf('text/') === 0 || ct.indexOf('octet') >= 0 || ct.indexOf('application/') === 0;
  }
  function check(url, ct, len, bodyFn) {
    if (!url) return;
    if (SUB_EXT.test(url)) return send(url, 'sub', '');
    var m = mimeFromType(ct);
    var manifestLike = m === 'application/x-mpegURL' || m === 'application/dash+xml' || MANIFEST_EXT.test(url);
    if (manifestLike && bodyFn && !(len > 262144)) {
      var done = false;
      var finish = function (t) {
        if (done) return; done = true;
        var bm = mimeFromBody(t);
        send(url, bm ? 'body' : (m ? 'ct' : 'ext'), bm || m, bm ? t : null);
      };
      try { bodyFn(finish); } catch (e) { finish(null); }
      setTimeout(function () { finish(null); }, 3000); // body unreadable (binary response type): report anyway
      return;
    }
    if (m) return send(url, 'ct', m);
    if (MEDIA_EXT.test(url)) return send(url, 'ext', '');
    if (bodyFn && worthPeeking(url, ct, len)) {
      try { bodyFn(function (t) { var bm = mimeFromBody(t); if (bm) send(url, 'body', bm, t); }); } catch (e) {}
    }
  }

  // fetch()
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      var url = abs(typeof input === 'string' ? input : (input && input.url) || input);
      var p = origFetch.apply(this, arguments);
      try {
        p.then(function (r) {
          try {
            var ct = r.headers.get('content-type'), len = parseInt(r.headers.get('content-length') || '0', 10);
            check(r.url || url, ct, len, function (cb) { r.clone().text().then(cb, function () { cb(null); }); });
          } catch (e) {}
        }, function () {});
      } catch (e) {}
      return p;
    };
  }

  // XMLHttpRequest
  var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (method, url) {
    try { this.__zbUrl = abs(url); } catch (e) {}
    return XO.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function () {
    var xhr = this;
    try {
      xhr.addEventListener('load', function () {
        try {
          var ct = xhr.getResponseHeader('content-type'), len = parseInt(xhr.getResponseHeader('content-length') || '0', 10);
          check(xhr.responseURL || xhr.__zbUrl, ct, len, function (cb) {
            if (xhr.responseType === '' || xhr.responseType === 'text') cb(xhr.responseText); else cb(null);
          });
        } catch (e) {}
      });
    } catch (e) {}
    return XS.apply(this, arguments);
  };

  // <video src=...> set from script
  try {
    var desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (desc && desc.set) {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        configurable: true, enumerable: desc.enumerable, get: desc.get,
        set: function (v) { try { var u = abs(v); if (u && /^https?:/i.test(u)) send(u, 'media', ''); } catch (e) {} return desc.set.call(this, v); }
      });
    }
  } catch (e) {}

  // Video elements in the markup.
  function scan() {
    try {
      var els = document.querySelectorAll('video, video source, track');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        var u = abs(el.currentSrc || el.src || el.getAttribute('src'));
        if (!u || !/^https?:/i.test(u)) continue;
        if (el.tagName === 'TRACK') send(u, 'sub', ''); else send(u, 'media', '');
      }
    } catch (e) {}
  }
  document.addEventListener('DOMContentLoaded', scan);
  setInterval(scan, 3000);

  // Tell the app which navigations the user really asked for (tapped links, submitted forms), so it can
  // let those through and block the redirects that ad scripts fire on the same tap.
  function reportNav(u) { try { zbSniffer.postMessage(JSON.stringify({ u: u, k: 'nav', top: isTop, f: location.href })); } catch (e) {} }
  document.addEventListener('click', function (ev) {
    try {
      var a = ev.target && ev.target.closest && ev.target.closest('a[href]');
      if (a) { var u = abs(a.href); if (u) reportNav(u); }
    } catch (e) {}
  }, true);
  document.addEventListener('submit', function (ev) {
    try { var f = ev.target; var u = abs((f && f.action) || location.href); if (u) reportNav(u); } catch (e) {}
  }, true);
})();
