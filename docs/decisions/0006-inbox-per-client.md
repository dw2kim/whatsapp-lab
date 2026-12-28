# ADR-0006: One inbox per client, one channel and one counter per user

- **Status:** accepted
- **Date:** 2026-12-26
- **Step:** 08

## Context

With one inbox per user, the first device that acks deletes the message for all the others
(`docs/design/05-deep-dives.md` section 6).

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Inbox per user (step 4) | One row per recipient | The laptop misses all that the phone acked: 0 of 6000 |
| Inbox per client (the source) | Each device is tracked on its own; small change | Up to 3 times the rows; the server must know the devices |
| Cursor per client (`DELIVERY=cursor`) | No rows, no list of devices | Not our default (ADR-0003) |

Do not send the sending device its own message back?

| Option | Pros | Cons |
| --- | --- | --- |
| Skip it on the server | One push less | Pub/Sub messages must say who to skip; the device's count (step 7) no longer matches |
| Send it, the device drops it by id | Nothing special in Pub/Sub or the counter | One extra push per message |

## Decision

Inbox per client. Channel and counter stay per user, and every device gets every push. In 3 runs all
devices got 6000 of 6000 messages, and the time to send did not change measurably
([step 8](../steps/step-08-several-devices.md)).

- At most 3 clients per user. A 4th is refused, not swapped for the oldest: dropping a device by
  itself would drop its messages by itself.
- A message for a user without any client is stored once, unclaimed. The first client takes it.
- `removeClient` moves what the removed client never got to the client that asks.

## Consequences

- Easier: two windows no longer ack away each other's messages (the open point of ADR-0005), if each
  has its own `clientId`.
- Harder: three rows per message instead of one with two devices each. A client that never comes back
  keeps collecting rows until someone removes it; the source's 30 days are not built.
- A client must keep its id. A new id is a new device, and uses up one of the 3.
- Every message costs one more counter and one more publish, for the sender.
- Known gap: a client removed in the same few ms as a message is stored for it can keep that row, and
  the message can be lost. Accepted for the lab; the fix for a real product is one row lock
  ([step 8](../steps/step-08-several-devices.md), "In a real product").
