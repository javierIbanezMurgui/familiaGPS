// Servidor de FamiliaGPS: recibe ubicaciones de los móviles y las sirve a la web.
// Sin dependencias: solo Node.js (>= 18).  Uso:  node server.js
'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const os = require('os');

// Configuración privada en server/.env (no se sube a git; plantilla en .env.example).
// Las variables que ya vengan del sistema tienen prioridad.
try {
  for (const line of fs.readFileSync(path.join(__dirname, '.env'), 'utf8').split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z_][A-Z0-9_]*)\s*=\s*(.*?)\s*$/);
    if (m && !line.trim().startsWith('#') && process.env[m[1]] === undefined) process.env[m[1]] = m[2].replace(/^(['"])(.*)\1$/, '$2');
  }
} catch { /* sin .env: valores por defecto */ }

const PORT = Number(process.env.PORT) || 8080;
const DATA_FILE = process.env.DATA_FILE || path.join(__dirname, 'data.json');
const LOG = !!process.env.LOG; // LOG=1: escribe en la consola cada petición a la API (para pruebas)
const log = msg => console.log(new Date().toLocaleTimeString('es-ES') + ' ' + msg);
const WEB_DIR = path.join(__dirname, 'web');
const HISTORY_DAYS = 30;            // días de historial guardados
const MAX_POINTS = 50000;           // tope de puntos por dispositivo
const MAX_ALERTS = 500;
const LEAVE_MARGIN_M = 30;          // margen para no oscilar dentro/fuera de un lugar
const MAX_PLACE_ACC_M = 200;        // con una lectura peor que esto no se decide nada
const CONFIRM_READINGS = 2;         // lecturas seguidas necesarias si la precisión deja dudas
const MAX_EVENTS = 5000;            // eventos de conducción guardados por dispositivo
const EVENT_TYPES = new Set(['hard_brake', 'hard_accel', 'phone_use']);

// ---------- datos persistentes ----------
let db = {};
try { db = JSON.parse(fs.readFileSync(DATA_FILE, 'utf8')); } catch { /* primer arranque */ }
if (process.env.CIRCLE_CODE) db.circleCode = process.env.CIRCLE_CODE.toUpperCase();
if (!db.circleCode) db.circleCode = crypto.randomBytes(5).toString('hex').toUpperCase();
db.devices = db.devices || {};
db.places = db.places || {};
db.removed = db.removed || {}; // miembros quitados del círculo: su móvil ya no puede enviar ni recibir nada
db.alerts = db.alerts || [];
db.alertSeq = db.alertSeq || db.alerts.length;
db.alerts.forEach((a, i) => { if (a.seq == null) a.seq = i + 1; });

// Un color por miembro, distinto para cada uno mientras haya colores libres (marcador, ruta, avatar)
const COLORS = ['#6b3fd4', '#e0533d', '#1a9c6b', '#d48a1f', '#2f7fd6', '#c23d8f', '#4a8b2c', '#0f9fb0', '#8a5a2b', '#d6336c', '#5c6b7a', '#9b8f00'];
function freeColor(exceptId) {
  const used = Object.values(db.devices).filter(d => d.id !== exceptId).map(d => d.color);
  return COLORS.find(c => !used.includes(c)) || COLORS[Object.keys(db.devices).length % COLORS.length];
}
function ensureColor(d) { if (!d.color) d.color = freeColor(d.id); return d; }
for (const d of Object.values(db.devices)) ensureColor(d);

let saveTimer = null;
function save() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    fs.writeFile(DATA_FILE + '.tmp', JSON.stringify(db), err => {
      if (!err) fs.rename(DATA_FILE + '.tmp', DATA_FILE, () => {});
    });
  }, 1000);
}
save();

function codeOk(code) {
  const a = Buffer.from(String(code || '').toUpperCase());
  const b = Buffer.from(db.circleCode);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

// ---------- tiempo real (Server-Sent Events) ----------
// Los avisos llevan un número (id) creciente: si un móvil pierde la conexión, al volver
// envía el último que recibió (cabecera Last-Event-ID o ?since=) y se le reenvían los que se perdió.
const clients = new Set();
const deviceConns = new Map();     // deviceId -> conexiones SSE de ese móvil (para cortarlas al quitarlo)
const deviceStreams = new Map();   // deviceId -> nº de conexiones SSE abiertas desde ese móvil
function sseMessage(event, data, id) {
  const idLine = id == null ? '' : 'id: ' + id + '\n';
  return idLine + `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
}
function broadcast(event, data, id) {
  const msg = sseMessage(event, data, id);
  for (const res of clients) res.write(msg);
}
setInterval(() => { for (const res of clients) res.write(': ping\n\n'); }, 25000);

const publicDevice = d => ({
  id: d.id, name: d.name, color: d.color, phoneName: d.phoneName || d.name, customName: !!d.customName, last: d.last, sharing: d.sharing, inPlaces: d.inPlaces || [], motion: d.motion || null,
  lastSeen: d.lastSeen || d.last?.ts || null, online: isOnline(d), issues: deviceIssues(d),
});

// ---------- problemas de ubicación ----------
// El móvil informa de su estado (permisos, GPS, ahorro de batería…) y el servidor lo traduce
// a una lista de problemas que se ve en la web, en vez de una ubicación vieja sin explicación.
/** En línea = conexión de avisos abierta y contacto reciente (una conexión puede quedarse "zombi"). */
const isOnline = d => (deviceStreams.get(d.id) || 0) > 0 && Date.now() - (d.lastSeen || 0) < OFFLINE_AFTER_MS;
const OFFLINE_AFTER_MS = (Number(process.env.OFFLINE_MIN) || 20) * 60e3; // OFFLINE_MIN: solo para pruebas   // el móvil reenvía cada 5 min: 20 min sin nada es raro
const ISSUE_TEXT = {
  perm_none: 'Ha quitado el permiso de ubicación',
  perm_foreground: 'Solo comparte con la app abierta (falta «Permitir todo el tiempo»)',
  perm_approx: 'Solo comparte la ubicación aproximada',
  gps_off: 'Tiene la ubicación del móvil desactivada',
  power_save: 'Ahorro de batería activado: puede actualizarse menos',
  battery_opt: 'Android puede parar la app (no está excluida del ahorro de batería)',
  notif_off: 'Tiene las notificaciones de FamiliaGPS desactivadas',
  autostart_off: 'Falta el «Inicio automático» (Xiaomi): no se reanudará tras reiniciar',
  offline: 'Sin conexión',
};
const SERIOUS_ISSUES = new Set(['perm_none', 'perm_foreground', 'gps_off']); // estas generan aviso

function deviceIssues(d) {
  const s = d.status || {}, codes = [];
  if (s.perm === 'none') codes.push('perm_none');
  else if (s.perm === 'foreground') codes.push('perm_foreground');
  if (s.precise === false && s.perm !== 'none') codes.push('perm_approx');
  if (s.locationOn === false) codes.push('gps_off');
  if (s.powerSave) codes.push('power_save');
  if (s.batteryOptimized) codes.push('battery_opt');
  if (s.notifications === false) codes.push('notif_off');
  if (s.autostart === false) codes.push('autostart_off');
  if (d.sharing && d.offline) codes.push('offline');
  return codes.map(code => ({ code, text: ISSUE_TEXT[code] }));
}

/** Guarda el estado que manda el móvil y avisa al círculo si aparece un problema grave nuevo. */
function updateStatus(d, s) {
  if (!s || typeof s !== 'object') return;
  const before = new Set(deviceIssues(d).map(i => i.code));
  d.status = {
    perm: ['always', 'foreground', 'none'].includes(s.perm) ? s.perm : d.status?.perm,
    precise: typeof s.precise === 'boolean' ? s.precise : undefined,
    locationOn: typeof s.locationOn === 'boolean' ? s.locationOn : undefined,
    powerSave: !!s.powerSave,
    batteryOptimized: !!s.batteryOptimized,
    notifications: typeof s.notifications === 'boolean' ? s.notifications : undefined,
    autostart: typeof s.autostart === 'boolean' ? s.autostart : undefined, // solo en Xiaomi/HyperOS
  };
  for (const i of deviceIssues(d)) {
    if (SERIOUS_ISSUES.has(i.code) && !before.has(i.code)) {
      addAlert({ type: 'issue', deviceId: d.id, name: d.name, text: `⚠️ ${d.name}: ${i.text.charAt(0).toLowerCase() + i.text.slice(1)}` });
    }
  }
}

/** Cualquier contacto del móvil cuenta como "visto"; si estaba sin conexión, avisa de que ha vuelto. */
function touch(d) {
  d.lastSeen = Date.now();
  if (d.offline) {
    d.offline = false;
    addAlert({ type: 'online', deviceId: d.id, name: d.name, text: `📶 ${d.name} vuelve a tener conexión` });
  }
}

setInterval(() => {
  const now = Date.now();
  for (const d of Object.values(db.devices)) {
    const seen = d.lastSeen || d.last?.ts || 0;
    // No se mira si su conexión de avisos sigue abierta: si el móvil pierde la cobertura de golpe,
    // la conexión se queda "medio abierta" y el servidor no se entera (comprobado en un móvil real).
    // El móvil envía algo al menos cada 5 min, así que este silencio basta.
    if (d.sharing && !d.offline && seen && now - seen > OFFLINE_AFTER_MS) {
      d.offline = true;
      const min = Math.round((now - seen) / 60e3);
      addAlert({ type: 'offline', deviceId: d.id, name: d.name,
        text: `📵 No se sabe nada de ${d.name} desde hace ${min} min (sin cobertura, móvil apagado o la app se ha cerrado)` });
      broadcast('location', publicDevice(d));
      save();
    }
  }
}, 60e3);

function addAlert(a) {
  const alert = { id: crypto.randomUUID(), seq: ++db.alertSeq, ts: Date.now(), ...a };
  db.alerts.push(alert);
  if (db.alerts.length > MAX_ALERTS) db.alerts.splice(0, db.alerts.length - MAX_ALERTS);
  broadcast('alert', alert, alert.seq);
  console.log(`  [aviso] ${alert.text}`);
  return alert;
}

// ---------- geometría ----------
function distM(a, b) {
  const R = 6371000, rad = Math.PI / 180;
  const dLat = (b.lat - a.lat) * rad, dLon = (b.lon - a.lon) * rad;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}

/**
 * Detecta llegadas y salidas de los lugares guardados teniendo en cuenta la precisión:
 *  - si todo el círculo de error de la lectura cae dentro (o fuera) del lugar, se decide ya;
 *  - si la lectura es dudosa, hacen falta CONFIRM_READINGS lecturas seguidas en el mismo sentido.
 * Así un salto puntual del GPS (típico en interiores) no genera un aviso falso de salida.
 */
function checkPlaces(d, p) {
  const inside = new Set(d.inPlaces || []);
  const pending = d.placePending || (d.placePending = {});
  const acc = p.acc ?? 0;
  if (acc > MAX_PLACE_ACC_M) return;
  for (const pl of Object.values(db.places)) {
    const dist = distM(p, pl);
    const isIn = inside.has(pl.id);
    let candidate = null, certain = false;
    if (!isIn && dist <= pl.radius) { candidate = 'in'; certain = dist + acc <= pl.radius; }
    else if (isIn && dist > pl.radius + LEAVE_MARGIN_M) { candidate = 'out'; certain = dist - acc > pl.radius + LEAVE_MARGIN_M; }
    if (!candidate) { delete pending[pl.id]; continue; }

    const prev = pending[pl.id];
    const n = prev && prev.dir === candidate ? prev.n + 1 : 1;
    if (!certain && n < CONFIRM_READINGS) { pending[pl.id] = { dir: candidate, n }; continue; }
    delete pending[pl.id];

    if (candidate === 'in') {
      inside.add(pl.id);
      addAlert({ type: 'arrive', deviceId: d.id, name: d.name, placeId: pl.id, place: pl.name, text: `${d.name} ha llegado a ${pl.name}` });
    } else {
      inside.delete(pl.id);
      addAlert({ type: 'leave', deviceId: d.id, name: d.name, placeId: pl.id, place: pl.name, text: `${d.name} ha salido de ${pl.name}` });
    }
  }
  for (const id of Object.keys(pending)) if (!db.places[id]) delete pending[id];
  d.inPlaces = [...inside].filter(id => db.places[id]);
}

function pruneHistory(d) {
  const cutoff = Date.now() - HISTORY_DAYS * 86400e3;
  let i = 0;
  while (i < d.history.length && d.history[i].ts < cutoff) i++;
  if (d.history.length - i > MAX_POINTS) i = d.history.length - MAX_POINTS;
  if (i) d.history.splice(0, i);
  if (d.events) {
    let j = 0;
    while (j < d.events.length && d.events[j].ts < cutoff) j++;
    if (d.events.length - j > MAX_EVENTS) j = d.events.length - MAX_EVENTS;
    if (j) d.events.splice(0, j);
  }
}

// ---------- utilidades HTTP ----------
function send(res, status, body, type = 'application/json; charset=utf-8') {
  res.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store' });
  res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body));
}
function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0; const chunks = [];
    req.on('data', c => { size += c.length; if (size > 64 * 1024) { reject(new Error('too big')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => {
      try {
        const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
        if (LOG) log(`${req.method} ${req.url.split('?')[0]} ${JSON.stringify(body)}`);
        resolve(body);
      } catch (e) { reject(e); }
    });
    req.on('error', reject);
  });
}
const num = (v, min, max) => (typeof v === 'number' && Number.isFinite(v) && v >= min && v <= max ? v : null);
const str = (v, max) => String(v ?? '').trim().slice(0, max);
const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.json': 'application/json' };

// ---------- límite de intentos con código incorrecto ----------
// Publicado en Internet, cualquiera puede probar códigos: tras FAIL_MAX fallos en FAIL_WINDOW_MS,
// esa IP queda bloqueada FAIL_BLOCK_MS (también para el código correcto, así no puede seguir probando).
const FAIL_MAX = 10, FAIL_WINDOW_MS = 15 * 60e3, FAIL_BLOCK_MS = 60 * 60e3;
const failures = new Map(); // ip -> { n, first, blockedUntil }
function clientIp(req) {
  const remote = req.socket.remoteAddress || '';
  // Detrás de Tailscale Funnel (o de otro proxy local) la IP real llega en X-Forwarded-For.
  const local = remote === '127.0.0.1' || remote === '::1' || remote === '::ffff:127.0.0.1';
  const fwd = local && String(req.headers['x-forwarded-for'] || '').split(',')[0].trim();
  return fwd || remote;
}
function isBlocked(ip) {
  const f = failures.get(ip);
  return !!f && f.blockedUntil > Date.now();
}
function noteFailure(ip) {
  const now = Date.now();
  let f = failures.get(ip);
  if (!f || now - f.first > FAIL_WINDOW_MS) f = { n: 0, first: now, blockedUntil: 0 };
  f.n++;
  if (f.n >= FAIL_MAX) {
    f.blockedUntil = now + FAIL_BLOCK_MS;
    console.log(`${new Date().toLocaleString('es-ES')}  Bloqueada la IP ${ip} durante 1 h por ${f.n} intentos con código incorrecto`);
  }
  failures.set(ip, f);
}
setInterval(() => { const now = Date.now(); for (const [ip, f] of failures) if (now - f.first > FAIL_WINDOW_MS && f.blockedUntil < now) failures.delete(ip); }, 10 * 60e3);

// ---------- rutas ----------
const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  const code = req.headers['x-circle-code'] || url.searchParams.get('code');
  const isApi = url.pathname.startsWith('/api/');
  if (isApi) {
    const ip = clientIp(req);
    if (isBlocked(ip)) return send(res, 429, { error: 'demasiados intentos con un código incorrecto; espera una hora' });
    if (!codeOk(code)) { noteFailure(ip); return send(res, 401, { error: 'código de círculo incorrecto' }); }
  }
  const route = `${req.method} ${url.pathname}`;
  if (LOG && isApi && req.method !== 'POST') log(`[${clientIp(req)}] ${route}${url.searchParams.get('device') ? ' device=' + url.searchParams.get('device').slice(0, 8) : ''}`);

  try {
    // El móvil envía su ubicación
    if (route === 'POST /api/location') {
      const b = await readJson(req);
      const id = str(b.deviceId, 64);
      const lat = num(b.lat, -90, 90), lon = num(b.lon, -180, 180);
      if (!id || lat === null || lon === null) return send(res, 400, { error: 'datos incompletos' });
      const point = {
        lat, lon,
        acc: num(b.accuracy, 0, 1e6),
        speed: num(b.speed, 0, 1000),
        battery: num(b.battery, 0, 100),
        charging: !!b.charging,
        ts: Math.min(num(b.time, 0, 1e14) || Date.now(), Date.now()),
      };
      if (db.removed[id]) return send(res, 403, { error: 'te han quitado del círculo' });
      const d = ensureColor(db.devices[id] || (db.devices[id] = { id, history: [] }));
      d.phoneName = str(b.name, 40) || 'Sin nombre';
      if (!d.customName) d.name = d.phoneName; // si el círculo le puso nombre desde la web, se respeta
      d.sharing = true;
      if (['stationary', 'moving', 'driving'].includes(b.motion)) d.motion = b.motion;
      touch(d);
      updateStatus(d, b.status);
      if (!d.last || point.ts >= d.last.ts) d.last = point;
      d.history.push(point);
      pruneHistory(d);
      checkPlaces(d, point);
      if (point.battery != null && point.battery <= 15 && !point.charging && !d.lowBatteryWarned) {
        d.lowBatteryWarned = true;
        addAlert({ type: 'battery', deviceId: id, name: d.name, text: `A ${d.name} le queda poca batería (${Math.round(point.battery)}%)` });
      } else if (point.battery != null && (point.battery > 25 || point.charging)) {
        d.lowBatteryWarned = false;
      }
      save();
      broadcast('location', publicDevice(d));
      return send(res, 200, { ok: true });
    }

    // Ubicaciones que el móvil guardó mientras no había conexión con el servidor.
    // Solo rellenan el historial (en su sitio por la hora): no generan avisos de llegada/salida
    // atrasados; los lugares y el estado los actualiza la siguiente ubicación en directo.
    if (route === 'POST /api/locations/batch') {
      const b = await readJson(req);
      const id = str(b.deviceId, 64);
      if (!id || !Array.isArray(b.points)) return send(res, 400, { error: 'datos incompletos' });
      if (db.removed[id]) return send(res, 403, { error: 'te han quitado del círculo' });
      const d = ensureColor(db.devices[id] || (db.devices[id] = { id, history: [] }));
      if (!d.name) d.name = d.phoneName = str(b.name, 40) || 'Sin nombre';
      const known = new Set(d.history.map(p => p.ts));
      let added = 0;
      for (const q of b.points.slice(0, 500)) {
        const lat = num(q.lat, -90, 90), lon = num(q.lon, -180, 180), ts = num(q.time, 0, 1e14);
        if (lat === null || lon === null || !ts || ts > Date.now() || known.has(ts)) continue;
        known.add(ts);
        d.history.push({
          lat, lon,
          acc: num(q.accuracy, 0, 1e6),
          speed: num(q.speed, 0, 1000),
          battery: num(q.battery, 0, 100),
          charging: !!q.charging,
          ts,
        });
        added++;
      }
      if (added) {
        d.history.sort((x, y) => x.ts - y.ts);
        const newest = d.history[d.history.length - 1];
        if (!d.last || newest.ts > d.last.ts) d.last = newest;
        pruneHistory(d);
        touch(d);
        save();
        broadcast('location', publicDevice(d));
        log(`${d.name}: ${added} ubicaciones guardadas sin conexión recibidas`);
      }
      return send(res, 200, { ok: true, added });
    }

    // El móvil informa de su estado sin ubicación (p. ej. al quitar el permiso o apagar el GPS)
    if (route === 'POST /api/status') {
      const b = await readJson(req);
      if (db.removed[str(b.deviceId, 64)]) return send(res, 403, { error: 'te han quitado del círculo' });
      const d = db.devices[str(b.deviceId, 64)];
      if (!d) return send(res, 404, { error: 'no existe' });
      touch(d);
      updateStatus(d, b.status);
      save(); broadcast('location', publicDevice(d));
      return send(res, 200, { ok: true });
    }

    // "Actualizar ahora": pide al móvil una ubicación precisa al momento
    const rm = url.pathname.match(/^\/api\/devices\/([^/]+)\/refresh$/);
    if (req.method === 'POST' && rm) {
      const d = db.devices[decodeURIComponent(rm[1])];
      if (!d) return send(res, 404, { error: 'no existe' });
      const online = isOnline(d);
      if (online) broadcast('command', { type: 'refresh', deviceId: d.id, ts: Date.now() });
      return send(res, 200, { ok: true, delivered: online, issues: deviceIssues(d) });
    }

    // El móvil avisa de que ha dejado de compartir
    if (route === 'POST /api/stop') {
      const b = await readJson(req);
      const d = db.devices[str(b.deviceId, 64)];
      if (d) {
        d.sharing = false; save(); broadcast('location', publicDevice(d));
        addAlert({ type: 'paused', deviceId: d.id, name: d.name, text: `${d.name} ha pausado su ubicación` });
      }
      return send(res, 200, { ok: true });
    }

    // Botón SOS
    if (route === 'POST /api/sos') {
      const b = await readJson(req);
      if (db.removed[str(b.deviceId, 64)]) return send(res, 403, { error: 'te han quitado del círculo' });
      const d = db.devices[str(b.deviceId, 64)];
      const name = d?.name || str(b.name, 40) || 'Alguien';
      const lat = num(b.lat, -90, 90), lon = num(b.lon, -180, 180);
      const crash = b.kind === 'crash';
      addAlert({ type: crash ? 'crash' : 'sos', deviceId: d?.id, name, lat: lat ?? d?.last?.lat, lon: lon ?? d?.last?.lon,
        text: crash ? `💥 Posible accidente de ${name}: no ha respondido al aviso` : `🆘 ${name} ha pulsado el botón SOS` });
      save();
      return send(res, 200, { ok: true });
    }

    // El móvil cancela su SOS (falsa alarma o ya está a salvo)
    if (route === 'POST /api/sos/cancel') {
      const b = await readJson(req);
      if (db.removed[str(b.deviceId, 64)]) return send(res, 403, { error: 'te han quitado del círculo' });
      const d = db.devices[str(b.deviceId, 64)];
      const name = d?.name || str(b.name, 40) || 'Alguien';
      addAlert({ type: 'sos_cancel', deviceId: d?.id, name, text: `✅ ${name} ha cancelado el aviso urgente: está bien` });
      save();
      return send(res, 200, { ok: true });
    }

    // Eventos de conducción detectados en el móvil (frenazo, acelerón, uso del móvil)
    if (route === 'POST /api/event') {
      const b = await readJson(req);
      const d = db.devices[str(b.deviceId, 64)];
      if (!d || !EVENT_TYPES.has(b.type)) return send(res, 400, { error: 'datos incompletos' });
      const ev = {
        type: b.type,
        ts: Math.min(num(b.time, 0, 1e14) || Date.now(), Date.now()),
        lat: num(b.lat, -90, 90), lon: num(b.lon, -180, 180),
        speed: num(b.speed, 0, 1000), value: num(b.value, -100, 100),
      };
      (d.events || (d.events = [])).push(ev);
      pruneHistory(d);
      save();
      return send(res, 200, { ok: true });
    }

    // Miembros
    if (route === 'GET /api/devices') return send(res, 200, Object.values(db.devices).map(publicDevice));

    const hm = url.pathname.match(/^\/api\/devices\/([^/]+)\/history$/);
    if (req.method === 'GET' && hm) {
      const d = db.devices[decodeURIComponent(hm[1])];
      if (!d) return send(res, 404, { error: 'no existe' });
      const from = Number(url.searchParams.get('from')) || Date.now() - 86400e3;
      const to = Number(url.searchParams.get('to')) || Date.now();
      return send(res, 200, d.history.filter(p => p.ts >= from && p.ts <= to));
    }

    const em = url.pathname.match(/^\/api\/devices\/([^/]+)\/events$/);
    if (req.method === 'GET' && em) {
      const d = db.devices[decodeURIComponent(em[1])];
      if (!d) return send(res, 404, { error: 'no existe' });
      const from = Number(url.searchParams.get('from')) || Date.now() - 86400e3;
      const to = Number(url.searchParams.get('to')) || Date.now();
      return send(res, 200, (d.events || []).filter(e => e.ts >= from && e.ts <= to));
    }

    // Renombrar a un miembro desde la web (nombre vacío = volver al que puso en su móvil)
    const nm = url.pathname.match(/^\/api\/devices\/([^/]+)\/name$/);
    if (req.method === 'POST' && nm) {
      const d = db.devices[decodeURIComponent(nm[1])];
      if (!d) return send(res, 404, { error: 'no existe' });
      const b = await readJson(req);
      const name = str(b.name, 40);
      d.phoneName = d.phoneName || d.name;
      d.customName = !!name;
      d.name = name || d.phoneName;
      save(); broadcast('location', publicDevice(d));
      return send(res, 200, publicDevice(d));
    }

    // Cambiar el color de un miembro (vacío = el siguiente color libre)
    const cm = url.pathname.match(/^\/api\/devices\/([^/]+)\/color$/);
    if (req.method === 'POST' && cm) {
      const d = db.devices[decodeURIComponent(cm[1])];
      if (!d) return send(res, 404, { error: 'no existe' });
      const b = await readJson(req);
      d.color = /^#[0-9a-fA-F]{6}$/.test(b.color || '') ? b.color.toLowerCase() : freeColor(d.id);
      save(); broadcast('location', publicDevice(d));
      return send(res, 200, publicDevice(d));
    }

    // Quitar a un miembro: se borran sus datos y su móvil queda fuera hasta que se le vuelva a admitir
    const dm = url.pathname.match(/^\/api\/devices\/([^/]+)$/);
    if (req.method === 'DELETE' && dm) {
      const id = decodeURIComponent(dm[1]);
      const d = db.devices[id];
      db.removed[id] = { id, name: d?.name || 'Sin nombre', ts: Date.now() };
      delete db.devices[id]; save(); broadcast('removed', { id });
      for (const r of deviceConns.get(id) || []) r.end(); // corta su conexión de avisos
      return send(res, 200, { ok: true });
    }
    // Para la ventana "Añadir miembro": direcciones de este servidor en la red local
    if (route === 'GET /api/info') return send(res, 200, { publicUrl: PUBLIC_URL || null, lanUrls: lanUrls() });
    if (route === 'GET /api/removed') return send(res, 200, Object.values(db.removed));
    const rr = url.pathname.match(/^\/api\/removed\/([^/]+)$/);
    if (req.method === 'DELETE' && rr) { // volver a admitir
      delete db.removed[decodeURIComponent(rr[1])]; save();
      return send(res, 200, { ok: true });
    }

    // Lugares (geovallas)
    if (route === 'GET /api/places') return send(res, 200, Object.values(db.places));
    if (route === 'POST /api/places') {
      const b = await readJson(req);
      const lat = num(b.lat, -90, 90), lon = num(b.lon, -180, 180);
      const name = str(b.name, 40);
      if (!name || lat === null || lon === null) return send(res, 400, { error: 'datos incompletos' });
      const pl = { id: crypto.randomUUID(), name, lat, lon, radius: num(b.radius, 50, 5000) || 150 };
      db.places[pl.id] = pl;
      // Quien ya esté dentro cuenta como dentro, sin generar aviso de llegada.
      for (const d of Object.values(db.devices)) {
        if (d.last && distM(d.last, pl) <= pl.radius) d.inPlaces = [...(d.inPlaces || []), pl.id];
      }
      save(); broadcast('places', Object.values(db.places));
      return send(res, 200, pl);
    }
    const pm = url.pathname.match(/^\/api\/places\/([^/]+)$/);
    if (req.method === 'DELETE' && pm) {
      const id = decodeURIComponent(pm[1]);
      delete db.places[id];
      for (const d of Object.values(db.devices)) d.inPlaces = (d.inPlaces || []).filter(x => x !== id);
      save(); broadcast('places', Object.values(db.places));
      return send(res, 200, { ok: true });
    }

    // Avisos
    if (route === 'GET /api/alerts') return send(res, 200, db.alerts.slice(-100).reverse());

    // Actualizaciones en tiempo real
    if (route === 'GET /api/stream') {
      if (db.removed[str(url.searchParams.get('device'), 64)]) return send(res, 403, { error: 'te han quitado del círculo' });
      req.socket.setKeepAlive(true, 30e3); // ayuda a cerrar antes las conexiones muertas
      res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', Connection: 'keep-alive' });
      res.write('retry: 3000\n\n');
      // Reenvía los avisos que se perdió durante la desconexión (como mucho 1 día).
      const since = Number(req.headers['last-event-id'] ?? url.searchParams.get('since'));
      if (Number.isFinite(since) && since > 0) {
        const minTs = Date.now() - 86400e3;
        for (const a of db.alerts) if (a.seq > since && a.ts >= minTs) res.write(sseMessage('alert', a, a.seq));
      }
      clients.add(res);
      // Si la conexión la abre un móvil (?device=), sabemos que está en línea y le podemos mandar órdenes.
      // Se cuenta por id aunque el móvil aún no exista: en su primer arranque abre esta conexión
      // a la vez que manda su primera ubicación, y puede llegar antes.
      const devId = str(url.searchParams.get('device'), 64);
      if (devId) {
        deviceStreams.set(devId, (deviceStreams.get(devId) || 0) + 1);
        (deviceConns.get(devId) || deviceConns.set(devId, new Set()).get(devId)).add(res);
        const dev = db.devices[devId];
        if (dev) { touch(dev); broadcast('location', publicDevice(dev)); }
      }
      req.on('close', () => {
        clients.delete(res);
        if (devId) {
          deviceConns.get(devId)?.delete(res);
          const n = (deviceStreams.get(devId) || 1) - 1;
          if (n > 0) deviceStreams.set(devId, n); else deviceStreams.delete(devId);
          const dev = db.devices[devId];
          if (dev) { dev.lastSeen = Date.now(); broadcast('location', publicDevice(dev)); }
        }
      });
      return;
    }

    if (isApi) return send(res, 404, { error: 'no existe' });

    // Archivos estáticos de la web
    if (req.method === 'GET') {
      const rel = url.pathname === '/' ? 'index.html' : decodeURIComponent(url.pathname).replace(/^\/+/, '');
      const file = path.resolve(WEB_DIR, rel);
      if (!file.startsWith(WEB_DIR + path.sep)) return send(res, 403, 'Prohibido', 'text/plain');
      return fs.readFile(file, (err, data) => {
        if (err) return send(res, 404, 'No encontrado', 'text/plain');
        send(res, 200, data, MIME[path.extname(file)] || 'application/octet-stream');
      });
    }

    send(res, 405, { error: 'método no permitido' });
  } catch (e) {
    send(res, 400, { error: 'petición no válida' });
  }
});

const PUBLIC_URL = (process.env.PUBLIC_URL || '').replace(/\/+$/, ''); // p. ej. la de Tailscale Funnel
const lanUrls = () => Object.values(os.networkInterfaces()).flat()
  .filter(i => i && i.family === 'IPv4' && !i.internal && !/^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(i.address)) // sin la IP interna de Tailscale
  .map(i => `http://${i.address}:${PORT}`);

server.listen(PORT, () => {
  const ips = lanUrls().map(u => u.slice(7, u.lastIndexOf(':')));
  console.log('\n  FamiliaGPS en marcha');
  console.log(`  Código de círculo: ${db.circleCode}`);
  console.log(`  Web en este PC:    http://localhost:${PORT}`);
  if (PUBLIC_URL) console.log(`  Desde Internet:    ${PUBLIC_URL}   <- pon esta URL en la app (funciona en cualquier sitio)`);
  for (const ip of ips) console.log(`  Desde tu red:      http://${ip}:${PORT}   <- pon esta URL en la app`);
  console.log('');
});
