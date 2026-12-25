// Step 6: dead connections. Everyone connects; after a random moment half of the users go silent:
// the socket stays open, but they answer nothing any more (a phone in a tunnel).
//   detect_ms        = went silent -> the server closed the socket
//   silent_found     = silent users the server closed
//   silent_not_found = silent users whose socket was still open at the end
//   healthy_closed   = users who answered every ping and were closed anyway (must be 0)
//
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/heartbeats.js
import ws from 'k6/ws';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const USERS = Number(__ENV.USERS || 200);
const RUN_MS = Number(__ENV.RUN_MS || 45000);          // the last one goes silent at 20 s, +15 s to be found

const detect = new Trend('detect_ms', true);
const pings = new Counter('pings');
const silentFound = new Counter('silent_found');
const silentNotFound = new Counter('silent_not_found');
const healthyClosed = new Counter('healthy_closed');

export const options = {
  scenarios: { users: { executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: '3m' } },
  summaryTrendStats: ['min', 'avg', 'p(50)', 'p(95)', 'max'],
};

export function setup() {
  return { run: `r${Date.now()}` };
}

export default function (data) {
  const goesSilent = __VU % 2 === 0;
  let silentAt = 0;                                    // 0 = still answering
  let done = false;                                    // we closed it ourselves, at the end

  ws.connect(`${BASE}/ws?userId=${data.run}-u${__VU}`, {}, (socket) => {
    socket.on('message', (raw) => {
      if (JSON.parse(raw).type === 'ping') {
        pings.add(1);
        if (!silentAt) {
          socket.send(JSON.stringify({ type: 'pong' }));
        }
      }
    });
    socket.on('close', () => {
      if (done) {
        return;
      }
      if (silentAt) {
        detect.add(Date.now() - silentAt);
        silentFound.add(1);
      } else {
        healthyClosed.add(1);
      }
    });
    if (goesSilent) {
      socket.setTimeout(() => { silentAt = Date.now(); }, 5000 + Math.random() * 15000);
    }
    socket.setTimeout(() => {
      done = true;
      if (silentAt) {
        silentNotFound.add(1);
      }
      socket.close();
    }, RUN_MS);
  });
}
