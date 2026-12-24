-- Step 4: two ways to remember who still needs what. The app uses one, set by DELIVERY.

-- Option A (DELIVERY=inbox): one row per recipient per message, deleted on ack.
-- A row here *is* the status "not delivered yet".
create table inbox_entry (
  user_id     text   not null,
  message_id  bigint not null references message(id),
  created_at  timestamptz not null default now(),
  primary key (user_id, message_id)              -- "what is waiting for user Y?", in id order
);

-- Option B (DELIVERY=cursor): every message gets a number per chat, 1, 2, 3, ...
-- The client remembers the highest number it has without gaps and asks for the rest.
alter table chat add column last_seq bigint not null default 0;   -- the counter, locked per send
alter table message add column seq bigint;                        -- null when DELIVERY is not cursor
create unique index on message (chat_id, seq);                    -- "chat X after N", and no duplicates
