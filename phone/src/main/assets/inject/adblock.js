// Injected at document start into every frame when the ad blocker is on. Network-level blocking
// happens in the app; this handles the tricks that don't need a network request.
(function () {
  if (window.__zbAdblock) return;
  window.__zbAdblock = true;

  // Pop-ups and pop-unders.
  try { window.open = function () { return null; }; } catch (e) {}

  // Links that hijack a click into a new tab on another site.
  document.addEventListener('click', function (ev) {
    try {
      var a = ev.target && ev.target.closest && ev.target.closest('a[target="_blank"]');
      if (!a || !a.href) return;
      var dest = new URL(a.href, location.href);
      if (dest.hostname !== location.hostname) { ev.preventDefault(); ev.stopImmediatePropagation(); }
    } catch (e) {}
  }, true);

  var AD_SIZES = ['300x250', '728x90', '160x600', '320x50', '300x600', '970x250', '320x100', '468x60'];
  function sweep() {
    try {
      var vw = window.innerWidth, vh = window.innerHeight;
      var nodes = document.querySelectorAll('body *');
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        if (el.tagName === 'VIDEO' || el.querySelector && el.querySelector('video')) continue;
        var cs = getComputedStyle(el);
        if (cs.position !== 'fixed' && cs.position !== 'absolute') continue;
        var z = parseInt(cs.zIndex || '0', 10);
        if (!(z > 999)) continue;
        var r = el.getBoundingClientRect();
        var covers = r.width * r.height > vw * vh * 0.5;
        var invisible = parseFloat(cs.opacity) < 0.1 ||
          ((cs.backgroundColor === 'rgba(0, 0, 0, 0)' || cs.backgroundColor === 'transparent') && !(el.innerText || '').trim() && !el.querySelector('img,canvas,svg'));
        // Invisible full-page layers that swallow your first tap and open an ad.
        if (covers && invisible) { el.remove(); continue; }
      }
      var frames = document.querySelectorAll('iframe');
      for (var j = 0; j < frames.length; j++) {
        var f = frames[j];
        var size = Math.round(f.getBoundingClientRect().width) + 'x' + Math.round(f.getBoundingClientRect().height);
        if (AD_SIZES.indexOf(size) >= 0 && !/player|embed|video/i.test(f.src || '')) f.style.setProperty('display', 'none', 'important');
      }
    } catch (e) {}
  }
  document.addEventListener('DOMContentLoaded', sweep);
  setInterval(sweep, 2000);
})();
