// SPDX-License-Identifier: AGPL-3.0-or-later
// GET /apk/RideScreen-china.apk: the installer of the edition for China, through our own address.
//
// From China github.com does not answer one time in three (measured on 26 Dec 2026), and it is GitHub that keeps the file.
// Here the Worker asks for it and passes it on as it comes: nothing is stored nor counted, and GitHub's own counter still works.
// One address for good, always the latest version of that project, so that nobody can use it to fetch anything else.

const PATH = "/apk/RideScreen-china.apk";
const SOURCE = "https://github.com/mgb1982/ridescreen-china/releases/latest/download/RideScreen-china.apk";
/** What a phone needs to show the progress and to go on with a download that was cut. */
const KEPT = ["Content-Length", "Content-Range", "ETag", "Last-Modified"];

export async function handleApk(request, url, get = (u, o) => fetch(u, o)) {
  if (url.pathname !== PATH) return new Response("not found", { status: 404 });
  if (request.method !== "GET" && request.method !== "HEAD") return new Response("method not allowed", { status: 405, headers: { Allow: "GET, HEAD" } });
  const ask = { "User-Agent": "RideScreen" };
  for (const h of ["Range", "If-Range"]) if (request.headers.has(h)) ask[h] = request.headers.get(h);
  let r = null;
  try { r = await get(SOURCE, { method: request.method, headers: ask, redirect: "follow" }); } catch (e) { console.log("apk", e && e.message); }
  if (!r || ![200, 206, 416].includes(r.status)) return new Response(null, { status: 302, headers: { Location: SOURCE } });   // let the phone try by itself
  const headers = new Headers({
    "Content-Type": "application/vnd.android.package-archive",
    "Content-Disposition": 'attachment; filename="RideScreen-china.apk"',
    "Accept-Ranges": "bytes",
    "Cache-Control": "no-cache, no-transform",   // the same address will bring another version
  });
  for (const h of KEPT) if (r.headers.has(h)) headers.set(h, r.headers.get(h));
  return new Response(request.method === "HEAD" ? null : r.body, { status: r.status, headers });
}
