# Traffic

A Worker for the map of RideScreen: routes that know about the traffic (HERE) and the closures, works, accidents and jams
that the public sources of Spain tell. Apart from `telemetry/` and from `fuel-source/` on purpose: it has its own database and
can be switched off without touching anything else.

**Not deployed yet, and no workflow does it.**

## It costs nothing

HERE gives a number of requests a month for free (5,000). `HERE_MONTHLY_LIMIT` is below it, the count goes up *before* each
request, and what is left of the month is shared out by days, so that the traffic does not run out in the first week. When
there are no more, the app uses the routes it has always had. The closures do not count.

Best with an account of HERE that has no card: then it cannot send a bill at all.

## What it keeps

How many requests each day, and the last reading of each source. No addresses, no places, no log. The route travels in the
body of the request and is passed on to HERE, which sees the address of Cloudflare and not the one of the rider.

`GET /events` gives the whole list and the app looks for what is on its route: nobody has to tell where they are going.

## Sources

| | What | Every | Terms |
|---|---|---|---|
| DGT (`nap.dgt.es`) | closures, works, snow, accidents: all Spain but Catalonia and the Basque Country | 5 min | reuse allowed, naming the source |
| Servei Català de Trànsit | the same in Catalonia | 5 min | reuse allowed, naming the source |
| Ajuntament de Barcelona | streets with jams or closed | 5 min | CC BY 4.0 |
| Ayuntamiento de Madrid | counters with queues | 5 min | reuse allowed, naming the source |

The Basque Country publishes its incidents without telling when they end, so they are left out.

## Tests

    npm test

They need nothing installed (Node 24 or later). `test/data/` holds a few real notices of 1 January 2027.

## To deploy it, when it is decided

1. `wrangler d1 create ridescreen-traffic`, and its id in `wrangler.toml`.
2. `wrangler secret put HERE_API_KEY` (optional: without it there are closures and no traffic).
3. `npm run deploy`.
4. The address, in the `TRAFFIC_URL` repository variable, for the app.
