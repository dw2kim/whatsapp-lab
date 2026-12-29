# 05: Deep dives

Each deep dive starts from a non-functional requirement. Options are summarized in our own
words from the source. In the lab we **run** them where we can.

Sections 1-2 are ours (the invariant, made concrete as a break-and-fix). Sections 3-8 follow
the source's six deep dives.

---

## Section 1: No message lost when the recipient is offline (steps 3-4)

**Problem.** The naive server pushes to sockets in its memory and forgets. A recipient who is
offline, or whose connection drops while messages are in flight, never gets them, even though
the sender was told `SUCCESS`.

**Options we will run and compare:**

| Option | Idea | Trade-off |
| --- | --- | --- |
| Naive (step 2) | Push to live sockets only | Loses every message to an offline user |
| A. Inbox + ack (the source) | Store the message and one inbox row per recipient in one transaction; delete the row on ack; push the inbox on reconnect | One extra write per recipient, one delete per ack; easy to reason about |
| B. Sequence + cursor | Each message gets a sequence number per chat; per chat, the client keeps a cursor and on reconnect asks `sync {chatId, afterSeq: N}` for each chat | No per-recipient rows; but the client must store one cursor per chat, and the server cannot tell when a message is delivered to everyone (harder to delete early) |

Option B's cursor is the **highest contiguous** sequence received, not the highest seen.
Delivery may be out of order: if #5 arrives before #4 and the client saved 5, `afterSeq=5`
would skip #4 forever. With "contiguous", the cursor stays at 3 until #4 arrives.

**Measure:** messages stored (SUCCESS) vs messages received per recipient -> lost count (must
be 0 for A and B), duplicates received, database writes per message, time to catch up after a
reconnect, p50/p95 delivery latency for online users.

**Lab result (steps 3-4):**

| Option | Recipient offline | Stored | Received | Lost | Step |
| --- | --- | --- | --- | --- | --- |
| Naive | 0 % | 4000 | 4000 | 0 | 3 |
| Naive | 50 % (2 s on / 2 s off) | 4000 | 1986 | 2014 (50.4 %) | 3 |
| Naive | 75 % (2 s on / 6 s off) | 4000 | 1008 | 2992 (74.8 %) | 3 |

Naive loss equals the share of time the recipient is offline. Step 4 (`load/offline.js`, 200
users, recipients come back online at the end; `DELIVERY` = server mode):

| Option | Recipient offline | Stored | Received | Lost | Duplicates | Catch-up p95 | Row writes per message |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Naive | 50 % / 75 % | 4000 | 2051 / 1015 | 1949 / 2985 | 0 | - | 1 insert |
| A. Inbox + ack | 50 % / 75 % | 4000 | 4000 / 4000 | 0 / 0 | 18 / 14 | 15 ms / 10 ms | 2 inserts + 1 delete |
| B. Seq + cursor | 50 % / 75 % | 4000 | 4000 / 4000 | 0 / 0 | 8 / 7 | 10 ms / 12 ms | 1 insert + 1 update |

Online users (nobody offline), p95 delivery, warm runs: naive 15-16 ms, A 21-29 ms, B
14-16 ms. Both fixes keep the invariant. We keep A as the default (ADR-0003).

---

## Section 2: Ordering (notes only, plus one rule)

The source's answer: **do not** enforce send order. That needs waiting for late messages and a
reorder buffer, and users prefer seeing new messages fast. Instead the server stamps each
message with its receive time (servers in sync via NTP) and every client sorts by that stamp.
All clients show the same order; now and then a message appears "above" a later one.

Lab: `message.created_at` is set by the database, clients sort by it. No step.

---

## Section 3: Many chat servers (step 5)

**Problem.** One server cannot hold 200M connections (the source: 1-2M per host, so hundreds of
hosts). With many servers, sender and recipient are often on different hosts: the in-memory
map on host 1 does not know host 2's sockets.

| Option | Idea | Trade-off |
| --- | --- | --- |
| Bad: just add hosts behind a load balancer | Each host only knows its own sockets | Messages to users on another host are never pushed |
| Bad: one Kafka topic per user | Server subscribes to the user's topic | Kafka is not built for a billion topics (about 50 KB each -> 50 TB+) |
| Good: consistent hashing | User id decides the host; a registry (ZooKeeper / etcd) maps hash ranges to hosts; hosts call each other | Every host talks to every host; adding hosts means moving users without a thundering herd and double-sending during the move |
| Great: Redis Pub/Sub | On connect, the host subscribes to channel `user:<id>`; to send, publish to each recipient's channel | At most once (a message with no subscriber is dropped), a few ms extra; fine because the inbox already holds it |

Write path: store (durable) -> SUCCESS -> publish (best effort). If publish fails the message
waits in the inbox.

Channel per user vs per chat: per user fits WhatsApp (mostly 1:1, max 100 per chat). For big
chats one could add a per-chat channel above a size threshold (say 25), publishing to both
while servers subscribe.

**Lab:** run two app instances; first naive (break), then Redis Pub/Sub (fix). Consistent
hashing is notes only (needs a registry and host-to-host calls; too much for one step).
**Measure:** live / late / lost across hosts, p95 delivery latency with one host vs two plus
pub/sub. (We planned a lost count; since step 4 the inbox makes these messages late, not lost.)

Step 5 (`load/two-servers.js`, 200 online users, random server, 3 runs of 4000 messages each):

| Route | Servers | Live | Late (after reconnect) | Lost | p95 live |
| --- | --- | --- | --- | --- | --- |
| Local sockets | 1 | 12000 | 0 | 0 | 21-38 ms |
| Local sockets | 2 | 5400 | 6600 (55 %) | 0 | 20-32 ms |
| Redis Pub/Sub | 1 | 12000 | 0 | 0 | 21-28 ms |
| Redis Pub/Sub | 2 | 12000 | 0 | 0 | 17-36 ms |

The Redis hop is smaller than the noise between runs on a laptop. Pub/Sub is the default
(ADR-0004).

---

## Section 4: Dead WebSocket connections (step 6)

**Problem.** On a bad network a socket can look open while nothing gets through. TCP keepalive
may take minutes to notice. Meanwhile the user misses messages.

| Option | Idea | Trade-off |
| --- | --- | --- |
| Bad: rely on TCP timeouts | Do nothing; the socket closes eventually, client reconnects | Minutes of silent loss of real time |
| Good: ack timeout + retry | No ack in 0.5-2 s -> retry; after a few tries close the socket so the client reconnects and syncs | Only notices when there is something to send |
| Great: application heartbeats | Server sends `ping` every 10-30 s; no `pong` in 5 s -> close | Detection bounded (10 s + 5 s = 15 s max); costs 20M ping/pong per second at 200M users, tiny messages |

**Lab:** build heartbeats; a test client that stops answering. **Measure:** time from "client
goes silent" to "server closes the socket", with and without heartbeats.

Step 6 (`load/heartbeats.js`, 200 users, 100 go silent at a random moment, ping every 10 s, 5 s to
answer, 3 runs):

| Heartbeats | Silent clients found | Time to find (min / avg / max) | Healthy clients closed |
| --- | --- | --- | --- |
| Off | 0 of 100 (1 run; silent for 25-40 s) | never | 0 |
| On | 300 of 300 | 5.0 s / 10.0 s / 15.0 s | 0 |

---

## Section 5: Pub/Sub dropped a message, client still connected (step 7)

**Problem.** The message is safe in the inbox, but a connected client will not see it until it
reconnects. How does it find out sooner?

| Option | Idea | Trade-off |
| --- | --- | --- |
| Good: periodic polling | Client asks "anything for me?" every 30-60 s | Load grows with connected users (about 7M queries/s at 200M users, 30 s) |
| Good: sequence per chat + gap detection | Client sees #5 after #3 -> asks for a resync | Only notices on the next message in that chat |
| Great: sequence per user in the heartbeat | One counter per user (Redis `INCR`); each `ping` carries it; client behind -> sync | One more dependency (the counter); catches gaps in any chat within one heartbeat |

In practice all three together: heartbeats for dead sockets, sequences for gaps, polling as
the last backstop.

**Lab:** build the sequence-in-heartbeat; drop pub/sub messages on purpose. **Measure:** time
until the client has a dropped message, polling vs heartbeat sequence.

Step 7 (`load/dropped.js`, 100 recipients, 4000 messages per run, 20 % of the pushes dropped, ping
every 10 s, poll every 30 s, 3 runs each):

| Recovery | Time to recover (avg / max) | Syncs per run | Syncs when nothing is dropped |
| --- | --- | --- | --- |
| None | only on reconnect | 0 | - |
| Polling | 14.9 s / 30.1 s | 147-155 | 151 |
| Sequence in the heartbeat | 5.0 s / 10.0 s | 193-195 | 0 in 4 runs of 5, 9 in one |

The counter is Redis `INCR` after the commit (ADR-0005). It misses one case: Redis fails for both
the counter and the push but keeps its memory. Polling as backstop would catch it; not built.

---

## Section 6: Several devices per user (step 8)

**Problem.** The phone acked the message, so the inbox row is gone; the laptop that was off
never gets it. A per-user inbox cannot track delivery per device.

**Source's change:** a Clients table (max 3 per user); the inbox becomes per client; sending
writes one inbox row per recipient client. Pub/sub stays per user.

**Our addition:** the sender's *other* devices need the message too (Alice sends from her phone;
her laptop must show it). So the inbox rows go to every client of every participant except the
sending client, and the server also publishes to the sender's own channel.

**Lab:** build it. **Measure:** a user with 2 clients, one offline -> both end with every
message.

Step 8 (`load/devices.js`, 50 pairs, 2 devices each, laptops off while the phones talk, 3 runs of
2000 messages each):

| Inbox | Stored | Phone got | Recipient's laptop got | Sender's laptop got | Inbox rows per message |
| --- | --- | --- | --- | --- | --- |
| shared by both devices | 6000 | 6000 | 0 | 0 | 1 |
| per client | 6000 | 6000 | 6000 | 6000 | 3 |

Two cases the source does not mention: a user without any client yet (one unclaimed row, taken by
the first client), and a removed client that still had undelivered messages (they move to the client
that removes it). See ADR-0006.

---

## Section 7: Last seen (step 9)

| Option | Idea | Trade-off |
| --- | --- | --- |
| Bad: write on every heartbeat or message | `last_seen = now()` each time | Millions of writes/s for data that is stale at once |
| Great: use the connections | Write only on disconnect (keep the newest: conditional update); ask the target's server via pub/sub if they are online now | Two answers may arrive at different times; a crashed server misses a disconnect (also write on connect to be safe) |

**Lab:** built simpler: a Postgres upsert on disconnect that only moves the time forward, plus "online"
if any server is subscribed to the user's channel (one answer instead of two, ADR-0007). **Measure:**
writes per minute, naive vs on-disconnect, for the same 1,000 connected clients.

Step 9 (`load/last-seen.js`, 1000 clients for a minute, ping every 10 s, 100 of them drop once, 3 runs
each):

| Written | Pongs | Disconnects | Writes |
| --- | --- | --- | --- |
| on every pong | 5945-5950 | 1100 | 5945-5950 |
| on disconnect | 5947-5955 | 1100 | 1100 |

1000 of the 1100 are everybody leaving at the end. A crashed server writes nothing; writing on connect
too would help, not built.

---

## Section 8: Media (notes only)

See `04-high-level-design.md` section 4. Not built: needs blob storage and pre-signed URLs,
which teach storage, not delivery.
