# 04: High-level design

Built one functional requirement at a time, simplest thing that works. The source first
assumes **one chat server** on purpose: get the mechanics right on one node, then scale out in
the deep dives.

## 1. Start a chat (FR1)

Client -> (L4 load balancer) -> Chat Server -> database

1. Client sends `createChat`.
2. Server writes one Chat row and one ChatParticipant row per user, in one transaction.
3. Server returns `chatId`.

Access paths: chat by id; participants by chat; chats by user. The source uses DynamoDB with a
secondary index for the last one; we use a Postgres primary key plus an index.

Side note from the source: an L4 load balancer is enough. WebSockets are long-lived TCP
connections and we need no path or header routing, which is what L7 adds.

## 2. Send and receive (FR2)

Client A -> Chat Server -> (in-memory map userId -> WebSocket) -> Client B

1. When a client connects, the server puts `userId -> socket` in a hash map in memory.
2. Client A sends `sendMessage`.
3. Server looks up the chat's participants.
4. For each one, find their socket in the map and push `newMessage`.

Strong assumptions: everyone is online and on the same server. **This is the naive app (step
2).** It works in a demo and loses messages the moment someone is offline (step 3).

## 3. Offline delivery (FR3)

Add an **inbox** per user: the list of messages not yet delivered to them.

Send:

1. Server looks up participants.
2. In one transaction: write the Message row and one InboxEntry per recipient. (= stored)
3. Return `SUCCESS` with `messageId` to the sender.
4. Push `newMessage` to each recipient who is connected.
5. Recipient's client sends `ack`; server deletes that InboxEntry. (= delivered)

Reconnect:

1. Register the socket in the map first, so new messages are pushed live while we read.
2. Read the user's inbox entries, load those messages, push them (a message may come twice;
   clients drop duplicates by message id).
3. Each `ack` deletes its inbox entry.

Lab (step 4): built as described, plus a `chatUpdate` per chat on connect. Option B (a
sequence number per chat and a client cursor) is built next to it for comparison; see
`05-deep-dives.md` section 1 and ADR-0003.

Old inbox entries and messages expire after 30 days (TTL in the source; a scheduled delete for
us).

Write cost from the source: about 40K messages/s, mostly 1:1, so one message row + one inbox
row each, about 100K writes/s with groups. Fine for a store partitioned by user.

## 4. Media (FR4 in the source, notes only for us)

Three options in the source:

| Option | Idea | Problem |
| --- | --- | --- |
| Bad | Upload over the WebSocket, store bytes in the database | Databases are poor at big blobs; chat servers waste bandwidth |
| Good | Chat server receives the file and puts it in blob storage (30-day TTL); readers fetch with a pre-signed URL | Chat server still forwards every byte |
| Great | Client asks for a pre-signed upload URL, uploads straight to blob storage, then sends the URL in the message | Expiring media after everyone downloaded it is still open |

A CDN helps little: a chat has at most 100 readers.

## Final design (after the deep dives)

```mermaid
flowchart LR
  C[Clients<br/>max 3 per user] -- WebSocket --> LB[L4 load balancer]
  LB --> CS1[Chat Server 1]
  LB --> CS2[Chat Server N]
  CS1 <-- subscribe / publish<br/>per userId --> PS[(Redis Pub/Sub<br/>sharded by userId)]
  CS2 <--> PS
  CS1 --> DB[(Database<br/>Chat, ChatParticipant,<br/>Message, Inbox per client,<br/>Clients, LastSeen)]
  CS2 --> DB
  C -- pre-signed URL --> BS[(Blob storage<br/>30-day TTL)]
  SEQ[(Redis INCR<br/>sequence per user)] --- CS1
```

Send path in the final design: write Message + Inbox (durable) -> return SUCCESS -> publish to
pub/sub (best effort) -> the server holding the recipient pushes it -> client acks -> delete
inbox entry. Heartbeats find dead sockets; a sequence number in the heartbeat finds messages
pub/sub dropped.

## What the lab actually runs

One app process with one package per service, plus Postgres and Redis. Step 5 runs two app
instances to show cross-server delivery. Blob storage, CDN, load balancer and ZooKeeper stay
as notes. See the stack table in `/CLAUDE.md`.
