-- Step 2: chats, who is in them, and messages. No inbox yet (step 4).

create table chat (
  id          bigserial primary key,
  name        text not null,
  created_at  timestamptz not null default now()
);

create table chat_participant (
  chat_id  bigint not null references chat(id),
  user_id  text   not null,
  primary key (chat_id, user_id)               -- "who is in chat X?"
);
create index on chat_participant (user_id);     -- "which chats is user Y in?" (the source's GSI)

create table message (
  id          bigserial primary key,
  chat_id     bigint not null references chat(id),
  sender_id   text   not null,
  body        text   not null,
  created_at  timestamptz not null default now()  -- server time = display order
);
