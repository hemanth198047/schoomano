-- B184 / M21: standing visitor passes. A staff member vouches for a regular guest (a vendor who comes every Tuesday, a
-- visiting coach) on named weekdays for a period of up to a year. The gate checks the guest in against the pass, once a day.
-- A pass is never edited; it can only be ended. Arrivals are permanent.

create table standing_visitor_pass (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  campus_id      uuid not null,
  host_person_id uuid not null,
  visitor_name   text not null check (char_length(btrim(visitor_name)) between 2 and 120),
  organisation   text check (organisation is null or char_length(organisation) <= 120),
  purpose        text not null check (char_length(btrim(purpose)) between 2 and 200),
  weekdays       int[] not null check (cardinality(weekdays) between 1 and 7 and weekdays <@ array[1,2,3,4,5,6,7]),
  valid_from     date not null,
  valid_until    date not null,
  status         text not null default 'ACTIVE' check (status in ('ACTIVE','ENDED')),
  ended_at       timestamptz,
  created_at     timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, host_person_id) references person(tenant_id, id),
  check (valid_until >= valid_from and valid_until - valid_from <= 365),
  check ((status = 'ENDED') = (ended_at is not null))
);
create index standing_visitor_pass_by_campus on standing_visitor_pass (tenant_id, campus_id, status);

create function standing_visitor_pass_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'passes are permanent' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'ACTIVE' then raise exception 'a pass starts active' using errcode = 'check_violation'; end if;
    if (select count(*) from standing_visitor_pass p where p.tenant_id = new.tenant_id and p.campus_id = new.campus_id and p.status = 'ACTIVE') >= 100 then
      raise exception 'a campus can have at most 100 active passes' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.campus_id, new.host_person_id, new.visitor_name, new.organisation, new.purpose, new.weekdays, new.valid_from, new.valid_until)
     is distinct from (old.campus_id, old.host_person_id, old.visitor_name, old.organisation, old.purpose, old.weekdays, old.valid_from, old.valid_until) then
    raise exception 'a pass cannot be edited' using errcode = 'check_violation';
  end if;
  if old.status = 'ENDED' and new.status = 'ENDED' and new.ended_at is distinct from old.ended_at then
    raise exception 'this pass has already ended' using errcode = 'check_violation';
  end if;
  if old.status = 'ENDED' and new.status <> 'ENDED' then raise exception 'this pass has already ended' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger standing_visitor_pass_check before insert or update or delete on standing_visitor_pass
  for each row execute function standing_visitor_pass_guard();

create table standing_pass_arrival (
  tenant_id  uuid not null references tenant(id),
  pass_id    uuid not null,
  visit_id   uuid not null,
  arrived_on date not null,
  primary key (tenant_id, pass_id, arrived_on),
  unique (tenant_id, visit_id),
  foreign key (tenant_id, pass_id) references standing_visitor_pass(tenant_id, id),
  foreign key (tenant_id, visit_id) references visitor_visit(tenant_id, id)
);

create function standing_pass_arrival_guard() returns trigger language plpgsql as $$
declare p standing_visitor_pass%rowtype;
begin
  if tg_op <> 'INSERT' then raise exception 'arrivals are permanent' using errcode = 'check_violation'; end if;
  select * into p from standing_visitor_pass where tenant_id = new.tenant_id and id = new.pass_id;
  if p.status <> 'ACTIVE' then raise exception 'this pass has ended' using errcode = 'check_violation'; end if;
  if new.arrived_on < p.valid_from or new.arrived_on > p.valid_until then
    raise exception 'this pass is not valid on that day' using errcode = 'check_violation';
  end if;
  if not (extract(isodow from new.arrived_on)::int = any (p.weekdays)) then
    raise exception 'this pass is not for that weekday' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from visitor_visit v where v.tenant_id = new.tenant_id and v.id = new.visit_id and v.campus_id = p.campus_id
                    and v.host_person_id = p.host_person_id and v.visitor_name = p.visitor_name) then
    raise exception 'arrival needs the matching visit' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger standing_pass_arrival_check before insert or update or delete on standing_pass_arrival
  for each row execute function standing_pass_arrival_guard();

alter table standing_visitor_pass enable row level security;
alter table standing_visitor_pass force row level security;
create policy tenant_isolation on standing_visitor_pass using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table standing_pass_arrival enable row level security;
alter table standing_pass_arrival force row level security;
create policy tenant_isolation on standing_pass_arrival using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());

grant select, insert, update (status, ended_at) on standing_visitor_pass to schoomano_app;
grant select, insert on standing_pass_arrival to schoomano_app;
