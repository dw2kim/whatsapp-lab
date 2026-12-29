# ADR-0007: "Online" is read from the Pub/Sub subscriptions, last seen is written on disconnect

- **Status:** accepted
- **Date:** 2026-12-28
- **Step:** 09

## Context

Alice wants to know if bob is there, or when he last was (`docs/design/05-deep-dives.md` section 7).
Bob may be connected to another server.

## Options

When to write the time:

| Option | Pros | Cons |
| --- | --- | --- |
| On every pong or command | A crash costs at most 10 s | One write per user every 10 s, for as long as they stay |
| On disconnect (the source) | One write per connection | A crashed server writes nothing |

How to know that bob is online:

| Option | Pros | Cons |
| --- | --- | --- |
| Ask bob's server over Pub/Sub; the client merges two answers (the source) | Works with any number of Redis nodes | Two answers at different times; silence means "offline", but only after waiting |
| Ask Redis how many servers subscribe to `user:bob` (`PUBSUB NUMSUB`) | One question, one answer, nothing new to store | In a Redis Cluster the question must go to the right node |

## Decision

Write on disconnect, and only if the time is newer than the stored one. Ask Redis for the
subscriptions. 1000 users for a minute: 1100 writes instead of about 5950
([step 9](../steps/step-09-last-seen.md)).

On a disconnect, the time is written before the server unsubscribes. An answer checks "online" first and
reads the time second. So whoever is not online any more has their time in the table.

## Consequences

- Easier: the client shows one answer and waits for nothing.
- Harder: a restart is a burst, one write per connected user, and it must happen before the database pool
  closes (`LastSeen.stop()`).
- If Redis does not answer, bob on another server looks offline, and alice sees his last time.
- A subscribe or unsubscribe that failed is now a wrong answer, so it is tried again every 10 s
  (`PubSubRouter.repair()`). After Redis is back, answers can be wrong until the next try.
- With several Redis nodes we would use sharded Pub/Sub and ask the node that owns the channel, or go
  back to the source's two answers.
- After a crash the time is old until bob connects and leaves again. Also writing on connect would fix
  most of it; not built.
