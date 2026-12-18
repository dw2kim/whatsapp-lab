# System design lab (template)

A starting point for learning one system design topic by **building and measuring it**, step
by step: the paper design first, then a naive app, then break it under load, then fix it
several ways and compare the numbers.

Made from [ticketmaster-lab](https://github.com/dw2kim/ticketmaster-lab), with the
Ticketmaster parts taken out. Same method, same stack, same docs layout.

> **New topic?** Click **Use this template** on GitHub, then follow [`KICKOFF.md`](KICKOFF.md).

## Steps

TODO(topic): fill in at step 1. The usual arc:

| # | Step | You do | Status |
| --- | --- | --- | --- |
| 1 | The problem, on paper (no code) | Read, answer 3 questions | To do |
| 2 | The naive app | Use it once: it works | To do |
| 3 | Break it | Run the load test, count what went wrong | To do |
| 4 | Fix it two or three ways, compare the numbers | Run each fix, read the table | To do |
| 5+ | Deep dives, one per non-functional requirement | | To do |

Each step: one idea, short notes in `docs/steps/`, and three "what to understand" bullets.

## What is already here

| Piece | Where |
| --- | --- |
| The framework (requirements, entities, API, high-level design, deep dives) | [`docs/design/`](docs/design/) (empty skeletons) |
| Working rules for Claude and humans | [`CLAUDE.md`](CLAUDE.md) |
| Code review rules for Codex | [`AGENTS.md`](AGENTS.md) |
| Step and decision templates | [`docs/steps/_template.md`](docs/steps/_template.md), [`docs/decisions/_template.md`](docs/decisions/_template.md) |
| A tiny Spring Boot app (`GET /status`), Postgres + Redis, Flyway, Testcontainers | `src/`, `compose.yaml` |
| k6 smoke test | [`load/smoke.js`](load/smoke.js) |
| Dockerfile, CI (tests + image + Terraform) | `Dockerfile`, `.github/workflows/ci.yml` |
| Deploy: Render (free) and AWS (Terraform) | [`docs/deploy.md`](docs/deploy.md), [`docs/deploy-aws.md`](docs/deploy-aws.md) |

## Run the empty app

Terminal 1, in this folder:

```bash
docker compose up -d
```

```bash
./mvnw spring-boot:run
```

Terminal 2:

```bash
curl -s localhost:8080/status
```

You should see `{"app":"up","dbTime":"..."}`.
