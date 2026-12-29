# Step 08: Several devices per user

**In the source:** Step 8 is a deep dive. In the PDF it's Deep Dive 2: "What do we do to handle multiple
clients for a given user?"
**Design link:** `docs/design/05-deep-dives.md` section 6, `03-api.md` (`clientId`, `removeClient`), ADR-0006
**Idea in one sentence:** the phone's `ack` says nothing about the laptop, so every device gets its
own inbox.

## What we built

- `V3__clients.sql`: a `client` table (which devices does bob have?), and `client_id` in
  `inbox_entry`: one row per message *per device*, deleted by that device's `ack`.
- Connect with `/ws?userId=bob&clientId=phone`. A new id is added to the table; without one it is
  `main`. At most 3 per user; a 4th is refused (close code 1008).
- `removeClient`: forget a lost phone, so that nothing is stored for it any more. What it never got
  goes to the device that removes it.
- The sender's other devices get the message too. Pub/Sub is unchanged, one channel per user: each
  push goes to all the user's devices, also to the one that sent it, which drops it by message id.
- `load/devices.js`: two devices per user, the laptops are off while the phones talk.
- `SeveralDevicesTest`: each device gets everything, the sender's too; the limit holds when 12 new
  devices come at once; a removed phone hands over what it never got, and cannot remove the laptop.

Not here: history for a new device (it gets messages from the moment it is added), forgetting a
device by itself after 30 days, and closing the socket of a device that you remove while it is
online. Ids are not URL-decoded, so use simple ones: `my%20phone` is stored just like that, and
`removeClient` with `my phone` does not find it.

## How to run it

Terminal 1 = the app. Terminal 2 = alice, k6, the rest. Terminal 3 = the other side. All in the
`whatsapp-lab` folder, on the branch `step-08-several-devices`.

### 0. Once, before you start

**Terminal 2.** Go to the branch:

```bash
git checkout step-08-several-devices
```

Start Postgres and Redis with an empty database:

```bash
docker compose down -v
```

```bash
docker compose up -d
```

**Terminal 1.** Start the app. It stays on for all the parts:

```bash
./mvnw spring-boot:run
```

### Part A: the problem

Two devices without an id of their own share one inbox, as in step 4. **Terminal 3.** This is
bob's phone:

```bash
java client/ChatClient.java bob
```

**Terminal 2.** Alice:

```bash
java client/ChatClient.java alice
```

```json
{"type":"createChat","participants":["bob"],"name":"trip"}
```

```json
{"type":"sendMessage","chatId":1,"body":"one"}
```

**Terminal 3.** Bob's phone shows the message. Say that you have it:

```json
{"type":"ack","messageId":1}
```

Quit with `Ctrl+C`. Now bob opens his laptop, which was off:

```bash
java client/ChatClient.java bob
```

You should see only the chat, and no message. The phone acked it, so it is gone from the inbox:

```
<- {"type":"chatUpdate","chatId":1,"name":"trip","participants":["alice","bob"]}
<- {"type":"synced","userSeq":1}
```

Quit bob and alice.

### Part B: the fix

Carol gives each device a name. **Terminal 3.** Her laptop says hello once, so that the server
knows it. Quit it when you see `synced`:

```bash
java client/ChatClient.java carol/laptop
```

Then her phone, and leave it open:

```bash
java client/ChatClient.java carol/phone
```

**Terminal 2.** Alice, on her phone:

```bash
java client/ChatClient.java alice/phone
```

```json
{"type":"createChat","participants":["carol"],"name":"trip"}
```

```json
{"type":"sendMessage","chatId":2,"body":"two"}
```

**Terminal 3.** Carol's phone shows it. Ack it, quit the phone, and open the laptop:

```json
{"type":"ack","messageId":2}
```

```bash
java client/ChatClient.java carol/laptop
```

This time it is there:

```
<- {"type":"newMessage","chatId":2,"messageId":2,"senderId":"alice","body":"two","createdAt":"..."}
```

Terminal 1 logs `carol/laptop connected (online: 2, pushed from inbox: 1)`. Quit the laptop.

### Part C: a lost phone

**Terminal 2.** Alice sends one more, while all of carol's devices are off:

```json
{"type":"sendMessage","chatId":2,"body":"three"}
```

**Terminal 3.** Carol gets a tablet. That is her third device. Quit it when you see `synced`:

```bash
java client/ChatClient.java carol/tablet
```

A fourth one is refused, with `closed by server: 1008 too many clients, remove one first`:

```bash
java client/ChatClient.java carol/watch
```

She lost the phone, so remove it from the laptop:

```bash
java client/ChatClient.java carol/laptop
```

```json
{"type":"removeClient","clientId":"phone"}
```

You should see `{"type":"removeClient","status":"SUCCESS"}`, and then the laptop's inbox again,
which now also holds what the phone never got. (`three` comes twice: the laptop had it already, and
you did not ack it.) Quit the laptop. `carol/watch` can connect now.

Quit alice too.

### Part D: the load test

**Terminal 2.** Both devices share an id:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e DEVICES=shared grafana/k6 run - < load/devices.js
```

About 25 s. The laptops get nothing, so k6 does not even print a line for them:

```
got_bob_phone.........: 2000
msgs_stored...........: 2000
```

Every device has its own id:

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e DEVICES=own grafana/k6 run - < load/devices.js
```

```
got_alice_laptop......: 2000
got_bob_laptop........: 2000
got_bob_phone.........: 2000
msgs_stored...........: 2000
```

### When you are done

Terminal 1: `Ctrl+C`. Then, in Terminal 2:

```bash
docker compose down -v
```

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |
| Carol's laptop does not get the message in Part B | It did not say hello before alice sent. A new device gets only what is stored after it was added | Connect it once first, then send again |
| `1008 too many clients` for a device you know | The id is spelled differently, so it is a new one | Use the same id, or `removeClient` |
| `"client not found"` | That id was never connected, or is removed already | Check the spelling |
| `"chat not found"` | The database was not empty | Use the `chatId` from your `createChat` reply |

## Numbers

k6 `load/devices.js`, MacBook, 50 pairs, 2 devices each, 2000 messages per run, 3 runs each. The
laptops are off while the phones talk, and come back at the end.

| Devices | Stored | Bob's phone | Bob's laptop | Alice's laptop | Inbox rows per message | send p95 |
| --- | --- | --- | --- | --- | --- | --- |
| share one id | 6000 | 6000 | 0 | 0 | 1 | 30-39 ms |
| own id each | 6000 | 6000 | 6000 | 6000 | 3 | 30-33 ms |

Three times the inbox rows, and no slower that we can measure: it is still one `insert`, with more
rows. At scale those rows are the real price, and the reason for the limit of 3.

The earlier load tests still lose nothing: `offline.js` 4000 of 4000, `two-servers.js` 4000 of 4000
live, `dropped.js` 4000 of 4000, back after 4.9 s on average.

## Quiz (multiple choice)

### Q1. Bob's phone and laptop share one inbox. The phone is online, the laptop is off. Which messages does the laptop miss?

- A) None. It gets them on connect.
- B) All that the phone acked. The row is deleted, and nobody remembers the laptop.
- C) Only those that Pub/Sub dropped.
- D) Only those from groups.

<details><summary>Answer</summary>

**B.** A row means "not delivered to bob yet". One `ack` from any device deletes it. In our run the
laptops got 0 of 6000.

- A is wrong: on connect it reads the inbox, and the phone has emptied it.
- C is wrong: nothing was dropped. The phone got everything and said so.
- D is wrong: the size of the chat does not matter.
</details>

### Q2. Alice writes to bob from her phone. Alice has 3 devices, bob has 2. How many inbox rows?

- A) 1, for bob.
- B) 2, bob's devices.
- C) 4: bob's 2, and alice's 2 other devices.
- D) 5, everybody's.

<details><summary>Answer</summary>

**C.** Every device that does not have the message yet: all of bob's, and alice's laptop and
tablet.

- A is wrong: that is step 4, one row per user.
- B is wrong: alice's laptop would show a chat with only bob's half of it.
- D is wrong: the phone that sent it has it already.
</details>

### Q3. Bob was added to a chat but has never connected, so he has no device. Alice sends him a message. What must the server do?

- A) Write one row that belongs to bob but to no device yet. His first device takes it.
- B) Write no row. There is no device to write it for.
- C) Answer FAILURE.
- D) Write 3 rows, for the 3 devices he may get.

<details><summary>Answer</summary>

**A.** Alice gets SUCCESS, so the message must not be lost.

- B is wrong: "one row per device" with zero devices is zero rows. The message would be lost, and
  nothing would look wrong.
- C is wrong: alice cannot know, or change, that bob did not open the app yet.
- D is wrong: we do not know their ids, and rows for devices that never come stay for ever.
</details>

## What surprised us

- "One row per device" quietly breaks for a user without a device: zero rows, message lost, no
  error. The source does not mention it.
- Removing a lost phone can lose messages too. If it was bob's only device when they came, nobody
  else has them. So they move to the device that removes it.
- Pub/Sub needed no change at all, as the source says: one channel per user, and the server hands
  the push to every device it holds.
- The counter of step 7 stays one per user. For that, the sending device gets its own message back
  and counts it; if it did not, its number would be wrong after every message it sends.
- Option B of step 4 (`DELIVERY=cursor`) gets several devices for free: every device keeps its own
  cursor, so the server need not know how many there are. That is a real point for option B that
  did not show in step 4's numbers.
- A device that you remove while it is online stays connected and still gets live pushes. It has no
  inbox any more, and on its next connect it counts as a new device. There is no login in this lab,
  so nothing can stop it. It may not remove other devices, though: their messages would move to a
  device that is not on the list, and wait there for nobody.
- Closing a socket does not stop what is already on its way. A refused 4th device could still send:
  the message was stored, but it never saw SUCCESS. So we ignore commands on a closed socket.

## In a real product

One known gap, left open on purpose to keep the lab's SQL simple. `saveMessage` and `removeClient`
do not wait for each other:

1. Alice sends. `saveMessage` sees only bob's phone and writes its inbox row, not committed yet.
2. In those few ms bob's new laptop connects and removes the phone. The handover does not see the
   row, so it moves nothing.
3. `saveMessage` commits and alice gets SUCCESS. The row belongs to a phone that is gone.

The live push usually still brings the message to the laptop. If that push is dropped too, `sync`
does not find it: a stored message is lost, against our invariant. If the laptop was known before
alice sent, it has its own row, and only a useless row stays behind.

The fix is to lock the clients while we write their rows, in `saveMessage`:

```sql
with c as materialized (
    select user_id, client_id from client
    where user_id in (select user_id from chat_participant where chat_id = ?)
    order by user_id, client_id
    for key share)              -- nobody can delete these until we commit
insert into inbox_entry (user_id, client_id, message_id)
select p.user_id, coalesce(c.client_id, ''), ?
from chat_participant p left join c on c.user_id = p.user_id
where p.chat_id = ? and (p.user_id <> ? or c.client_id <> ?)
```

`removeClient` then waits for the messages being written, and hands their rows over too. Senders do
not block each other: many can hold a `key share` lock at once. We tried it with a test that forces
this timing: it fails without the lock and passes with it. We did not measure what it costs.

## What to understand

1. **Delivery is per device, not per person.** "Bob has it" is not one fact but one per device, so
   it needs one row per device.
2. **The sender is a recipient too.** All of alice's other devices need what her phone wrote.
3. **More copies, so set a limit.** Rows and pushes grow with the number of devices. Three per user
   and a way to remove one keep that under control.
