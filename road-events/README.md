# Road events

A Worker for the map of RideScreen: the closures, works, accidents and jams that the public sources of Spain tell, all in one
list. Apart from `telemetry/` and from `fuel-source/` on purpose: it has its own database and can be switched off without
touching anything else.

**Not deployed yet, and no workflow does it.**

It costs nothing: every source is free and there is no key. `GET /events` gives the whole list and the app looks for what is on
its route, so nobody has to tell where they are going. It keeps the last reading of each source and nothing else: no
addresses, no places, no log.

## The answer

    {"v":1,"feeds":[{"source":"dgt","at":1798804500,"events":[…]}]}

`at`: when that source was last read (s). Each event, with only the fields that are known:

| | |
|---|---|
| `id` | the same while it is the same notice |
| `k` | `works`, `accident`, `jam`, `hazard`, `snow`, `weather`: what it is |
| `x` | 1: nobody gets through |
| `r` | the road (`N-340`) or the street |
| `t` | the town |
| `p` | `[lat,lon]`, or `[lat,lon,lat,lon,…]` in the direction of travel of the side it is on |
| `b` | 1: both sides |
| `g` | for a single point, the course of the side it is on (1 to 360). Without `b` nor `g`, nobody says which side |
| `s`, `e` | since and until (s) |
| `h` | `[from,to]`, minutes of the day in Madrid: only then. It can go past midnight |
| `n` | how bad a jam is, 1 to 3 |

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

1. `wrangler d1 create ridescreen-road-events`, and its id in `wrangler.toml`.
2. `npm run deploy`. It needs the paid plan of Workers: reading the list of the DGT takes some 10 to 20 ms of CPU, and the free
   one allows 10.
3. After five minutes, `GET /events` has to bring the four sources, each with its `at`. One that is missing did not answer.
4. The address, in the `ROAD_EVENTS_URL` repository variable, for the app.
