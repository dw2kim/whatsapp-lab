# Step 09: Last seen

**In the source:** Step 9 is a deep dive. In the PDF it's Deep Dive 6: "How can we handle a "last seen"
functionality?"
**Design link:** `docs/design/05-deep-dives.md` section 7, `03-api.md` (`getLastSeen`), ADR-0007
**Idea in one sentence:** while bob is connected, his connection says "online", so the time needs to
be written only once: when he leaves.

## What we built

- `V4__last_seen.sql`: one row per user with a time.
- `getLastSeen` answers `ONLINE`, a time, or `null` (never seen).
- `LastSeen`: writes the time when a connection closes, also when the heartbeat (step 6) closes a
  dead one. The time only moves forward: two servers may report bob at once, and the older time may
  come last.
- `LAST_SEEN=heartbeat`: the break. It writes on every pong and every command.
- "Online" on any server: a server is subscribed to `user:bob` while it holds a socket of bob's (step
  5). So we ask Redis how many servers are subscribed (`PUBSUB NUMSUB`).
- `load/last-seen.js`: 1000 users connected for a minute, 100 of them drop once and come back.

The source does the last part differently: it asks bob's server over Pub/Sub, and the client merges two
answers, one from the database and one from that server. ADR-0007 says why we do not.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, k6, the rest. Terminal 3 = bob. Terminal 4 = a second
server. All in the `whatsapp-lab` folder, on the branch `step-09-last-seen`.

### 0. Once, before you start

**Terminal 2.** Go to the branch:

```bash
git checkout step-09-last-seen
```

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

### Part A: is bob there?

**Terminal 1.** The first server:

```bash
./mvnw spring-boot:run
```

**Terminal 4.** Wait until the first one says `Started LabApplication`. Then the second server:

```bash
PORT=8081 ./mvnw spring-boot:run
```

**Terminal 3.** Bob connects to the second server:

```bash
java client/ChatClient.java bob ws://localhost:8081
```

**Terminal 2.** Alice connects to the first one:

```bash
java client/ChatClient.java alice
```

She asks:

```json
{"type":"getLastSeen","targetUserId":"bob"}
```

Her server does not hold bob's socket, but it knows:

```
<- {"type":"getLastSeen","status":"SUCCESS","targetUserId":"bob","lastSeen":"ONLINE"}
```

**Terminal 3.** Quit bob with `Ctrl+C`. **Terminal 2.** Ask again (same line). Now there is a time, in
UTC:

```
<- {"type":"getLastSeen","status":"SUCCESS","targetUserId":"bob","lastSeen":"2026-12-29T00:27:21.046790Z"}
```

Ask for `carol`, who was never here, and you get `"lastSeen":null`.

### Part B: the server crashes

**Terminal 3.** Bob comes back. Leave him connected for a minute:

```bash
java client/ChatClient.java bob ws://localhost:8081
```

**Terminal 2.** Alice sees `ONLINE` again. Open one more terminal in the same folder, and kill the
second server the hard way, so that it cannot say goodbye:

```bash
kill -9 $(lsof -ti tcp:8081 -sTCP:LISTEN)
```

Terminal 4 says `BUILD FAILURE`: that is Maven, telling you that the app was killed. Bob prints
`closed by server: 1006`.

**Terminal 2.** Alice asks again and gets the *old* time from Part
A, although bob was here a second ago. Nobody was left to write the new one. When bob connects to
another server and leaves it, the time is right again.

Quit alice. Terminal 1: `Ctrl+C`.

### Part C: what it costs

First the break: a write on every pong. **Terminal 2.** Wipe:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.**

```bash
LAST_SEEN=heartbeat ./mvnw spring-boot:run
```

**Terminal 2.** 1000 users for a minute (about 65 s):

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/last-seen.js
```

You should see about this:

```
connected.............: 1000
disconnects...........: 1100
pongs.................: 5945
```

**Terminal 1.** Stop the app with `Ctrl+C`. (Postgres counts with a delay; the number is complete once
the app is gone.) **Terminal 2.** Ask Postgres how often the table was written:

```bash
docker compose exec postgres psql -U lab -c "select n_tup_ins + n_tup_upd as writes from pg_stat_user_tables where relname = 'last_seen'"
```

It is the number of pongs: 5945.

Now the fix. Wipe again:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.** The default writes on disconnect:

```bash
./mvnw spring-boot:run
```

**Terminal 2.** The same load test, then `Ctrl+C` in Terminal 1, then the same question to Postgres.
It says 1100, the number of disconnects.

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| Fewer writes than pongs or disconnects | The app still runs, and Postgres counts with a delay | Stop the app first, then ask |
| More writes than expected | The numbers of the run before are still in it | Wipe the database between the runs |
| `ONLINE` for up to 15 s after bob's network is gone | Nobody noticed yet; the heartbeat finds it (step 6) | Wait |
| `"targetUserId missing"` | The field is not `userId` | Use `targetUserId` |

## Numbers

k6 `load/last-seen.js`, MacBook, one server, 1000 users connected for a minute, ping every 10 s, 100 users
drop once and come back, 3 runs each. Nobody writes a message.

| Written | Pongs | Disconnects | Writes | Grows with |
| --- | --- | --- | --- | --- |
| on every pong (`heartbeat`) | 5945-5950 | 1100 | 5945-5950 | how long people stay |
| on disconnect (default) | 5947-5955 | 1100 | 1100 | how often people leave |

1000 of the 1100 are everybody leaving at the end of the test. While all of them were there, it was
about 100 writes against almost 6000. And the longer they stay, the bigger the gap: a user who is
connected for an hour costs 360 writes, or 1.

For the 200M connected users of the source, a ping every 10 s would be 20 million writes per second.

The earlier load tests still lose nothing: `offline.js` 4000 of 4000, `two-servers.js` 4000 of 4000
live, `devices.js` 2000 of 2000 on every device.

## Quiz (multiple choice)

### Q1. 1000 users are connected for an hour, and nobody leaves. How many "last seen" writes, with LAST_SEEN=disconnect?

- A) 360,000: one per user per ping.
- B) 1000: one per user.
- C) 0.
- D) 60: one per minute.

<details><summary>Answer</summary>

**C.** We write when a connection closes, and none does.

- A is wrong: that is the break, `LAST_SEEN=heartbeat`.
- B is wrong: those come when they leave.
- D is wrong: there is no timer that writes.
</details>

### Q2. Bob moves from server A to server B, then leaves B. Server A is slow and reports its older disconnect last. What does the table say?

- A) A's time, because it was written last.
- B) B's time. The older time does not replace a newer one.
- C) Both; the reader picks one.
- D) Nothing; the two writes cancel each other.

<details><summary>Answer</summary>

**B.** The update has a condition: `where last_seen.last_seen < excluded.last_seen`.

- A is wrong: that is what happens without the condition. Bob would jump back in time.
- C is wrong: there is one row per user.
- D is wrong: one of them always counts, the newer one.
</details>

### Q3. Bob's phone drives into a tunnel. What does alice see one second later?

- A) `null`.
- B) The time he entered the tunnel.
- C) An error.
- D) `ONLINE`, for up to 15 s.

<details><summary>Answer</summary>

**D.** The socket still looks open. Only a missing pong tells the server (step 6), and then it writes
the time.

- A is wrong: `null` means never seen.
- B is wrong: the server does not know about the tunnel. Later it writes the time at which it noticed.
- C is wrong: nothing failed; the answer is only a bit old.
</details>

## What surprised us

- We did not have to build "who is online". Step 5 had done it: being subscribed to `user:bob` means
  "bob is here".
- The order matters twice. On a disconnect we write the time first and unsubscribe second. To answer,
  we look for "online" first and read the table second. The other way round, alice could ask in
  between and get an old time.
- The cheap way moves the writes to one bad moment: a restart disconnects everybody on that server, and
  every one of them is a write.
- That restart wrote nothing at first (found in review). Spring closes the database pool before the
  sockets, so every write came too late. Now `LastSeen.stop()` writes for everyone who is connected,
  just before the pool closes.
- A subscription got a second meaning, so it has to be right. In step 5 a missing one only made
  messages late, and one too many did nothing. Now they say "offline" and "online". If Redis is down
  when bob comes or goes, `PubSubRouter.repair()` tries again every 10 s until it matches who is here.

## In a real product

- **Crashes.** A server that dies writes nothing, as in Part B. The source's answer: also write when a
  connection opens. That is 2 writes per connection instead of 1, still nothing next to one per ping.
- **Postgres hangs while many users leave.** Each disconnect waits for its write, and holds a server
  thread. We paused Postgres and dropped 400 users at once: a healthy user was closed with
  `4500 no pong` after 9 s, because no thread was free to read their pong. They reconnect and no message
  is lost. The fix: do the write, and the `unregister` after it, in a virtual thread, in that order. Not
  built: the order is easier to see without it.
- **Privacy.** Here anybody may ask about anybody. A real product answers only people who share a chat
  with bob, and lets him turn it off.
- **A server that vanishes** (power cut, no goodbye to Redis) stays subscribed until Redis notices that
  the connection is dead. Until then its users look online.

## What to understand

1. **Do not store what you can see.** An open connection already says "online". Store only what you
   cannot see any more: when it ended.
2. **Write when something changes, not all the time.** Pongs grow with the time people stay,
   disconnects with how often they leave.
3. **"Last seen" is a hint, not a record.** It can be 15 s late, or old after a crash, and that is fine.
   A message must not be: that is why the inbox works so differently.
