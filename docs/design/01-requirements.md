# 01: Requirements

Summary of the source's requirements, in our own words, plus what the lab keeps.

## Functional ("users should be able to...")

The source lists four. We build the first three; media is written down but not built.

**Above the line (we build these):**

1. **Start a chat** with other users: 1:1 or a group of up to 100 participants. A 1:1 chat is
   just a group of 2, so we solve the group case once.
2. **Send and receive messages** in a chat, in real time when both sides are online.
3. **Receive messages sent while offline**: anything sent while you were away arrives when you
   come back (kept up to 30 days).

**Below the line (written down, not built):**

- Media in messages (photos, video). The source treats it as a 4th core requirement; for us it
  is notes only (see `04-high-level-design.md` section 4). Reason: the lesson is blob storage
  and pre-signed URLs, not delivery, and it needs another store.
- Audio and video calls.
- Talking to businesses.
- Sign-up, login and profiles. Users are just an id in the lab.
- Read receipts, typing indicators, reactions, message edit and delete.
- Chat history on a new or refreshed client. Read receipts and history may come later, for the web demo
  (`docs/decisions/0008-web-demo.md`).

## Non-functional ("the system should...")

**Above the line:**

1. **Guaranteed delivery.** Once the server says SUCCESS to the sender, the message must reach
   every recipient, even if they were offline or their connection broke. This is our
   invariant (see `/CLAUDE.md`).
   CAP: the source does not name a side. Our reading: the *write* of a message must be durable
   before we answer SUCCESS (one database, consistent); *delivery* is allowed to be late and
   even duplicated (clients drop duplicates by message id). Order across clients is best
   effort: display by server timestamp.
2. **Low latency for online users:** a message reaches an online recipient in **< 500 ms**.
3. **Scale.** Source: about 1B users, about 200M connected at once, about 20 messages per user
   per day -> about 4B messages/day, about 40K messages/s, about 100K database writes/s
   (message + inbox rows). One chat server holds 1-2M connections, so hundreds of servers.
   Lab-sized: **one laptop, 1-2 app instances, about 1,000 connected WebSocket clients and a
   few hundred messages/s.** These lab numbers are a target to measure, not a claim.

**Also in the source, folded into the above:**

- Resilient to failure of single components (a server or Redis node dies): covered by
  guaranteed delivery plus the reconnect and heartbeat deep dives.
- Keep messages on the servers no longer than needed: delete once delivered, 30-day TTL
  otherwise. Built simply (a scheduled delete), not a deep dive.

**Below the line:** end-to-end encryption and the full security story, spam and scraping
prevention, GDPR, backups, multi-region.

## What this means for the lab

| Requirement | Shows up in |
| --- | --- |
| FR1 start a chat | Step 2 |
| FR2 send / receive in real time | Step 2 |
| FR3 offline delivery | Steps 3-4 (break it, then fix it) |
| NFR1 guaranteed delivery (the invariant) | Steps 3-4, 6, 7 |
| NFR2 < 500 ms for online users | Measured from step 2 on; step 5 (cost of pub/sub hop) |
| NFR3 scale (many servers) | Step 5 |
| Multiple devices per user | Step 8 |
| Last seen | Step 9 |
