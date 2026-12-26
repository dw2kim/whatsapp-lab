# Step 02: The naive chat server

**In the source:** Step 2 is high-level design. In the PDF it's High-Level Design 1: "Users should be
able to start group chats with multiple participants (limit 100)" and 2: "Users should be able to
send/receive messages."
**Design link:** `docs/design/04-high-level-design.md` sections 1-2, `03-api.md`,
`02-core-entities.md` (data model)
**Idea in one sentence:** one server keeps a map `userId -> open WebSocket` in memory; to send,
it stores the message row and pushes it to every participant it finds in the map. That is all.

## What we built

- `GET /ws?userId=alice` opens a WebSocket. No `userId` -> HTTP 400. No login.
- `lab/chat/Sockets.java`: the in-memory map `userId -> socket`. One socket per user (a second
  connect replaces the first; several devices come in step 8).
- `lab/chat/ChatSocketHandler.java`: reads JSON commands.
  - `createChat`: one `chat` row + one `chat_participant` row per user, in one transaction.
    Replies `{"type":"createChat","status":"SUCCESS","chatId":1}`. Pushes `chatUpdate` to the
    other participants who are online.
  - `sendMessage`: checks the sender is in the chat, inserts one `message` row, replies
    `SUCCESS` with the `messageId`, then pushes `newMessage` to each participant **in the map**.
    Anyone not in the map gets nothing, and nothing remembers that.
  - Bad JSON or an unknown command: the server closes the socket (code 1007).
- `lab/chat/ChatStore.java`: the SQL, with plain `JdbcClient`.
- `V1__chat.sql`: tables `chat`, `chat_participant` (+ index by user), `message`. No inbox.
- `client/ChatClient.java`: a terminal client in one Java file. Type JSON, see what arrives.
- `load/chat.js`: k6, 200 users in 100 pairs, all online, 20 messages each.
- Deleted the template's `StatusController` and `StatusTest`. `load/smoke.js` now checks
  `/actuator/health`.

Not here on purpose: inbox, `ack`, `chatUpdate` on connect (all step 4), heartbeats (step 6).

## How to run it

Terminal 1 = the app. Terminal 2 = alice. Terminal 3 = bob. All in the `whatsapp-lab` folder.

### 0. Once, before you start

**Terminal 2.** Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-02-naive-chat-server
```

You should see `Switched to a new branch 'step-02-naive-chat-server'`.

Check Java:

```bash
java -version
```

You should see `openjdk version "25...`.

Start Postgres and Redis, with an empty database (so the first chat gets id 1):

```bash
docker compose down -v
```

```bash
docker compose up -d
```

You should see `Container whatsapp-lab-postgres-1 Started` and `... redis-1 Started`.

### Part A: two people chat

**Terminal 1.** Start the app:

```bash
./mvnw spring-boot:run
```

Wait for `Started LabApplication in ... seconds`. Just above it you should see
`Successfully applied 1 migration to schema "public", now at version v1`.

**Terminal 3.** Connect as bob:

```bash
java client/ChatClient.java bob
```

You should see `connected as bob. Type a JSON command and press Enter.`
Terminal 1 logs `bob connected (online: 1)`.

**Terminal 2.** Connect as alice:

```bash
java client/ChatClient.java alice
```

You should see `connected as alice. ...`. Terminal 1 logs `alice connected (online: 2)`.

1. In Terminal 2 (alice), start a chat with bob. Paste this line and press Enter:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

Alice sees `<- {"type":"createChat","status":"SUCCESS","chatId":1}`.
Bob sees `<- {"type":"chatUpdate","chatId":1,"name":"trip","participants":["alice","bob"]}`.

2. In Terminal 2 (alice), send a message:

```json
{"type":"sendMessage","chatId":1,"body":"hi bob"}
```

Alice sees `<- {"type":"sendMessage","status":"SUCCESS","messageId":1}`.
Bob sees `<- {"type":"newMessage","chatId":1,"messageId":1,"senderId":"alice","body":"hi bob","createdAt":"..."}`.
Terminal 1 logs `message 1 from alice: pushed to [bob], not online []`.

3. In Terminal 3 (bob), answer:

```json
{"type":"sendMessage","chatId":1,"body":"hi alice"}
```

Bob sees `SUCCESS` with `"messageId":2`; alice sees the `newMessage`.

4. Try the rules. In Terminal 2 (alice), send to a chat that does not exist:

```json
{"type":"sendMessage","chatId":99,"body":"anyone?"}
```

Alice sees `<- {"type":"sendMessage","status":"FAILURE","reason":"chat not found"}`.

5. Type `not json` and press Enter. Alice sees `closed by server: 1007 bad JSON`.

Press `Ctrl+C` in Terminal 3 to quit bob. Terminal 1 logs `bob disconnected (online: 0)`.

### Part B: 200 users at once

Terminal 1 still runs the app. **Terminal 2.** Run:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/chat.js
```

It takes about 10 seconds. You should see (times vary):

```
delivery_ms...........: avg=8.11ms  p(50)=6.5ms   p(95)=21ms    p(99)=33ms    max=55ms
msgs_received.........: 4000
msgs_stored...........: 4000
```

`msgs_stored` = messages whose sender got SUCCESS. `msgs_received` = `newMessage` pushes that
arrived. Equal: nothing lost, because everyone was online.

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| `Bind for 0.0.0.0:6379 failed: port is already allocated` (or 5432) | Another lab's Postgres/Redis is running | `docker compose down` in that lab's folder, then `docker compose up -d` here |
| Client prints `java.net.ConnectException` | The app is not running | Start it in Terminal 1, wait for `Started LabApplication` |
| `"reason":"chat not found"` for `chatId` 1 | The database was not empty, so your chat got another id | Use the `chatId` from your `createChat` reply |
| Bob gets no `chatUpdate` | Bob connected after the chat was created | Expected in step 2: nothing is replayed on connect (step 4) |
| k6: `msgs_received` < `msgs_stored` | A user was not connected yet when its partner sent | Rerun; that is exactly step 3's problem |

## Numbers

k6 `load/chat.js`, MacBook, app and Postgres on the same laptop. 200 users online, 100
pairs, each user sends 20 messages (one every 200 ms). Delivery = sender's send to the
recipient's `newMessage`, measured in the same k6 process.

| Run | Users | Stored (SUCCESS) | Received | Lost | p50 | p95 | p99 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 200 | 4000 | 4000 | 0 | 6.5 ms | 21 ms | 33 ms |
| 2 | 200 | 4000 | 4000 | 0 | 10 ms | 21 ms | 34 ms |
| 3 | 200 | 4000 | 4000 | 0 | 9 ms | 21 ms | 32 ms |

`select count(*) from message` after the three runs and the demo: 12002 (3 x 4000 + 2).
Target from step 1: p95 < 500 ms for an online user. We are far under it, with everyone
online on one host. Step 3 removes "everyone online".

## Quiz (multiple choice)

### Q1. Bob has closed his app. Alice sends `"see you at 8"` in their chat and gets `SUCCESS`. Bob opens the app an hour later. What does bob get?

- A) Nothing. The message row is in the database, but nothing records that bob still needs it,
  and the server only pushes at send time.
- B) The message: the server kept it in memory next to bob's socket entry.
- C) The message: on connect the server sends bob everything from his chats.
- D) Alice got `FAILURE`, not `SUCCESS`, because bob was not online.

<details><summary>Answer</summary>

**A.** `sendMessage` stores the row, answers SUCCESS, looks bob up in the map, finds nothing,
and moves on (the log says `not online [bob]`). This breaks the invariant: SUCCESS, then lost.
Step 3 measures it; step 4 fixes it.

- B is wrong: when bob disconnects his map entry is removed; nothing is kept for him.
- C is wrong: in step 2 nothing is sent on connect. Replay on connect is step 4 (the inbox).
- D is wrong: SUCCESS only means the row is stored. The server does not check who is online.
</details>

### Q2. Why does every socket go through a `ConcurrentWebSocketSessionDecorator`?

- A) So the socket survives a server restart.
- B) Two threads can write to the same socket at once (alice's reply to her own command, and
  bob's message pushed to alice), and a plain session does not allow concurrent sends.
- C) It compresses messages to save bandwidth.
- D) It keeps messages for a user who is offline.

<details><summary>Answer</summary>

**B.** Each incoming message runs on the sender's thread, and that thread writes to *other*
users' sockets. So one socket can get writes from many threads. The decorator queues them and
sends one at a time (it drops the socket if one write blocks more than 5 s).

- A is wrong: a socket is a TCP connection to this process; a restart closes it, always.
- C is wrong: it does no compression.
- D is wrong: it only buffers for a socket that is open. An offline user has no socket at all.
</details>

### Q3. We start a second copy of the app on port 8081. Alice connects to 8080, bob to 8081, both online. Alice sends to bob. What happens?

- A) Bob gets it: both servers use the same Postgres.
- B) Bob gets it: Spring forwards it to the other server.
- C) Alice gets SUCCESS but bob gets nothing: the 8080 server looks bob up in **its own** map
  and does not find him.
- D) Alice gets FAILURE "not a participant".

<details><summary>Answer</summary>

**C.** The map lives in one process's memory. Each server only knows its own sockets. The
message is stored, but no one pushes it to bob. Step 5 shows this and fixes it with Redis
Pub/Sub.

- A is wrong: Postgres has the row, but the 8081 server is not told about it, so it never
  pushes it.
- B is wrong: nothing links the two servers.
- D is wrong: bob's chat membership is in Postgres, which both share; alice is a participant.
</details>

## What surprised us

- SUCCESS here is honest about storage (the row is committed) but says nothing about
  delivery. The database has the message; nothing knows bob still needs it.
- A plain `WebSocketSession` must not be written by two threads at once. In a chat server
  that happens all the time, because senders write to recipients' sockets.
- 200 sockets and 400 messages/s on one laptop: p95 = 21 ms. The naive design is fast. It
  is not wrong because it is slow; it is wrong because it forgets.

## What to understand

1. **The map is the whole naive design.** `userId -> socket` in one process's memory: push if
   found, drop if not. It works only while every recipient is online and on this server.
2. **Stored is not delivered.** The sender's SUCCESS means the row is committed. Pushing is a
   separate, best-effort step, and in step 2 a failed push is never retried.
3. **Measure the happy path first.** 4000 stored, 4000 received, p95 = 21 ms with everyone
   online. Step 3 takes users offline and counts what goes missing.
