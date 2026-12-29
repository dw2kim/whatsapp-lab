# Step 05: Two servers: break it, then fix with Redis Pub/Sub

**In the source:** Step 5 is a deep dive. In the PDF it's Deep Dive 1: "How can we handle billions of
simultaneous users?"
**Design link:** `docs/design/05-deep-dives.md` section 3, ADR-0004
**Idea in one sentence:** a server can only push to its own sockets, so with two servers it needs
a way to reach the one that holds bob: publish to bob's channel, and whoever has him listens.

This is the source's deep dive on many chat servers. It lists four options; we run the naive one
and Redis Pub/Sub. Kafka and consistent hashing stay notes.

## What we built

- `Router`: how a push finds the server that holds the user. `ROUTE=pubsub|local` picks one.
- `LocalRouter` (`local`): this server's own sockets only. This is steps 2-4, and the break.
- `PubSubRouter` (`pubsub`, the default): one Redis channel per user, `user:bob`.
  - Bob connects: his server subscribes, waits for Redis to confirm, *then* reads his inbox.
    So nothing falls between the two.
  - Alice sends: store -> SUCCESS -> `PUBLISH user:bob`. Bob's server gets it and pushes.
  - Bob's socket closes: unsubscribe, unless he is already back on a newer socket.
- `load/two-servers.js`: 100 pairs, every user picks a server at random. Counts **live** (arrived
  while connected), **late** (only after a reconnect) and **lost** (never).
- `TwoServersTest`: two real app instances. Local misses bob, pub/sub reaches him, an old socket
  closing does not cut off the new one, and with Redis frozen messages are late, not lost.

Not here: a load balancer (the client picks a port), several devices per user (step 8).

## How to run it

Terminal 1 = server 1 (port 8080). Terminal 2 = alice, k6, the rest. Terminal 3 = server 2
(port 8081). Terminal 4 = bob. All in the `whatsapp-lab` folder.

### 0. Once, before you start

Stop any app that is still running (`Ctrl+C` in its terminal).

**Terminal 2.** Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-05-two-servers-pubsub
```

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

### Part A: the break, two servers that do not know each other

**Terminal 1.** Server 1:

```bash
ROUTE=local ./mvnw spring-boot:run
```

Wait for `Started LabApplication`. Then **Terminal 3.** Server 2:

```bash
ROUTE=local PORT=8081 ./mvnw spring-boot:run
```

Wait for `Started LabApplication` again.

**Terminal 4.** Bob connects to server 2:

```bash
java client/ChatClient.java bob ws://localhost:8081
```

**Terminal 2.** Alice connects to server 1:

```bash
java client/ChatClient.java alice ws://localhost:8080
```

As alice, create the chat and send:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

```json
{"type":"sendMessage","chatId":1,"body":"are you there?"}
```

Alice sees `SUCCESS`. Bob, who is connected, sees **nothing**. Terminal 1 logs:

```
message 1 from alice: pushed to [], not online [bob]
```

Server 1 thinks bob is offline. Now quit bob with `Ctrl+C` and connect him again (Terminal 4):

```bash
java client/ChatClient.java bob ws://localhost:8081
```

You should see the `chatUpdate`, then `"body":"are you there?"`. The step 4 inbox saved it: late,
not lost. Quit alice and bob.

### Part B: the fix, Redis Pub/Sub

Stop both servers (`Ctrl+C` in Terminals 1 and 3). **Terminal 2.** Wipe:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.** Server 1 (`pubsub` is the default):

```bash
./mvnw spring-boot:run
```

**Terminal 3.** Server 2:

```bash
PORT=8081 ./mvnw spring-boot:run
```

Connect bob (Terminal 4) and alice (Terminal 2) and send the same two commands as in Part A. Now
bob sees both right away:

```
<- {"type":"chatUpdate","chatId":1,"name":"trip","participants":["alice","bob"]}
<- {"type":"newMessage","chatId":1,"messageId":1,"senderId":"alice","body":"are you there?","createdAt":"..."}
```

Terminal 1 logs `pushed to [bob], not online []`. With pub/sub, "pushed" means at least one server
was subscribed to bob's channel.

Look at the channels while both are connected. Quit alice first, or use a new terminal:

```bash
docker compose exec redis redis-cli pubsub channels
```

You should see `user:bob`, `keep-open`, and `user:alice` if she is still connected. (`keep-open`
is ours: it keeps the subscription connection open when nobody is online.) Quit alice and bob.

### Part C: the load test

Both servers from Part B still run. **Terminal 2:**

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e BASE_URL_2=http://host.docker.internal:8081 grafana/k6 run - < load/two-servers.js
```

About 20 s. You should see (times vary), and no `msgs_late` line:

```
delivery_live_ms......: avg=10.88ms p(50)=11ms    p(95)=17ms    p(99)=20ms    max=28ms
msgs_live.............: 4000
msgs_stored...........: 4000
```

Now the break. Stop both servers. Restart them with `ROUTE=local`, as in Part A, and run the
same k6 command. You should see about half late:

```
msgs_late.............: 2160
msgs_live.............: 1840
msgs_stored...........: 4000
```

`live + late = stored`: nothing lost. To compare with one server, leave out
`-e BASE_URL_2=...`.

### When you are done

Terminals 1 and 3: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| `Port 8080 was already in use` | An app from an earlier step still runs | Stop it with `Ctrl+C` in its terminal |
| Bob gets the message live in Part A | Alice and bob are on the same server, or a server runs without `ROUTE=local` | Check the ports, and both start commands |
| Late messages in Part B or C | The two servers have different `ROUTE` values | Same `ROUTE` on both |
| The app does not start, `Unable to connect to Redis` | Redis is not running | `docker compose up -d` |
| `"chat not found"` | The database was not empty | Use the `chatId` from your `createChat` reply |

## Numbers

k6 `load/two-servers.js`, MacBook, everything on one laptop. 100 senders, 100 recipients, all
online; 4000 messages stored per run. Fresh database and app start per row group.

| Route | Servers | Stored | Live | Late | Lost |
| --- | --- | --- | --- | --- | --- |
| local | 1 | 4000 | 4000 | 0 | 0 |
| local | 2, run 1 | 4000 | 1840 | 2160 (54 %) | 0 |
| local | 2, run 2 | 4000 | 1560 | 2440 (61 %) | 0 |
| local | 2, run 3 | 4000 | 2000 | 2000 (50 %) | 0 |
| pubsub | 1 | 4000 | 4000 | 0 | 0 |
| pubsub | 2 (each of 3 runs) | 4000 | 4000 | 0 | 0 |

Delivery p95, live messages only (for `local` with 2 servers that is just the lucky half):

| Route | Servers | run 1 | run 2 | run 3 |
| --- | --- | --- | --- | --- |
| local | 1 | 38 ms | 29 ms | 21 ms |
| local | 2 | 32 ms | 20 ms | 30 ms |
| pubsub | 1 | 28 ms | 25 ms | 21 ms |
| pubsub | 2 | 36 ms | 17 ms | 28 ms |

The extra Redis hop does not show: runs of the same setup differ more than the setups do. On a
laptop Redis is next door; across a real network expect a few ms.

## Quiz (multiple choice)

### Q1. `ROUTE=local`, two servers. Alice is on server 1, bob is connected to server 2. Why does bob see nothing?

- A) Postgres has not copied the message to server 2 yet.
- B) Server 1 looks for bob in its own memory, does not find him, and treats him as offline.
- C) The message was lost because the inbox works only with one server.
- D) Server 2 got the message but bob's client did not `ack`.

<details><summary>Answer</summary>

**B.** The socket map lives in each process. Server 1 logs `not online [bob]`, which is true for
server 1 and wrong for the system.

- A is wrong: both servers use the same database; there is nothing to copy.
- C is wrong: the inbox is in Postgres and works for any number of servers. Bob gets the message
  when he reconnects.
- D is wrong: nothing ever told server 2 about the message.
</details>

### Q2. When bob connects, why must his server subscribe to `user:bob` first and read the inbox second?

- A) Redis needs the channel to exist before anyone can publish.
- B) The other way round, a message stored after the inbox read but published before the
  subscribe is in neither: bob waits until his next reconnect.
- C) Subscribing loads the old messages from the channel.
- D) It is faster in that order.

<details><summary>Answer</summary>

**B.** Subscribe first and the two overlap instead of leaving a gap. The price is that a message
can come twice; clients drop it by message id.

- A is wrong: publishing to a channel nobody listens to is fine; it just reaches nobody.
- C is wrong: Pub/Sub keeps nothing. Old messages come only from the inbox.
- D is wrong: the order is about not missing a message, not speed.
</details>

### Q3. Redis Pub/Sub drops a message when nobody is subscribed. Why is that acceptable here?

- A) Redis writes it to disk and sends it later.
- B) The sender gets FAILURE and sends again.
- C) It never happens in practice.
- D) The message is already in Postgres with an inbox row before we publish. Pub/Sub only makes it
  arrive sooner.

<details><summary>Answer</summary>

**D.** Order matters: store, SUCCESS, publish. A lost publish makes a message late, never lost.
`TwoServersTest.redisDownMeansLateNotLost` freezes Redis and shows it.

- A is wrong: Pub/Sub has no storage, and our Redis is memory only anyway.
- B is wrong: the sender got SUCCESS before the publish even started.
- C is wrong: it happens every time the recipient is offline.
</details>

## What surprised us

- The README said "count lost messages", but nothing was lost. Since step 4 the inbox turns this
  break from "lost" into "late". For a chat app, late until the next reconnect is still broken.
- The loss-like number again follows a simple rule: two servers at random -> about 1/2 of pairs
  are split. With 100 servers it would be 99 %.
- With Redis frozen, the sender still gets SUCCESS, but each publish then waits 1 s for its
  timeout, one recipient after the other. In a 100-person group that blocks the sender's
  next command for up to 99 s. We accept it in the lab; a real server would publish in the
  background or stop trying for a while.
- Connecting suffers more. Subscribes go one at a time, so with Redis frozen each connecting user
  waits 1 s for everyone ahead of them, before their inbox is read. We measured 10 users at once:
  the first got data after 1 s, the last after 10 s. A lock per user does not help (we tried:
  still 10 s), because Spring's Redis listener has its own lock. Late, not lost. A real server
  would subscribe without waiting in line, for example with the Lettuce client directly.
- If the subscribe fails while bob connects, he stays online without live pushes until he
  reconnects. Nobody notices. Step 7 (sequence in the heartbeat) is the fix for that.
  (Since step 9 the server tries the subscribe again every 10 s.)

## What to understand

1. **A socket lives in one server.** Adding servers adds connections, but each one only sees its
   own users. Something must carry a message from alice's server to bob's.
2. **Pub/Sub finds bob without knowing where he is.** His server subscribes to his channel, the
   sender's server publishes to it. No registry, no server-to-server calls.
3. **Store first, publish second.** Postgres makes delivery certain, Redis makes it fast. That is
   why an at-most-once Pub/Sub is good enough.
