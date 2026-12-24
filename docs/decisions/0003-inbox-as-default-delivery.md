# ADR-0003: Inbox + ack is the default delivery; the sequence cursor stays as a mode

- **Status:** accepted
- **Date:** 2026-12-22
- **Step:** 04

## Context

Step 3 showed the naive server loses every message sent while the recipient is offline (50 %
offline -> 50 % lost). The invariant needs the server to remember who still needs what
(`docs/design/05-deep-dives.md` section 1). Step 4 built two ways to do it.
A is the source's design; B is our addition, for comparison.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| A. Inbox + ack (the source) | The server knows exactly what each user still lacks; the inbox empties as clients ack (0 rows left after our runs); per-client inbox in step 8 is a small change | One inbox insert and one delete per recipient: 3 row writes per 1:1 message, about 199 for a 100-person group; one `ack` per message from the client |
| B. Seq per chat + client cursor | 2 row writes per message whatever the group size; the client sends one `sync` per chat on connect, not one `ack` per message | The client must keep a cursor per chat and get "highest contiguous" right; the server cannot tell when everyone has a message, so it cannot delete early; the per-chat counter row lock serializes sends in one chat |
| Naive (step 2) | Fastest, simplest | Loses messages (step 3) |

## Decision

A is the default (`DELIVERY=inbox`). Both A and B lost 0 of 4000 messages at 50 % and 75 %
offline, and both caught up in about 10-15 ms (p95) after a reconnect
([step 4](../steps/step-04-inbox-vs-cursor.md)). B was cheaper (online p95 14-16 ms vs
21-29 ms, 2 vs 3 row writes), but the next steps lean on A: step 5's pub/sub may drop a
message "because the inbox holds it", and step 8 makes the inbox per device.

## Consequences

- Easier: steps 5-8 can reason with one rule: a message is safe until its inbox row is gone.
- Harder: big groups cost one inbox row per member per message. At real scale with large
  groups, B's numbers (or a mix) would be worth revisiting.
- Switching modes needs an empty database. `inbox` stores no `seq` and `cursor` stores no inbox
  row, so messages still waiting in one mode are never delivered by the other.
- `DELIVERY=cursor` and `DELIVERY=naive` stay while they cost little. A later step that would
  have to change them may drop them, and says so. Step 7 reuses the sequence idea.
