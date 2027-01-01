# CLAUDE.md

Guidance for Claude (and humans) working in this repo.

## What this repo is

A **learning lab**, not a product. It answers one question:
*many users, many devices, flaky networks, many servers - how does every message reach every
recipient, even one who was offline when it was sent?*

The design follows the Hello Interview "Design a Messaging App Like WhatsApp" breakdown:
https://www.hellointerview.com/learn/system-design/problem-breakdowns/whatsapp
The original (e.g. a PDF export) is kept locally in `source/`, which is
git-ignored: **never commit it or copy it**. Our own summary of that design lives in
[`docs/design/`](docs/design/) and is the **source of truth** for what we build. If code and design disagree, fix one of them in the same change and
say which.

## How the design is approached (the framework)

Every piece of work follows the same order. Don't skip ahead.

1. **Requirements** - functional ("users can...") and non-functional ("the system should..."),
   top 3 only, the rest written down as *below the line*. -> `docs/design/01-requirements.md`
2. **Core entities** - the nouns. -> `docs/design/02-core-entities.md`
3. **API** - the smallest interface that meets the requirements. -> `docs/design/03-api.md`
4. **High-level design** - satisfy each functional requirement one by one, simplest thing
   that works. -> `docs/design/04-high-level-design.md`
5. **Deep dives** - use the non-functional requirements to find what breaks, then compare
   bad / good / great options with numbers. -> `docs/design/05-deep-dives.md`

The mapping from lab steps to these stages is in `docs/design/00-approach.md`.

## The invariant

**A message the server answered SUCCESS for is never lost: every recipient gets it, even if
they were offline or their connection dropped (within 30 days).** Every step keeps this true,
or demonstrably breaks it on purpose in a "break it" step. Exception: steps 2-3 knowingly
lack the inbox (step 2 builds the naive server, step 3 measures the loss); step 4 restores
the invariant. The public web demo (`DEMO=true`, off by default) is also an exception: it
deletes everything older than a day, delivered or not. Duplicates are allowed (clients drop them by
message id); order is best effort (server timestamp). PostgreSQL is the source of truth;
anything in Redis is an optimization or short-lived state, never the record.

## How Daewon wants to work

- Slow and small: one idea per step. **Never start the next step unless asked.**
- Short chat messages. No long walkthroughs unless asked.
- Daewon runs things himself; give the exact commands. In step notes, "How to run it" says
  for every command which terminal (Terminal 1 = app, Terminal 2 = the rest), which folder
  and branch, and what output to expect. Run the steps yourself first so the expected
  output is real. One command per code block.
  Mac only: a command that must reach the app on the host (e.g. k6 in Docker) uses
  `-e BASE_URL=http://host.docker.internal:8080`. No Linux / Raspberry Pi variants.
- End every step with three bullets: "What to understand".
- Step questions are **multiple choice** (A-D, one correct answer), never free-text. Each one
  has a folded `<details>` "Answer" that names the correct letter and says why the others are
  wrong.
- Keep the app tiny: few tables, few endpoints, no login, no tenants.
- Plain ASCII in docs; short sentences.
- **Branch names say what the change is:** `step-NN-<slug>` for a step (e.g. `step-05-holds`),
  `chore/<what>` or `fix/<what>` otherwise. Never a random name.
- Never paste or commit secrets (access keys, passwords). Cloud costs: say the price first;
  free plans by default.

## How to work in this repo

- **One idea per step.** A step adds the minimum code to show its idea. No speculative
  features, no frameworks the step does not need.
- **The user is learning.** Explain *why*, show the numbers, keep code short and readable.
  Prefer a small script the user can run and read over a clever abstraction.
- **Measure, don't claim.** Concurrency and speed claims need a load script and a result
  table (e.g. "200 users, 20 items -> 20 sold, 180 rejected, p95 = ...").
- **Every step ends with notes** in `docs/steps/step-NN-<slug>.md` using
  `docs/steps/_template.md`. Update the status column in `README.md`.
- **Say where each step comes from in the source**, both in chat when the step is created and
  as the "In the source" line at the top of its notes. Example: `Step 6 is a deep dive. In the
  PDF it's Deep Dive 3: "What happens if the WebSocket connection fails?"` Open the file in
  `source/` and read the heading each time; never quote it from memory. Quote the heading
  only. If the step has no matching section, or the file is missing, say that instead.
- **`docs/steps/_overview.md` lists every planned step**, 1-3 lines each. When the plan
  changes, update it in the same change.
- **Decisions get a short ADR** in `docs/decisions/` (template: `docs/decisions/_template.md`)
  when we pick between real alternatives.
- **Keep vocabulary consistent** with the design docs. Entities: user, chat, chat participant,
  message, inbox entry, client. Delivery words: **stored** (committed, sender got SUCCESS),
  **pushed** (written to a socket), **delivered** (client sent `ack`), **lost** (stored but
  never delivered). Commands: `createChat`, `sendMessage`, `newMessage`, `chatUpdate`, `ack`, `sync`,
  `synced`, `ping`, `pong`, `removeClient`, `getLastSeen`.

## Scope

In scope (above the line): start a chat (2-100 participants), send and receive messages in
real time, receive messages sent while offline (30 days).

Out of scope unless a step says otherwise: media attachments (notes only), calls, businesses,
sign-up / login / profiles, end-to-end encryption, spam prevention, plus real payments, GDPR,
backups, multi-region.

Web demo (not a step): `web/` (React page) and `DemoLimits` / `DemoCleanup` are a showcase
(`docs/decisions/0008-web-demo.md`). Keep demo code out of the lab's own classes. The page never opens a
new tab or window. Read status and chat history come later.

Deploy (not a step): Render free plans (`render.yaml`, `docs/deploy.md`) or AWS with Terraform
(`infra/aws/`, `docs/deploy-aws.md`). The web demo runs on a
Raspberry Pi, its page on Vercel (`deploy/pi/`, `docs/deploy-pi.md`); never commit the Pi's address. Same image and env vars (`DB_HOST`, `DB_PORT`,
`DB_NAME`, `DB_USER`, `DB_PASSWORD`, `REDIS_URL`, `PORT`) with laptop defaults. CI runs tests,
the web build, the image build and `terraform validate` on every PR; keep it green. Never commit Terraform
state; do commit `.terraform.lock.hcl`. Never run load tests against the cloud.

## Tech stack

| Design component | In this lab |
| --- | --- |
| Database | PostgreSQL 17 in Docker |
| Cache / short-lived state | Redis 7 in Docker, memory only |
| Services | Packages in **one** Spring Boot app (separate services only if a step needs it) |
| Chat Server (WebSockets) | Spring WebSocket handler in the one app; JSON commands (step 2) |
| DynamoDB (Chat, ChatParticipant, Message, Inbox, Clients, LastSeen) | PostgreSQL tables with the same access paths |
| Redis Pub/Sub, channel per user | Redis 7 pub/sub (step 5) |
| Several chat servers | Two app instances on two ports (step 5) |
| Sequence counter (Redis INCR) | Redis `INCR` (step 7) |
| ZooKeeper / etcd, consistent hashing | Notes only |
| Blob storage + pre-signed URLs, CDN | Notes only (media is below the line) |
| API gateway / load balancer / CDN | Out of scope; mentioned in notes only |

**Application:**

- **Java 25 (LTS) + Spring Boot 4.1.x** (Spring MVC), built with **Maven** and its wrapper.
- **Plain SQL through `JdbcClient`, no JPA.** The SQL is the lesson, so keep it visible.
  Keep transactions short and explicit with `@Transactional`; never hold one open across a
  user's think time.
- **Flyway** migrations in `src/main/resources/db/migration`; each step adds its own
  `V<n>__<what>.sql` and never edits an old one.
- **Spring Data Redis** when a step needs Redis.
- **Tests:** JUnit 5 + Testcontainers (real Postgres/Redis). Concurrency tests assert the
  invariant, not timings.
- **Load tests:** k6 scripts in `load/`, run via Docker so nothing extra is installed.

Layout: one package per service idea under `src/main/java/lab/` (step 2: `lab.chat`).

## Commands

```bash
docker compose up -d          # Postgres 17 :5432 (lab/lab/lab), Redis 7 :6379
./mvnw spring-boot:run        # run the app on :8080
./mvnw test                   # tests; start their own Postgres and Redis via Testcontainers
docker compose down -v        # stop and wipe the database
docker build -t lab .         # the image Render and AWS run
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/smoke.js
java client/ChatClient.java alice   # step 2: terminal chat client; type JSON commands
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/chat.js   # step 2: 200 users chat
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/offline.js   # step 3: flaky recipients, count lost
DELIVERY=cursor ./mvnw spring-boot:run   # step 4: inbox (default) | cursor | naive; k6 offline.js takes the same -e MODE=...
PORT=8081 ./mvnw spring-boot:run   # step 5: a second server; ROUTE=pubsub (default) | local (the break), same on both
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e BASE_URL_2=http://host.docker.internal:8081 grafana/k6 run - < load/two-servers.js   # step 5: count live, late, lost
HEARTBEAT=0s ./mvnw spring-boot:run   # step 6: heartbeats off (the break); default 10s
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/heartbeats.js   # step 6: half the users go silent, time until the server notices
DROP=0.2 ./mvnw spring-boot:run   # step 7: drop 20 % of the pub/sub pushes on purpose; default 0
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e RECOVER=heartbeat grafana/k6 run - < load/dropped.js   # step 7: RECOVER=heartbeat (default) | poll | none, time to get a dropped message
java client/ChatClient.java alice/phone   # step 8: one of alice's devices (clientId); default "main"
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e DEVICES=own grafana/k6 run - < load/devices.js   # step 8: DEVICES=own (default) | shared (the break), does the laptop get what the phone got
LAST_SEEN=heartbeat ./mvnw spring-boot:run   # step 9: write "last seen" on every pong (the break); default disconnect
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/last-seen.js   # step 9: 1000 users for a minute; count the writes in Postgres after stopping the app
DEMO=true ./mvnw spring-boot:run   # the public web demo: limits per visitor (DemoLimits), rows older than a day deleted; default off
npm --prefix web run dev   # the web demo's page on :5173, needs the app on :8080; Node 24, first time: npm --prefix web ci
npm --prefix web test   # tests of the page; npm --prefix web run build also checks the types
terraform -chdir=infra/aws apply   # AWS (docs/deploy-aws.md); terraform -chdir=infra/aws destroy to stop the bill
```

Steps add their own commands here, one line each with a short comment.
