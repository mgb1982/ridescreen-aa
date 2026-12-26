// Tests of src/index.js with a key pair of our own in the place of GitHub's. Runs in Chromium via run_fuel.py (no Node on the dev PC).
import worker, { AUDIENCE, ISSUER, REPOSITORY_ID, SOURCES, isOurWorkflow } from "../src/index.js";

const NOW = Math.floor(Date.now() / 1000);
const RSA = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]) };
const b64 = (data) => btoa(String.fromCharCode(...new Uint8Array(data))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const part = (object) => b64(new TextEncoder().encode(JSON.stringify(object)));

export async function runAll() {
  const failures = [];
  let passed = 0;
  const is = (name, got, want) => {
    if (JSON.stringify(got) === JSON.stringify(want)) passed++;
    else failures.push(`${name}: ${JSON.stringify(got)} instead of ${JSON.stringify(want)}`);
  };

  const github = await crypto.subtle.generateKey(RSA, true, ["sign", "verify"]);
  const stranger = await crypto.subtle.generateKey(RSA, true, ["sign", "verify"]);
  const jwk = { ...(await crypto.subtle.exportKey("jwk", github.publicKey)), kid: "k1", use: "sig" };

  const good = { iss: ISSUER, aud: AUDIENCE, repository_id: REPOSITORY_ID, nbf: NOW - 300, iat: NOW, exp: NOW + 300 };
  const sign = async (claims = {}, header = {}, pair = github) => {
    const signed = `${part({ typ: "JWT", alg: "RS256", kid: "k1", ...header })}.${part({ ...good, ...claims })}`;
    return `${signed}.${b64(await crypto.subtle.sign(RSA.name, pair.privateKey, new TextEncoder().encode(signed)))}`;
  };

  // --- the network: GitHub's keys, and what each host of the Ministry answers
  let asked = [];
  let ministry = {};
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, options = {}) => {
    asked.push({ url: String(url), headers: options.headers || {} });
    if (String(url).startsWith(ISSUER)) return new Response(JSON.stringify({ keys: [jwk] }));
    const answer = ministry[String(url)];
    if (answer instanceof Error) throw answer;
    return answer;
  };
  const list = () => new Response('{"Fecha":"x"}', { headers: { "Content-Type": "application/json; charset=utf-8" } });
  const down = () => new Response("<h2>Service Unavailable</h2>", { status: 503, headers: { "Content-Type": "text/html" } });
  const call = async (token, method = "GET") => {
    asked = [];
    const headers = token ? { Authorization: `Bearer ${token}` } : {};
    const answer = await worker.fetch(new Request("https://fuel.example/", { method, headers }));
    return { status: answer.status, source: answer.headers.get("X-Source"), body: await answer.text() };
  };

  try {
    // --- who is calling
    is("a token of ours", await isOurWorkflow(await sign()), true);
    is("another repository", await isOurWorkflow(await sign({ repository_id: "1" })), false);
    is("a token without repository", await isOurWorkflow(await sign({ repository_id: undefined })), false);
    is("a token for somebody else", await isOurWorkflow(await sign({ aud: "sts.amazonaws.com" })), false);
    is("another issuer", await isOurWorkflow(await sign({ iss: "https://example.com" })), false);
    is("expired", await isOurWorkflow(await sign({ exp: NOW - 120 })), false);
    is("just expired, within the leeway", await isOurWorkflow(await sign({ exp: NOW - 20 })), true);
    is("not valid yet", await isOurWorkflow(await sign({ nbf: NOW + 600 })), false);
    is("without an end", await isOurWorkflow(await sign({ exp: undefined })), false);
    is("signed by somebody else", await isOurWorkflow(await sign({}, {}, stranger)), false);
    is("a key GitHub does not have", await isOurWorkflow(await sign({}, { kid: "k2" })), false);
    is("no signature wanted", await isOurWorkflow(await sign({}, { alg: "none" })), false);
    const [head, , signature] = (await sign()).split(".");
    is("claims changed after signing", await isOurWorkflow(`${head}.${part({ ...good, exp: NOW + 9e6 })}.${signature}`), false);
    for (const junk of ["", "a", "a.b", "a.b.c", "a.b.c.d", "....", "ñ.ñ.ñ"]) is(`junk ${junk}`, await isOurWorkflow(junk), false);

    // --- strangers get nothing, and cause no request
    ministry = { [SOURCES[0]]: list(), [SOURCES[1]]: list() };
    is("no token", (await call(null)).status, 403);
    is("no token: nothing asked", asked.length, 0);
    is("a stranger's repository", (await call(await sign({ repository_id: "1" }))).status, 403);
    is("a stranger's repository: nothing asked", asked.length, 0);
    is("only GET", (await call(await sign(), "POST")).status, 405);

    // --- the list
    ministry = { [SOURCES[0]]: list(), [SOURCES[1]]: list() };
    is("the first host", await call(await sign()), { status: 200, source: "energia.serviciosmin.gob.es", body: '{"Fecha":"x"}' });
    is("the first host is enough", asked.map((a) => a.url), [`${ISSUER}/.well-known/jwks`, SOURCES[0]]);
    is("the token stays here", JSON.stringify(asked).includes("Authorization"), false);
    ministry = { [SOURCES[0]]: down(), [SOURCES[1]]: list() };
    is("the second host", (await call(await sign())).source, "sedeaplicaciones.minetur.gob.es");
    ministry = { [SOURCES[0]]: new DOMException("late", "TimeoutError"), [SOURCES[1]]: list() };
    is("the second host after a time-out", (await call(await sign())).source, "sedeaplicaciones.minetur.gob.es");
    ministry = { [SOURCES[0]]: new Response("<html>", { headers: { "Content-Type": "text/html" } }), [SOURCES[1]]: down() };
    is("a web page is not the list", await call(await sign()),
       { status: 502, source: null, body: "energia.serviciosmin.gob.es: HTTP 200\nsedeaplicaciones.minetur.gob.es: HTTP 503\n" });
    ministry = { [SOURCES[0]]: new TypeError("no route"), [SOURCES[1]]: down() };
    is("both down", (await call(await sign())).body, "energia.serviciosmin.gob.es: TypeError\nsedeaplicaciones.minetur.gob.es: HTTP 503\n");
  } finally {
    globalThis.fetch = realFetch;
  }
  return { passed, failed: failures.length, failures };
}
