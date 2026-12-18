# 04: High-level design

Built one functional requirement at a time, simplest thing that works.

## 1. TODO(topic): FR1

Client -> ... -> Postgres

## 2. TODO(topic): FR2

## 3. TODO(topic): FR3

## Final design (after the deep dives)

TODO(topic): a mermaid diagram of the source's final design.

```mermaid
flowchart LR
  C[Client] --> GW[API Gateway]
  GW --> S[Service]
  S <--> PG[(PostgreSQL)]
```

## What the lab actually runs

One app process with one package per service, plus Postgres and Redis. Parts not built stay
as notes. See the stack table in `/CLAUDE.md`.
