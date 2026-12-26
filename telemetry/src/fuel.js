// SPDX-License-Identifier: AGPL-3.0-or-later
// A look a day at the fuel prices that the site publishes (site build: scripts/fuel_tiles.py). In December 2026 they stood
// still for 17 days and nobody noticed: when the source fails the site goes on publishing the last good ones, and the apps
// showed them as today's. Nothing is stored: one line a day to Telegram while it lasts.

const URL_INDEX = "https://ridescreen.app/fuel/index.json";
const STALE_MS = 24 * 3_600_000;
const HOUR_UTC = 8; // 09:17 or 10:17 in Barcelona

/** "26/12/2026 14:43:56" (Madrid) → ms. Read as UTC: one or two hours off, which a limit of a day doesn't notice. */
export function parsePricesTime(t) {
  const m = /^(\d{1,2})\/(\d{1,2})\/(\d{4}) (\d{1,2}):(\d{2}):(\d{2})$/.exec(typeof t === "string" ? t.trim() : "");
  if (!m) return null;
  const ms = Date.UTC(+m[3], +m[2] - 1, +m[1], +m[4], +m[5], +m[6]);
  return new Date(ms).getUTCDate() === +m[1] && new Date(ms).getUTCMonth() === +m[2] - 1 ? ms : null;
}

/** The line for Telegram, or null when all is well. [read] gives the "t" of index.json, or throws. */
export async function fuelWarning(now, read = readIndex) {
  let t = null;
  for (let i = 0; i < 2 && t === null; i++) { try { t = await read(); } catch { t = null; } }
  if (t === null) return "⛽ No he podido leer los precios de gasolina de la web. Si mañana sigue igual, algo se ha roto.";
  const ms = parsePricesTime(t);
  if (ms === null) return "⛽ Los precios de gasolina de la web traen una fecha que no entiendo. Las apps pueden estar igual.";
  const days = Math.floor((now - ms) / STALE_MS);
  if (now - ms <= STALE_MS) return null;
  return `⛽ Los precios de gasolina llevan ${days === 1 ? "un día" : days + " días"} sin actualizarse: son del ${t.trim().slice(0, 10)}. Hay que mirar la publicación de la web y el servidor de Madrid.`;
}

/** Called by the hourly cron; only one of its 24 runs looks. */
export async function checkFuel(env, now, send) {
  if (new Date(now).getUTCHours() !== HOUR_UTC) return;
  const line = await fuelWarning(now);
  if (line) await send(line);
}

async function readIndex() {
  const r = await fetch(URL_INDEX + "?c=" + Math.floor(Date.now() / 3_600_000), { signal: AbortSignal.timeout(10_000) });
  if (!r.ok) throw new Error("index " + r.status);
  return (await r.json()).t;
}
