-- B159 / M16 contracts and the exit workflow. A staff member has at most one running contract; a fixed-term or probation
-- contract names its end date. Contracts are kept, and end by being closed. Leaving is a short workflow: it is started with
-- the last day, four clearances are ticked off (hand-over, assets returned, finance cleared, access removed), and only then
-- can it be completed; completing is done by the API together with marking the profile as left.
create table staff_contract (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  person_id   uuid not null,
  kind        text not null check (kind in ('PERMANENT','FIXED_TERM','PROBATION','CONSULTANT')),
  starts_on   date not null,
  ends_on     date,
  notes       text check (notes is null or char_length(notes) <= 500),
  status      text not null default 'RUNNING' check (status in ('RUNNING','ENDED')),
  closed_on   date,
  recorded_by uuid not null,
  recorded_at timestamptz not null default now(),
  foreign key (tenant_id, person_id) references staff_profile(tenant_id, person_id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  check ((status = 'ENDED') = (closed_on is not null)),
  check (ends_on is null or ends_on >= starts_on),
  check (kind in ('PERMANENT') or ends_on is not null)
);
create unique index staff_contract_one_running on staff_contract (tenant_id, person_id) where status = 'RUNNING';
create table staff_exit (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  person_id   uuid not null,
  last_day    date not null,
  reason      text not null check (char_length(btrim(reason)) between 3 and 300),
  status      text not null default 'OPEN' check (status in ('OPEN','COMPLETED','WITHDRAWN')),
  started_by  uuid not null,
  started_at  timestamptz not null default now(),
  closed_by   uuid,
  closed_at   timestamptz,
  foreign key (tenant_id, person_id) references staff_profile(tenant_id, person_id),
  foreign key (tenant_id, started_by) references person(tenant_id, id),
  check ((status = 'OPEN') = (closed_at is null))
);
create unique index staff_exit_one_open on staff_exit (tenant_id, person_id) where status = 'OPEN';
create unique index staff_exit_id_key on staff_exit (tenant_id, id);
create table staff_exit_item (
  tenant_id uuid not null references tenant(id),
  exit_id   uuid not null,
  item      text not null check (item in ('HAND_OVER','ASSETS_RETURNED','FINANCE_CLEARED','ACCESS_REMOVED')),
  done_by   uuid not null,
  done_at   timestamptz not null default now(),
  note      text check (note is null or char_length(note) <= 300),
  primary key (tenant_id, exit_id, item),
  foreign key (tenant_id, exit_id) references staff_exit(tenant_id, id),
  foreign key (tenant_id, done_by) references person(tenant_id, id)
);
do $$ declare t text; begin
  foreach t in array array['staff_contract','staff_exit','staff_exit_item'] loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())', t);
  end loop;
end $$;
grant select, insert, update (status, closed_on) on staff_contract to schoomano_app;
grant select, insert, update (status, closed_by, closed_at) on staff_exit to schoomano_app;
grant select, insert on staff_exit_item to schoomano_app;

create function staff_contract_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'contracts are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if old.status = 'ENDED' or new.status <> 'ENDED' then raise exception 'a contract can only be closed, once' using errcode = 'check_violation'; end if;
    if new.closed_on < old.starts_on then raise exception 'a contract cannot close before it starts' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if new.status <> 'RUNNING' then raise exception 'a new contract starts running' using errcode = 'check_violation'; end if;
  if (select status from staff_profile where tenant_id = new.tenant_id and person_id = new.person_id) <> 'ACTIVE' then
    raise exception 'this staff member has left' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger staff_contract_guard before insert or update or delete on staff_contract for each row execute function staff_contract_guard();

create function staff_exit_guard() returns trigger language plpgsql as $$
declare done integer;
begin
  if tg_table_name = 'staff_exit_item' then
    if tg_op <> 'INSERT' then raise exception 'clearances are kept' using errcode = 'check_violation'; end if;
    if (select status from staff_exit where tenant_id = new.tenant_id and id = new.exit_id) <> 'OPEN' then
      raise exception 'this exit is closed' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if tg_op = 'DELETE' then raise exception 'exits are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'OPEN' then raise exception 'a new exit starts open' using errcode = 'check_violation'; end if;
    if (select status from staff_profile where tenant_id = new.tenant_id and person_id = new.person_id) <> 'ACTIVE' then
      raise exception 'this staff member has left' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.status <> 'OPEN' then raise exception 'a closed exit is final' using errcode = 'check_violation'; end if;
  if new.status = 'COMPLETED' then
    select count(*) into done from staff_exit_item where tenant_id = new.tenant_id and exit_id = new.id;
    if done < 4 then raise exception 'every clearance must be done first' using errcode = 'check_violation'; end if;
  end if;
  return new;
end $$;
create trigger staff_exit_guard before insert or update or delete on staff_exit for each row execute function staff_exit_guard();
create trigger staff_exit_item_guard before insert or update or delete on staff_exit_item for each row execute function staff_exit_guard();
