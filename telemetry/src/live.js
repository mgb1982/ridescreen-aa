// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen AA — "share my ride live": a temporary link that shows where the rider is.
//
//   POST /v1/live                 start → {id, token, url}            (from the app)
//   POST /v1/live/<id>            position {lat,lon,spd,ts} + Bearer token (from the app, ~every 10 s)
//   POST /v1/live/<id>/end        stop sharing (Bearer token)
//   GET  /v1/live/<id>/pos        latest position + short trail (the page polls this)
//   GET  /l/<id>                  the page people open from WhatsApp
//
// A session lives at most MAX_HOURS. Ending it deletes its positions at once; an expired one stops showing them at
// once and the hourly cleanup deletes them. The empty session stays DELETE_AFTER_END_H, so the page can say it ended.

const MAX_HOURS = 12;
const DELETE_AFTER_END_H = 24;
const TRAIL_POINTS = 120;
const MIN_UPDATE_MS = 4_000;

export async function handleLive(request, env, url) {
  const p = url.pathname;
  if (request.method === "GET" && p.startsWith("/l/")) return page(p.slice(3), pageLanguage(request.headers.get("accept-language")));
  if (request.method === "POST" && p === "/v1/live") return start(request, env, url);
  const m = p.match(/^\/v1\/live\/([A-Za-z0-9]{12})(\/end|\/pos)?$/);
  if (!m) return null;
  const [, id, tail] = m;
  if (request.method === "GET" && tail === "/pos") return pos(env, id, Number(url.searchParams.get("since")) || 0);
  if (request.method === "POST" && !tail) return update(request, env, id);
  if (request.method === "POST" && tail === "/end") return end(request, env, id);
  return null;
}

export async function cleanupLive(env) {
  const now = Date.now();
  const old = now - DELETE_AFTER_END_H * 3_600_000;
  // Expired without an end (phone dead, no coverage): no position may stay.
  const over = await env.DB.prepare(
    "SELECT id FROM live WHERE (ended_at IS NOT NULL OR expires_at < ?) AND last_ts IS NOT NULL"
  ).bind(now).all();
  for (const r of over.results) await env.DB.batch(wipe(env, r.id));
  // Ended (or expired) sessions older than a day: drop them with their points.
  const gone = await env.DB.prepare(
    "SELECT id FROM live WHERE (ended_at IS NOT NULL AND ended_at < ?1) OR expires_at < ?1"
  ).bind(old).all();
  for (const r of gone.results) {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM live_points WHERE id = ?").bind(r.id),
      env.DB.prepare("DELETE FROM live WHERE id = ?").bind(r.id),
    ]);
  }
}

/** Statements that delete every position of a session, keeping the session itself. */
function wipe(env, id) {
  return [
    env.DB.prepare("DELETE FROM live_points WHERE id = ?").bind(id),
    env.DB.prepare("UPDATE live SET lat = NULL, lon = NULL, spd = NULL, last_ts = NULL, last_update = NULL WHERE id = ?").bind(id),
  ];
}

async function start(request, env, url) {
  const b = await request.json().catch(() => ({}));
  const name = String(b.name || "").slice(0, 40);
  const now = Date.now();
  // Abuse guard without storing IPs: a global cap of new links per hour.
  const r = await env.DB.prepare(
    "INSERT INTO rate (key, bucket, n) VALUES ('live', ?, 1) ON CONFLICT(key, bucket) DO UPDATE SET n = n + 1 RETURNING n"
  ).bind(Math.floor(now / 3_600_000)).first();
  if (r && r.n > 200) return json({ error: "busy" }, 429);
  const id = randomId(12);
  const token = randomId(32);
  await env.DB.prepare(
    "INSERT INTO live (id, token_hash, name, created_at, expires_at) VALUES (?, ?, ?, ?, ?)"
  ).bind(id, await sha(token), name, now, now + MAX_HOURS * 3_600_000).run();
  return json({ id, token, url: `${url.origin}/l/${id}`, expiresAt: now + MAX_HOURS * 3_600_000 });
}

async function auth(request, env, id) {
  const row = await env.DB.prepare("SELECT * FROM live WHERE id = ?").bind(id).first();
  if (!row) return null;
  const h = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  if (!h || (await sha(h)) !== row.token_hash) return null;
  return row;
}

async function update(request, env, id) {
  const row = await auth(request, env, id);
  if (!row) return json({ error: "unknown" }, 404);
  const now = Date.now();
  if (row.ended_at || now > row.expires_at) return json({ ended: true }, 410);
  if (row.last_ts && now - row.last_update < MIN_UPDATE_MS) return json({ ok: true, throttled: true });
  const b = await request.json().catch(() => null);
  const lat = Number(b && b.lat), lon = Number(b && b.lon);
  if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
    return json({ error: "bad position" }, 400);
  }
  const spd = Math.max(0, Math.min(400, Math.round(Number(b.spd) || 0)));
  const ts = Number.isFinite(Number(b.ts)) ? Math.min(Number(b.ts), now) : now;
  await env.DB.batch([
    env.DB.prepare(
      "UPDATE live SET lat = ?, lon = ?, spd = ?, last_ts = ?, last_update = ? WHERE id = ? AND ended_at IS NULL"
    ).bind(lat, lon, spd, ts, now, id),
    // Only while open: a position that crosses with the end on the way must not be stored again.
    env.DB.prepare(
      "INSERT INTO live_points (id, ts, lat, lon) SELECT id, ?, ?, ? FROM live WHERE id = ? AND ended_at IS NULL"
    ).bind(ts, lat, lon, id),
  ]);
  return json({ ok: true, expiresAt: row.expires_at });
}

async function end(request, env, id) {
  const row = await auth(request, env, id);
  if (!row) return json({ error: "unknown" }, 404);
  // Repeatable: the apps retry until they get a 200.
  await env.DB.batch([
    env.DB.prepare("UPDATE live SET ended_at = ? WHERE id = ? AND ended_at IS NULL").bind(Date.now(), id),
    ...wipe(env, id),
  ]);
  return json({ ok: true });
}

async function pos(env, id, since = 0) {
  const row = await env.DB.prepare("SELECT * FROM live WHERE id = ?").bind(id).first();
  if (!row) return json({ gone: true }, 404);
  const now = Date.now();
  const ended = !!row.ended_at || now > row.expires_at;
  const headers = { "cache-control": "no-store", "access-control-allow-origin": "*" };
  if (ended) return json({ name: row.name, ended: true, trail: [], last: since }, 200, headers); // no position once it is over
  // Only the points the page doesn't have yet (it sends the last ts it drew).
  const trail = await env.DB.prepare(
    "SELECT lat, lon, ts FROM live_points WHERE id = ? AND ts > ? ORDER BY ts DESC LIMIT ?"
  ).bind(id, since, TRAIL_POINTS).all();
  const rows = trail.results;   // newest first; reverse() works in place, so take `last` before it
  const last = rows.length ? rows[0].ts : since;
  return json(
    {
      name: row.name,
      lat: row.lat,
      lon: row.lon,
      spd: row.spd,
      ts: row.last_ts,
      ended: false,
      trail: rows.reverse().map((r) => [r.lat, r.lon]),
      last,
    },
    200,
    headers,
  );
}

// The page in the viewer's language (not the rider's): the languages of the apps, English for any other.
const TEXTS = {
  en: { title: "On the road", loading: "Loading…", gone: "This link no longer exists", rider: "The rider", riding: "{name} is on the road", ended: "{name} has finished the ride", stopped: "No longer sharing the location", waiting: "Waiting for the first position…", updated: "updated {ago}", offline: "No connection, retrying…", nomap: "The map could not be loaded" },
  es: { title: "En ruta", loading: "Cargando…", gone: "Este enlace ya no existe", rider: "Motorista", riding: "{name} está en ruta", ended: "{name} ha terminado el viaje", stopped: "Ya no comparte su posición", waiting: "Esperando la primera posición…", updated: "actualizado {ago}", offline: "Sin conexión, reintentando…", nomap: "No se ha podido cargar el mapa" },
  ca: { title: "En ruta", loading: "S’està carregant…", gone: "Aquest enllaç ja no existeix", rider: "Motorista", riding: "{name} està en ruta", ended: "{name} ha acabat el viatge", stopped: "Ja no comparteix la posició", waiting: "S’espera la primera posició…", updated: "actualitzat {ago}", offline: "Sense connexió, es torna a provar…", nomap: "No s’ha pogut carregar el mapa" },
  pt: { title: "Em viagem", loading: "A carregar…", gone: "Esta ligação já não existe", rider: "Motociclista", riding: "{name} está em viagem", ended: "{name} terminou a viagem", stopped: "Já não partilha a posição", waiting: "À espera da primeira posição…", updated: "atualizado {ago}", offline: "Sem ligação, a tentar de novo…", nomap: "Não foi possível carregar o mapa" },
  fr: { title: "En route", loading: "Chargement…", gone: "Ce lien n’existe plus", rider: "Motard", riding: "{name} est en route", ended: "{name} a terminé le trajet", stopped: "La position n’est plus partagée", waiting: "En attente de la première position…", updated: "actualisé {ago}", offline: "Pas de connexion, nouvel essai…", nomap: "Impossible de charger la carte" },
  it: { title: "In viaggio", loading: "Caricamento…", gone: "Questo link non esiste più", rider: "Motociclista", riding: "{name} è in viaggio", ended: "{name} ha terminato il viaggio", stopped: "Non condivide più la posizione", waiting: "In attesa della prima posizione…", updated: "aggiornato {ago}", offline: "Nessuna connessione, nuovo tentativo…", nomap: "Impossibile caricare la mappa" },
  ro: { title: "Pe drum", loading: "Se încarcă…", gone: "Acest link nu mai există", rider: "Motociclist", riding: "{name} este pe drum", ended: "{name} a încheiat călătoria", stopped: "Poziția nu mai este distribuită", waiting: "Se așteaptă prima poziție…", updated: "actualizat {ago}", offline: "Fără conexiune, se reîncearcă…", nomap: "Harta nu a putut fi încărcată" },
  de: { title: "Unterwegs", loading: "Wird geladen…", gone: "Diesen Link gibt es nicht mehr", rider: "Motorrad", riding: "{name} ist unterwegs", ended: "{name}: Fahrt beendet", stopped: "Der Standort wird nicht mehr geteilt", waiting: "Warten auf die erste Position…", updated: "aktualisiert {ago}", offline: "Keine Verbindung, neuer Versuch…", nomap: "Die Karte konnte nicht geladen werden" },
  nl: { title: "Onderweg", loading: "Laden…", gone: "Deze link bestaat niet meer", rider: "Motorrijder", riding: "{name} is onderweg", ended: "{name} heeft de rit beëindigd", stopped: "De locatie wordt niet meer gedeeld", waiting: "Wachten op de eerste positie…", updated: "bijgewerkt {ago}", offline: "Geen verbinding, opnieuw proberen…", nomap: "De kaart kon niet worden geladen" },
  pl: { title: "W trasie", loading: "Ładowanie…", gone: "Ten link już nie istnieje", rider: "Motocyklista", riding: "{name} jest w trasie", ended: "{name}: trasa zakończona", stopped: "Pozycja nie jest już udostępniana", waiting: "Oczekiwanie na pierwszą pozycję…", updated: "zaktualizowano {ago}", offline: "Brak połączenia, ponawianie…", nomap: "Nie udało się wczytać mapy" },
  cs: { title: "Na cestě", loading: "Načítání…", gone: "Tento odkaz už neexistuje", rider: "Motorkář", riding: "{name} je na cestě", ended: "{name}: jízda skončila", stopped: "Poloha se už nesdílí", waiting: "Čeká se na první polohu…", updated: "aktualizováno {ago}", offline: "Bez připojení, zkouší se znovu…", nomap: "Mapu se nepodařilo načíst" },
  hu: { title: "Úton", loading: "Betöltés…", gone: "Ez a link már nem létezik", rider: "A motoros", riding: "{name} úton van", ended: "{name} befejezte az utat", stopped: "Már nem osztja meg a helyzetét", waiting: "Várakozás az első helyzetre…", updated: "frissítve {ago}", offline: "Nincs kapcsolat, újrapróbálkozás…", nomap: "A térképet nem sikerült betölteni" },
  el: { title: "Στον δρόμο", loading: "Φόρτωση…", gone: "Αυτός ο σύνδεσμος δεν υπάρχει πια", rider: "Μοτοσικλετιστής", riding: "{name}: στον δρόμο", ended: "{name}: η διαδρομή τελείωσε", stopped: "Η θέση δεν κοινοποιείται πια", waiting: "Αναμονή για την πρώτη θέση…", updated: "ενημερώθηκε {ago}", offline: "Χωρίς σύνδεση, νέα προσπάθεια…", nomap: "Δεν ήταν δυνατή η φόρτωση του χάρτη" },
  tr: { title: "Yolda", loading: "Yükleniyor…", gone: "Bu bağlantı artık yok", rider: "Sürücü", riding: "{name} yolda", ended: "{name} yolculuğu bitirdi", stopped: "Artık konumunu paylaşmıyor", waiting: "İlk konum bekleniyor…", updated: "{ago} güncellendi", offline: "Bağlantı yok, yeniden deneniyor…", nomap: "Harita yüklenemedi" },
  bg: { title: "На път", loading: "Зареждане…", gone: "Тази връзка вече не съществува", rider: "Мотоциклетист", riding: "{name} е на път", ended: "{name}: пътуването приключи", stopped: "Местоположението вече не се споделя", waiting: "Изчаква се първата позиция…", updated: "обновено {ago}", offline: "Няма връзка, нов опит…", nomap: "Картата не можа да се зареди" },
  ru: { title: "В пути", loading: "Загрузка…", gone: "Этой ссылки больше нет", rider: "Мотоциклист", riding: "{name} в пути", ended: "{name}: поездка завершена", stopped: "Местоположение больше не передаётся", waiting: "Ожидание первой позиции…", updated: "обновлено {ago}", offline: "Нет связи, повторная попытка…", nomap: "Не удалось загрузить карту" },
  uk: { title: "У дорозі", loading: "Завантаження…", gone: "Цього посилання вже немає", rider: "Мотоцикліст", riding: "{name} у дорозі", ended: "{name}: поїздку завершено", stopped: "Місцезнаходження більше не передається", waiting: "Очікування першої позиції…", updated: "оновлено {ago}", offline: "Немає зв’язку, повторна спроба…", nomap: "Не вдалося завантажити карту" },
  ko: { title: "주행 중", loading: "불러오는 중…", gone: "더 이상 존재하지 않는 링크입니다", rider: "라이더", riding: "{name} 님이 주행 중입니다", ended: "{name} 님이 주행을 마쳤습니다", stopped: "더 이상 위치를 공유하지 않습니다", waiting: "첫 위치를 기다리는 중…", updated: "{ago} 업데이트됨", offline: "연결 끊김, 다시 시도하는 중…", nomap: "지도를 불러오지 못했습니다" },
  th: { title: "กำลังเดินทาง", loading: "กำลังโหลด…", gone: "ลิงก์นี้ไม่มีอยู่แล้ว", rider: "ผู้ขับขี่", riding: "{name} กำลังเดินทาง", ended: "{name} จบทริปแล้ว", stopped: "หยุดแชร์ตำแหน่งแล้ว", waiting: "กำลังรอตำแหน่งแรก…", updated: "อัปเดตเมื่อ {ago}", offline: "ไม่มีการเชื่อมต่อ กำลังลองใหม่…", nomap: "โหลดแผนที่ไม่ได้" },
  zh: { title: "骑行中", loading: "加载中…", gone: "此链接已失效", rider: "骑手", riding: "{name} 正在骑行", ended: "{name} 已结束行程", stopped: "已停止共享位置", waiting: "正在等待首个位置…", updated: "{ago}更新", offline: "连接中断，正在重试…", nomap: "地图加载失败" },
  ms: { title: "Dalam perjalanan", loading: "Memuatkan…", gone: "Pautan ini tidak lagi wujud", rider: "Penunggang", riding: "{name} dalam perjalanan", ended: "{name} telah menamatkan perjalanan", stopped: "Tidak lagi berkongsi lokasi", waiting: "Menunggu lokasi pertama…", updated: "dikemas kini {ago}", offline: "Tiada sambungan, mencuba lagi…", nomap: "Peta tidak dapat dimuatkan" },
};

/** The first language of the browser's list the page has. Chinese is the Simplified one, as in the apps. */
export function pageLanguage(accept) {
  for (const part of String(accept || "").slice(0, 500).split(",")) {
    const tag = part.split(";")[0].trim().toLowerCase();
    const lang = tag.split("-")[0];
    if (lang === "zh" && /-(hant|tw|hk|mo)\b/.test(tag) && !tag.includes("hans")) continue;
    if (Object.hasOwn(TEXTS, lang)) return lang;
  }
  return "en";
}

// The map is MapLibre with OpenFreeMap, like the apps' own map: the picture tiles of openstreetmap.org don't open from
// China. Without a map (the library didn't load, or no WebGL) the card still says who is riding and how fast.
const MAPLIBRE = "https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl";
const MAPLIBRE_JS_HASH = "sha256-vpYzxNhw4m+zfxz+XFp3GBZnEUAD6hYgeseFDY2ordE=";
const MAPLIBRE_CSS_HASH = "sha256-V2sIX92Uh6ZaGSFTKMHghsB85b9toJtmazgG09AI2uk=";

function page(id, lang) {
  if (!/^[A-Za-z0-9]{12}$/.test(id)) return new Response("not found", { status: 404 });
  const t = TEXTS[lang];
  const html = `<!doctype html><html lang="${lang === "zh" ? "zh-Hans" : lang}"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex">
<title>${t.title} · RideScreen AA</title>
<link rel="stylesheet" href="${MAPLIBRE}.css" integrity="${MAPLIBRE_CSS_HASH}" crossorigin="anonymous">
<style>
:root{--bg:#18211B;--card:#243028;--gold:#D1A955;--text:#F1F4EC;--muted:#AEBAAA}
*{box-sizing:border-box}html,body{margin:0;height:100%;background:var(--bg);color:var(--text);font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif}
#map{position:absolute;inset:0}
.card{position:absolute;left:12px;right:12px;bottom:max(12px,env(safe-area-inset-bottom));z-index:1000;background:var(--card);border:1px solid #D1A95555;border-radius:18px;padding:14px 16px;box-shadow:0 6px 24px #0008}
.brand{font-weight:900;letter-spacing:.02em}.brand b{color:var(--gold)}
.who{font-size:20px;font-weight:800;margin:4px 0 2px;overflow-wrap:anywhere}.row{color:var(--muted);font-size:14px}
.spd{color:var(--gold);font-weight:800}
.dot{width:24px;height:24px;border-radius:50%;background:var(--gold);border:3px solid #fff;box-shadow:0 0 0 6px #D1A95544,0 1px 4px #000a}
.maplibregl-ctrl-attrib{color:#222}
</style></head><body>
<div id="map"></div>
<div class="card"><div class="brand">RideScreen <b>AA</b></div>
<div class="who" id="who">${t.loading}</div><div class="row" id="row"></div><div class="row" id="nomap" hidden>${t.nomap}</div></div>
<script src="${MAPLIBRE}.js" integrity="${MAPLIBRE_JS_HASH}" crossorigin="anonymous"></script>
<script>
const id=${JSON.stringify(id)},T=${JSON.stringify(t)},lang=${JSON.stringify(lang)};
const who=document.getElementById('who'),row=document.getElementById('row'),nomap=document.getElementById('nomap');
let map=null,marker=null,drawn=false,timer=null,since=0,pts=[],done=false;
let rel=null;try{rel=new Intl.RelativeTimeFormat(lang,{style:'short'})}catch(e){}
function ago(ts){
  const s=Math.max(0,Math.round((Date.now()-ts)/1000)),m=Math.round(s/60);
  const [n,unit]=s<60?[s,'second']:m<60?[m,'minute']:[Math.round(m/60),'hour'];
  return rel?rel.format(-n,unit):n+' '+unit[0];
}
function trail(){return {type:'Feature',properties:{},geometry:{type:'LineString',coordinates:pts.length>1?pts:[]}}}
function openMap(ll){
  if(map||!nomap.hidden)return;
  try{
    map=new maplibregl.Map({container:'map',style:'https://tiles.openfreemap.org/styles/liberty',center:ll,zoom:14,attributionControl:false});
    map.addControl(new maplibregl.AttributionControl({compact:true}),'top-right');
    const dot=document.createElement('div');dot.className='dot';
    marker=new maplibregl.Marker({element:dot}).setLngLat(ll).addTo(map);
    map.on('load',()=>{
      map.addSource('trail',{type:'geojson',data:trail()});
      const line={type:'line',source:'trail',layout:{'line-cap':'round','line-join':'round'}};
      map.addLayer({id:'edge',...line,paint:{'line-color':'#18211B','line-width':8,'line-opacity':.7}});
      map.addLayer({id:'trail',...line,paint:{'line-color':'#D1A955','line-width':5}});
      drawn=true;nomap.hidden=true;draw();
    });
    map.on('error',()=>{if(!drawn&&!done)nomap.hidden=false});   // the style didn't arrive
  }catch(e){map=null;marker=null;nomap.hidden=false}
}
function draw(){if(drawn)map.getSource('trail').setData(trail())}
function follow(ll){
  const p=map.project(ll),b=map.getContainer(),w=b.clientWidth,h=b.clientHeight;
  if(p.x<w*.15||p.x>w*.85||p.y<h*.15||p.y>h*.7)map.easeTo({center:ll});
}
async function tick(){
  try{
    const r=await fetch('/v1/live/'+id+'/pos?since='+since,{cache:'no-store'});
    if(r.status===404){who.textContent=T.gone;row.textContent='';over();return}
    const d=await r.json();
    who.textContent=(d.ended?T.ended:T.riding).replace('{name}',()=>d.name||T.rider);
    if(d.ended){row.textContent=T.stopped;over();return}
    if(d.lat==null){row.textContent=T.waiting;return}
    const ll=[d.lon,d.lat];
    if(d.trail&&d.trail.length){pts=pts.concat(d.trail.map(p=>[p[1],p[0]])).slice(-600);since=d.last||since}
    const spd=document.createElement('span');spd.className='spd';spd.textContent=d.spd+' km/h';
    row.replaceChildren(spd,' · '+T.updated.replace('{ago}',()=>ago(d.ts)));
    openMap(ll);
    if(map){marker.setLngLat(ll);draw();follow(ll)}
  }catch(e){row.textContent=T.offline}
}
function over(){done=true;stopPolling();nomap.hidden=true;if(marker){marker.remove();marker=null}pts=[];if(map)draw()}
function startPolling(){if(!timer&&!done){tick();timer=setInterval(tick,10000)}}
function stopPolling(){if(timer){clearInterval(timer);timer=null}}
document.addEventListener('visibilitychange',()=>{document.hidden?stopPolling():startPolling()});
startPolling();
</script></body></html>`;
  return new Response(html, {
    headers: {
      "content-type": "text/html; charset=utf-8", "content-language": lang === "zh" ? "zh-Hans" : lang, "cache-control": "no-store",
      "x-robots-tag": "noindex",
    },
  });
}

function json(o, status = 200, headers = {}) {
  return new Response(JSON.stringify(o), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...headers },
  });
}

function randomId(n) {
  const abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
  const bytes = crypto.getRandomValues(new Uint8Array(n));
  return [...bytes].map((b) => abc[b % abc.length]).join("");
}

async function sha(s) {
  const h = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(h)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
