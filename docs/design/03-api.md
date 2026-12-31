# 03: API

The smallest interface that meets the functional requirements. Later steps may change it (say
which step and why).

## Why a WebSocket, not REST

Messages flow both ways, often and at any time: the server must push to the client without
being asked. So, like the source, the client opens **one WebSocket** when the app starts and
both sides send small JSON **commands** over it. (A custom protocol over TLS/TCP would also
work; WebSocket is simpler to try.)

Connection: `GET /ws?userId=alice&clientId=phone` upgraded to a WebSocket. No login: the query
parameters *are* the user and the device (lab only). Without `clientId` it is `main` (step 8).
Ids are percent-encoded: `bob#1` is sent as `bob%231`.

Every command is a JSON object with a `type`. Every command the server pushes gets an `ack`
back from the client: that ack is what tells the server "delivered", not just "pushed".

## Client -> server

| Command | Body | Server replies | Requirement |
| --- | --- | --- | --- |
| `createChat` | `{"participants": ["bob","carol"], "name": "trip"}` | `{"status": "SUCCESS", "chatId": 7}` or `{"status": "FAILURE", "reason": "..."}` | FR1 |
| `sendMessage` | `{"chatId": 7, "body": "hi"}` | `{"status": "SUCCESS", "messageId": 42}` or `{"status": "FAILURE", "reason": "..."}` | FR2 |
| `ack` | `{"messageId": 42}` | nothing | FR3 (step 4, option A; ignored otherwise) |
| `sync` (option A) | `{}` | the inbox again as `newMessage`s, then `synced` | a push was dropped (step 7) |
| `sync` (option B) | `{"chatId": 7, "afterSeq": 3}` | `newMessage` for each message with `seq` > 3, in order | FR3 (step 4) |
| `pong` | `{}` | nothing | answers `ping` (step 6) |
| `removeClient` | `{"clientId": "phone"}` | `{"status": "SUCCESS"}`, then the inbox as for `sync`; or `FAILURE` | a lost device (step 8, option A) |
| `getLastSeen` | `{"targetUserId": "bob"}` | `{"status": "SUCCESS", "targetUserId": "bob", "lastSeen": "ONLINE"}`, or a time, or `null` (never seen) | last seen (step 9) |

`SUCCESS` means **stored** (see `02-core-entities.md`), not "everyone has it".

A reply carries the `type` of the command it answers, e.g.
`{"type": "sendMessage", "status": "SUCCESS", "messageId": 42}`, so the client can tell replies
from pushes. The creator is in the chat too: `participants` lists the others (step 2).

## Server -> client

| Command | Body | Client replies | Requirement |
| --- | --- | --- | --- |
| `newMessage` | `{"chatId": 7, "messageId": 42, "senderId": "alice", "body": "hi", "createdAt": "..."}` (+ `"seq": 4` with option B; + `"userSeq": 17` on a live push with option A, step 7) | `ack` (option A) | FR2, FR3 |
| `chatUpdate` | `{"chatId": 7, "name": "trip", "participants": [...]}` | nothing | FR1 |
| `ping` | `{"userSeq": 17}` | `pong` within 5 s, or the server closes the socket (4500 "no pong"); `sync` if the client's own count is not 17 | find dead connections (step 6), dropped pushes (step 7) |
| `synced` | `{"userSeq": 17}` | nothing | option A: the inbox was just pushed, the client has everything up to 17 (step 7) |

From step 8, `newMessage` and `chatUpdate` go to every client of every participant, also to the client
that sent the command. It drops them by message id or chat id.

`chatUpdate` is best effort, not stored in the inbox: on connect the server sends one
`chatUpdate` per chat the user is in, read from `chat_participant`. So a user who was offline
when a chat was created still learns about it.

On connect, in this order (step 4):

0. Remember the client if it is new (step 8, option A); refuse a 4th one.
1. Register the socket (from step 5: subscribe to the user's pub/sub channel).
2. Send `chatUpdate` for each of the user's chats.
3. Read the inbox and push everything still waiting (option A). With option B the client
   sends one `sync` per `chatUpdate` instead.

Registering first closes a gap: a message stored while we read the inbox is pushed live
instead of waiting for the next reconnect. After the inbox comes `synced` (step 7). The client's
own count = the last `synced` number + the live messages with a higher `userSeq` since. A live
`userSeq` that is not higher means that the counter restarted: `sync`. `userSeq`
is left out when Redis did not answer, and in the `ping` to an older socket of the same user; the client then compares nothing. The price is that a message can come twice (live and
from the inbox); clients drop duplicates by message id.

## Changes planned by later steps

| Step | Change | Why |
| --- | --- | --- |
| 4 | Add `ack`; option B adds `sync {"chatId": 7, "afterSeq": N}` instead (one per chat) | Know what was really delivered |
| 6 | Add `ping` / `pong` | Find dead connections in seconds |
| 7 | `ping` and `newMessage` carry `userSeq`; `synced`; `sync` for option A | Find messages pub/sub dropped |
| 8 | `GET /ws?userId=alice&clientId=phone` | One user, several devices |
| 9 | Add `getLastSeen` | Last seen |

Not built (source only): `modifyChatParticipants` (add / remove a user), and
`getAttachmentTarget` (returns a pre-signed upload URL for media).

## Errors

| Where | When |
| --- | --- |
| Handshake 400 | `userId` missing |
| `FAILURE` "chat not found" | `chatId` does not exist |
| `FAILURE` "not a participant" | sender is not in the chat |
| `FAILURE` "too many participants" | more than 100 |
| `FAILURE` "client not found", "cannot remove the client you are using", "this client was removed" | `removeClient` (step 8) |
| `FAILURE` "targetUserId missing" | `getLastSeen` (step 9) |
| Socket closed by server | bad JSON, (step 6) no `pong` in time, or (step 8) a 4th client, code 1008 |
