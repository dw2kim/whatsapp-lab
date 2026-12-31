# AGENTS.md

## Code Review Rules

### Review Style

- Preserve the native Codex PR review format and severity labels.
- Prefer concise bullet points over paragraphs.
- Structure findings around:
  - Issue: What is wrong.
  - Impact: What can happen.
  - Fix: What should change.
- Name the relevant method, variable, or SQL statement.
- Keep findings concise, specific, and actionable.
- Provide additional context only when necessary.
- Preserve the built-in no-findings behavior.

### Review Priorities

1. Functional bugs and regressions.
2. Security vulnerabilities.
3. Race conditions and concurrency issues.
4. Data integrity and consistency.
5. Error handling and failure recovery.
6. Performance and scalability.

### Repository Rules

- **Invariant:** a message the server answered SUCCESS for is never
  lost (within 30 days; undelivered messages older than that may be
  deleted): it is stored (message + inbox rows committed) before SUCCESS,
  and an inbox entry is deleted only after the client's `ack`.
  Exception: steps 2-3 knowingly lack the inbox (step 2 builds the
  naive server, step 3 measures the loss); step 4 restores it.
  The public web demo (`DEMO=true`, off by default) is also an exception:
  it deletes everything older than a day, delivered or not.
- **PostgreSQL:** Source of truth. Redis holds only
  cache or short-lived state.
- **Transactions:** Stay short and never wait on
  a user or a stream.
- **Flyway:** Create new `V<n>__*.sql` files;
  never modify existing migrations.
- **Security:** No secrets in code, config, or docs.

### Avoid

- Generic advice, compliments, and repetition.
- Cosmetic issues and subjective stylistic preferences.
- Issues that can be enforced by a linter.
- Unnecessary explanations and summaries.
