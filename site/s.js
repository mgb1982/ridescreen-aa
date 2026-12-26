/* RideScreen site counters: daily totals only, no cookies, no ids. Source of the receiver: telemetry/src/web.js */
(function () {
  try {
    var E = "__TELEMETRY_URL__", n = navigator, h = location.hostname;
    if (!E || E.indexOf("__") > -1 || location.protocol == "file:") return;
    if (!window.__rsStatTest && (h == "localhost" || h == "127.0.0.1" || h == "[::1]")) return;
    if (n.doNotTrack == "1" || n.globalPrivacyControl) return;
    E = E.replace(/\/+$/, "") + "/v1/web";
    window.rsStat = function (k, v) {
      try {
        var b = JSON.stringify(/^(view|visit|appstore|android)$/.test(k) ? { k: k, p: v } : { k: k, id: v });
        if (!(n.sendBeacon && n.sendBeacon(E, b))) fetch(E, { method: "POST", body: b, keepalive: true, mode: "no-cors" });
      } catch (e) {}
    };
    rsStat("view", location.pathname);
    // Clicks on the two download buttons, by page: "appstore" = the App Store link, "android" = the GitHub releases page or
    // the APK on our server. On /cn/ the links to the normal version (data-normal) do not count: only its two buttons do.
    var go = function (ev) {
      try {
        if (ev.type == "auxclick" && ev.button != 1) return; // middle click opens a tab; right click does not count
        var a = ev.target.closest && ev.target.closest("a[href]"), u = a ? a.href : "";
        if (/^https:\/\/apps\.apple\.com\//.test(u)) rsStat("appstore", location.pathname);
        else if (/^https:\/\/(github\.com\/mgb1982\/ridescreen-(aa|china)\/releases|api\.ridescreen\.app\/apk)\b/.test(u) && !a.hasAttribute("data-normal")) rsStat("android", location.pathname);
      } catch (e) {}
    };
    document.addEventListener("click", go, true);
    document.addEventListener("auxclick", go, true);
    try { if (!sessionStorage.rs_v) { sessionStorage.rs_v = 1; rsStat("visit", location.pathname); } } catch (e) {}
  } catch (e) {}
})();
