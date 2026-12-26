// SPDX-License-Identifier: AGPL-3.0-or-later
// GET /apk/<tag>.apk: the installer of an edition for China, through our own address.
//
// From China github.com did not answer 2 to 4 times out of 10 (measured on 26 Dec 2026), and it is GitHub that keeps the file.
// Here the Worker asks for it and passes it on as it comes: nothing is stored nor counted, and GitHub's own counter still works.
// Only that edition's tags, so that nobody can use this address to fetch anything else.

const RELEASES = "https://github.com/mgb1982/ridescreen-aa/releases/download/";
const PATH = /^\/apk\/(test-china[a-z-]{0,20}-(\d{1,6}))\.apk$/;
/** What a phone needs to show the progress and to go on with a download that was cut. */
const KEPT = ["Content-Length", "Content-Range", "ETag", "Last-Modified"];

export async function handleApk(request, url, get = (u, o) => fetch(u, o)) {
  const [, tag, build] = PATH.exec(url.pathname) || [];
  if (!tag) return new Response("not found", { status: 404 });
  if (request.method !== "GET" && request.method !== "HEAD") return new Response("method not allowed", { status: 405, headers: { Allow: "GET, HEAD" } });
  const source = `${RELEASES}${tag}/RideScreen-AA-${tag}.apk`;
  const ask = { "User-Agent": "RideScreen" };
  for (const h of ["Range", "If-Range"]) if (request.headers.has(h)) ask[h] = request.headers.get(h);
  let r = null;
  try { r = await get(source, { method: request.method, headers: ask, redirect: "follow" }); } catch (e) { console.log("apk", e && e.message); }
  if (r && r.status === 404) return new Response("not found", { status: 404 });
  if (!r || ![200, 206, 416].includes(r.status)) return new Response(null, { status: 302, headers: { Location: source } });   // let the phone try by itself
  const headers = new Headers({
    "Content-Type": "application/vnd.android.package-archive",
    "Content-Disposition": `attachment; filename="RideScreen-china-${build}.apk"`,
    "Accept-Ranges": "bytes",
    "Cache-Control": "no-transform",
  });
  for (const h of KEPT) if (r.headers.has(h)) headers.set(h, r.headers.get(h));
  return new Response(request.method === "HEAD" ? null : r.body, { status: r.status, headers });
}
