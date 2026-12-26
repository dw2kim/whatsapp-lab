// Step 8: two devices per user. 50 pairs, 4 VUs each:
//   alice/phone sends, bob/phone is online and acks everything,
//   alice/laptop and bob/laptop say hello once, are off while alice sends, and come back at the end.
// Do the laptops get everything their phone has?
//   DEVICES=own     every device has its own clientId (default)
//   DEVICES=shared  the break: both devices use the same id, so they share one inbox (step 4)
//
//   got_* = messages each device has at the end; all of them should equal msgs_stored
//   send_ms = sendMessage -> SUCCESS
//
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e DEVICES=own grafana/k6 run - < load/devices.js
import ws from 'k6/ws';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const DEVICES = __ENV.DEVICES || 'own';
const PAIRS = Number(__ENV.PAIRS || 50);
const MESSAGES = Number(__ENV.MESSAGES || 40);         // sent by each alice/phone
const SEND_EVERY_MS = 250;                             // 40 messages -> 10 s of sending
const WAIT_MS = 4000;                                  // by now the laptops have come and gone
const PHONE_MS = WAIT_MS + MESSAGES * SEND_EVERY_MS + 3000;

const stored = new Counter('msgs_stored');
const failed = new Counter('msgs_failed');
const got = {
  'bob/phone': new Counter('got_bob_phone'),
  'bob/laptop': new Counter('got_bob_laptop'),
  'alice/laptop': new Counter('got_alice_laptop'),
};
const sendMs = new Trend('send_ms', true);

export const options = {
  scenarios: { devices: { executor: 'per-vu-iterations', vus: PAIRS * 4, iterations: 1, maxDuration: '2m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'max'],
};

export function setup() {
  if (!['own', 'shared'].includes(DEVICES)) {
    throw new Error('DEVICES must be own or shared');
  }
  return { run: `r${Date.now()}`, start: Date.now() };
}

export default function (data) {
  const pair = Math.floor((__VU - 1) / 4);
  const [user, device] = [['alice', 'phone'], ['bob', 'phone'], ['alice', 'laptop'], ['bob', 'laptop']][(__VU - 1) % 4];
  const id = (name) => `${data.run}-${name}${pair}`;
  const url = `${BASE}/ws?userId=${id(user)}&clientId=${DEVICES === 'own' ? device : 'shared'}`;

  if (device === 'laptop') {
    receive(url, 1000, `${user}/laptop`);
    sleep((data.start + PHONE_MS + 2000 - Date.now()) / 1000);   // the phones are gone by then
    receive(url, 3000, `${user}/laptop`);
  } else if (user === 'bob') {
    sleep(1.5);                                        // with a shared id, not at the same time as the laptop
    receive(url, PHONE_MS - 1500, 'bob/phone');
  } else {
    sleep(1.5);
    send(url, id('bob'));
  }
}

function receive(url, ms, who) {
  const seen = new Set();
  ws.connect(url, {}, (socket) => {
    socket.on('message', (raw) => {
      const msg = JSON.parse(raw);
      if (msg.type === 'ping') {
        socket.send(JSON.stringify({ type: 'pong' }));
      } else if (msg.type === 'newMessage') {
        socket.send(JSON.stringify({ type: 'ack', messageId: msg.messageId }));
        if (!seen.has(msg.messageId)) {
          seen.add(msg.messageId);
          got[who].add(1);
        }
      }
    });
    socket.setTimeout(() => socket.close(), ms);
  });
}

function send(url, partner) {
  ws.connect(url, {}, (socket) => {
    let sent = 0;
    let sentAt = 0;                                    // one message at a time is on its way
    socket.setTimeout(() => {
      socket.send(JSON.stringify({ type: 'createChat', participants: [partner], name: 'pair' }));
    }, WAIT_MS - 1500);
    socket.on('message', (raw) => {
      const msg = JSON.parse(raw);
      if (msg.type === 'ping') {
        socket.send(JSON.stringify({ type: 'pong' }));
      } else if (msg.type === 'createChat' && msg.status === 'SUCCESS') {
        socket.setInterval(() => {
          if (sent < MESSAGES && !sentAt) {
            sent++;
            sentAt = Date.now();
            socket.send(JSON.stringify({ type: 'sendMessage', chatId: msg.chatId, body: 'hi' }));
          }
        }, SEND_EVERY_MS);
      } else if (msg.type === 'sendMessage') {
        msg.status === 'SUCCESS' ? stored.add(1) : failed.add(1);
        sendMs.add(Date.now() - sentAt);
        sentAt = 0;
      }
    });
    socket.setTimeout(() => socket.close(), PHONE_MS - 1500);
  });
}
