// Step 2: everyone online, one server. Pairs of users chat; we count messages stored
// (sender got SUCCESS) vs messages received, and the delivery time.
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/chat.js
import ws from 'k6/ws';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const USERS = Number(__ENV.USERS || 200);        // even number: user 1 talks to 2, 3 to 4, ...
const MESSAGES = Number(__ENV.MESSAGES || 20);   // sent by each user
const WAIT_MS = 3000;                            // let every user connect before anyone sends

const stored = new Counter('msgs_stored');       // sender got SUCCESS
const received = new Counter('msgs_received');   // a recipient got newMessage
const failed = new Counter('msgs_failed');       // sender got FAILURE
const delivery = new Trend('delivery_ms', true); // send -> newMessage at the recipient

export const options = {
  scenarios: { chat: { executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: '1m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

// One id per run, so user names never clash with an earlier run.
export function setup() {
  return { run: `r${Date.now()}` };
}

export default function (data) {
  const me = `${data.run}-u${__VU}`;
  const partner = `${data.run}-u${__VU % 2 === 1 ? __VU + 1 : __VU - 1}`;

  ws.connect(`${BASE}/ws?userId=${me}`, {}, (socket) => {
    let sent = 0;

    socket.on('open', () => {
      socket.setTimeout(() => {
        socket.send(JSON.stringify({ type: 'createChat', participants: [partner], name: 'pair' }));
      }, WAIT_MS);
    });

    socket.on('message', (raw) => {
      const msg = JSON.parse(raw);
      if (msg.type === 'ping') {
        socket.send(JSON.stringify({ type: 'pong' }));   // step 6
        return;
      }
      if (msg.type === 'createChat' && msg.status === 'SUCCESS') {
        socket.setInterval(() => {
          if (sent < MESSAGES) {
            sent++;
            socket.send(JSON.stringify({ type: 'sendMessage', chatId: msg.chatId, body: String(Date.now()) }));
          }
        }, 200);
      } else if (msg.type === 'sendMessage') {
        msg.status === 'SUCCESS' ? stored.add(1) : failed.add(1);
      } else if (msg.type === 'newMessage' && msg.senderId !== me) {   // step 8: not our own echo
        received.add(1);
        delivery.add(Date.now() - Number(msg.body));
      }
    });

    // Sending takes MESSAGES * 200 ms; then stay a little longer for the last pushes.
    socket.setTimeout(() => socket.close(), WAIT_MS + MESSAGES * 200 + 3000);
  });
}
