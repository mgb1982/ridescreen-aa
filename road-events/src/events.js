// What the public sources of Spain say about the roads right now, all turned into the same small list:
//
//   { id, k, x, r, t, p, b, g, s, e, h }
//
//   k  works | accident | jam | hazard | snow | weather
//   x  1 when nobody gets through (in the direction told by p, or by g)
//   r  the road as its signs call it ("N-340"), or the street
//   t  the town
//   p  [lat, lon] or [lat, lon, lat, lon, …] in the direction of travel
//   b  1 when it is for both directions
//   g  for a single point: which way the affected side goes, in degrees. Without b and without g, nobody knows the side
//   s, e  since and until, in seconds
//   h  [from, to] in minutes of the day, when it is only for some hours
//   n  how bad a jam is, 1 to 3
//
// What is of no use on a motorcycle stays out: bans on lorries, bus and car-pool lanes, slip roads, speed signs.

const between = (text, open, close, from = 0) => {
  const i = text.indexOf(open, from);
  if (i < 0) return "";
  const start = i + open.length;
  const j = text.indexOf(close, start);
  return j < 0 ? "" : text.slice(start, j);
};
const all = (text, open, close) => {
  const found = [];
  for (let i = text.indexOf(open); i >= 0; i = text.indexOf(open, i)) {
    const start = i + open.length;
    const j = text.indexOf(close, start);
    if (j < 0) break;
    found.push(text.slice(start, j));
    i = j;
  }
  return found;
};
const unescape = (text) =>
  text.includes("&")
    ? text.replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(+n)).replace(/&amp;/g, "&")
    : text;
const seconds = (date) => {
  const ms = Date.parse(date);
  return Number.isNaN(ms) ? undefined : Math.floor(ms / 1000);
};
const place = (n) => Math.round(n * 1e5) / 1e5;
/** Leaves out what is not told, so that it does not travel. */
const clean = (event) => {
  for (const key of Object.keys(event)) if (event[key] === undefined || event[key] === "" || event[key] === 0) delete event[key];
  return event;
};

// ---------------------------------------------------------------------------------------------- DGT (DATEX II, all Spain
// but Catalonia and the Basque Country)

const OTHER_VEHICLES = /^(heavyVehicle|bus|lorry|articulatedVehicle|vehicleWithTrailer|highSidedVehicle|agriculturalVehicle|constructionOrMaintenanceVehicle|vehicleCarryingHazardousGoods|carWithTrailer|carWithCaravan|articulatedBus)$/;
const NOT_FOR_US = [">exitSlipRoad<", ">entrySlipRoad<", ">carPoolLane<", ">busLane<"];
const SNOW = /snow|frost|ice|slush|blizzard|avalanche/i;

function dgtKind(causes, cause, management) {
  if (management === "useSnowChainsOrTyres") return "snow";
  switch (cause) {
    case "roadMaintenance":
      return "works";
    case "accident":
      return "accident";
    case "abnormalTraffic":
    case "congestion":
      return "jam";
    case "poorEnvironment":
      return SNOW.test(causes) ? "snow" : "weather";
    default:
      return "hazard";
  }
}

/**
 * Reads forwards only, each search from where the last one ended: the list is 2 MB long. The order of
 * the elements is the one of the schema: validity, cause, lanes, road, place (the end of the stretch comes before its start),
 * side, vehicles and measure.
 */
class Reader {
  constructor(text) {
    this.text = text;
    this.at = 0;
  }
  /** What follows `open`, up to the next "<". Empty, and without moving, when it is not there or comes after `limit`. */
  next(open, limit = this.text.length) {
    const i = this.text.indexOf(open, this.at);
    if (i < 0 || i >= limit) return "";
    const start = i + open.length;
    const end = this.text.indexOf("<", start);
    this.at = this.text.indexOf(">", end) + 1; // past its closing tag, which has the same name
    return this.text.slice(start, end);
  }
  /** Everything up to `mark`, and goes there. */
  upTo(mark) {
    const i = this.text.indexOf(mark, this.at);
    if (i < 0) return "";
    const part = this.text.slice(this.at, i);
    this.at = i;
    return part;
  }
}

export function dgt(xml, now) {
  const found = new Map();
  const contraflow = new Set(); // roads on which the traffic goes by the other side
  for (const record of xml.split("<sit:situationRecord ").slice(1)) {
    if (record.startsWith('xsi:type="sit:SpeedManagement"')) continue;
    const id = between(record, ' id="', '"');
    const read = new Reader(record);
    const validity = read.upTo("</sit:validity>");
    const since = seconds(between(validity, "overallStartTime>", "<"));
    let until = seconds(between(validity, "overallEndTime>", "<"));
    if (until !== undefined && until * 1000 < now) continue;
    if (since !== undefined && since * 1000 > now + 86_400_000) continue;
    const causes = read.upTo("</sit:cause>");
    // The tow trucks and the emergency beacons of cars tell of a vehicle that has stopped. The DGT takes each one off after an
    // hour and does not say so: with its end written, it also goes when the list is not read for a while,
    // and nobody who would get there later is told.
    if (until === undefined && since !== undefined && causes.includes(">vehicleStuck<") && record.startsWith('xsi:type="sit:GenericSituationRecord"')) until = since + 3600;
    const cause = between(causes, "causeType>", "<");

    const lanes = read.upTo("roadName>");
    if (NOT_FOR_US.some((word) => lanes.includes(word))) continue;
    const road = unescape(read.next("roadName>")).trim();
    const side = read.next("tpegDirection>");
    const ends = [];
    let town = "";
    while (ends.length < 2) {
      const lat = +read.next("latitude>");
      if (!lat) break;
      ends.push({ lat, lon: +read.next("longitude>"), km: +read.next("kilometerPoint>") });
      town ||= read.next("municipality>");
    }
    if (!ends.length || ends.some((x) => !x.lat || !x.lon)) continue; // (0, 0) is nowhere in Spain
    const both = read.next("tpegDirectionRoad>") === "both";
    const vehicles = [];
    for (let v = read.next("vehicleType>"); v; v = read.next("vehicleType>")) vehicles.push(v);
    if (vehicles.length && vehicles.every((v) => OTHER_VEHICLES.test(v))) continue;
    const management = read.next("ManagementType>");
    if (management === "weightRestrictionInOperation") continue;

    const km = ends.map((x) => x.km).sort((a, b) => a - b).join("-");
    if (management === "useOfSpecifiedLanesOrCarriagewaysAllowed") {
      contraflow.add(road + " " + km);
      continue;
    }
    const p = ends.reverse().flatMap((x) => [place(x.lat), place(x.lon)]);
    const event = {
      id: "dgt-" + id,
      k: dgtKind(causes, cause, management),
      x: management === "roadClosed" || management === "carriagewayClosures" ? 1 : 0,
      r: road,
      t: unescape(town),
      p: p.length === 4 && p[0] === p[2] && p[1] === p[3] ? p.slice(0, 2) : p,
      b: both ? 1 : 0,
      s: since,
      e: until,
      km,
    };
    if (event.p.length === 2 && !both) event.g = compass(side);
    // The same stretch comes several times, once for each measure taken: the worst one is kept.
    const key = `${road} ${event.p.join()} ${event.k}`;
    const known = found.get(key);
    if (!known || event.x > known.x) found.set(key, event);
  }
  const events = [...found.values()];
  // One side closed and the other shared by both directions: slow, but the road is open.
  for (const e of events) if (e.x && !e.b && contraflow.has(e.r + " " + e.km)) e.x = 0;
  for (const e of events) delete e.km;
  return events.map(clean);
}

const WINDS = ["north", "northEast", "east", "southEast", "south", "southWest", "west", "northWest"];
const compass = (direction) => {
  const i = WINDS.indexOf(direction.replace(/Bound$/, ""));
  return i < 0 ? undefined : i * 45 || 360; // 360 and not 0, which would be taken as not told
};

// ---------------------------------------------------------------------------------------------- Trànsit (Catalonia)

export function sct(xml, now) {
  const events = [];
  for (const feature of all(xml, "<gml:featureMember>", "</gml:featureMember>")) {
    const tag = (name) => unescape(between(feature, `<cite:${name}>`, "<")).trim();
    const [lon, lat] = between(feature, 'ts=" ">', "<").split(",").map(Number);
    if (!lat || !lon) continue;
    const since = seconds(tag("data"));
    if (since !== undefined && since * 1000 > now + 86_400_000) continue;
    const what = `${tag("descripcio_tipus")} ${tag("causa")} ${tag("descripcio")}`.toLowerCase();
    const note = tag("cap_a");
    const way = tag("sentit");
    events.push({
      id: "sct-" + tag("identificador"),
      k: sctKind(what),
      x: (/tallada|tancada/i.test(tag("descripcio")) || /tall total/i.test(note)) && !/veïns/i.test(note) ? 1 : 0,
      r: tag("carretera"),
      p: [place(lat), place(lon)],
      b: /ambdós|ambdos/i.test(way) ? 1 : 0,
      s: since,
      h: hours(note),
      up: /^creixent/i.test(way) ? 1 : /^decreixent/i.test(way) ? -1 : 0,
      km: +tag("pk_inici") || 0,
    });
  }
  // It tells the side as "growing" or "shrinking" kilometres, and a single point. Another notice of the same road, at another
  // kilometre, shows which way they grow.
  for (const e of events) {
    if (!e.up) continue;
    let near = null;
    for (const o of events) {
      const apart = Math.abs(o.km - e.km);
      if (o.r === e.r && apart >= 0.5 && apart <= 25 && (!near || apart < Math.abs(near.km - e.km))) near = o;
    }
    if (near) e.g = bearing(near.km > e.km === e.up > 0 ? [e.p, near.p] : [near.p, e.p]) || 360;
  }
  for (const e of events) {
    delete e.up;
    delete e.km;
  }
  return events.map(clean);
}

const sctKind = (what) =>
  /retenci|congesti|circulació (lenta|intensa|densa)/.test(what) ? "jam"
  : /accident|col·lisió|xoc|bolcad/.test(what) ? "accident"
  : /neu|gel|cadenes|nevad/.test(what) ? "snow"
  : /boira|vent|pluja|visibilitat/.test(what) ? "weather"
  : /obres/.test(what) ? "works"
  : "hazard";

/** "HORARI: 7 a 16h" → [420, 960]; "HORARI NOCTURN" → from ten at night to six. */
export function hours(note) {
  const m = /HORARI\D*(\d{1,2})(?:[:.](\d\d))?\s*h?\s*a\s*(\d{1,2})(?:[:.](\d\d))?/i.exec(note);
  if (m) return [+m[1] * 60 + +(m[2] || 0), +m[3] * 60 + +(m[4] || 0)];
  return /NOCTURN/i.test(note) ? [22 * 60, 6 * 60] : undefined;
}

const bearing = ([a, b]) => {
  const east = (b[1] - a[1]) * Math.cos((a[0] * Math.PI) / 180);
  return Math.round((Math.atan2(east, b[0] - a[0]) * 180) / Math.PI + 360) % 360;
};

// ---------------------------------------------------------------------------------------------- Barcelona

/** `streets`: number → [name, lat, lon, lat, lon, …], made by scripts/barcelona_streets.py. */
export function barcelona(text, now, streets) {
  const events = [];
  for (const line of text.split("\n")) {
    const [number, when, state] = line.trim().split("#");
    const jam = state === "4" ? 2 : state === "5" ? 3 : 0;
    if (!jam && state !== "6") continue;
    const street = streets[number];
    if (!street || now - madridTime(when) > 30 * 60_000) continue;
    events.push(clean({ id: "bcn-" + number, k: jam ? "jam" : "hazard", x: state === "6" ? 1 : 0, n: jam, r: street[0], t: "Barcelona", p: street.slice(1) }));
  }
  return events;
}

/** "20270101125052", in the time of Spain, to milliseconds. */
export function madridTime(digits) {
  const n = (from, to) => +digits.slice(from, to);
  const utc = Date.UTC(n(0, 4), n(4, 6) - 1, n(6, 8), n(8, 10), n(10, 12), n(12, 14));
  // Summer time: from the last Sunday of March to the last one of October, at one in the morning UTC.
  const lastSunday = (month) => {
    const last = new Date(Date.UTC(n(0, 4), month + 1, 0));
    return Date.UTC(n(0, 4), month, last.getUTCDate() - last.getUTCDay(), 1);
  };
  const winter = utc - 3_600_000;
  return winter >= lastSunday(2) && winter < lastSunday(9) ? winter - 3_600_000 : winter;
}

// ---------------------------------------------------------------------------------------------- Madrid

/** One point for each counter with queues (2) or a jam (3). On their own they say little: the app wants several in a row. */
export function madrid(xml, now) {
  const [date, time] = between(xml, "<fecha_hora>", "<").split(" ");
  const read = madridTime(date.split("/").reverse().join("") + time.replaceAll(":", ""));
  if (!(now - read < 30 * 60_000)) return [];
  const events = [];
  const LEVEL = "<nivelServicio>";
  for (let i = xml.indexOf(LEVEL); i >= 0; i = xml.indexOf(LEVEL, i + 200)) {
    const level = xml.charCodeAt(i + LEVEL.length) - 48;
    if (level !== 2 && level !== 3) continue;
    const start = xml.lastIndexOf("<pm>", i);
    const point = xml.slice(start, xml.indexOf("</pm>", i));
    if (between(point, "<error>", "<") !== "N") continue;
    const [lat, lon] = fromUtm30(number(between(point, "<st_x>", "<")), number(between(point, "<st_y>", "<")));
    if (!(lat > 40 && lat < 41)) continue;
    const name = unescape(between(point, "<descripcion>", "<")).replace(/^\(TACTICO\)\s*/i, "").replace(/\s*(Ø|nº|,|\(| [NSEO]{1,2}-[NSEO]{1,2}).*$/i, "").trim();
    events.push({ id: "mad-" + between(point, "<idelem>", "<"), k: "jam", n: level, r: name, t: "Madrid", p: [place(lat), place(lon)] });
  }
  return events;
}

const number = (text) => +text.replace(",", ".");

/** UTM zone 30 north (ETRS89) to latitude and longitude, good to a metre. */
export function fromUtm30(east, north) {
  const a = 6378137, f = 1 / 298.257222101, k0 = 0.9996;
  const e2 = f * (2 - f), e1 = (1 - Math.sqrt(1 - e2)) / (1 + Math.sqrt(1 - e2)), ep2 = e2 / (1 - e2);
  const mu = north / k0 / (a * (1 - e2 / 4 - (3 * e2 ** 2) / 64 - (5 * e2 ** 3) / 256));
  const phi = mu + ((3 * e1) / 2 - (27 * e1 ** 3) / 32) * Math.sin(2 * mu) + ((21 * e1 ** 2) / 16) * Math.sin(4 * mu) + ((151 * e1 ** 3) / 96) * Math.sin(6 * mu);
  const s = Math.sin(phi), c = Math.cos(phi), t = Math.tan(phi) ** 2, cc = ep2 * c * c;
  const n = a / Math.sqrt(1 - e2 * s * s), r = (a * (1 - e2)) / (1 - e2 * s * s) ** 1.5, d = (east - 500000) / (n * k0);
  const lat = phi - ((n * Math.tan(phi)) / r) * (d ** 2 / 2 - ((5 + 3 * t + 10 * cc - 4 * cc ** 2 - 9 * ep2) * d ** 4) / 24);
  const lon = (d - ((1 + 2 * t + cc) * d ** 3) / 6 + ((5 - 2 * cc + 28 * t) * d ** 5) / 120) / c;
  return [(lat * 180) / Math.PI, (lon * 180) / Math.PI - 3];
}
