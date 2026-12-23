// Step 3: break it. Pairs of users again, but now only one side talks:
//   odd user  = sender: always online, sends MESSAGES messages, one every SEND_EVERY_MS.
//   even user = recipient: flaky. Online ON_MS, offline OFF_MS, online again, ... until the end.
// Every message the sender got SUCCESS for should reach the recipient. We count how many do not.
// Mac:   docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/offline.js
// Linux / Raspberry Pi: docker run --rm -i --network host grafana/k6 run - < load/offline.js
// Knobs: -e OFF_MS=0 (nobody goes offline), -e OFF_MS=6000, -e USERS=..., -e MESSAGES=...
import ws from 'k6/ws';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const USERS = Number(__ENV.USERS || 200);              // even number: user 1 sends to 2, 3 to 4, ...
const MESSAGES = Number(__ENV.MESSAGES || 40);         // sent by each sender
const SEND_EVERY_MS = 250;                             // 40 messages -> 10 s of sending
const ON_MS = Number(__ENV.ON_MS || 2000);             // recipient online this long ...
const OFF_MS = Number(__ENV.OFF_MS ?? 2000);           // ... then offline this long, repeat
const WAIT_MS = 3000;                                  // let every user connect before anyone sends
const END_MS = WAIT_MS + MESSAGES * SEND_EVERY_MS + 3000;  // last send, plus time for the pushes

const stored = new Counter('msgs_stored');             // sender got SUCCESS
const received = new Counter('msgs_received');         // the recipient got newMessage
const failed = new Counter('msgs_failed');             // sender got FAILURE
const reconnects = new Counter('reconnects');          // recipient came back online
const delivery = new Trend('delivery_ms', true);       // send -> newMessage, for those that arrive

export const options = {
  scenarios: { chat: { executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: '2m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

// One id per run, so user names never clash with an earlier run.
export function setup() {
  return { run: `r${Date.now()}`, start: Date.now() };
}

export default function (data) {
  if (__VU % 2 === 1) {
    sender(data, `${data.run}-u${__VU}`, `${data.run}-u${__VU + 1}`);
  } else {
    recipient(data, `${data.run}-u${__VU}`);
  }
}

function sender(data, me, partner) {
  ws.connect(`${BASE}/ws?userId=${me}`, {}, (socket) => {
    let sent = 0;
    socket.on('open', () => {
      socket.setTimeout(() => {
        socket.send(JSON.stringify({ type: 'createChat', participants: [partner], name: 'pair' }));
      }, WAIT_MS);
    });
    socket.on('message', (raw) => {
      const msg = JSON.parse(raw);
      if (msg.type === 'createChat' && msg.status === 'SUCCESS') {
        socket.setInterval(() => {
          if (sent < MESSAGES) {
            sent++;
            socket.send(JSON.stringify({ type: 'sendMessage', chatId: msg.chatId, body: String(Date.now()) }));
          }
        }, SEND_EVERY_MS);
      } else if (msg.type === 'sendMessage') {
        msg.status === 'SUCCESS' ? stored.add(1) : failed.add(1);
      }
    });
    socket.setTimeout(() => socket.close(), END_MS);
  });
}

function recipient(data, me) {
  // Each recipient starts at a random point of its on/off cycle, so they do not all
  // drop at the same moment.
  let first = true;
  const phase = Math.floor(Math.random() * (ON_MS + OFF_MS));
  let firstOnline = ON_MS - phase;             // start in the online part ...
  if (OFF_MS > 0 && phase >= ON_MS) {
    sleep((ON_MS + OFF_MS - phase) / 1000);    // ... or in the offline part
    firstOnline = ON_MS;
  }
  while (Date.now() - data.start < END_MS) {
    const left = END_MS - (Date.now() - data.start);
    const online = OFF_MS === 0 ? left : Math.min(first ? firstOnline : ON_MS, left);
    if (!first) reconnects.add(1);
    first = false;
    ws.connect(`${BASE}/ws?userId=${me}`, {}, (socket) => {
      socket.on('message', (raw) => {
        const msg = JSON.parse(raw);
        if (msg.type === 'newMessage') {
          received.add(1);
          delivery.add(Date.now() - Number(msg.body));
        }
      });
      socket.setTimeout(() => socket.close(), online);
    });
    if (OFF_MS > 0 && Date.now() - data.start < END_MS) {
      sleep(OFF_MS / 1000);                     // offline: no socket at all
    }
  }
}
