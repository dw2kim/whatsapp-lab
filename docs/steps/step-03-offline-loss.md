# Step 03: Break it: offline users lose messages

**Design link:** `docs/design/05-deep-dives.md` section 1
**Idea in one sentence:** take recipients offline part of the time and count it: every message
sent while a recipient has no socket is stored, answered SUCCESS, and never delivered.

## What we built

- No server change. The step 2 server is the thing we break.
- `load/offline.js`: k6, 200 users in 100 pairs. The sender is always online and sends 40
  messages (one every 250 ms). The recipient is flaky: online `ON_MS` (2 s), offline `OFF_MS`
  (2 s), repeat, each starting at a random point of the cycle. Counts stored vs received.
- `ChatServerTest.offlineRecipientNeverGetsTheMessage`: bob is offline, alice gets SUCCESS,
  the row is in Postgres, bob connects and gets nothing. The test asserts the bug on purpose;
  step 4 flips it.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, then bob, then psql and k6. All in the
`whatsapp-lab` folder.

### 0. Once, before you start

**Terminal 2.** Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-03-offline-loss
```

You should see `Switched to a new branch 'step-03-offline-loss'`.

Start Postgres and Redis with an empty database (so the first chat gets id 1):

```bash
docker compose down -v
```

```bash
docker compose up -d
```

You should see `Container whatsapp-lab-postgres-1 Started` and `... redis-1 Started`.

### Part A: one message, lost

**Terminal 1.** Start the app:

```bash
./mvnw spring-boot:run
```

Wait for `Started LabApplication in ... seconds`.

**Terminal 2.** Bob is not connected. Connect as alice:

```bash
java client/ChatClient.java alice
```

1. Start a chat with bob:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

You should see `<- {"type":"createChat","status":"SUCCESS","chatId":1}`.

2. Send him a message:

```json
{"type":"sendMessage","chatId":1,"body":"see you at 8"}
```

You should see `<- {"type":"sendMessage","status":"SUCCESS","messageId":1}`.
Terminal 1 logs `message 1 from alice: pushed to [], not online [bob]`.

3. Quit alice with `Ctrl+C`. Now bob comes online:

```bash
java client/ChatClient.java bob
```

You should see `connected as bob. ...` and then nothing, however long you wait.
Terminal 1 logs `bob connected (online: 1)`. Quit bob with `Ctrl+C`.

4. The message is not gone from the database. It is gone from bob's point of view:

```bash
docker compose exec postgres psql -U lab -c "select id, chat_id, sender_id, body from message"
```

You should see:

```
 id | chat_id | sender_id |     body
----+---------+-----------+--------------
  1 |       1 | alice     | see you at 8
(1 row)
```

### Part B: 200 users, half of them flaky

Terminal 1 still runs the app. **Terminal 2.**

1. Baseline: recipients never go offline. Run the line for your machine:

```bash
# Mac
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e OFF_MS=0 grafana/k6 run - < load/offline.js
# Linux / Raspberry Pi
docker run --rm -i --network host -e OFF_MS=0 grafana/k6 run - < load/offline.js
```

It takes about 20 seconds. You should see `msgs_received: 4000` and `msgs_stored: 4000`.

2. Recipients online 2 s, offline 2 s (the default):

```bash
# Mac
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/offline.js
# Linux / Raspberry Pi
docker run --rm -i --network host grafana/k6 run - < load/offline.js
```

You should see about half received (counts vary a little):

```
delivery_ms...........: avg=9.02ms  p(50)=8ms     p(95)=19ms    p(99)=28ms    max=35ms
msgs_received.........: 1994
msgs_stored...........: 4000
reconnects............: 349
```

Lost = `msgs_stored - msgs_received` = 2006.

3. Recipients online 2 s, offline 6 s:

```bash
# Mac
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e OFF_MS=6000 grafana/k6 run - < load/offline.js
# Linux / Raspberry Pi
docker run --rm -i --network host -e OFF_MS=6000 grafana/k6 run - < load/offline.js
```

You should see `msgs_received` about 1000 of 4000.

4. Count the rows. Every SUCCESS is a row, lost or not:

```bash
docker compose exec postgres psql -U lab -c "select count(*) from message"
```

You should see `12001` (3 runs x 4000, plus alice's message from Part A).

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| Bob gets the message in Part A | Bob was connected when alice sent | Quit bob first; only alice may be connected at step 2 |
| `"reason":"chat not found"` | The database was not empty, so your chat got another id | Use the `chatId` from your `createChat` reply |
| k6 `msgs_received` < 4000 with `OFF_MS=0` | A recipient had not connected yet when the first message went out | Rerun; with a slow machine raise the wait in `WAIT_MS` |
| `msgs_failed` > 0 | The app returned FAILURE (look at Terminal 1) | Not expected; check the app log |

## Numbers

k6 `load/offline.js`, MacBook, app and Postgres on the same laptop. 100 senders always online,
100 recipients flaky, 40 messages per sender. Lost = stored - received. p95 is for the
messages that did arrive.

| Recipient offline | On / off | Stored (SUCCESS) | Received | Lost | Lost % | Reconnects | p95 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 0 % | always on | 4000 | 4000 | 0 | 0 % | 0 | 35 ms |
| 50 % | 2 s / 2 s | 4000 | 1986 | 2014 | 50.4 % | 346 | 10 ms |
| 50 % | 2 s / 2 s | 4000 | 1978 | 2022 | 50.6 % | 348 | 9 ms |
| 50 % | 2 s / 2 s | 4000 | 1994 | 2006 | 50.2 % | 349 | 19 ms |
| 75 % | 2 s / 6 s | 4000 | 1008 | 2992 | 74.8 % | 121 | 18 ms |
| 75 % | 2 s / 6 s | 4000 | 977 | 3023 | 75.6 % | 122 | 16 ms |

Cross-check against the server log for the first three runs: `pushed` 6994 times = k6
received 6994; `not online` 5006 times = lost 5006. Postgres held all 12000 rows.

## Quiz (multiple choice)

### Q1. Recipients are offline 50 % of the time and we lose 50 % of messages. What does that tell us?

- A) The server is too slow under load; a faster server would lose fewer.
- B) Loss is decided only by whether the recipient has a socket at send time. Nothing else
  matters, so the loss rate equals the share of time offline.
- C) Postgres dropped half the writes.
- D) k6 cannot count received messages reliably.

<details><summary>Answer</summary>

**B.** The server pushes once, to the map, at send time. Offline 50 % of the time -> half the
sends find no socket. 75 % offline -> about 75 % lost.

- A is wrong: p95 for the messages that arrived is 9-19 ms. Speed is not the problem.
- C is wrong: every SUCCESS is a row; `count(*)` matches stored.
- D is wrong: the server log agrees exactly: 5006 `not online` = 5006 lost.
</details>

### Q2. Bob reconnects. The message he missed is in the `message` table. Why does he still not get it?

- A) The server deletes the row when the push fails.
- B) Bob's chat membership was removed when he disconnected.
- C) Nothing records that bob still needs it, and nothing runs on connect to look for it.
- D) The message expired after 30 days.

<details><summary>Answer</summary>

**C.** The `message` row says "this was said", not "bob has not received this". With no
per-recipient record and no work on connect, the server has no question to ask. Step 4 adds
both (inbox + ack, or a sequence cursor).

- A is wrong: the row stays; Part A shows it with `psql`.
- B is wrong: `chat_participant` lives in Postgres and is not touched on disconnect.
- D is wrong: bob reconnected seconds later.
</details>

### Q3. In our runs every lost message was logged `not online`; no message was `pushed` and then missed. When can a pushed message still be lost?

- A) Never: pushed means delivered.
- B) When the socket is dead but still looks open (bad network, no close frame): the write goes
  into a buffer and the server thinks it is done.
- C) When the recipient is in more than one chat.
- D) When two senders write to the same recipient at the same moment.

<details><summary>Answer</summary>

**B.** Our k6 recipients close cleanly, so the server drops them from the map right away. A
phone that walks into a tunnel sends no close frame; until TCP gives up, pushes "succeed" into
the void. That is why delivery needs a client `ack` (step 4) and dead-socket detection
(step 6).

- A is wrong: pushed = written to a socket; delivered = client sent `ack`.
- C is wrong: chats do not matter; pushes go per user.
- D is wrong: the session decorator from step 2 queues concurrent writes safely.
</details>

## What surprised us

- The loss rate is not "some under load". It is exactly the offline share: 50 % off -> 50.4 %
  lost, 75 % off -> 75 % lost. A simple rule makes a precise number.
- Speed is fine the whole time (p95 under 20 ms). A dashboard of latency and errors would show
  a healthy system that loses half of its messages.
- The database is perfect: 12000 SUCCESS, 12000 rows. Durable storage alone does not deliver.

## What to understand

1. **SUCCESS + offline recipient = lost.** The naive server pushes once, at send time. If the
   recipient has no socket then, the message never reaches them, even though it is stored.
2. **Loss = time offline.** It does not depend on load or speed. Phones go offline all the
   time, so this is not an edge case; it is the normal case.
3. **To fix it the server must remember who still needs what.** Either one row per recipient
   until they `ack` (inbox), or a cursor per client per chat (sequence). Step 4 builds both.
