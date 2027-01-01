// The request to HERE Routing v8 (https://docs.here.com/routing), made from what the app asks for.

const URL_BASE = "https://router.hereapi.com/v8/routes";
const AVOIDABLE = { tolls: "tollRoad", highways: "controlledAccessHighway", ferries: "ferry", unpaved: "dirtRoad" };

/**
 * `ask`: { from: [lat, lon], to: [lat, lon], via: [[lat, lon], …], course, avoid: ["tolls", …], lang, alternatives }.
 * Null when it makes no sense: it would only use up a request.
 */
export function hereUrl(ask, key, { course = true } = {}) {
  const from = point(ask?.from), to = point(ask?.to);
  if (!from || !to) return null;
  const via = Array.isArray(ask.via) ? ask.via.map(point) : [];
  if (via.length > 20 || via.includes(null)) return null;
  const query = new URLSearchParams({
    // There is no motorcycle among its vehicles, and "scooter" keeps off the motorways.
    transportMode: "car",
    origin: from + (course && Number.isFinite(ask.course) ? `;course=${((Math.round(ask.course) % 360) + 360) % 360}` : ""),
    destination: to,
    return: "polyline,summary,turnByTurnActions,incidents",
    spans: "incidents",
    lang: /^[a-z]{2,3}(-[A-Za-z]{2,4})?$/.test(ask.lang) ? ask.lang : "en",
  });
  for (const v of via) query.append("via", v + "!passThrough=true");
  // HERE gives no alternatives to a route with stops.
  const alternatives = Math.min(3, Math.max(0, Math.floor(ask.alternatives) || 0));
  if (alternatives && !via.length) query.set("alternatives", alternatives);
  const avoid = (Array.isArray(ask.avoid) ? ask.avoid : []).map((name) => AVOIDABLE[name]).filter(Boolean);
  if (avoid.length) query.set("avoid[features]", [...new Set(avoid)].join());
  query.set("apiKey", key);
  return `${URL_BASE}?${query}`;
}

const point = (p) =>
  Array.isArray(p) && Number.isFinite(p[0]) && Number.isFinite(p[1]) && Math.abs(p[0]) <= 90 && Math.abs(p[1]) <= 180
    ? `${p[0].toFixed(5)},${p[1].toFixed(5)}`
    : null;
