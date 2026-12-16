-- Free space on every page lets PostgreSQL put an alert's new version next to the old one and leave the
-- indexes alone. Without it every firing also wrote to both indexes of this table.
alter table alert set (fillfactor = 70);

-- The outbox held each message as JSON, put together by the database while the alert was being saved. Now it
-- holds plain columns, and the publisher writes the JSON. The event id becomes the key, which saves an index.
create table outbox_v2 (
    event_id     text        primary key,
    position     bigint      generated always as identity,
    user_id      bigint      not null,
    alert_id     bigint      not null,
    symbol       text        not null,
    direction    text        not null,
    threshold    bigint      not null,
    price        bigint      not null,
    traded_at    timestamptz not null,
    -- Present only if the user asked for that channel on this alert.
    email        text,
    phone        text,
    created_at   timestamptz not null default now(),
    published_at timestamptz
);

insert into outbox_v2 (event_id, user_id, alert_id, symbol, direction, threshold, price, traded_at, email, phone, created_at)
select event_id, (payload->>'userId')::bigint, (payload->>'alertId')::bigint, payload->>'symbol', payload->>'direction',
       ((payload->>'threshold')::numeric * 10000)::bigint, ((payload->>'price')::numeric * 10000)::bigint,
       (payload->>'tradedAt')::timestamptz, payload->>'email', payload->>'phone', created_at
  from outbox where published_at is null order by id;

drop table outbox;
alter table outbox_v2 rename to outbox;
alter index outbox_v2_pkey rename to outbox_pkey;
create index outbox_unpublished on outbox (position) where published_at is null;
