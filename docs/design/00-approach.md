# 00: Approach

## The framework

```
Requirements --> Core entities --> API --> High-level design --> Deep dives
 (what, top 3)    (the nouns)     (contract)  (one FR at a time)    (driven by NFRs)
```

Rules:

- **Top 3 functional requirements only.** Everything else is written down as *below the line*
  so we know we chose not to build it.
- **Functional requirements first, then non-functional ones.** Get a simple design that works,
  then let the non-functional requirements (consistency, scale, latency) point at what breaks.
- **Start with a simple API and evolve it.**
- **Deep dives compare options.** For each problem, a bad, a good and a great option. In this
  lab we **run** the options and compare numbers.
- **Don't follow rules blindly.** Say why when we deviate from the source design.

## The invariant

**A message the server answered SUCCESS for is never lost: every recipient gets it, even if
they were offline or their connection dropped (within 30 days).**

Duplicates are allowed (clients drop them by message id). Order is best effort (server
timestamp). See `/CLAUDE.md`.

## How deep to go (from the source's "expected at each level")

- Mid-level: a working API and high-level design; scaling has rough edges but you know them.
- Senior: race through the basics, spend the time on scaling and robustness, argue trade-offs
  such as channel per user vs per chat; know consistent hashing and long-lived sockets.
- Staff: two or three levels deeper on failure modes (dead sockets, dropped pub/sub, server
  restarts).

So the lab spends one step on the basics (step 2) and the rest on what breaks.

## How the lab steps map onto the framework

| Lab step | Framework stage | Design doc |
| --- | --- | --- |
| 1. The problem, on paper | Requirements, entities, API | 01, 02, 03 |
| 2. The naive chat server | High-level design FR1 + FR2, one host, in-memory socket map | 04 sections 1-2 |
| 3. Break it: offline users lose messages | Shows why guaranteed delivery needs work | 05 section 1 |
| 4. Fix it two ways: inbox + ack vs sequence cursor | High-level design FR3, deep dive on the invariant | 04 section 3, 05 section 1 |
| 5. Two servers: break, then Redis Pub/Sub | Deep dive: many chat servers | 05 section 3 |
| 6. Dead connections: heartbeats | Deep dive: WebSocket failure | 05 section 4 |
| 7. Dropped pub/sub: sequence in the heartbeat | Deep dive: missed messages | 05 section 5 |
| 8. Several devices per user | Deep dive: multiple clients | 05 section 6 |
| 9. Last seen | Deep dive: last seen | 05 section 7 |

## What happens to each part of the source

| Source part | Lab |
| --- | --- |
| Chat Server with WebSockets | **Built** (step 2): Spring WebSocket handler in the one app |
| DynamoDB tables + GSI | **Built simpler**: PostgreSQL tables + an index, same access paths |
| Inbox + client ack | **Built and measured** (step 4, option A) |
| Sequence numbers / cursor | **Built and measured** (step 4 option B, step 7) |
| Naive horizontal scaling | **Built and measured** (step 5, the "break") |
| Kafka topic per user | **Notes only**: its failure is about a billion topics, which a laptop cannot show |
| Consistent hashing + ZooKeeper | **Notes only**: needs a registry and host-to-host calls; a whole project by itself |
| Redis Pub/Sub, per-user channels | **Built and measured** (step 5) |
| Channel per chat for big groups | **Notes only**: an optimization on top of step 5 |
| TCP timeout / ack retry / heartbeats | **Built and measured** (step 6): heartbeats vs nothing |
| Polling / gap detection / sequence in heartbeat | **Built and measured** (step 7): polling vs heartbeat sequence |
| Out-of-order: server timestamp | **Built simpler**: `created_at` from the database, no step |
| Multiple clients per user | **Built** (step 8) |
| Last seen | **Built simpler** (step 9): Postgres conditional update instead of DynamoDB; "online" from the Pub/Sub subscriptions |
| 30-day TTL | **Built simpler**: a scheduled delete, added when a step needs it |
| Media: blob storage, pre-signed URLs, CDN | **Notes only**: teaches storage, not delivery |
| L4 load balancer | **Notes only**: in step 5 clients pick an app port at random |
