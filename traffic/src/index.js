// Traffic for RideScreen: routes that know about it (HERE) and the closures and jams that the public sources tell.
//
//   POST /route    what the app asks for, in the body → the answer of HERE as it comes, or 429 when there are no more today
//   GET  /events   closures, works, accidents and jams of Spain, all of them: the app looks for the ones on its route, so
//                  nobody has to tell where they are going
//
// What it keeps: how many requests HERE has had each day, and the last reading of each public source. Neither addresses nor
// places, and nothing is written in a log: the route goes in the body so that it does not stay in the address either.
import { pause, pausedUntil, take, untilTomorrow } from "./budget.js";
import { barcelona, dgt, madrid, sct } from "./events.js";
import { hereUrl } from "./here.js";
import streets from "./streets.js";

const USER_AGENT = "RideScreen-traffic/1.0 (+https://github.com/mgb1982/ridescreen-aa)";
const HOUR_MS = 3_600_000;
const MAX_BODY = 4_000;

/** One each minute, in turn. `sign`: without it, what has come is not the list, and the last one stays. */
export const SOURCES = [
  { name: "dgt", url: "https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v36.xml", sign: "SituationPublication", read: dgt },
  { name: "sct", url: "https://www.gencat.cat/transit/opendata/incidenciesGML.xml", sign: "FeatureCollection", read: sct },
  { name: "bcn", url: "https://www.bcn.cat/transit/dades/dadestrams.dat", sign: "#", read: (text, now) => barcelona(text, now, streets) },
  { name: "madrid", url: "https://datos.madrid.es/egob/catalogo/202087-0-trafico-intensidad.xml", sign: "<pms>", read: madrid },
];

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    if (pathname === "/events" && request.method === "GET") return events(env);
    if (pathname === "/route" && request.method === "POST") return route(request, env);
    return json({ error: "not found" }, 404);
  },

  async scheduled(event, env) {
    const source = SOURCES[new Date(event.scheduledTime).getUTCMinutes() % 5];
    if (source) await refresh(source, env, Date.now());
  },
};

export async function refresh(source, env, now) {
  const answer = await fetch(source.url, { headers: { "User-Agent": USER_AGENT }, signal: AbortSignal.timeout(25_000) });
  if (!answer.ok) throw new Error(`${source.name}: HTTP ${answer.status}`);
  const text = await answer.text();
  if (!text.includes(source.sign)) throw new Error(`${source.name}: this is not the list`);
  const body = JSON.stringify(source.read(text, now));
  await env.DB.prepare("INSERT INTO feed (source, at, body) VALUES (?1, ?2, ?3) ON CONFLICT (source) DO UPDATE SET at = ?2, body = ?3")
    .bind(source.name, Math.floor(now / 1000), body)
    .run();
}

async function events(env) {
  const { results } = await env.DB.prepare("SELECT source, at, body FROM feed").all();
  // Joined as text: each list is already written, and reading them again would only take time.
  const feeds = results.map((f) => `{"source":"${f.source}","at":${f.at},"events":${f.body}}`);
  return new Response(`{"v":1,"feeds":[${feeds.join()}]}`, {
    headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=120" },
  });
}

async function route(request, env) {
  const now = Date.now();
  const limit = Math.floor(+env.HERE_MONTHLY_LIMIT) || 0;
  if (!env.HERE_API_KEY || limit <= 0) return json({ error: "off", retry: 86_400 }, 503);
  if (env.PER_ADDRESS) {
    const { success } = await env.PER_ADDRESS.limit({ key: request.headers.get("CF-Connecting-IP") || "?" });
    if (!success) return json({ error: "too many", retry: 60 }, 429);
  }
  const text = await request.text();
  let ask = null;
  try {
    if (text.length <= MAX_BODY) ask = JSON.parse(text);
  } catch {
    // answered below
  }
  const url = hereUrl(ask, env.HERE_API_KEY);
  if (!url) return json({ error: "bad request" }, 400);

  const paused = (await pausedUntil(env.DB)) - now;
  if (paused > 0) return json({ error: "paused", retry: Math.ceil(paused / 1000) }, 503);
  const none = () => json({ error: "no more today", retry: untilTomorrow(now) }, 429);
  if (!(await take(env.DB, limit, now))) return none();
  let answer = await askHere(url);
  if (answer?.status === 400 && Number.isFinite(ask.course)) {
    // It can refuse a course that no road near the rider follows. Without it there is a route.
    await answer.body?.cancel();
    if (!(await take(env.DB, limit, now))) return none();
    answer = await askHere(hereUrl(ask, env.HERE_API_KEY, { course: false }));
  }
  if (answer?.status === 200) {
    return new Response(answer.body, { headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
  }
  await answer?.body?.cancel();
  if (answer && [401, 403, 429].includes(answer.status)) {
    // The key is not valid, or HERE says it is enough: asking again would only bring the same.
    const rest = answer.status === 429 ? HOUR_MS : 6 * HOUR_MS;
    await pause(env.DB, now + rest);
    return json({ error: "paused", retry: rest / 1000 }, 503);
  }
  return json({ error: "no route", retry: 0 }, 502);
}

const askHere = (url) => fetch(url, { headers: { "User-Agent": USER_AGENT }, signal: AbortSignal.timeout(12_000) }).catch(() => null);

const json = (body, status) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...(body.retry ? { "Retry-After": String(body.retry) } : {}) },
  });
