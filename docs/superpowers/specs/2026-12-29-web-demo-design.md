# Design: a retro web demo for the lab

- **Status:** approved
- **Date:** 2026-12-29
- **Step:** none (showcase, after step 9)

## Why

The lab is a server only. Visitors of daewonkim.com should be able to play with it in a minute, without a
terminal, and see its main promise: a message sent to somebody offline still arrives.

## Goals

- Type a name and you are in. No password.
- Chat between two users of your own, side by side, in **one page**. This is the default.
- Chat with a bot, as the second choice.
- See your chats, who is online, and when somebody was last seen.
- Retro look: 2D and pixelated.

## Must not happen

- The page opens a new tab or window. Links open in the same tab.
- A visitor lands on an empty chat list and does not know what to do.
- Demo code makes the lab's own code hard to read.

## Later, not now

- **Read status** ("bob read it"). Needs server work: today the sender is not even told that a message was
  delivered. Until then one tick means **stored**.
- **Chat history.** The server sends only what a client has not received yet. Until then a refresh keeps
  your users and chats, but clears the messages on the screen.
- Group chats and several devices per user on the page. The server can do both.

## Approaches

| | Good | Not so good |
| --- | --- | --- |
| **1. React page on Vercel, bot in the page (chosen)** | Same setup as the other two labs; the server knows nothing about bots | The bot lives only while the page is open |
| 2. The same page, bot in the server | The bot is always there | Demo code inside the lab's code |
| 3. Page served by the Java app | One thing to deploy | Unlike the other labs; server asleep = no page |

Daewon picked 1: the bot is only needed while somebody is looking.

## The page

```
+-------- ana#482193 -------+  +-------- bob#190752 -------+
| ONLINE       [go offline] |  | OFFLINE       [go online] |
|---------------------------|  |---------------------------|
| > bob#190752 seen 9:41    |  | > ana#482193 ONLINE       |
|---------------------------|  |---------------------------|
|              hi bob!  v   |  |                           |
|       are you there?  v   |  |     zzz... offline        |
|---------------------------|  |---------------------------|
| [ type a message... ] [>] |  | [ you are offline     ]   |
+---------------------------+  +---------------------------+
     2 messages are waiting in bob's inbox
         [ + ADD ANOTHER USER ]    [ CHAT WITH A BOT ]
```

1. **Start:** one field, "What is your name?". The page adds a random number: `ana#482193`. Not the IP
   address: that is personal data, is shared by everyone on one Wi-Fi, and changes.
2. **First phone**, with the big button "Add a second user" next to it, and the smaller "Chat with a bot".
3. **Second user:** type a name, the phone appears, and a chat between the two is open.
4. **Go offline / go online:** closes and opens that user's connection. While bob is offline, a line under
   the phones says how many messages wait in his inbox. When he returns, they all arrive.
5. **Small screen:** one phone at a time, with a tab per user inside the page.

Up to 3 users per page. A new user gets a chat with each user who is already there.

**Look:** an old handheld console. Chunky borders, a pixel font (bundled, with a normal font for letters it
lacks), a small palette, a 2D character per user picked from the name. Normal HTML and CSS, no game
engine, so typing, phone keyboards and screen readers work. No movement for people who turned that off.

**Server not answering:** a pixel "waking up the server..." screen that keeps trying. A message with no
SUCCESS is marked "not sent", with a button to send it again.

## How it works

- `web/`: React, Vite, TypeScript, as in the other labs. No other libraries at run time.
- **One WebSocket per user**, straight to the server. The page answers `ping` and sends `ack`, like
  `client/ChatClient.java`. It drops duplicates by message id, and sends `sync` when its count is behind.
- **Online status:** the server does not push it, so the page asks `getLastSeen` every 5 s for each
  chat in the list (3 at most).
- **The bot** is one more WebSocket with its own name (`robo#730264`), new for each visitor. It has scripted
  lines, no AI. After a few messages it says "brb" and goes offline for 10 s, then says how many
  messages were waiting.
- **Users survive a refresh** (kept in the tab's `sessionStorage`).

## Server changes

1. **Decode ids.** `bob#190752` is sent as `bob%23190752`, and the server keeps it like that today. Fixing it
   also makes names in any language work.
2. **`DEMO=true`**, off by default, so the steps and load tests do not change. Anybody can reach the
   public server, so with it on:

| Limit | Value |
| --- | --- |
| Name / message length | 40 / 500 characters |
| Messages per connection | 30 per minute |
| Connections at a time | 200 |
| New connections, all visitors together | 300 per minute, then "the demo is busy" |
| Messages and chats stored at a time | 50,000, then "the demo is full" |
| People in a chat, with the creator | 10 |
| Everything older than a day | deleted every hour (so the 30-day promise does not hold in the demo) |

Why one day and not 30: a visitor's name lives only in the browser tab, so nobody can come back for older
messages. A full demo also has room again after a day. The disk is not the reason: 50,000 messages, all
undelivered in the biggest chats, take about 300 MB.

Known limit: the number in the name is not a password. Whoever knows `bob#190752` can connect as him. The page
says: do not write anything private.

## Tests

- Server: a test per limit, one for ids with `#` and non-English letters, and one that the limits are off
  by default.
- Page: unit tests for the connection code (duplicates, falling behind, not sent) and the bot's script.
- By hand, on desktop and phone width: two users, offline and back, bot, refresh, server down.

## Order

1. Server changes. 2. The page, running locally. 3. Online. 4. The entry in the `daewonkim` repo
(`src/projects.ts`). One PR each.

## Where the server runs

On the Raspberry Pi 5 behind a Cloudflare Tunnel, like the other two live labs. Render's free plan sleeps
(first visitor waits 1-3 minutes) and deletes its Postgres after about 30 days. Details in the plan for
part 3.
