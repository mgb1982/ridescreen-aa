// SPDX-License-Identifier: AGPL-3.0-or-later
// Voice of a group ride (trial, test Worker only): push to talk, one rider at a time. Nothing is stored or logged.
//
//   GET /v2/voice/<room>   WebSocket; <room> = 64 hex digits derived from the group's code on the phones
//
// The server never sees the code and cannot listen: what it passes on is encrypted with a key that also comes from the code.
// Binary messages: [version=1][type: 0 start, 1 sound, 2 end][12 bytes nonce][encrypted]. Text messages, server to phone:
//   {"t":"n","n":3}  riders connected     {"t":"ok"}  you have the floor     {"t":"busy"}  another rider is talking
import { gjson } from "./http.js";

export const MAX_RIDERS = 40;
export const MAX_FRAME = 1200;
const QUIET_MS = 1500;      // without sound for this long, the floor is free again
const MAX_TURN_MS = 31_000; // one turn at most (the phones stop at 30 s)
const PER_SECOND = 40;      // messages of one rider

export async function handleVoice(request, env, url) {
  const m = url.pathname.match(/^\/v2\/voice\/([0-9a-f]{64})$/);
  if (!m) return gjson({ error: "not_found" }, 404);
  if ((request.headers.get("upgrade") || "").toLowerCase() !== "websocket") return gjson({ error: "websocket" }, 426);
  if (!env.VOICE) return gjson({ error: "unavailable" }, 503);
  return env.VOICE.get(env.VOICE.idFromName("v:" + m[1])).fetch(request);
}

export class VoiceRoom {
  constructor(state, env) {
    this.state = state;
    this.now = () => (env && env.__now ? env.__now() : Date.now());
    this.floor = null; // {ws, since, last}
    this.rate = new Map();
    state.setWebSocketAutoResponse?.(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch() {
    if (this.state.getWebSockets().length >= MAX_RIDERS) return gjson({ error: "full" }, 409);
    const { 0: client, 1: server } = new WebSocketPair();
    this.state.acceptWebSocket(server);
    this.count();
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws, msg) {
    if (typeof msg === "string") return;
    const b = new Uint8Array(msg);
    if (b.length < 14 || b.length > MAX_FRAME || b[0] !== 1 || b[1] > 2) return;
    const t = this.now();
    const sec = Math.floor(t / 1000);
    const r = this.rate.get(ws);
    const n = r && r.sec === sec ? r.n + 1 : 1;
    this.rate.set(ws, { sec, n });
    if (n > PER_SECOND) return;

    const f = this.floor;
    const free = !f || t - f.last > QUIET_MS || t - f.since > MAX_TURN_MS;
    if (f && f.ws === ws && t - f.since > MAX_TURN_MS && b[1] === 1) return; // the turn is over: press again
    if (f && f.ws !== ws && !free) {
      if (b[1] === 0) this.tell(ws, { t: "busy" });
      return;
    }
    if (b[1] === 2) { if (f && f.ws === ws) this.floor = null; } else if (!f || f.ws !== ws || b[1] === 0) this.floor = { ws, since: t, last: t };
    else f.last = t;
    if (b[1] === 0) this.tell(ws, { t: "ok" });
    for (const o of this.state.getWebSockets()) if (o !== ws) { try { o.send(msg); } catch { /* closing */ } }
  }

  webSocketClose(ws, code) { this.gone(ws); try { ws.close(code >= 3000 && code < 5000 ? code : 1000); } catch { /* already */ } }
  webSocketError(ws) { this.gone(ws); }

  gone(ws) {
    this.rate.delete(ws);
    if (this.floor && this.floor.ws === ws) this.floor = null;
    this.count(ws);
  }
  count(except) {
    const all = this.state.getWebSockets().filter((w) => w !== except);
    for (const w of all) this.tell(w, { t: "n", n: all.length });
  }
  tell(ws, o) { try { ws.send(JSON.stringify(o)); } catch { /* closing */ } }
}
