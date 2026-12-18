# 03: API

The smallest interface that meets the functional requirements. Later steps may change it (say
which step and why).

## Why a WebSocket, not REST

Messages flow both ways, often and at any time: the server must push to the client without
being asked. So, like the source, the client opens **one WebSocket** when the app starts and
both sides send small JSON **commands** over it. (A custom protocol over TLS/TCP would also
work; WebSocket is simpler to try.)

Connection: `GET /ws?userId=alice` upgraded to a WebSocket. No login: the query parameter *is*
the user (lab only).

Every command is a JSON object with a `type`. Every command the server pushes gets an `ack`
back from the client: that ack is what tells the server "delivered", not just "pushed".

## Client -> server

| Command | Body | Server replies | Requirement |
| --- | --- | --- | --- |
| `createChat` | `{"participants": ["bob","carol"], "name": "trip"}` | `{"chatId": 7}` | FR1 |
| `sendMessage` | `{"chatId": 7, "body": "hi"}` | `{"status": "SUCCESS", "messageId": 42}` or `{"status": "FAILURE", "reason": "..."}` | FR2 |
| `ack` | `{"messageId": 42}` | nothing | FR3 (step 4) |

`SUCCESS` means **stored** (see `02-core-entities.md`), not "everyone has it".

## Server -> client

| Command | Body | Client replies | Requirement |
| --- | --- | --- | --- |
| `newMessage` | `{"chatId": 7, "messageId": 42, "senderId": "alice", "body": "hi", "createdAt": "..."}` | `ack` (from step 4) | FR2, FR3 |
| `chatUpdate` | `{"chatId": 7, "name": "trip", "participants": [...]}` | `ack` (from step 4) | FR1 |

On connect, the server first pushes everything still waiting for this user (step 4), then live
messages.

## Changes planned by later steps

| Step | Change | Why |
| --- | --- | --- |
| 4 | Add `ack`; option B adds `sync {"afterSeq": N}` instead | Know what was really delivered |
| 6 | Add `ping` / `pong` | Find dead connections in seconds |
| 7 | `ping` carries the user's latest sequence number | Find messages pub/sub dropped |
| 8 | `GET /ws?userId=alice&clientId=phone` | One user, several devices |
| 9 | Add `getLastSeen` / `lastSeen` | Last seen |

Not built (source only): `modifyChatParticipants` (add / remove a user), and
`getAttachmentTarget` (returns a pre-signed upload URL for media).

## Errors

| Where | When |
| --- | --- |
| Handshake 400 | `userId` missing |
| `FAILURE` "chat not found" | `chatId` does not exist |
| `FAILURE` "not a participant" | sender is not in the chat |
| `FAILURE` "too many participants" | more than 100 |
| Socket closed by server | bad JSON, or (step 6) no `pong` in time |
