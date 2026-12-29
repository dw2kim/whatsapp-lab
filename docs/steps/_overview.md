# Overview: all the steps

The whole road: how many steps there are, what you do in each one, and what you get out of
it. Status lives in the [`README.md`](../../README.md) table.

**Question:** many users, many devices, flaky networks, many servers - how does every message
reach every recipient, even one who was offline when it was sent?
**Invariant:** a message the server answered SUCCESS for is never lost.
**Total:** 9 steps (1 on paper, 8 with code).

1. **[The problem, on paper](step-01-the-problem.md).** No code. Read the requirements,
   entities and API, name the invariant, answer 3 questions.
2. **[The naive chat server](step-02-naive-chat-server.md).** One server, one WebSocket per
   user, an in-memory map `userId -> socket`. Chat between two terminals: it works.
3. **[Break it: offline users lose messages](step-03-offline-loss.md).** 100 senders, 100
   flaky recipients. Offline half the time = about half of 4000 stored messages never arrive.
4. **[Fix it two ways](step-04-inbox-vs-cursor.md).** An inbox row per recipient until they
   `ack`, or a sequence number the client asks from. Both lose 0; compare writes and p95.
5. **[Two servers](step-05-two-servers-pubsub.md).** Alice and Bob on different servers: 50-61 %
   of messages arrive late. Add one Redis Pub/Sub channel per user: all 4000 arrive live.
6. **[Dead connections](step-06-heartbeats.md).** A silent client looks online forever. Ping
   every 10 s, close after 5 s of silence: every dead socket is found within 15 s.
7. **[Dropped pushes](step-07-dropped-pushes.md).** Drop 20 % of Pub/Sub pushes on purpose. Put a
   sequence number in the ping and compare with polling: p95 to recover 9.6 s vs 28 s.
8. **[Several devices per user](step-08-several-devices.md).** The phone acks, the inbox row is
   gone, the laptop gets 0 of 6000 messages. Move to one inbox per client (max 3): both devices,
   and the sender's other ones, get all 6000.
9. **[Last seen](step-09-last-seen.md).** Writing `last_seen` on every heartbeat is a flood of writes.
   Write only on disconnect: 1100 writes instead of about 5950, for 1000 clients in a minute.
