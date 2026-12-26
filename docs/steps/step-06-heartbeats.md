# Step 06: Dead connections: heartbeats

**In the source:** Step 6 is a deep dive. In the PDF it's Deep Dive 3: "What happens if the WebSocket
connection fails?"
**Design link:** `docs/design/05-deep-dives.md` section 4, `03-api.md` (`ping`, `pong`)
**Idea in one sentence:** an open socket does not prove anyone is there, so the server asks every
10 s, and closes the socket if nothing comes back within 5 s.

## What we built

- `Heartbeats`: every 10 s send `{"type":"ping"}` to every open socket. 5 s later, close each one
  we heard nothing from since. Any command counts as a sign of life, not only `pong`.
- Closing does the rest: bob is unsubscribed from Redis, he counts as offline, and when he
  reconnects his inbox (step 4) brings what he missed.
- `HEARTBEAT=0s` turns it off, to see the problem.
- All clients now answer `ping`: `ChatClient`, the k6 scripts, the test client. One that does not
  is disconnected after at most 15 s.
- `load/heartbeats.js`: 200 users, half go silent at a random moment. Measures the time until the
  server closes them.
- `HeartbeatsTest`: a silent client is closed and catches up, an answering one stays, and an old
  socket that was replaced by a newer one is closed too. Also: a slow client with a big inbox gets
  all of it, and a socket that is already closed never replaces a live one.
- `SocketsTest`: a ping that overflows a slow client's buffer closes the socket.

Not here: the client checking that the *server* is alive (a real app reconnects if no `ping` comes
for a while), and reconnecting by itself.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, k6, the rest. Terminal 3 = bob. All in the
`whatsapp-lab` folder.

### 0. Once, before you start

**Terminal 2.** Get the branch:

```bash
git fetch origin
```

```bash
git checkout step-06-heartbeats
```

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

### Part A: the problem, no heartbeats

**Terminal 1.**

```bash
HEARTBEAT=0s ./mvnw spring-boot:run
```

Wait for `Started LabApplication`. **Terminal 3.** Connect bob:

```bash
java client/ChatClient.java bob
```

**Terminal 2.** Connect alice:

```bash
java client/ChatClient.java alice
```

1. As alice, create the chat:

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

2. **Terminal 3.** Freeze bob: press `Ctrl+Z`. You should see `suspended`. His program is stopped,
   but his socket is still open. That is our phone in a tunnel.

3. **Terminal 2.** As alice, wait as long as you like, then send:

```json
{"type":"sendMessage","chatId":1,"body":"one"}
```

Terminal 1 logs:

```
message 1 from alice: pushed to [bob], not online []
```

The server thinks bob has it. It will think so for as long as you wait.

4. **Terminal 3.** Wake bob up:

```bash
fg
```

He now prints the message. Quit bob and alice with `Ctrl+C`.

(He gets it because the same computer kept the bytes for him. A real phone that loses its network
may never get them on that socket.)

### Part B: the fix, heartbeats

**Terminal 1.** `Ctrl+C`. **Terminal 2.** Wipe:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.** Start with heartbeats (the default, 10 s):

```bash
./mvnw spring-boot:run
```

Connect bob (Terminal 3) and alice (Terminal 2), and create the chat, as in Part A. Freeze bob with
`Ctrl+Z`. Within 15 s Terminal 1 logs:

```
bob sent no pong, closing
bob disconnected (online: 1)
```

As alice, send:

```json
{"type":"sendMessage","chatId":1,"body":"two"}
```

Terminal 1 now tells the truth:

```
message 1 from alice: pushed to [], not online [bob]
```

**Terminal 3.** Wake bob up:

```bash
fg
```

You should see `closed by server: 4500 no pong`. Connect him again:

```bash
java client/ChatClient.java bob
```

You should see the `chatUpdate` and `"body":"two"`, from his inbox. Quit bob and alice.

### Part C: the load test

Terminal 1 still runs the app. **Terminal 2:**

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/heartbeats.js
```

About 45 s. You should see (times vary), and no `healthy_closed` line:

```
detect_ms.............: min=5.01s   avg=9.61s   p(50)=9.12s   p(95)=14.45s max=14.91s
silent_found..........: 100
```

Now without heartbeats. **Terminal 1:** `Ctrl+C`, then:

```bash
HEARTBEAT=0s ./mvnw spring-boot:run
```

Run the same k6 command. You should see only:

```
silent_not_found......: 100
```

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| Bob is never closed in Part B | The app runs with `HEARTBEAT=0s` | Restart Terminal 1 without it |
| `closed by server: 4500 no pong` while you did not freeze anything | An old client that does not know `ping`, or the laptop was asleep | Use the client from this branch and reconnect |
| `fg` says `no current job` | Another terminal | Type it in the terminal where you pressed `Ctrl+Z` |
| `"chat not found"` | The database was not empty | Use the `chatId` from your `createChat` reply |

## Numbers

k6 `load/heartbeats.js`, MacBook, 200 users, 100 of them go silent between 5 and 20 s after the
start. Ping every 10 s, 5 s to answer.

| Heartbeats | Silent, found | Min | Avg | p95 | Max | Healthy closed |
| --- | --- | --- | --- | --- | --- | --- |
| off (silent for 25-40 s) | 0 of 100 | - | - | - | never | 0 |
| on, run 1 | 100 of 100 | 5.01 s | 9.61 s | 14.45 s | 14.91 s | 0 |
| on, run 2 | 100 of 100 | 5.13 s | 10.35 s | 13.83 s | 14.97 s | 0 |
| on, run 3 | 100 of 100 | 5.23 s | 10.09 s | 14.83 s | 14.95 s | 0 |

With heartbeats on, the earlier load tests still lose nothing: `offline.js` 4000 of 4000,
`two-servers.js` 4000 of 4000 live, p95 30 ms.

## Quiz (multiple choice)

### Q1. Ping every 10 s, 5 s to answer. Bob goes silent right after answering a ping. When is his socket closed?

- A) After 5 s.
- B) After 10 s.
- C) After about 15 s.
- D) Right away.

<details><summary>Answer</summary>

**C.** The next ping is 10 s away, and then the server waits 5 s more. This is the worst case; if
he goes silent just before a ping it is about 5 s. Our runs: 5.01 s to 14.97 s, 10 s on average.

- A is wrong: that is the best case, silent just before a ping.
- B is wrong: at 10 s the ping only goes out; he still has 5 s to answer.
- D is wrong: silence sends no signal. That is the whole problem.
</details>

### Q2. Without heartbeats, bob is frozen and the log says `pushed to [bob]`. What does that prove?

- A) Bob has seen the message.
- B) The server wrote the bytes to a socket. Nothing about bob.
- C) Bob's client sent an `ack`.
- D) The message was removed from bob's inbox.

<details><summary>Answer</summary>

**B.** Writing to a socket fills a buffer; it succeeds with nobody reading.

- A is wrong: his program was stopped at that moment.
- C is wrong: a stopped program sends nothing.
- D is wrong: only an `ack` deletes the inbox row, so the message is safe. It is why closing the
  socket is harmless: he gets it on reconnect.
</details>

### Q3. Why not ping every second and close after one second without an answer?

- A) WebSockets allow one ping per 10 s.
- B) The inbox could not keep up.
- C) It would find dead clients faster, but cost ten times the pings, and close healthy phones on a
  slow network.
- D) It would make no difference.

<details><summary>Answer</summary>

**C.** It is a trade-off. At 200M connected users, every 10 s is already 20M pings per second. And
a phone that needs 1.5 s to answer is slow, not dead; closing it causes a reconnect, which costs
far more than a ping.

- A is wrong: there is no such limit.
- B is wrong: pings do not touch the inbox.
- D is wrong: detection would take at most 2 s instead of 15 s.
</details>

## What surprised us

- Without heartbeats nothing looks broken. No error, no warning, and the log says `pushed`. The
  server is wrong and cannot know it.
- The numbers are the arithmetic: min 5 s, max 15 s, average 10 s. Load does not matter.
- We ping *sockets*, not users. If bob reconnects before his old socket is found dead, the user map
  only knows the new one, and the old one would stay open for ever.
- Our first version closed healthy clients. While the server pushes bob's inbox it reads nothing
  from him, so it never saw his `pong`. With 6000 waiting messages and a slow client he was closed
  on every reconnect, stuck at 3744 left. Now the clock starts after the inbox is pushed, and he
  gets all 6000.
- The price: a client that freezes *during* the inbox push is not found by pings, but by Tomcat
  giving up on the write. In our one run that took about 25 s instead of 15.
- A client's commands are handled one at a time. If one is stuck for more than 5 s (step 5: Redis
  hangs, big group), the `pong` behind it waits too, and a healthy client would be closed. We did
  not test this; it follows from the code. It reconnects, so late, not lost.

## What to understand

1. **Open is not alive.** A socket closes cleanly only if somebody closes it. A tunnel, a dead
   battery or a frozen app sends nothing, and TCP alone can take minutes to notice.
2. **Interval + timeout = your worst case.** 10 s + 5 s = 15 s. Shorter means faster detection,
   more traffic, and more healthy clients closed by mistake.
3. **Closing is the repair.** It makes the server stop believing the socket, and the client
   reconnect and read its inbox. The heartbeat only decides when.
