create table ledger_users (
    id uuid primary key,
    username varchar(64) not null unique,
    password_hash text not null
);

create table ledger_sessions (
    token_digest char(64) primary key,
    user_id uuid not null references ledger_users (id) on delete cascade,
    expires_at timestamptz not null
);

alter table accounts
    add column owner_id uuid references ledger_users (id),
    add constraint settlement_has_no_owner check (kind = 'CUSTOMER' or owner_id is null);

-- Existing keys retain their movement reference in a namespace no HTTP caller can select.
-- Rebuild the primary key so a legacy key that already starts with the prefix cannot collide
-- during the update.
alter table idempotency_keys drop constraint idempotency_keys_pkey;
alter table idempotency_keys alter column idempotency_key type varchar(292);
update idempotency_keys set idempotency_key = 'legacy:' || idempotency_key;
alter table idempotency_keys add primary key (idempotency_key);
