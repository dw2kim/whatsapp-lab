// Step 5: two servers. Pairs of users; only one side talks:
//   odd user = sender, even user = recipient. Everyone stays online while messages are sent.
// Every user picks server 1 or server 2 at random (what a load balancer does), so about half of
// the pairs are split over the two servers.
// When sending is over, every recipient reconnects once, for FINAL_MS, to empty its inbox.
//
//   live = arrived while the recipient was connected, without reconnecting
//   late = arrived only after the reconnect
//   lost = stored - live - late
//
// Both servers need DELIVERY=inbox (the default) and the same ROUTE.
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e BASE_URL_2=http://host.docker.internal:8081 grafana/k6 run - < load/two-servers.js
// One server, to compare: leave out BASE_URL_2.
import ws from 'k6/ws';
import { Counter, Trend } from 'k6/metrics';

const toWs = (url) => url.replace(/^http/, 'ws');
const SERVER_1 = toWs(__ENV.BASE_URL || 'http://localhost:8080');
const SERVERS = [SERVER_1, __ENV.BASE_URL_2 ? toWs(__ENV.BASE_URL_2) : SERVER_1];
const USERS = Number(__ENV.USERS || 200);              // even number: user 1 sends to 2, 3 to 4, ...
const MESSAGES = Number(__ENV.MESSAGES || 40);         // sent by each sender
const SEND_EVERY_MS = 250;                             // 40 messages -> 10 s of sending
const WAIT_MS = 3000;                                  // let every user connect before anyone sends
const LIVE_MS = WAIT_MS + MESSAGES * SEND_EVERY_MS + 3000;
const FINAL_MS = 3000;

const stored = new Counter('msgs_stored');             // sender got SUCCESS
const failed = new Counter('msgs_failed');             // sender got FAILURE
const live = new Counter('msgs_live');
const late = new Counter('msgs_late');
const duplicates = new Counter('msgs_duplicate');
const delivery = new Trend('delivery_live_ms', true);  // send -> newMessage, live ones only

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
  const url = `${SERVERS[Math.floor(Math.random() * 2)]}/ws?userId=${me}`;
  if (__VU % 2 === 1) {
    sender(url, `${data.run}-u${__VU + 1}`);
  } else {
    recipient(url);
  }
}

function sender(url, partner) {
  ws.connect(url, {}, (socket) => {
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
        }, SEND_EVERY_MS);
      } else if (msg.type === 'sendMessage') {
        msg.status === 'SUCCESS' ? stored.add(1) : failed.add(1);
      }
    });
    socket.setTimeout(() => socket.close(), LIVE_MS);
  });
}

function recipient(url) {
  const seen = new Set();                              // message ids we have, to drop duplicates
  online(LIVE_MS, live);
  online(FINAL_MS, late);

  function online(ms, counter) {
    ws.connect(url, {}, (socket) => {
      socket.on('message', (raw) => {
        const msg = JSON.parse(raw);
        if (msg.type === 'ping') {
          socket.send(JSON.stringify({ type: 'pong' }));   // step 6
          return;
        }
        if (msg.type !== 'newMessage') {
          return;
        }
        socket.send(JSON.stringify({ type: 'ack', messageId: msg.messageId }));  // even a duplicate
        if (seen.has(msg.messageId)) {
          duplicates.add(1);
          return;
        }
        seen.add(msg.messageId);
        counter.add(1);
        if (counter === live) {
          delivery.add(Date.now() - Number(msg.body));
        }
      });
      socket.setTimeout(() => socket.close(), ms);
    });
  }
}
