// Steps 3-4: flaky recipients. Pairs of users; only one side talks:
//   odd user  = sender: always online, sends MESSAGES messages, one every SEND_EVERY_MS.
//   even user = recipient: online ON_MS, offline OFF_MS, repeat. When sending is over, every
//               recipient comes back online once more, for FINAL_MS, to catch up.
// Every message the sender got SUCCESS for should reach the recipient. We count how many do not.
//
// MODE must match the server's DELIVERY (step 4):
//   naive  = do nothing extra (step 3)
//   inbox  = option A: ack every newMessage; the server pushes the inbox on connect
//   cursor = option B: keep a cursor per chat; on each chatUpdate send sync {chatId, afterSeq}
//
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e MODE=inbox grafana/k6 run - < load/offline.js
// Knobs: -e OFF_MS=0 (nobody goes offline), -e OFF_MS=6000, -e USERS=..., -e MESSAGES=...
import ws from 'k6/ws';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const MODE = __ENV.MODE || 'inbox';
const USERS = Number(__ENV.USERS || 200);              // even number: user 1 sends to 2, 3 to 4, ...
const MESSAGES = Number(__ENV.MESSAGES || 40);         // sent by each sender
const SEND_EVERY_MS = 250;                             // 40 messages -> 10 s of sending
const ON_MS = Number(__ENV.ON_MS || 2000);             // recipient online this long ...
const OFF_MS = Number(__ENV.OFF_MS ?? 2000);           // ... then offline this long, repeat
const FINAL_MS = 3000;                                 // the last time online, after sending is over
const WAIT_MS = 3000;                                  // let every user connect before anyone sends
const SEND_END_MS = WAIT_MS + MESSAGES * SEND_EVERY_MS;

const stored = new Counter('msgs_stored');             // sender got SUCCESS
const received = new Counter('msgs_received');         // the recipient got it (first time only)
const duplicates = new Counter('msgs_duplicate');      // the recipient got it again
const failed = new Counter('msgs_failed');             // sender got FAILURE
const reconnects = new Counter('reconnects');          // recipient came back online
const delivery = new Trend('delivery_ms', true);       // send -> first newMessage at the recipient
const catchup = new Trend('catchup_ms', true);         // connect -> a message sent before it arrives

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
    sender(`${data.run}-u${__VU}`, `${data.run}-u${__VU + 1}`);
  } else {
    recipient(data, `${data.run}-u${__VU}`);
  }
}

function sender(me, partner) {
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
        }, SEND_EVERY_MS);
      } else if (msg.type === 'sendMessage') {
        msg.status === 'SUCCESS' ? stored.add(1) : failed.add(1);
      }
    });
    socket.setTimeout(() => socket.close(), SEND_END_MS + 3000);
  });
}

function recipient(data, me) {
  // Kept across reconnects, like a phone keeps them on disk.
  const seen = new Set();                      // message ids we have, to drop duplicates
  const cursor = {};                           // option B: chatId -> highest seq with no gap below
  const above = {};                            // option B: chatId -> seqs we have above the cursor

  const elapsed = () => Date.now() - data.start;
  let connects = 0;

  function online(ms) {
    if (++connects > 1) reconnects.add(1);
    ws.connect(`${BASE}/ws?userId=${me}`, {}, (socket) => {
      const connectedAt = Date.now();
      socket.on('message', (raw) => {
        const msg = JSON.parse(raw);
        if (msg.type === 'ping') {
          socket.send(JSON.stringify({ type: 'pong' }));   // step 6
          return;
        }
        if (msg.type === 'chatUpdate' && MODE === 'cursor') {
          socket.send(JSON.stringify({ type: 'sync', chatId: msg.chatId, afterSeq: cursor[msg.chatId] || 0 }));
        } else if (msg.type === 'newMessage') {
          if (MODE === 'inbox') {
            socket.send(JSON.stringify({ type: 'ack', messageId: msg.messageId }));  // even a duplicate
          }
          if (MODE === 'cursor') {
            advance(msg.chatId, msg.seq);
          }
          if (seen.has(msg.messageId)) {
            duplicates.add(1);
            return;
          }
          seen.add(msg.messageId);
          received.add(1);
          const sentAt = Number(msg.body);
          delivery.add(Date.now() - sentAt);
          if (sentAt < connectedAt) {
            catchup.add(Date.now() - connectedAt);
          }
        }
      });
      socket.setTimeout(() => socket.close(), ms);
    });
  }

  // Highest contiguous, not highest seen: if 5 comes before 4, the cursor stays at 3.
  function advance(chatId, seq) {
    const set = (above[chatId] = above[chatId] || new Set());
    set.add(seq);
    let c = cursor[chatId] || 0;
    while (set.has(c + 1)) {
      set.delete(++c);
    }
    cursor[chatId] = c;
  }

  // Each recipient starts at a random point of its on/off cycle, so they do not all
  // drop at the same moment.
  const phase = Math.floor(Math.random() * (ON_MS + OFF_MS));
  let next = ON_MS - phase;                    // start in the online part ...
  if (OFF_MS > 0 && phase >= ON_MS) {
    sleep((ON_MS + OFF_MS - phase) / 1000);    // ... or in the offline part
    next = ON_MS;
  }
  if (OFF_MS === 0) {
    online(SEND_END_MS + FINAL_MS - elapsed());
    return;
  }
  while (elapsed() < SEND_END_MS) {
    online(Math.min(next, SEND_END_MS - elapsed()));
    next = ON_MS;
    if (elapsed() < SEND_END_MS) {
      sleep(OFF_MS / 1000);                    // offline: no socket at all
    }
  }
  online(FINAL_MS);                            // everyone comes back at the end
}
