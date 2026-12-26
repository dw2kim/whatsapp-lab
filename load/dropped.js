// Step 7: Pub/Sub drops some pushes (start the app with DROP=0.2) while everyone stays connected.
// Pairs of users: odd user = sender, even user = recipient. How does the recipient find out?
//   RECOVER=none       it does not, until it reconnects
//   RECOVER=poll       it asks for its inbox every POLL_MS (30 s)
//   RECOVER=heartbeat  every ping carries its number; it asks only when it has fewer (default)
//
//   msgs_live      = pushed right away
//   msgs_recovered = came from a sync, while still connected
//   msgs_late      = came only after the reconnect at the very end
//   recover_ms     = send -> received, for the recovered ones
//   syncs          = how often a client asked (syncs_useless: and got nothing new)
//
// Run: docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e RECOVER=heartbeat grafana/k6 run - < load/dropped.js
import ws from 'k6/ws';
import { Counter, Trend } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/^http/, 'ws');
const RECOVER = __ENV.RECOVER || 'heartbeat';
const POLL_MS = Number(__ENV.POLL_MS || 30000);
const USERS = Number(__ENV.USERS || 200);              // even number
const MESSAGES = Number(__ENV.MESSAGES || 40);         // sent by each sender
const SEND_EVERY_MS = 250;                             // 40 messages -> 10 s of sending
const WAIT_MS = 3000;                                  // let every user connect before anyone sends
const LIVE_MS = WAIT_MS + MESSAGES * SEND_EVERY_MS + POLL_MS + 3000;   // time for one more poll
const FINAL_MS = 3000;

const stored = new Counter('msgs_stored');
const live = new Counter('msgs_live');
const recovered = new Counter('msgs_recovered');
const late = new Counter('msgs_late');
const syncs = new Counter('syncs');
const useless = new Counter('syncs_useless');
const recover = new Trend('recover_ms', true);

export const options = {
  scenarios: { chat: { executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: '3m' } },
  summaryTrendStats: ['min', 'avg', 'p(50)', 'p(95)', 'max'],
};

export function setup() {
  if (!['none', 'poll', 'heartbeat'].includes(RECOVER)) {
    throw new Error('RECOVER must be none, poll or heartbeat');
  }
  return { run: `r${Date.now()}` };
}

export default function (data) {
  const url = `${BASE}/ws?userId=${data.run}-u${__VU}`;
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
        socket.send(JSON.stringify({ type: 'pong' }));
      } else if (msg.type === 'createChat' && msg.status === 'SUCCESS') {
        socket.setInterval(() => {
          if (sent < MESSAGES) {
            sent++;
            socket.send(JSON.stringify({ type: 'sendMessage', chatId: msg.chatId, body: String(Date.now()) }));
          }
        }, SEND_EVERY_MS);
      } else if (msg.type === 'sendMessage' && msg.status === 'SUCCESS') {
        stored.add(1);
      }
    });
    socket.setTimeout(() => socket.close(), LIVE_MS);
  });
}

function recipient(url) {
  const seen = new Set();                              // message ids we have, to drop duplicates
  online(LIVE_MS, false);
  online(FINAL_MS, true);

  function online(ms, reconnected) {
    ws.connect(url, {}, (socket) => {
      let base = null;                                 // "synced": we have everything up to here...
      let liveSinceBase = 0;                           // ...plus this many live messages after it
      let syncing = false;
      let gotNew = false;

      function sync() {
        if (syncing) {
          return;
        }
        syncing = true;
        gotNew = false;
        syncs.add(1);
        socket.send(JSON.stringify({ type: 'sync' }));
      }

      if (RECOVER === 'poll' && !reconnected) {
        // Clients do not start at the same moment, so neither do their polls.
        socket.setTimeout(() => {
          sync();
          socket.setInterval(sync, POLL_MS);
        }, 1 + Math.random() * POLL_MS);
      }

      socket.on('message', (raw) => {
        const msg = JSON.parse(raw);
        if (msg.type === 'ping') {
          socket.send(JSON.stringify({ type: 'pong' }));
          if (RECOVER === 'heartbeat' && msg.userSeq !== undefined && msg.userSeq !== base + liveSinceBase) {
            sync();
          }
        } else if (msg.type === 'synced') {
          if (syncing && !gotNew) {
            useless.add(1);
          }
          syncing = false;
          base = msg.userSeq;
          liveSinceBase = 0;
        } else if (msg.type === 'newMessage') {
          socket.send(JSON.stringify({ type: 'ack', messageId: msg.messageId }));   // even a duplicate
          const pushed = msg.userSeq !== undefined;    // only live pushes carry a number
          if (pushed && base !== null) {
            if (msg.userSeq > base) {
              liveSinceBase++;
            } else if (RECOVER === 'heartbeat') {
              sync();                                  // went backwards: the counter restarted
            }
          }
          if (seen.has(msg.messageId)) {
            return;
          }
          seen.add(msg.messageId);
          if (reconnected) {
            late.add(1);
          } else if (pushed) {
            live.add(1);
          } else {
            gotNew = true;
            recovered.add(1);
            recover.add(Date.now() - Number(msg.body));
          }
        }
      });
      socket.setTimeout(() => socket.close(), ms);
    });
  }
}
