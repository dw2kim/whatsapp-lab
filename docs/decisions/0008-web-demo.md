# ADR-0008: A web demo in front of the lab

- **Status:** accepted
- **Date:** 2026-12-30
- **Step:** none (showcase, after step 9)

## Context

The lab is a server and a terminal client. Visitors of a web page should see its promise in a minute: a
message to somebody offline still arrives. They have no login, and anybody can reach the server.
Design: [`2026-12-29-web-demo-design.md`](../superpowers/specs/2026-12-29-web-demo-design.md).

## Options

Where the bot lives:

| Option | Pros | Cons |
| --- | --- | --- |
| **In the page, as one more WebSocket** | The server knows nothing about bots | Gone when the page is closed |
| In the server | Always there | Demo code inside the lab's code |

Where the limits for strangers live:

| Option | Pros | Cons |
| --- | --- | --- |
| **A wrapper around the chat handler, only with `DEMO=true`** | The steps and load tests see no limits | One more class to know |
| Checks inside the chat handler | One place | Every step's code gets harder to read |

Who is "ana" when two visitors are called ana:

| Option | Pros | Cons |
| --- | --- | --- |
| **A random number: `ana#482193`** | No login, nothing personal | Not a password: whoever knows it can connect as her |
| The IP address | Nothing to remember | Personal data, shared in one Wi-Fi, changes |
| A login | Real protection | Out of scope for the lab |

## Decision

The bold ones. The page is React in `web/`; one WebSocket per user, straight to the server.

## Consequences

- Easier: with `DEMO` off nothing changes. The page follows the same rules as `client/ChatClient.java`.
- The 30-day promise does not hold in the demo: everything older than a day is deleted.
- If the connection breaks after the server stored a message but before its SUCCESS arrived, the page says
  "not sent". Sending it again makes a second message. A real app would send its own id per message.
- Two visitors with the same name and the same number (1 in 900,000) share a user.
- Later: **read status** (today the sender is not even told that a message was delivered) and **chat
  history** (the server sends only what a client has not received, so a refresh clears the messages).
