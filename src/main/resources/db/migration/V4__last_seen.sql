-- Step 9: when a user was last connected. One row per user, whatever the number of devices.

create table last_seen (
  user_id    text primary key,
  last_seen  timestamptz not null
);
