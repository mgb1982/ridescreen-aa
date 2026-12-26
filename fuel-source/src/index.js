// Hands the Ministry's list of fuel stations to the workflow that publishes ridescreen.app, and to nobody else.
//
// Since 9 Dec 2026 the only host of the Ministry that still works answers just inside the European Union, and GitHub's
// runners are in the United States. This Worker is placed in Madrid (wrangler.toml) and asks from there. The list (12 MB)
// goes through as it comes, so it takes no processor time: scripts/fuel_tiles.py cuts it into tiles, as before.
//
// The caller shows the identity token that GitHub gives to each workflow run: there is no key to keep, or to leak.

const PATH = "/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/";
export const SOURCES = [
  "https://energia.serviciosmin.gob.es" + PATH,
  "https://sedeaplicaciones.minetur.gob.es" + PATH,
];
const USER_AGENT = "RideScreenAA-fuel/1.0 (+https://github.com/mgb1982/ridescreen-aa)";
const SOURCE_TIMEOUT_MS = 60_000;

export const ISSUER = "https://token.actions.githubusercontent.com";
export const AUDIENCE = "ridescreen-fuel";
// The number of the repository, not its name: a name can change hands.
export const REPOSITORY_ID = "1381456986";
// How far off a clock may be, in seconds.
const LEEWAY = 60;

export default {
  async fetch(request) {
    if (request.method !== "GET") return text("GET only", 405);
    const token = (request.headers.get("Authorization") || "").replace(/^Bearer +/i, "");
    if (!(await isOurWorkflow(token))) return text("only for the workflow that publishes ridescreen.app", 403);

    const problems = [];
    for (const url of SOURCES) {
      const { host } = new URL(url);
      try {
        const answer = await fetch(url, {
          headers: { Accept: "application/json", "User-Agent": USER_AGENT },
          signal: AbortSignal.timeout(SOURCE_TIMEOUT_MS),
        });
        if (answer.status === 200 && /json/i.test(answer.headers.get("Content-Type") || "")) {
          return new Response(answer.body, {
            headers: { "Content-Type": "application/json", "Cache-Control": "no-store", "X-Source": host },
          });
        }
        problems.push(`${host}: HTTP ${answer.status}`);
        await answer.body?.cancel();
      } catch (error) {
        problems.push(`${host}: ${error?.name || "no answer"}`);
      }
    }
    return text(problems.join("\n"), 502);
  },
};

/** True when `token` is one that GitHub has just given to a workflow run of this repository. */
export async function isOurWorkflow(token, now = Date.now() / 1000) {
  const parts = token.split(".");
  if (parts.length !== 3) return false;
  try {
    const header = json(parts[0]);
    const claims = json(parts[1]);
    if (header.alg !== "RS256" || claims.iss !== ISSUER || claims.aud !== AUDIENCE) return false;
    if (claims.repository_id !== REPOSITORY_ID) return false;
    if (!(claims.exp > now - LEEWAY && claims.nbf < now + LEEWAY)) return false;

    const answer = await fetch(`${ISSUER}/.well-known/jwks`, { cf: { cacheEverything: true, cacheTtl: 3600 } });
    const { keys } = await answer.json();
    const jwk = keys.find((k) => k.kid === header.kid && k.kty === "RSA");
    if (!jwk) return false;
    const rsa = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
    const key = await crypto.subtle.importKey("jwk", { kty: "RSA", n: jwk.n, e: jwk.e }, rsa, false, ["verify"]);
    const signed = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
    return await crypto.subtle.verify(rsa.name, key, bytes(parts[2]), signed);
  } catch {
    return false; // not a token, or GitHub's keys could not be read
  }
}

const bytes = (part) => Uint8Array.from(atob(part.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));
const json = (part) => JSON.parse(new TextDecoder().decode(bytes(part)));
const text = (message, status) => new Response(message + "\n", { status, headers: { "Content-Type": "text/plain; charset=utf-8" } });
