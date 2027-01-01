import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { barcelona, dgt, fromUtm30, hours, madrid, madridTime, sct } from "../src/events.js";
import streets from "../src/streets.js";

const data = (name) => readFileSync(new URL(`data/${name}`, import.meta.url), "utf8");
const NOW = Date.parse("2027-01-01T11:55:00Z"); // when the samples were taken
const by = (events, id) => events.find((e) => e.id === id);

test("DGT: a road closed in both directions", () => {
  const e = by(dgt(data("dgt.xml"), NOW), "dgt-30946956");
  assert.equal(e.r, "N-121-A");
  assert.equal(e.k, "works");
  assert.equal(e.x, 1);
  assert.equal(e.b, 1);
  assert.equal(e.p.length, 4);
  assert.equal(e.t, "Baztan");
});

test("DGT: one direction only, from where it starts to where it ends", () => {
  const e = by(dgt(data("dgt.xml"), NOW), "dgt-25624107"); // M-305, kilometre 0.7 to 0.95, growing
  assert.equal(e.x, 1);
  assert.equal(e.b, undefined);
  assert.equal(e.k, "hazard");
  const xml = data("dgt.xml");
  const record = xml.slice(xml.indexOf('id="25624107"'));
  const from = record.slice(record.indexOf("<loc:from "));
  assert.equal(e.p[0], Math.round(+/latitude>([-\d.]+)/.exec(from)[1] * 1e5) / 1e5);
});

test("DGT: closed on one side with the traffic going by the other is not a closed road", () => {
  const e = by(dgt(data("dgt.xml"), NOW), "dgt-20321927"); // A-32, and 20321928 opens the other side
  assert.equal(e.k, "works");
  assert.equal(e.x, undefined);
});

test("DGT: what is no business of a motorcycle, or is over, stays out", () => {
  const ids = dgt(data("dgt.xml"), NOW).map((e) => e.id);
  for (const out of ["30415629", "31526077", "28029007", "21113703", "27216349", "20321928"]) assert.ok(!ids.includes("dgt-" + out), out);
});

test("DGT: a vehicle that has stopped is over in an hour", () => {
  const e = by(dgt(data("dgt.xml"), NOW), "dgt-31532001"); // since 11:30
  assert.equal(e.k, "hazard");
  assert.equal(e.e - e.s, 3600);
  assert.ok(e.p.length === 2 && e.g > 0);
  assert.equal(by(dgt(data("dgt.xml"), NOW), "dgt-31526079").e, undefined); // the rest, only when they say it
});

test("DGT: snow, fog, an accident and a landslide", () => {
  const events = dgt(data("dgt.xml"), NOW);
  assert.equal(by(events, "dgt-31526079").k, "snow"); // chains
  assert.equal(by(events, "dgt-31505470").k, "snow"); // closed by the snow
  assert.equal(by(events, "dgt-31505470").x, 1);
  assert.equal(by(events, "dgt-31430022").k, "weather");
  assert.ok(events.some((e) => e.k === "accident"));
});

test("DGT: a single point", () => {
  const e = by(dgt(data("dgt.xml"), NOW), "dgt-16676270");
  assert.deepEqual(e.p, [41.70517, -0.02555]);
  assert.equal(e.b, 1);
});

test("Trànsit: works, closures, hours and sides", () => {
  const events = sct(data("sct.xml"), NOW);
  const road = (r) => events.filter((e) => e.r === r);
  assert.deepEqual(road("C-13")[0].h, [420, 960]);
  assert.equal(road("C-13")[0].b, 1);
  const closed = road("A-2").find((e) => e.x);
  assert.ok(closed.g > 45 && closed.g < 180, `towards Barcelona: ${closed.g}`); // the kilometres of the A-2 grow eastwards
  assert.ok(road("A-2").some((e) => e.g > 225 && e.g < 330));
  assert.equal(road("BV-4608")[0].x, 1);
  assert.equal(road("BV-4608")[0].g, undefined); // nothing else on that road tells the side
  assert.equal(road("BV-4023")[0].x, undefined); // closed, but not to everybody
  assert.deepEqual([road("B-20")[0].x, road("B-20")[0].h], [1, [1320, 360]]); // "TALL TOTAL EN HORARI NOCTURN"
});

test("hours", () => {
  assert.deepEqual(hours("HORARI: 7 a 16h"), [420, 960]);
  assert.deepEqual(hours("HORARI: 22:30 a 5h"), [1350, 300]);
  assert.equal(hours("BARCELONA"), undefined);
});

test("Barcelona: jams and streets closed, and nothing of an old reading", () => {
  const events = barcelona(data("barcelona.dat"), NOW, streets);
  assert.ok(events.length > 5);
  assert.ok(events.every((e) => e.x || (e.k === "jam" && e.n >= 2)));
  assert.ok(events.every((e) => e.p.length >= 4 && e.p.length % 2 === 0 && e.r));
  assert.deepEqual(barcelona(data("barcelona.dat"), NOW + 3_600_000, streets), []);
});

test("Madrid: only the counters that work and have a queue, and where they are", () => {
  const events = madrid(data("madrid.xml"), NOW);
  assert.equal(events.length, 3);
  assert.ok(events.every((e) => e.k === "jam" && e.p[0] > 40.3 && e.p[0] < 40.6 && e.p[1] < -3.5 && e.p[1] > -3.9));
  assert.equal(events[0].r, "SEPULVEDA");
  assert.deepEqual(madrid(data("madrid.xml"), NOW + 3_600_000), []);
});

test("UTM: the Puerta del Sol", () => {
  const [lat, lon] = fromUtm30(440291, 4474254);
  assert.ok(Math.abs(lat - 40.4168) < 0.0005 && Math.abs(lon + 3.7038) < 0.0005, `${lat}, ${lon}`);
});

test("the time of Spain, in winter, in summer and on the nights it changes", () => {
  assert.equal(madridTime("20270101125052"), Date.parse("2027-01-01T11:50:52Z"));
  assert.equal(madridTime("20270715090000"), Date.parse("2027-07-15T07:00:00Z"));
  assert.equal(madridTime("20270328015900"), Date.parse("2027-03-28T00:59:00Z"));
  assert.equal(madridTime("20270328030000"), Date.parse("2027-03-28T01:00:00Z"));
  assert.equal(madridTime("20271031040000"), Date.parse("2027-10-31T03:00:00Z"));
});
