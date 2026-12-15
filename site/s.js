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
        var b = JSON.stringify(k == "view" || k == "visit" ? { k: k, p: v } : { k: k, id: v });
        if (!(n.sendBeacon && n.sendBeacon(E, b))) fetch(E, { method: "POST", body: b, keepalive: true, mode: "no-cors" });
      } catch (e) {}
    };
    rsStat("view", location.pathname);
    try { if (!sessionStorage.rs_v) { sessionStorage.rs_v = 1; rsStat("visit", location.pathname); } } catch (e) {}
  } catch (e) {}
})();
