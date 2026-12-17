// Simulirani "mobitel" za provjeru poslužitelja bez Android uređaja.
// Pokretanje:  node tools/fake-phone.ts [host:port]
// Ispisuje primljene poruke i svake sekunde mjeri RTT (ping/pong).

import { WebSocket } from 'ws';

const host = process.argv[2] ?? 'localhost:8080';
const ws = new WebSocket(`ws://${host}/ws`);
const t = () => Number(process.hrtime.bigint() / 1_000_000n);

ws.on('open', () => {
  console.log(`Spojeno na ${host}`);
  ws.send(JSON.stringify({ type: 'hello', role: 'phone', name: 'fake-phone' }));
  setInterval(() => ws.send(JSON.stringify({ type: 'ping', t0: t() })), 1000);
});

ws.on('message', data => {
  const msg = JSON.parse(data.toString());
  switch (msg.type) {
    case 'pong': {
      const rtt = t() - msg.t0;
      ws.send(JSON.stringify({ type: 'metrics', rttMs: rtt }));
      break;
    }
    case 'profile':
      console.log(`profil: ${msg.profile.events?.length ?? 0} događaja`);
      break;
    default:
      console.log(JSON.stringify(msg));
  }
});

ws.on('close', code => { console.log(`Veza zatvorena (${code})`); process.exit(0); });
ws.on('error', err => console.error('Greška:', err.message));
