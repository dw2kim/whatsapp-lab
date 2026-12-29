-- Step 8: a user has several clients (devices). Each one has its own inbox, used with DELIVERY=inbox.

create table client (
  user_id     text not null,
  client_id   text not null,                     -- "phone", "laptop"; chosen by the client
  created_at  timestamptz not null default now(),
  primary key (user_id, client_id)               -- "which clients does user Y have?", max 3
);

-- '' = the user had no client yet when the message was stored. Their first client takes these over.
-- So do the rows from before this step.
alter table inbox_entry add column client_id text not null default '';
alter table inbox_entry drop constraint inbox_entry_pkey;
alter table inbox_entry add primary key (user_id, client_id, message_id);
