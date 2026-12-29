# 02: Core entities

The nouns of the system, and the fields that matter for the hard parts.

| Entity | Key fields | Notes |
| --- | --- | --- |
| User | `id` | Just an id. No profile, no login. |
| Chat | `id`, `name`, `created_at` | 2 to 100 participants. 1:1 is a chat of 2. |
| ChatParticipant | `chat_id`, `user_id` | Who is in a chat. Must answer both "who is in chat X?" and "which chats is user Y in?". |
| Message | `id`, `chat_id`, `sender_id`, `body`, `created_at` | `created_at` is stamped by the server; it is the display order. |
| InboxEntry | `user_id`, `client_id`, `message_id`, `created_at` | "This message is not yet delivered to this client." Deleted when that client acks. Added in step 4 per user, per client from step 8. |
| Client | `user_id`, `client_id` | One device of a user (phone, laptop). Max 3 per user. Added in step 8. |
| LastSeen | `user_id`, `last_seen` | When the user's last connection closed. One row per user. Not read while they are online. Added in step 9. |

Delivery words (use these everywhere):

- **stored**: the message row and its inbox entries are committed. Only then does the sender
  get `SUCCESS`.
- **pushed**: the server wrote `newMessage` to a recipient's WebSocket. Pushed is not
  delivered: the socket may be dead.
- **delivered**: the recipient's client sent `ack` for that message id. Only now may the inbox
  entry be deleted.
- **lost**: stored, but some recipient never gets it. The invariant says this never happens.

## Data model (first version)

The source uses DynamoDB (Chat by id; ChatParticipant keyed by chat, with a secondary index by
user; Inbox keyed by user). We use PostgreSQL with the same access paths.

Step 2 (`V1__chat.sql`) creates:

```sql
create table chat (
  id          bigserial primary key,
  name        text not null,
  created_at  timestamptz not null default now()
);

create table chat_participant (
  chat_id  bigint not null references chat(id),
  user_id  text   not null,
  primary key (chat_id, user_id)            -- "who is in chat X?"
);
create index on chat_participant (user_id);  -- "which chats is user Y in?" (the source's GSI)

create table message (
  id          bigserial primary key,
  chat_id     bigint not null references chat(id),
  sender_id   text   not null,
  body        text   not null,
  created_at  timestamptz not null default now()
);
```

Step 4 adds the table the invariant depends on (one fix option; the other uses a cursor):

```sql
create table inbox_entry (
  user_id     text   not null,
  message_id  bigint not null references message(id),
  created_at  timestamptz not null default now(),
  primary key (user_id, message_id)
);
```

No status column: a row in `inbox_entry` *is* the status "not delivered yet".

Step 4 (`V2__inbox_and_seq.sql`) adds exactly that table (option A), and for option B a
counter per chat and a number per message:

```sql
alter table chat add column last_seq bigint not null default 0;
alter table message add column seq bigint;          -- null unless DELIVERY=cursor
create unique index on message (chat_id, seq);
```

The app uses one of the two, set by `DELIVERY` (`inbox` by default).

Step 8 (`V3__clients.sql`) makes the inbox per client:

```sql
create table client (
  user_id     text not null,
  client_id   text not null,                 -- "phone", "laptop"
  created_at  timestamptz not null default now(),
  primary key (user_id, client_id)
);
alter table inbox_entry add column client_id text not null default '';   -- '' = no client yet
-- primary key is now (user_id, client_id, message_id)
```

Step 9 (`V4__last_seen.sql`):

```sql
create table last_seen (
  user_id    text primary key,
  last_seen  timestamptz not null
);
```
