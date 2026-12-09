// SPDX-License-Identifier: AGPL-3.0-or-later
import { PROTO_MAX } from "./core.js";

export const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-methods": "POST, OPTIONS",
  "access-control-allow-headers": "authorization, content-type, x-rs-proto",
  "access-control-expose-headers": "x-rs-proto",
  "access-control-max-age": "86400",
};

/** Every group response: JSON, the protocol number in the body and in X-RS-Proto, never cached. */
export function gjson(o, status = 200, headers = {}) {
  return new Response(JSON.stringify({ ...o, proto: PROTO_MAX }), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "x-rs-proto": String(PROTO_MAX),
      ...CORS,
      ...headers,
    },
  });
}
