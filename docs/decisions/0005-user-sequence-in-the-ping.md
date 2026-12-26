# ADR-0005: A per-user sequence number in the ping finds dropped pushes

- **Status:** accepted
- **Date:** 2026-12-25
- **Step:** 07

## Context

Redis Pub/Sub delivers at most once. A dropped push stays in the inbox, but a client that is still
connected does not know (`docs/design/05-deep-dives.md` section 5).

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Client polls its inbox every 30 s | Very simple; needs no counter; catches everything | Up to 30 s late; a query per user all the time, nearly all for nothing |
| Sequence per chat, find the gap | Notices at the next message | A quiet chat never notices |
| Sequence per user in the ping, counter in Postgres | Exact: same transaction as the message | Senders to the same user wait for each other's row lock |
| Sequence per user in the ping, counter in Redis | No locks; one read per server per round | Only a hint: counted after the commit, and Redis can lose it |

## Decision

Counter in Redis (`INCR` after the commit), as the source does. With 20 % of the pushes dropped,
messages came back after 5.0 s on average (max 10.0 s), against 14.9 s (max 30.1 s) with polling.
With nothing dropped it made 0 syncs in four runs of five and 9 in the other, polling 151
([step 7](../steps/step-07-dropped-pushes.md)).

## Consequences

- Easier: the ping we already send now answers "am I up to date?" too.
- Harder: clients must count. The protocol gets `synced` and `userSeq`.
- Counter and Pub/Sub share one Redis. If both fail for the same message, and Redis keeps its
  memory, nobody notices until the next reconnect or sync. Late, not lost. Slow polling would be
  the backstop; not built.
- Each message costs one more Redis round trip, however many recipients (a small script; a pipeline
  would open a new connection every time). When Redis hangs, that is
  up to 1 s more of waiting per message.
- Only the newest socket of a user on a server gets the number. Two windows on two servers can still
  ack away each other's messages, until step 8 (an inbox per device).
- Only with `DELIVERY=inbox`.
