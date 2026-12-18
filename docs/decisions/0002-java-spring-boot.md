# ADR-0002: Java 25 + Spring Boot 4.1, Maven, plain SQL, k6

- **Status:** accepted (inherited from the template)
- **Date:** TODO(topic)
- **Step:** 02

## Context

The app must keep SQL and transaction boundaries visible, and we must be able to fire
hundreds to thousands of concurrent users at it.

## Options

| Choice | Picked | Why / why not the others |
| --- | --- | --- |
| Language | **Java 25 (LTS)** | Current LTS. |
| Framework | **Spring Boot 4.1.x**, Spring MVC | `@Transactional` makes transaction boundaries explicit. |
| Build | **Maven** (with wrapper) | Nothing to install but Java. |
| Data access | **`JdbcClient`, hand-written SQL** | JPA hides the SQL and adds its own locking and caching: often the very thing we study. |
| Migrations | **Flyway** | Plain `.sql` files; each step adds a new one. |
| Redis | **Spring Data Redis** | `SET NX EX`, sorted sets, Lua. |
| Tests | **JUnit 5 + Testcontainers** | Real Postgres and Redis, so results are real. |
| Load tests | **k6**, run in Docker | Real HTTP load with p95 and error counts; nothing to install. |
| Infra | **Docker Compose** | One command for the laptop. |

## Decision

As in the table. A topic may add one store or broker when a step needs it, with its own ADR.

## Consequences

- The SQL in each step's code is the SQL in the design docs, so they are easy to compare.
- k6 tests through HTTP, so numbers include the web layer.
