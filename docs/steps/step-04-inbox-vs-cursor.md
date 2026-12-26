# Step 04: Fix it two ways: inbox + ack vs sequence cursor

**In the source:** Step 4 is high-level design. In the PDF it's High-Level Design 3: "Users should be
able to receive messages sent while they are not online (up to 30 days)."
**Design link:** `docs/design/04-high-level-design.md` section 3,
`docs/design/05-deep-dives.md` section 1, `03-api.md` (`ack`, `sync`), ADR-0003
**Idea in one sentence:** the server must remember who still needs what: either one inbox row
per recipient until they `ack` (A), or a number per message so the client can ask "what comes
after #N?" (B).

**Where the options come from:** A is the source's design. B is our addition, to have something
to compare A with; the source uses sequence numbers only to spot dropped pub/sub messages (step 7).

## What we built

- `V2__inbox_and_seq.sql`: table `inbox_entry` (A); `chat.last_seq` and `message.seq` (B).
- `DELIVERY=inbox|cursor|naive` picks the mode at start (default `inbox`). `naive` is step 2,
  kept to measure against.
- On connect, in every mode: register the socket first, then one `chatUpdate` per chat.
- **A, inbox:** `sendMessage` writes the message + one inbox row per recipient in one
  transaction, then SUCCESS. On connect the server pushes the whole inbox. `ack
  {messageId}` deletes the row. Pushed but not acked -> pushed again next time.
- **B, cursor:** `sendMessage` does `update chat set last_seq = last_seq + 1 ... returning`
  and stores that as the message's `seq`. The row lock makes the numbers gapless and in commit
  order. `newMessage` carries `seq`. The client sends `sync {chatId, afterSeq}` for each
  `chatUpdate`; the server pushes every message after it.
- A failed push (client too slow, buffer full) now closes that socket, so the client reconnects
  and catches up. Before, it stayed open and silently got nothing more.
- `load/offline.js` now takes `-e MODE=...` (same value as `DELIVERY`). The client acks (A)
  or keeps a cursor per chat and syncs (B). It counts unique messages and duplicates, and
  every recipient comes back online for 3 s at the end.
- Tests: the step 3 test is flipped (bob gets it on connect); "no ack -> comes again"; cursor
  sync; 10 senders x 10 messages at once in one chat -> seq exactly 1..100.

Not here: the 30-day delete (no step needs it yet), a limit on how much one reconnect pushes.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, bob, psql and k6. All in the `whatsapp-lab` folder.

### 0. Once, before you start

**Terminal 2.** Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-04-inbox-vs-cursor
```

You should see `Switched to a new branch 'step-04-inbox-vs-cursor'`.

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

### Part A: option A, the inbox

**Terminal 1.** Start the app (inbox is the default):

```bash
./mvnw spring-boot:run
```

Wait for `Started LabApplication`. Above it: `Successfully applied 2 migrations ... now at
version v2`.

**Terminal 2.** Bob is offline. Connect as alice:

```bash
java client/ChatClient.java alice
```

1. Create the chat and send, as in step 3:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

```json
{"type":"sendMessage","chatId":1,"body":"see you at 8"}
```

You should see `SUCCESS` with `"messageId":1`. Terminal 1 logs
`message 1 from alice: pushed to [], not online [bob]`. Quit alice with `Ctrl+C`.

2. Bob's inbox row is waiting:

```bash
docker compose exec postgres psql -U lab -c "select * from inbox_entry"
```

You should see one row: `bob | 1 | ...`.

3. Bob comes online:

```bash
java client/ChatClient.java bob
```

You should see:

```
<- {"type":"chatUpdate","chatId":1,"name":"trip","participants":["alice","bob"]}
<- {"type":"newMessage","chatId":1,"messageId":1,"senderId":"alice","body":"see you at 8","createdAt":"..."}
```

Terminal 1 logs `bob connected (online: 1, pushed from inbox: 1)`. Step 3 lost this message.

4. Quit bob with `Ctrl+C` **without** acking, and connect again:

```bash
java client/ChatClient.java bob
```

The same `newMessage` comes again: pushed is not delivered. Now ack it:

```json
{"type":"ack","messageId":1}
```

5. Quit bob, connect once more:

```bash
java client/ChatClient.java bob
```

You should see only the `chatUpdate`. Terminal 1: `pushed from inbox: 0`. Quit bob.

### Part B: option B, the cursor

**Terminal 1.** `Ctrl+C`, then start fresh in cursor mode. In Terminal 2:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1:**

```bash
DELIVERY=cursor ./mvnw spring-boot:run
```

**Terminal 2.** As alice, create the chat and send three messages, `one`, `two`, `three`:

```bash
java client/ChatClient.java alice
```

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

```json
{"type":"sendMessage","chatId":1,"body":"one"}
```

(and the same with `two` and `three`). Quit alice. Connect as bob:

```bash
java client/ChatClient.java bob
```

You should see only the `chatUpdate`: nothing is pushed until bob asks. Ask from the start:

```json
{"type":"sync","chatId":1,"afterSeq":0}
```

You should see three `newMessage`, ending with `"seq":1`, `"seq":2`, `"seq":3`. Now pretend bob
had 1 and 2:

```json
{"type":"sync","chatId":1,"afterSeq":2}
```

You should see only `"body":"three",...,"seq":3`. Quit bob.

### Part C: the load test, all three modes

Always wipe the database when you switch modes: each mode records only what it needs, so it
cannot find messages that another mode stored for offline users.

For each mode: in Terminal 1 stop the app (`Ctrl+C`); in Terminal 2 wipe the database; in
Terminal 1 start the app with that mode; in Terminal 2 run k6 with the same `MODE`.

Terminal 2:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

Terminal 1 (one of these):

```bash
DELIVERY=naive ./mvnw spring-boot:run
```

```bash
DELIVERY=inbox ./mvnw spring-boot:run
```

```bash
DELIVERY=cursor ./mvnw spring-boot:run
```

Terminal 2, with `MODE` the same as `DELIVERY` (here `inbox`):

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e MODE=inbox grafana/k6 run - < load/offline.js
```

About 20 s. With `inbox` or `cursor` you should see (counts vary):

```
catchup_ms............: avg=3.81ms   p(50)=2ms    p(95)=15ms    p(99)=21ms    max=31ms
delivery_ms...........: avg=508.06ms p(50)=26ms   p(95)=1.8s    p(99)=1.99s   max=2.03s
msgs_duplicate........: 18
msgs_received.........: 4000
msgs_stored...........: 4000
reconnects............: 370
```

`msgs_received` = `msgs_stored`: nothing lost. With `naive` you see about 2000 received.
Add `-e OFF_MS=6000` (75 % offline) or `-e OFF_MS=0` (nobody offline) for the other rows.

Then count the row writes (Postgres counters can lag a second):

```bash
docker compose exec postgres psql -U lab -c "select relname, n_tup_ins, n_tup_upd, n_tup_del from pg_stat_user_tables where relname in ('chat','message','inbox_entry') order by relname"
```

After 3 runs (0, 2000, 6000) in `inbox` mode you should see `inbox_entry` about 12000
inserts and 12000 deletes; in `cursor` mode `chat` about 12000 updates and no inbox rows.

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| `"reason":"sync needs DELIVERY=cursor"` | The app runs in inbox mode | Restart Terminal 1 with `DELIVERY=cursor` |
| k6 `msgs_received` about 2000 with `MODE=inbox` | The app runs with `DELIVERY=naive`, or `MODE` does not match | Same value in both places |
| `"chat not found"` | The database was not empty | Use the `chatId` from your `createChat` reply |
| Bob gets nothing on connect in Part A | The app is in cursor or naive mode | Restart with plain `./mvnw spring-boot:run` |

## Numbers

k6 `load/offline.js`, MacBook, everything on one laptop. 100 senders online, 100 recipients
flaky, 40 messages each, 4000 stored per run; at the end every recipient is online for 3 s.
Catch-up = connect -> a message sent before the connect arrives. Fresh database per mode.

| Mode | Offline | Stored | Received | Lost | Dupes | Reconnects | Catch-up p95 | Delivery p95 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| naive | 0 % | 4000 | 4000 | 0 | 0 | 0 | - | 19 ms |
| naive | 50 % | 4000 | 2051 | 1949 | 0 | 385 | - | 16 ms |
| naive | 75 % | 4000 | 1015 | 2985 | 0 | 185 | - | 28 ms |
| inbox | 0 % | 4000 | 4000 | 0 | 0 | 0 | - | 41 ms |
| inbox | 50 % | 4000 | 4000 | 0 | 18 | 370 | 15 ms | 1.8 s |
| inbox | 75 % | 4000 | 4000 | 0 | 14 | 190 | 10 ms | 5.65 s |
| cursor | 0 % | 4000 | 4000 | 0 | 0 | 0 | - | 29 ms |
| cursor | 50 % | 4000 | 4000 | 0 | 8 | 371 | 10 ms | 1.81 s |
| cursor | 75 % | 4000 | 4000 | 0 | 7 | 185 | 12 ms | 5.61 s |

Delivery p95 with recipients offline is mostly the time they were away (2 s, 6 s), not server
work. Catch-up after a reconnect is about 10-15 ms in both fixes.

Online users only (`OFF_MS=0`), 3 runs per mode after a fresh start. Run 1 is JVM warm-up:

| Mode | p95 run 1 | p95 run 2 | p95 run 3 |
| --- | --- | --- | --- |
| naive | 32 ms | 16 ms | 15 ms |
| inbox | 40 ms | 29 ms | 21 ms |
| cursor | 33 ms | 16 ms | 14 ms |

Writes for 12000 messages (3 runs), from `pg_stat_user_tables`:

| Mode | message inserts | inbox inserts | inbox deletes | chat updates | Row writes per 1:1 message | Client -> server per message |
| --- | --- | --- | --- | --- | --- | --- |
| naive | 12000 | 0 | 0 | 0 | 1 | 0 |
| inbox | 12000 | 12000 | ~12000 (0 rows left) | 0 | 3 | 1 `ack` |
| cursor | 12000 | 0 | 0 | 12000 | 2 | 1 `sync` per chat per reconnect |

For a 100-person group: inbox = 1 + 99 + 99 = 199 row writes per message; cursor = 2.

## Quiz (multiple choice)

### Q1. With option A, why does the server delete the inbox row when the client sends `ack`, and not right after it pushes `newMessage`?

- A) Deleting right after the push would be slower.
- B) A push only means "written to a socket". The socket may be dead or the app may close
  before showing it. Only the client's `ack` proves it arrived.
- C) Postgres cannot delete a row in the same transaction as the insert.
- D) The `ack` carries the message body, which the server needs.

<details><summary>Answer</summary>

**B.** Part A step 4 shows it: bob got the push, quit without `ack`, and got it again. If the
server had deleted on push, that message would be lost.

- A is wrong: it is one delete either way; the point is *when*.
- C is wrong: the insert is in the send transaction; the delete comes much later anyway.
- D is wrong: `ack` carries only `messageId`.
</details>

### Q2. Option B. Bob has received seq 1, 2 and 4 of a chat (3 is still on its way) when his phone loses the network. On reconnect, which `afterSeq` must his client send?

- A) 4, the highest seq it has.
- B) 3, because 4 - 1.
- C) 2, the highest seq with no gap below it.
- D) 0, always start from the beginning to be safe.

<details><summary>Answer</summary>

**C.** The cursor is the highest *contiguous* seq. `afterSeq=2` gets 3 and 4 again; the client
drops 4 as a duplicate by message id. That is why the k6 client keeps `above` next to `cursor`.

- A is wrong: `afterSeq=4` would skip #3 forever. Lost.
- B is wrong: the client does not know it has 3; it never arrived.
- D is wrong: correct, but it pushes the whole chat history on every reconnect.
</details>

### Q3. In our runs option B was faster and wrote fewer rows. Why is option A still the default (ADR-0003)?

- A) B loses messages under load.
- B) The server always knows what each user still lacks, so later steps can rely on "safe
  until the inbox row is gone" (pub/sub in step 5, devices in step 8), and the inbox empties as
  clients ack.
- C) B needs Redis.
- D) A writes fewer rows for big groups.

<details><summary>Answer</summary>

**B.** With B the server never learns who has what, so it cannot delete early, and the
client carries a cursor per chat. With A, delivery state lives on the server.

- A is wrong: B lost 0 of 4000 at 50 % and 75 % offline.
- C is wrong: B uses a Postgres row as the counter (Redis `INCR` comes in step 7).
- D is wrong: the opposite. A writes about 199 rows per message to a 100-person group; B writes 2.
</details>

## What surprised us

- Both fixes were simple and both lost 0 messages. The difference is cost and who keeps the
  state: the server (A) or the client (B).
- Duplicates showed up (7-18 per run) exactly as the design said: registering the socket
  before reading the inbox means a message can arrive live and from the inbox.
- B's counter row lock is what makes "after #N" safe: the next sender in the chat waits for
  our commit. A counter that could hand out 8 before 7 is committed would let a fast reader
  skip 7. The 10 senders x 10 messages test checks seq is exactly 1..100.

## What to understand

1. **The fix is memory on the server side of "who still needs what".** A: one row per recipient,
   deleted on `ack`. B: a gapless number per chat; the client remembers where it is.
2. **Pushed is not delivered.** Without an `ack` (A) or a contiguous cursor (B), a dropped
   connection loses what was pushed. Duplicates are the price, and clients drop them by id.
3. **Measure the cost.** Both kept the invariant (0 lost). A: 3 row writes per 1:1 message and
   +5-13 ms p95 online; B: 2 writes and a smarter client. We keep A as the default (ADR-0003).
