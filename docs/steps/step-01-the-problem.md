# Step 01: The problem, on paper

**In the source:** Step 1 is the paper part. In the PDF it's four sections: "Functional
Requirements", "Non-Functional Requirements", "Defining the Core Entities" and "API or System
Interface".
**Design link:** `docs/design/00-approach.md`, `01-requirements.md`, `02-core-entities.md`,
`03-api.md` (and a first look at `04` and `05`)
**Idea in one sentence:** a chat app is easy while everyone is online on one server; the hard
part is that a message the server accepted must still reach a recipient who is offline, on
another server, or behind a dead connection.

## What we built

- No code. The design docs `docs/design/00-05`, summarized from the Hello Interview WhatsApp
  breakdown in our own words.
- The invariant, in `CLAUDE.md`: **a message the server answered SUCCESS for is never lost.**
- The step plan (steps 2-9) in `00-approach.md` and the `README.md` step table.

## How to run it

Nothing to run. Read the docs.

### 0. Once, before you start

**Terminal 2**, in the `whatsapp-lab` folder. Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-01-the-problem
```

You should see `Switched to a new branch 'step-01-the-problem'` (or `Switched to branch ...`
if you had it already).

### Part A: read, in this order

1. `docs/design/01-requirements.md`: the 3 things users do, and the 3 things the system must
   guarantee. Note what is *below the line*.
2. `docs/design/02-core-entities.md`: the nouns, and the four delivery words: stored, pushed,
   delivered, lost.
3. `docs/design/03-api.md`: why one WebSocket, and why every push gets an `ack`.
4. `docs/design/04-high-level-design.md` sections 2 and 3: the naive send (step 2) and the
   inbox (step 4).
5. `docs/design/00-approach.md`: the step plan, and which parts of the source we do not build.

Then answer the quiz below before opening the answers.

### When you are done

Nothing to stop.

## Numbers

The source's numbers, to compare against later steps:

| What | Source | Lab target |
| --- | --- | --- |
| Users | about 1B, about 200M connected | about 1,000 connected WebSocket clients |
| Messages | about 40K/s (20 per user per day) | a few hundred/s |
| Database writes | about 100K/s (message + inbox) | measured in step 4 |
| Connections per chat server | 1-2M | measured in step 5 |
| Delivery latency, online user | < 500 ms | p95 measured from step 2 on |

## Quiz (multiple choice)

### Q1. When may the server answer `SUCCESS` to the sender of a message?

- A) As soon as it has parsed the `sendMessage` command.
- B) After the message row and one inbox entry per recipient are committed to the database.
- C) After it has pushed `newMessage` to every recipient who is online.
- D) After every recipient has sent `ack`.

<details><summary>Answer</summary>

**B.** SUCCESS means **stored**: from then on the message survives a crash, and anyone not
reached now is reached later from the inbox. That is the only point where the server can keep
the invariant's promise.

- A is wrong: nothing is saved yet; a crash right after loses the message after we said
  SUCCESS.
- C is wrong: pushed is not delivered (the socket may be dead), and offline recipients get
  nothing; without a stored copy they never will.
- D is wrong: an offline recipient may not ack for days, so the sender would wait for days.
  Delivery is tracked separately, by the ack.
</details>

### Q2. In the final design, Redis Pub/Sub delivers "at most once": if nobody is subscribed, or Redis has a hiccup, the message is dropped. Why does this not break the invariant?

- A) Redis writes each pub/sub message to disk, so it can be replayed.
- B) The sender's client retries until every recipient acks.
- C) The message and its inbox entries are stored before publishing, so a dropped publish only
  delays the message until the client syncs from the inbox.
- D) It does break it; that is why the source uses one Kafka topic per user instead.

<details><summary>Answer</summary>

**C.** The order is: store (durable) -> SUCCESS -> publish (best effort). Pub/sub is only the
fast path. The inbox is the record; reconnect, polling or a sequence number in the heartbeat
brings the message across later.

- A is wrong: Redis Pub/Sub keeps no messages at all; that is exactly why it is light.
- B is wrong: senders do not track recipients' acks; the server does.
- D is wrong: the source rejects one Kafka topic per user (about 50 KB per topic, 1B users ->
  50 TB+) and picks Redis Pub/Sub.
</details>

### Q3. A user has a phone and a laptop. The laptop is off. The phone receives message 42 and acks it. With one inbox per *user*, what happens?

- A) The inbox entry for 42 is deleted, so the laptop never gets message 42 when it wakes up.
- B) The laptop gets 42 on wake-up, because the server keeps a copy for each device anyway.
- C) The phone's ack is ignored until all devices are online.
- D) Nothing special: pub/sub sends 42 to the laptop when it reconnects.

<details><summary>Answer</summary>

**A.** The inbox says "not yet delivered to this user", and the phone's ack makes it true for
the user. The laptop is a second recipient the design did not know about. The source's fix
(step 8): a Clients table, and the inbox becomes one row per client.

- B is wrong: with a per-user inbox there is no per-device copy; that is the bug.
- C is wrong: nothing in the design waits for all devices; and an offline device could block
  deletion forever.
- D is wrong: pub/sub only reaches sockets subscribed *now*; it stores nothing for later.
</details>

## What surprised us

- The source does not promise message order. It stamps each message with the server's time and
  every client sorts by it; a late message may pop in above a newer one, and users accept that.
- The "obvious" scaling move (a load balancer in front of more chat servers) is the bad option:
  it breaks delivery, because each server only knows its own sockets.

## What to understand

1. **SUCCESS means stored, not delivered.** Pushed, delivered and lost are separate states; the
   `ack` is what turns pushed into delivered.
2. **The database is the record, the fast path may fail.** Sockets and Redis Pub/Sub are best
   effort; the inbox (in Postgres) is why a dropped push is late, not lost.
3. **Solve it on one server first.** The naive design works on one host with everyone online;
   each later step removes one of those assumptions (offline, many servers, dead sockets,
   several devices).
