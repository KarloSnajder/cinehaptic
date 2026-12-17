// CineHaptic – WebSocket poslužitelj
// Uloge:
//  - "player": web stranica s HTML5 video playerom (na laptopu) šalje stanje reprodukcije
//  - "phone":  Android aplikacija prima profil događaja i stanje reprodukcije
// Poslužitelj ne šalje naredbe "vibriraj sada"; šalje STANJE (pozicija, reproducira li se),
// a mobitel sam procjenjuje poziciju i okida efekte.

import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';
import type { RawData } from 'ws';

const PORT = Number(process.env.PORT ?? 8080);
const ROOT = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_DIR = path.join(ROOT, 'public');
const PROFILE_PATH = path.join(ROOT, 'profile.json');
const LOG_DIR = path.join(ROOT, 'logs');

// Identifikator ove pokrenute instance poslužitelja. Ako se poslužitelj ponovno pokrene,
// redni brojevi poruka (seq) kreću od nule pa mobitel po novom sessionId zna da ih treba resetirati.
const SESSION_ID = crypto.randomUUID().slice(0, 8);

type Role = 'player' | 'phone';

interface Client {
  id: number;
  ws: WebSocket;
  role: Role | null;
  name: string;
  address: string;
}

interface PlaybackState {
  seq: number;
  playing: boolean;
  positionMs: number;   // pozicija u trenutku updatedAt
  rate: number;
  updatedAt: number;    // Date.now() poslužitelja kad je stanje primljeno
  reason: string;
}

const clients = new Map<WebSocket, Client>();
let nextClientId = 1;

let state: PlaybackState = {
  seq: 0, playing: false, positionMs: 0, rate: 1, updatedAt: Date.now(), reason: 'init',
};

// ---------------------------------------------------------------------------
// Profil događaja
// ---------------------------------------------------------------------------
function loadProfile(): unknown {
  try {
    return JSON.parse(fs.readFileSync(PROFILE_PATH, 'utf8'));
  } catch (err) {
    console.error('[profil] Ne mogu učitati profile.json:', (err as Error).message);
    return { movieId: 'none', categories: [], events: [] };
  }
}
let profile = loadProfile();

// Ponovno učitavanje profila kad se datoteka promijeni (zgodno pri izradi profila)
let reloadTimer: NodeJS.Timeout | null = null;
fs.watch(PROFILE_PATH, () => {
  if (reloadTimer) clearTimeout(reloadTimer);
  reloadTimer = setTimeout(() => {
    profile = loadProfile();
    console.log('[profil] Ponovno učitan, šaljem mobitelima.');
    broadcast('phone', { type: 'profile', profile });
  }, 200);
});

// ---------------------------------------------------------------------------
// CSV zapisi za testiranje
// ---------------------------------------------------------------------------
fs.mkdirSync(LOG_DIR, { recursive: true });
const stamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
const firedLog = path.join(LOG_DIR, `efekti-${stamp}.csv`);
const rttLog = path.join(LOG_DIR, `rtt-${stamp}.csv`);
const msgLog = path.join(LOG_DIR, `poruke-${stamp}.csv`);
fs.writeFileSync(firedLog, 'serverTime,phone,eventId,category,effect,atMs,estPosMs,lateMs,rttMs,status\n');
fs.writeFileSync(rttLog, 'serverTime,phone,rttMs\n');
fs.writeFileSync(msgLog, 'serverTime,seq,reason,playing,positionMs\n');

function appendCsv(file: string, values: Array<string | number | boolean | null | undefined>) {
  fs.appendFile(file, values.map(v => (v ?? '')).join(',') + '\n', () => {});
}

// ---------------------------------------------------------------------------
// Pomoćne funkcije za stanje i slanje
// ---------------------------------------------------------------------------

/** Trenutna procijenjena pozicija na poslužitelju (ekstrapolacija od zadnjeg stanja). */
function currentPositionMs(now = Date.now()): number {
  if (!state.playing) return state.positionMs;
  return Math.round(state.positionMs + (now - state.updatedAt) * state.rate);
}

function stateMessage(reason: string) {
  const now = Date.now();
  return {
    type: 'state',
    seq: state.seq,
    reason,
    playing: state.playing,
    positionMs: currentPositionMs(now),
    rate: state.rate,
    sentAt: now,
  };
}

function send(ws: WebSocket, msg: object) {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(msg));
}

function broadcast(role: Role, msg: object) {
  const data = JSON.stringify(msg);
  for (const c of clients.values()) {
    if (c.role === role && c.ws.readyState === WebSocket.OPEN) c.ws.send(data);
  }
}

function phoneCount(): number {
  let n = 0;
  for (const c of clients.values()) if (c.role === 'phone') n++;
  return n;
}

function announceClients() {
  const phones = [...clients.values()].filter(c => c.role === 'phone').map(c => ({ id: c.id, name: c.name, address: c.address }));
  broadcast('player', { type: 'clients', phones });
}

// ---------------------------------------------------------------------------
// Obrada poruka
// ---------------------------------------------------------------------------
function handleMessage(client: Client, raw: RawData) {
  let msg: any;
  try {
    msg = JSON.parse(raw.toString());
  } catch {
    console.warn(`[#${client.id}] Neispravan JSON, poruka odbačena.`);
    return;
  }
  if (typeof msg?.type !== 'string') return;

  switch (msg.type) {
    case 'hello': {
      client.role = msg.role === 'player' ? 'player' : 'phone';
      client.name = typeof msg.name === 'string' ? msg.name.slice(0, 40) : `klijent-${client.id}`;
      console.log(`[#${client.id}] Prijava: ${client.role} "${client.name}" (${client.address})`);
      send(client.ws, { type: 'welcome', sessionId: SESSION_ID, clientId: client.id, serverTime: Date.now() });
      if (client.role === 'phone') {
        // Mobitel dobiva cijeli profil i trenutno stanje kako bi se odmah sinkronizirao
        send(client.ws, { type: 'profile', profile });
        send(client.ws, stateMessage('sync'));
      }
      announceClients();
      break;
    }

    case 'state': {
      // Samo player smije mijenjati stanje reprodukcije
      if (client.role !== 'player') return;
      const positionMs = Number(msg.positionMs);
      if (!Number.isFinite(positionMs) || positionMs < 0) return;
      state = {
        seq: state.seq + 1,
        playing: Boolean(msg.playing),
        positionMs: Math.round(positionMs),
        rate: Number.isFinite(Number(msg.rate)) && Number(msg.rate) > 0 ? Number(msg.rate) : 1,
        updatedAt: Date.now(),
        reason: typeof msg.reason === 'string' ? msg.reason : 'tick',
      };
      const out = stateMessage(state.reason);
      appendCsv(msgLog, [out.sentAt, out.seq, out.reason, out.playing, out.positionMs]);
      if (state.reason !== 'tick') {
        console.log(`[stanje] seq=${out.seq} ${out.reason} playing=${out.playing} pos=${formatMs(out.positionMs)}`);
      }
      broadcast('phone', out);
      break;
    }

    case 'ping': {
      // Mobitel mjeri RTT: vraćamo njegov t0 nepromijenjen (mjeri se njegovim satom)
      send(client.ws, { type: 'pong', t0: msg.t0, serverTime: Date.now() });
      break;
    }

    case 'metrics': {
      if (typeof msg.rttMs === 'number') appendCsv(rttLog, [Date.now(), client.name, msg.rttMs]);
      break;
    }

    case 'report': {
      // Mobitel javlja da je izvršio (ili preskočio) efekt
      appendCsv(firedLog, [
        Date.now(), client.name, msg.eventId, msg.category, msg.effect,
        msg.atMs, msg.estPosMs, msg.lateMs, msg.rttMs, msg.status,
      ]);
      broadcast('player', { type: 'report', phone: client.name, ...msg });
      break;
    }

    default:
      console.warn(`[#${client.id}] Nepoznata vrsta poruke: ${msg.type}`);
  }
}

function formatMs(ms: number): string {
  const total = Math.max(0, Math.round(ms));
  const m = Math.floor(total / 60000);
  const s = Math.floor((total % 60000) / 1000);
  const r = total % 1000;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}.${String(r).padStart(3, '0')}`;
}

// ---------------------------------------------------------------------------
// HTTP poslužitelj: web player + video s podrškom za Range zahtjeve
// ---------------------------------------------------------------------------
const MIME: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.vtt': 'text/vtt; charset=utf-8',
};

const server = http.createServer((req, res) => {
  const url = new URL(req.url ?? '/', 'http://localhost');
  if (url.pathname === '/profile.json') {
    res.writeHead(200, { 'Content-Type': MIME['.json'], 'Cache-Control': 'no-store' });
    res.end(JSON.stringify(profile, null, 2));
    return;
  }

  const rel = url.pathname === '/' ? 'index.html' : decodeURIComponent(url.pathname).replace(/^\/+/, '');
  const filePath = path.resolve(PUBLIC_DIR, rel);
  // Zaštita od izlaska iz mape public (../)
  if (!filePath.startsWith(PUBLIC_DIR + path.sep)) {
    res.writeHead(403).end('Zabranjeno');
    return;
  }

  fs.stat(filePath, (err, stat) => {
    if (err || !stat.isFile()) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' }).end('Nije pronađeno');
      return;
    }
    const type = MIME[path.extname(filePath).toLowerCase()] ?? 'application/octet-stream';
    const range = req.headers.range;

    // Preglednik za premotavanje videa traži dijelove datoteke (HTTP 206 Partial Content)
    if (range) {
      const match = /^bytes=(\d*)-(\d*)$/.exec(range);
      let start = match && match[1] ? Number(match[1]) : 0;
      let end = match && match[2] ? Number(match[2]) : stat.size - 1;
      if (match && !match[1] && match[2]) { start = stat.size - Number(match[2]); end = stat.size - 1; }
      if (!match || start > end || end >= stat.size) {
        res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` }).end();
        return;
      }
      res.writeHead(206, {
        'Content-Type': type,
        'Content-Length': end - start + 1,
        'Content-Range': `bytes ${start}-${end}/${stat.size}`,
        'Accept-Ranges': 'bytes',
      });
      fs.createReadStream(filePath, { start, end }).pipe(res);
      return;
    }

    res.writeHead(200, { 'Content-Type': type, 'Content-Length': stat.size, 'Accept-Ranges': 'bytes' });
    fs.createReadStream(filePath).pipe(res);
  });
});

// ---------------------------------------------------------------------------
// WebSocket poslužitelj na putanji /ws (dijeli isti port s HTTP-om – HTTP Upgrade)
// ---------------------------------------------------------------------------
const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 64 * 1024 });

wss.on('connection', (ws, req) => {
  const client: Client = {
    id: nextClientId++,
    ws,
    role: null,
    name: 'nepoznat',
    address: req.socket.remoteAddress ?? '?',
  };
  clients.set(ws, client);
  console.log(`[#${client.id}] Nova WebSocket veza s ${client.address}`);

  ws.on('message', data => handleMessage(client, data));
  ws.on('close', (code, reason) => {
    clients.delete(ws);
    console.log(`[#${client.id}] Veza zatvorena (kod ${code}${reason.length ? ', ' + reason.toString() : ''})`);
    announceClients();
  });
  ws.on('error', err => console.warn(`[#${client.id}] Greška: ${err.message}`));
});

// Dok je film pauziran, player ne šalje periodične poruke; poslužitelj zato svakih 5 s
// pošalje mobitelima trenutno stanje kao "keepalive" i za oporavak od izgubljenog stanja.
setInterval(() => {
  if (!state.playing && phoneCount() > 0) broadcast('phone', stateMessage('keepalive'));
}, 5000);

server.listen(PORT, '0.0.0.0', () => {
  console.log('\nCineHaptic poslužitelj je pokrenut.');
  console.log(`  Player na ovom laptopu:   http://localhost:${PORT}/`);
  console.log('  Adresa za Android aplikaciju (upiši jednu od ovih):');
  for (const [name, addrs] of Object.entries(os.networkInterfaces())) {
    for (const a of addrs ?? []) {
      if (a.family === 'IPv4' && !a.internal) console.log(`    ${a.address}:${PORT}   (${name})`);
    }
  }
  console.log(`  Zapisi testova: ${LOG_DIR}`);
  console.log(`  Sesija: ${SESSION_ID}\n`);
});
