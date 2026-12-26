# Step 07: Dropped pushes: a sequence number in the heartbeat

**In the source:** Step 7 is a deep dive. In the PDF it's Deep Dive 4: "What happens if Redis fails to
deliver a message?"
**Design link:** `docs/design/05-deep-dives.md` section 5, `03-api.md` (`ping`, `sync`, `synced`), ADR-0005
**Idea in one sentence:** every ping tells bob how many messages he should have; if he counted
fewer, he asks for his inbox.

## What we built

- `UserSeqs`: one counter per user in Redis (`seq:bob`). After a message is stored, `INCR` for
  every recipient. A live `newMessage` carries the new number as `userSeq`.
- The `ping` of step 6 now carries it too: `{"type":"ping","userSeq":7}`. One Redis read (`MGET`)
  per server per round, for all its users.
- `sync` (inbox mode): the server pushes the inbox again, then says
  `{"type":"synced","userSeq":7}`: "you have everything up to 7". It says the same on connect.
- The client counts: the last `synced` number + the live messages after it. Not the same as the
  ping, or a number that goes backwards? It sends `sync`. `ChatClient` does this by itself.
- `DROP=0.2` throws away 20 % of the pushes on purpose, `DROP=1` all of them.
- `load/dropped.js`: no recovery, polling, and the number in the ping, side by side.
- `DroppedPushTest`: every push is dropped; a client that compares numbers gets the message while
  connected, one that ignores them hears nothing until it reconnects. More tests cover what the code review
  found (see "What surprised us").

Only for `DELIVERY=inbox` (the default). Not here: polling as a last backstop (see "What surprised
us"), and a sequence per chat, which notices a gap only when the next message arrives.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, k6, the rest. Terminal 3 = bob. All in the
`whatsapp-lab` folder, on the branch `step-07-dropped-pushes`.

### 0. Once, before you start

**Terminal 2.** Go to the branch:

```bash
git checkout step-07-dropped-pushes
```

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

### Part A: the problem

Drop every push, and turn the pings off so nothing can repair it. **Terminal 1.**

```bash
DROP=1 HEARTBEAT=0s ./mvnw spring-boot:run
```

Wait for `Started LabApplication`. **Terminal 3.** Connect bob:

```bash
java client/ChatClient.java bob
```

You should see `<- {"type":"synced","userSeq":0}`: bob has everything up to 0. **Terminal 2.**
Connect alice:

```bash
java client/ChatClient.java alice
```

As alice, create the chat:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

Then send:

```json
{"type":"sendMessage","chatId":1,"body":"one"}
```

Terminal 1 logs:

```
push on user:bob dropped
message 1 from alice: pushed to [bob], not online []
```

The sender's server thinks it worked. Bob is connected and healthy, and sees nothing, for as long
as you wait. Quit bob and alice with `Ctrl+C`.

### Part B: the fix

**Terminal 1.** `Ctrl+C`. **Terminal 2.** Wipe:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.** Still drop every push, but with pings:

```bash
DROP=1 ./mvnw spring-boot:run
```

Connect bob and alice, create the chat and send, as in Part A. Within 10 s bob prints (times
vary):

```
-- I have 0, the ping says 1: asking for my inbox
<- {"type":"newMessage","chatId":1,"messageId":1,"senderId":"alice","body":"one","createdAt":"..."}
<- {"type":"synced","userSeq":1}
```

Terminal 1 logs `bob is behind and asked for its inbox: 1 pushed`. He never reconnected.

Bob gets no `chatUpdate`: that push was dropped as well, and only messages are counted. He would
see the chat on his next connect. Quit bob and alice.

### Part C: the load test

**Terminal 1.** `Ctrl+C`, then drop 20 %:

```bash
DROP=0.2 ./mvnw spring-boot:run
```

**Terminal 2.** The number in the ping:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e RECOVER=heartbeat grafana/k6 run - < load/dropped.js
```

About 50 s. You should see something like:

```
msgs_live.............: 3211
msgs_recovered........: 789
msgs_stored...........: 4000
recover_ms............: min=55ms   avg=5.09s   p(50)=5.06s   p(95)=9.58s   max=10.09s
syncs.................: 194
```

Polling every 30 s:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e RECOVER=poll grafana/k6 run - < load/dropped.js
```

`recover_ms` is now about 15 s on average, 30 s at most. No recovery:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e RECOVER=none grafana/k6 run - < load/dropped.js
```

There is no `msgs_recovered`, but about 800 `msgs_late`: they came only after the reconnect at the
end.

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| Bob gets the message at once in Part A or B | The app runs without `DROP=1` | Restart Terminal 1 with it |
| Bob gets nothing in Part B | Still `HEARTBEAT=0s`, or an old client | Restart Terminal 1 without it; use the client from this branch |
| Bob prints an old message again | You did not `ack` it, so it is still in his inbox | Normal: duplicates are allowed. `{"type":"ack","messageId":1}` removes it |
| `"chat not found"` | The database was not empty | Use the `chatId` from your `createChat` reply |

## Numbers

k6 `load/dropped.js`, MacBook, 100 senders, 100 recipients, 4000 messages per run, everyone stays
connected. Ping every 10 s, poll every 30 s.

`DROP=0.2`:

| Recovery | Runs | Dropped pushes | Back while connected | Avg | p95 | Max | Syncs per run (found nothing) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| none | 2 | 1608 | 0 | - | - | only on reconnect | 0 |
| poll, 30 s | 3 | about 2400 | all | 14.9 s | 27.8-28.4 s | 30.1 s | 147-155 (25-38) |
| number in the ping, 10 s | 3 | about 2420 | all | 5.0 s | 9.5-9.6 s | 10.0 s | 193-195 (0) |

"About": a sync can also bring a message whose push is just on its way; the script counts it as
recovered.

`DROP=0`, nothing dropped (polling 1 run, ping 5 runs). This is the normal day:

| Recovery | Syncs | Found nothing |
| --- | --- | --- |
| poll, 30 s | 151 | 145 |
| number in the ping | 0 in four runs, 9 in one | the 9 |

The 9: a ping can cross a message that is still on its way. That costs one sync, nothing else.

Nothing was lost in any run: 4000 of 4000 stored messages arrived. `two-servers.js` still delivers
4000 of 4000 live.

## Quiz (multiple choice)

### Q1. Redis drops a push to bob. His socket is healthy and he answers every ping. What did step 6 do about it?

- A) It closed his socket, so he reconnected.
- B) Nothing. Step 6 finds dead sockets, and his is alive.
- C) It sent the message again.
- D) It told alice that the push failed.

<details><summary>Answer</summary>

**B.** Bob sends a `pong`, so the heartbeat is happy. It asks "are you there?", not "do you have
everything?".

- A is wrong: only a client that sends nothing is closed.
- C is wrong: nobody knows it was dropped. `PUBLISH` answered "1 server got it".
- D is wrong: alice got SUCCESS, which means stored. The log even says `pushed to [bob]`.
</details>

### Q2. Why do we count (`INCR`) after the message is committed, not before?

- A) `INCR` is slow.
- B) Redis cannot count inside a transaction.
- C) If we count first, a ping can make bob sync before the message is in his inbox. He gets
  nothing, is told "you have everything up to 7", and never asks for number 7 again.
- D) It makes no difference.

<details><summary>Answer</summary>

**C.** The number promises "this message is in your inbox". Promise it only when it is true. For
the same reason a sync reads the number first and the inbox second.

- A is wrong: it takes far less than a millisecond of work in Redis.
- B is wrong: nothing stops us from calling Redis at any moment. That is the danger.
- D is wrong: see C. The message would wait for the next reconnect.
</details>

### Q3. Nothing is dropped all day. What does each option cost?

- A) Both cost nothing.
- B) Polling costs nothing, the number in the ping costs a sync per user per ping.
- C) Both cost one inbox query per user per 30 s.
- D) Polling costs one inbox query per user per 30 s. The number costs one Redis read per server
  per ping round, and no inbox queries.

<details><summary>Answer</summary>

**D.** Our run without drops: 151 polls, 145 of them for nothing, against 0 syncs in
four runs of five, and 9 in the other.

- A is wrong: a poll asks the database even when nothing is missing.
- B is wrong: it is the other way round; a client syncs only when the numbers differ.
- C is wrong: with the number, the client already knows that there is nothing to ask for.
</details>

## What surprised us

- The sender's server cannot see a drop. `PUBLISH` said one server got it, so the log says
  `pushed to [bob]`.
- "The highest number I have seen" is not enough. If 4 is dropped and 5 arrives, the highest is 5,
  same as the ping, and 4 is missing. So the client *counts* what it received.
- If Redis restarts empty, the counter falls back to 0. "Not the same" instead of "fewer" catches
  that: `I have 2, the ping says 0`, and the message sent while Redis was down arrived.
- The code review found six problems, and all of them were real when we tried:
  - Alice's connection dies right after the commit: her reply failed, and the count and the push
    were skipped with it. Now they always run.
  - Bob has two windows: the old one fetched the inbox and acked it, and the new one got nothing.
    Now only the newest socket gets the number and may sync. Two windows on two *servers* still
    have this problem, until step 8.
  - A slow bob was closed for "no pong" during a big sync, the same trap as in step 6. The heartbeat
    now pauses during a sync.
  - Live messages during a big sync filled the 64 KB send buffer, and he was closed for that. The
    inbox push now waits until the buffer is empty.
  - Every message opened a new Redis connection, because Spring gives each pipeline its own. Now a
    small script does the counting, over the shared one.
  - Redis restarts empty and the counter climbs back to bob's old number before the next ping: the
    totals match. The number going backwards gives it away. Not caught: it climbs back, and *every*
    one of those pushes was dropped too.
- **What it does not catch:** the counter and Pub/Sub live in the same Redis. We let Redis refuse
  both for a moment, keeping its memory. The message was stored, not counted, not pushed: bob's
  number still matched, and he did not get it until he reconnects. Late, not lost. A crash of the
  app between the commit and `INCR` would do the same (we did not test that one). This is why the
  source keeps slow polling as the last backstop.

## What to understand

1. **Alive is not up to date.** Step 6 asks "are you there?". This step adds "do you have
   everything?" to the same question.
2. **Pushing is allowed to fail, if somebody notices.** The inbox makes it safe, Pub/Sub makes it
   fast, and the number says when the fast path missed one.
3. **Compare a number instead of asking for the data.** Polling pays for every user all the time.
   A number on a message we send anyway makes only the ones who miss something ask.
