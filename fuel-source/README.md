# Fuel prices, asked from Madrid

A small Cloudflare Worker (`ridescreen-fuel`) that passes on the Ministry's open data list of fuel stations.

- **Why:** since 9 Dec 2026 the only host of the Ministry that works (`energia.serviciosmin.gob.es`) answers just inside the
  European Union. `pages.yml` runs on GitHub's machines in the United States, so the site went on with the prices of that day.
- **What it does:** `GET /` returns the list as it comes (12 MB). `scripts/fuel_tiles.py` cuts it into tiles, as before.
- **Who may use it:** only workflow runs of this repository. They show the identity token GitHub gives them
  (`permissions: id-token: write`, audience `ridescreen-fuel`), so there is no key.
- **What it keeps:** nothing.
- **Deploy:** `.github/workflows/fuel-source.yml`, on a push that touches this folder. Its address is the `FUEL_SOURCE_URL`
  repo variable.
- **Tests:** `py -3 -I -X utf8 fuel-source\test\run_fuel.py` (Chromium through Python Playwright, no Node needed).
