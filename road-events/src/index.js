// What there is on the roads of Spain, as the public sources tell it: closures, works, accidents and jams.
//
//   GET /events    all of them: the app looks for the ones on its route, so nobody has to tell where they are going
//
// What it keeps: the last reading of each source. Nothing of who asks, and nothing is written in a log.
import { barcelona, dgt, madrid, sct } from "./events.js";
import streets from "./streets.js";

const USER_AGENT = "RideScreen-road-events/1.0 (+https://github.com/mgb1982/ridescreen-aa)";

/** One each minute, in turn. `sign`: without it, what has come is not the list, and the last one stays. */
export const SOURCES = [
  { name: "dgt", url: "https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v36.xml", sign: "SituationPublication", read: dgt },
  { name: "sct", url: "https://www.gencat.cat/transit/opendata/incidenciesGML.xml", sign: "FeatureCollection", read: sct },
  { name: "bcn", url: "https://www.bcn.cat/transit/dades/dadestrams.dat", sign: "#", read: (text, now) => barcelona(text, now, streets) },
  { name: "madrid", url: "https://datos.madrid.es/egob/catalogo/202087-0-trafico-intensidad.xml", sign: "<pms>", read: madrid },
];

/** Only this Worker can ask with this name: whatever comes from outside brings the one it was called by. */
const ITSELF = "itself.internal";

export default {
  async fetch(request, env) {
    const { hostname, pathname } = new URL(request.url);
    if (pathname === "/events" && request.method === "GET") return events(env);
    const source = hostname === ITSELF && SOURCES.find((s) => pathname === "/" + s.name);
    if (!source) return new Response("not found\n", { status: 404 });
    try {
      await refresh(source, env, Date.now());
      return new Response("read\n");
    } catch (e) {
      return new Response(`${e.message}\n`, { status: 502 });
    }
  },

  // A scheduled call runs anywhere in the world, and some public servers only answer from nearby. So it asks itself: the
  // call that comes in by fetch does run where [placement] says (wrangler.toml).
  async scheduled(event, env) {
    const source = SOURCES[new Date(event.scheduledTime).getUTCMinutes() % 5];
    if (!source) return;
    const answer = await env.SELF.fetch(`https://${ITSELF}/${source.name}`, { method: "POST" });
    if (!answer.ok) throw new Error((await answer.text()).trim());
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
