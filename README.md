# WhatsApp lab

Learning "Design WhatsApp" by **building and measuring it**, step by step: the paper design
first, then a naive chat server, then break it, then fix it several ways and compare the
numbers.

**The question:** many users, many devices, flaky networks, many servers - how does every
message reach every recipient, even one who was offline when it was sent?

**The invariant:** a message the server answered SUCCESS for is never lost.

Design source: [Hello Interview, Design a Messaging App Like WhatsApp](https://www.hellointerview.com/learn/system-design/problem-breakdowns/whatsapp),
summarized in our own words in [`docs/design/`](docs/design/). Made from the system design lab
template (see [`KICKOFF.md`](KICKOFF.md)).

## Steps

| # | Step | You do | Status |
| --- | --- | --- | --- |
| 1 | [The problem, on paper (no code)](docs/steps/step-01-the-problem.md) | Read, answer 3 questions | Done |
| 2 | [The naive chat server: WebSocket, one host, in-memory socket map](docs/steps/step-02-naive-chat-server.md) | Chat between two terminals: it works | Done |
| 3 | [Break it: offline users lose messages](docs/steps/step-03-offline-loss.md) | Run the load test, count lost messages | Done |
| 4 | [Fix it two ways: inbox + ack vs sequence cursor](docs/steps/step-04-inbox-vs-cursor.md) | Run each fix, read the table | Done |
| 5 | [Two servers: break it, then fix with Redis Pub/Sub](docs/steps/step-05-two-servers-pubsub.md) | Count live vs late messages, compare p95 | Done |
| 6 | [Dead connections: heartbeats](docs/steps/step-06-heartbeats.md) | Time to detect a silent client | Done |
| 7 | [Dropped pushes: a sequence number in the heartbeat](docs/steps/step-07-dropped-pushes.md) | Time to recover, polling vs heartbeat | Done |
| 8 | [Several devices per user](docs/steps/step-08-several-devices.md) | One device offline, both catch up | Done |
| 9 | [Last seen](docs/steps/step-09-last-seen.md) | Writes per minute, naive vs on-disconnect | Done |

Not built (notes only): media and blob storage, consistent hashing, Kafka per user. Why, per
item: [`docs/design/00-approach.md`](docs/design/00-approach.md).

What each step involves, 1-3 lines each: [`docs/steps/_overview.md`](docs/steps/_overview.md).

Each step: one idea, short notes in `docs/steps/`, and three "what to understand" bullets.

## Web demo

**Live: https://whatsapp-lab-web.vercel.app**

A retro page in `web/` where you chat between two users of your own, or with a bot. Take one offline, write
to them, bring them back: everything arrives. Why it is built this way:
[ADR-0008](docs/decisions/0008-web-demo.md).

![Two pixel-art phones. Bob is offline, and 3 messages wait in his inbox.](docs/web-demo.png)

It needs Node 24. Terminal 1, in this folder (Postgres and Redis as in "Run the app"):

```bash
DEMO=true ./mvnw spring-boot:run
```

Terminal 2, in this folder. The first time only:

```bash
npm --prefix web ci
```

```bash
npm --prefix web run dev
```

You should see `Local:   http://localhost:5173/`. Open that address.

To put it online (Raspberry Pi and Vercel): [`docs/deploy-pi.md`](docs/deploy-pi.md).

## What is already here

| Piece | Where |
| --- | --- |
| The framework (requirements, entities, API, high-level design, deep dives) | [`docs/design/`](docs/design/) (filled at step 1) |
| Working rules for Claude and humans | [`CLAUDE.md`](CLAUDE.md) |
| Code review rules for Codex | [`AGENTS.md`](AGENTS.md) |
| Step and decision templates | [`docs/steps/_template.md`](docs/steps/_template.md), [`docs/decisions/_template.md`](docs/decisions/_template.md) |
| The chat server (`/ws` WebSocket, step 2), Postgres + Redis, Flyway, Testcontainers | `src/`, `compose.yaml` |
| Terminal chat client (one Java file) | [`client/ChatClient.java`](client/ChatClient.java) |
| Web demo (React) | [`web/`](web/) |
| k6 smoke test | [`load/smoke.js`](load/smoke.js) |
| Dockerfile, CI (tests + web + image + Terraform) | `Dockerfile`, `.github/workflows/ci.yml` |
| Deploy: Render (free) and AWS (Terraform) | [`docs/deploy.md`](docs/deploy.md), [`docs/deploy-aws.md`](docs/deploy-aws.md) |
| Deploy: the web demo, on a Raspberry Pi and Vercel | [`docs/deploy-pi.md`](docs/deploy-pi.md), `deploy/pi/` |

## Run the app

Terminal 1, in this folder:

```bash
docker compose up -d
```

```bash
./mvnw spring-boot:run
```

Terminal 2:

```bash
curl -s localhost:8080/actuator/health
```

You should see `{"groups":["liveness","readiness"],"status":"UP"}`. To chat, see
[step 2](docs/steps/step-02-naive-chat-server.md).
