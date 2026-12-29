// Step 9: what does "last seen" cost? 1000 users are connected for a minute and answer every ping.
// 1 in 10 loses the connection once and is back 5 s later. Nobody writes a message.
//   connected   = users who got a connection (must be all of them)
//   pongs       = pings answered
//   disconnects = connections that ended: 1000 at the end, plus the 100 in between
// The writes are counted by the database, not here. See docs/steps/step-09-last-seen.md.
//
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/last-seen.js
import ws from 'k6/ws';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const USERS = Number(__ENV.USERS || 1000);
const STAY_MS = Number(__ENV.STAY_MS || 60000);

const connected = new Counter('connected');
const pongs = new Counter('pongs');
const disconnects = new Counter('disconnects');

export const options = {
  scenarios: { users: { executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: '5m' } },
};

export function setup() {
  return { run: `r${Date.now()}` };
}

function stay(user, ms) {
  let open = false;
  ws.connect(`${BASE}/ws?userId=${user}`, {}, (socket) => {
    socket.on('open', () => { open = true; });
    socket.on('message', (raw) => {
      if (JSON.parse(raw).type === 'ping') {
        socket.send(JSON.stringify({ type: 'pong' }));
        pongs.add(1);
      }
    });
    socket.setTimeout(() => socket.close(), ms);
  });
  if (open) {
    disconnects.add(1);
  }
  return open;
}

export default function (data) {
  const user = `${data.run}-u${__VU}`;
  sleep(Math.random() * 5);                            // not all in the same moment
  let ok;
  if (__VU % 10 === 0) {
    const first = STAY_MS * (0.2 + Math.random() * 0.5);
    ok = stay(user, first);
    sleep(5);
    ok = stay(user, STAY_MS - first - 5000) && ok;
  } else {
    ok = stay(user, STAY_MS);
  }
  if (ok) {
    connected.add(1);
  }
}
