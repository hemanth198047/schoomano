-- B118: planned maintenance. A plan is a job that comes round again (service the fire extinguishers every 180 days,
-- clean the water tanks every 90). When a plan is due a job raises an ordinary maintenance request from it, unless the
-- last one is still unresolved (then it waits, so jobs never pile up). A plan can be stopped, never edited or deleted.
create table maintenance_plan (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  room_id     uuid,
  title       text not null check (char_length(btrim(title)) between 3 and 120),
  description text check (description is null or char_length(description) <= 2000),
  priority    text not null default 'NORMAL' check (priority in ('LOW','NORMAL','URGENT')),
  every_days  integer not null check (every_days between 7 and 366),
  next_due    date not null,
  active      boolean not null default true,
  created_by  uuid not null,
  created_at  timestamptz not null default clock_timestamp(),
  stopped_at  timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, room_id) references room(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check (active = (stopped_at is null))
);
create index maintenance_plan_due on maintenance_plan (next_due) where active;
create index maintenance_plan_by_campus on maintenance_plan (tenant_id, campus_id, next_due);

alter table maintenance_request add column plan_id uuid;
alter table maintenance_request add constraint maintenance_request_plan_fk
  foreign key (tenant_id, plan_id) references maintenance_plan(tenant_id, id);
create index maintenance_request_by_plan on maintenance_request (tenant_id, plan_id) where plan_id is not null;

alter table maintenance_plan enable row level security;
alter table maintenance_plan force row level security;
create policy tenant_isolation on maintenance_plan using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (active, stopped_at) on maintenance_plan to schoomano_app;

create function maintenance_plan_guard() returns trigger language plpgsql as $$
declare r_campus uuid;
begin
  if tg_op = 'DELETE' then raise exception 'plans are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.room_id is not null then
      select campus_id into r_campus from room where tenant_id = new.tenant_id and id = new.room_id;
      if r_campus is distinct from new.campus_id then raise exception 'the room is on another campus' using errcode = 'check_violation'; end if;
    end if;
    if new.next_due < (now() at time zone 'Asia/Kolkata')::date then
      raise exception 'the first due date cannot be in the past' using errcode = 'check_violation';
    end if;
    if not new.active then raise exception 'a plan starts active' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.tenant_id, new.campus_id, new.room_id, new.title, new.description, new.priority, new.every_days, new.created_by, new.created_at)
     is distinct from (old.tenant_id, old.campus_id, old.room_id, old.title, old.description, old.priority, old.every_days, old.created_by, old.created_at) then
    raise exception 'a plan cannot be edited, stop it and make a new one' using errcode = 'check_violation';
  end if;
  if not old.active and new.active then raise exception 'a stopped plan stays stopped' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger maintenance_plan_check before insert or update or delete on maintenance_plan
  for each row execute function maintenance_plan_guard();

-- Raises the requests that are due, across all schools. Each plan is moved on to its next due date after today even if
-- several were missed, so a long outage never raises a backlog. Returns how many requests were raised.
create function maintenance_raise_due(p_limit integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare p maintenance_plan%rowtype; today date := (now() at time zone 'Asia/Kolkata')::date; made integer := 0; skip integer;
begin
  for p in select * from maintenance_plan where active and next_due <= today order by next_due limit p_limit for update skip locked
  loop
    begin
      perform set_config('app.tenant_id', p.tenant_id::text, true);
      if not exists (select 1 from maintenance_request r where r.tenant_id = p.tenant_id and r.plan_id = p.id and r.status <> 'RESOLVED') then
        insert into maintenance_request (tenant_id, campus_id, room_id, title, description, priority, reported_by, plan_id)
        values (p.tenant_id, p.campus_id, p.room_id, p.title, p.description, p.priority, p.created_by, p.id);
        made := made + 1;
      end if;
      skip := ((today - p.next_due) / p.every_days) + 1;
      update maintenance_plan set next_due = p.next_due + skip * p.every_days where id = p.id;
    exception when others then
      null;
    end;
  end loop;
  perform set_config('app.tenant_id', '', true);
  return made;
end $$;
revoke all on function maintenance_raise_due(integer) from public;
grant execute on function maintenance_raise_due(integer) to schoomano_app;
