# ADR-0001: Follow one reference design, scaled down to a laptop

- **Status:** accepted
- **Date:** 2026-12-17
- **Step:** 01

## Context

The lab needs one reference design so each step has a clear target, and so the code can be
compared to a well-known interview answer.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Make it up as we go | Flexible | No target; easy to wander |
| Follow a known breakdown (e.g. Hello Interview) | Clear framework; known bad/good/great options to compare | Built for a whiteboard; some parts are heavy for a laptop |

## Decision

Follow the Hello Interview "Design a Messaging App Like WhatsApp" breakdown and its framework. Implement it as **one app process + Postgres
(+ Redis when a step needs it)**; heavy parts (CDN, gateway, extra stores) are notes or
stretch steps. Here: DynamoDB becomes Postgres; blob storage, ZooKeeper and the load balancer
are notes only; step 5 runs a second app instance to show many chat servers.

## Consequences

- `docs/design/` is the source of truth; code that diverges must update it.
- "Services" are packages, not deployments: we learn the ideas without the ops cost.
- Numbers come from local load scripts: they show *relative* differences between options, not
  production capacity.
