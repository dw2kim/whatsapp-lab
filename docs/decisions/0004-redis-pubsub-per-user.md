# ADR-0004: Redis Pub/Sub, one channel per user, finds the recipient's server

- **Status:** accepted
- **Date:** 2026-12-23
- **Step:** 05

## Context

With two servers, the sender's server does not hold the recipient's socket about half of the
time, so the live push fails even though both are online
(`docs/design/05-deep-dives.md` section 3).

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Local sockets only (`ROUTE=local`) | Nothing to add | 50-61 % of messages late with two servers; gets worse with more |
| Kafka topic per user | Keeps messages | Not built for a billion topics; the inbox already keeps them |
| Consistent hashing + registry | No extra hop through a broker | Needs a registry, host-to-host calls, and care when servers are added |
| Redis Pub/Sub, channel per user | Small; servers need not know each other | At most once; one more dependency for live delivery |

## Decision

Redis Pub/Sub is the default (`ROUTE=pubsub`). With two servers all 12000 messages arrived live,
against 5400 of 12000 with `local`, and the p95 did not change measurably
([step 5](../steps/step-05-two-servers-pubsub.md)). Every push goes through Redis, also when both
users are on the same server: one path to understand.

## Consequences

- Easier: add servers without telling the others.
- Harder: a push can be dropped while the client stays connected. The inbox keeps the message
  safe, but the client sees it only on reconnect until step 7.
- The app needs Redis to start. If Redis goes away later, messages are stored and late, and each
  publish waits for the 1 s timeout.
- If Redis hangs, connecting users also wait in line, 1 s each, before they get their inbox
  (measured: 10 users at once, the last waited 10 s). Accepted for the lab; nothing is lost.
- `ROUTE=local` stays, to show the break.
