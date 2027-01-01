import assert from "node:assert/strict";
import { test } from "node:test";
import { take, todaysShare, untilTomorrow } from "../src/budget.js";
import { testDb } from "./db.js";

const at = (text) => Date.parse(text);

test("the month is shared out by days, and what a quiet day leaves goes to the rest", () => {
  assert.equal(todaysShare(4500, 0, at("2027-01-01T00:00:00Z")), 145);
  assert.equal(todaysShare(4500, 0, at("2027-01-16T12:00:00Z")), 281);
  assert.equal(todaysShare(4500, 4400, at("2027-01-31T23:00:00Z")), 100);
  assert.equal(todaysShare(4500, 4500, at("2027-01-20T10:00:00Z")), 0);
  assert.equal(todaysShare(4500, 9000, at("2027-01-20T10:00:00Z")), 0);
  assert.equal(todaysShare(4500, 0, at("2028-02-29T10:00:00Z")), 4500);
});

test("when the share of the day is gone there is no more until tomorrow", async () => {
  const db = testDb();
  const now = at("2027-01-31T10:00:00Z");
  for (let i = 0; i < 3; i++) assert.equal(await take(db, 3, now), true);
  assert.equal(await take(db, 3, now), false);
  assert.equal(await take(db, 3, at("2027-02-01T00:00:01Z")), false); // 3 in 28 days: none a day
  assert.equal(await take(db, 28, at("2027-02-01T00:00:01Z")), true);
});

test("a whole year of riders who never stop asking never goes over the limit of any month", async () => {
  const db = testDb();
  const limit = 400;
  for (let day = at("2027-01-01T09:00:00Z"); day < at("2028-01-01T00:00:00Z"); day += 86_400_000) {
    for (let i = 0; i < 60; i++) await take(db, limit, day);
  }
  const months = db.sqlite.prepare("SELECT substr(day, 1, 7) AS m, SUM(n) AS n FROM spent GROUP BY m").all();
  assert.equal(months.length, 12);
  for (const { m, n } of months) assert.ok(n <= limit && n > limit - 31, `${m}: ${n}`);
});

test("until tomorrow", () => assert.equal(untilTomorrow(at("2027-01-01T23:59:00Z")), 60));
