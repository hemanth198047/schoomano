-- B203 / M15: a chart of accounts a campus can edit, and a double-entry journal. An entry is a date, a memo and at least two
-- lines; its debits equal its credits (checked when the entry is saved). An entry is never edited or deleted: a mistake is
-- put right by a reversal entry that mirrors it. An account is never deleted; it can be renamed or switched off.
create table gl_account (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  campus_id  uuid not null,
  code       text not null check (code ~ '^[0-9A-Z]{2,10}$'),
  name       text not null check (char_length(btrim(name)) between 2 and 80),
  type       text not null check (type in ('ASSET','LIABILITY','EQUITY','INCOME','EXPENSE')),
  active     boolean not null default true,
  created_by uuid not null,
  created_at timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, campus_id, code),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);

create table journal_entry (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  on_date     date not null,
  memo        text not null check (char_length(btrim(memo)) between 2 and 200),
  reverses_id uuid,
  created_by  uuid not null,
  created_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, reverses_id) references journal_entry(tenant_id, id)
);
create unique index journal_entry_one_reversal on journal_entry (tenant_id, reverses_id) where reverses_id is not null;
create index journal_entry_by_date on journal_entry (tenant_id, campus_id, on_date);

create table journal_line (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  entry_id     uuid not null,
  account_id   uuid not null,
  debit_paise  bigint not null default 0 check (debit_paise >= 0),
  credit_paise bigint not null default 0 check (credit_paise >= 0),
  check ((debit_paise > 0) <> (credit_paise > 0)),
  unique (tenant_id, id),
  foreign key (tenant_id, entry_id) references journal_entry(tenant_id, id),
  foreign key (tenant_id, account_id) references gl_account(tenant_id, id)
);
create index journal_line_by_entry on journal_line (tenant_id, entry_id);
create index journal_line_by_account on journal_line (tenant_id, account_id);

create function gl_account_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'an account is never deleted; switch it off' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' and (new.code, new.type, new.campus_id, new.tenant_id) is distinct from (old.code, old.type, old.campus_id, old.tenant_id) then
    raise exception 'an account keeps its code and type' using errcode = 'check_violation';
  end if;
  return coalesce(new, old);
end $$;
create trigger gl_account_check before update or delete on gl_account for each row execute function gl_account_guard();

create function journal_line_guard() returns trigger language plpgsql as $$
declare e journal_entry%rowtype; a gl_account%rowtype;
begin
  if tg_op <> 'INSERT' then raise exception 'journal entries are never edited or deleted' using errcode = 'check_violation'; end if;
  select * into e from journal_entry where tenant_id = new.tenant_id and id = new.entry_id;
  select * into a from gl_account where tenant_id = new.tenant_id and id = new.account_id;
  if a.campus_id <> e.campus_id then raise exception 'the account belongs to another campus' using errcode = 'check_violation'; end if;
  if not a.active and e.reverses_id is null then raise exception 'the account is switched off' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger journal_line_check before insert or update or delete on journal_line for each row execute function journal_line_guard();

create function journal_entry_guard() returns trigger language plpgsql as $$
declare r journal_entry%rowtype;
begin
  if tg_op <> 'INSERT' then raise exception 'journal entries are never edited or deleted' using errcode = 'check_violation'; end if;
  if new.reverses_id is not null then
    select * into r from journal_entry where tenant_id = new.tenant_id and id = new.reverses_id;
    if r.campus_id <> new.campus_id then raise exception 'a reversal belongs to the same campus' using errcode = 'check_violation'; end if;
  end if;
  return new;
end $$;
create trigger journal_entry_check before insert or update or delete on journal_entry for each row execute function journal_entry_guard();

-- Checked at the end of the statement set (deferred): at least two lines and debits equal credits.
create function journal_balanced() returns trigger language plpgsql as $$
declare eid uuid; ten uuid; n int; d bigint; c bigint;
begin
  ten := new.tenant_id;
  if tg_table_name = 'journal_line' then eid := new.entry_id; else eid := new.id; end if;
  select count(*), coalesce(sum(debit_paise), 0), coalesce(sum(credit_paise), 0) into n, d, c from journal_line where tenant_id = ten and entry_id = eid;
  if n < 2 then raise exception 'an entry needs at least two lines' using errcode = 'check_violation'; end if;
  if d <> c then raise exception 'debits and credits of an entry must be equal' using errcode = 'check_violation'; end if;
  return null;
end $$;
create constraint trigger journal_entry_balanced after insert on journal_entry deferrable initially deferred
  for each row execute function journal_balanced();
create constraint trigger journal_line_balanced after insert on journal_line deferrable initially deferred
  for each row execute function journal_balanced();

alter table gl_account enable row level security;
alter table gl_account force row level security;
create policy tenant_isolation on gl_account using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table journal_entry enable row level security;
alter table journal_entry force row level security;
create policy tenant_isolation on journal_entry using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table journal_line enable row level security;
alter table journal_line force row level security;
create policy tenant_isolation on journal_line using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (name, active) on gl_account to schoomano_app;
grant select, insert on journal_entry, journal_line to schoomano_app;
