create table app_user (
    id            bigint generated always as identity primary key,
    email         text        not null,
    password_hash text        not null,
    phone         text,
    created_at    timestamptz not null default now()
);
create unique index app_user_email on app_user (lower(email));

create table watchlist (
    id      bigint generated always as identity primary key,
    user_id bigint not null references app_user on delete cascade,
    name    text   not null,
    unique (user_id, name)
);

create table watchlist_symbol (
    watchlist_id bigint      not null references watchlist on delete cascade,
    symbol       text        not null,
    added_at     timestamptz not null default now(),
    primary key (watchlist_id, symbol)
);

-- Prices are bigint in 1/10,000 of a dollar, the same unit the engine compares.
create table alert (
    id              bigint generated always as identity primary key,
    user_id         bigint      not null references app_user on delete cascade,
    symbol          text        not null,
    direction       text        not null check (direction in ('ABOVE', 'BELOW')),
    threshold       bigint      not null check (threshold > 0),
    band            bigint      not null check (band >= 1),
    -- Set for percent-move alerts: the move asked for and the price it was measured from.
    percent_move    numeric(7, 3),
    reference_price bigint,
    notify_email    boolean     not null default false,
    notify_sms      boolean     not null default false,
    armed           boolean     not null default true,
    firings         integer     not null default 0,
    last_fired_at   timestamptz,
    created_at      timestamptz not null default now()
);
create index alert_user on alert (user_id);

-- Fired alerts waiting to be published. Written in the same transaction that disarms the alert, so a
-- crash can neither lose a firing nor publish one that was rolled back.
create table outbox (
    id           bigint generated always as identity primary key,
    event_id     text        not null unique,
    payload      jsonb       not null,
    channels     text[]      not null,
    created_at   timestamptz not null default now(),
    published_at timestamptz
);
create index outbox_unpublished on outbox (id) where published_at is null;

-- Written by the history queue consumer. The primary key makes redelivery harmless. There is no
-- foreign key to alert: history outlives the alert that produced it.
create table alert_history (
    event_id    text        primary key,
    user_id     bigint      not null references app_user on delete cascade,
    alert_id    bigint      not null,
    symbol      text        not null,
    direction   text        not null,
    threshold   bigint      not null,
    price       bigint      not null,
    traded_at   timestamptz not null,
    recorded_at timestamptz not null default now()
);
create index alert_history_user on alert_history (user_id, traded_at desc);
