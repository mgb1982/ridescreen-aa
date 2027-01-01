// How many requests HERE may still have. Its free allowance is by the month; here it is shared out by days, so that the
// first week does not leave the other three without traffic.

const DAY_MS = 86_400_000;

/** What today may use: what is left of the month, divided by the days left, today included. */
export function todaysShare(limit, usedBefore, now) {
  const date = new Date(now);
  const daysInMonth = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
  const daysLeft = daysInMonth - date.getUTCDate() + 1;
  return Math.max(0, Math.floor((limit - usedBefore) / daysLeft));
}

/**
 * Takes one request from today's share. True when there was one. The count goes up before asking HERE, never after: two
 * riders at the same moment cannot both take the last one, and an answer that never comes still counts.
 */
export async function take(db, limit, now) {
  const day = new Date(now).toISOString().slice(0, 10);
  const before = await db
    .prepare("SELECT COALESCE(SUM(n), 0) AS n FROM spent WHERE day >= ?1 AND day < ?2")
    .bind(day.slice(0, 8) + "01", day)
    .first();
  const share = todaysShare(limit, before?.n ?? 0, now);
  if (share <= 0) return false;
  const row = await db
    .prepare("INSERT INTO spent (day, n) VALUES (?1, 1) ON CONFLICT (day) DO UPDATE SET n = n + 1 WHERE n < ?2 RETURNING n")
    .bind(day, share)
    .first();
  return row != null;
}

/** HERE has said no: nobody asks it again until `until`. The count of the month stays as it was. */
export async function pause(db, until) {
  await db.prepare("INSERT INTO pause (id, until) VALUES (1, ?1) ON CONFLICT (id) DO UPDATE SET until = ?1").bind(until).run();
}

export async function pausedUntil(db) {
  return (await db.prepare("SELECT until FROM pause WHERE id = 1").first())?.until ?? 0;
}

/** Seconds until there is a new share. */
export const untilTomorrow = (now) => Math.ceil((DAY_MS - (now % DAY_MS)) / 1000);
