-- B210 / M23: hostel rooms, who sleeps where, sign-out and sign-in of boarders, and the night roll call. Nothing is deleted.
create table hostel_room (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  campus_id  uuid not null,
  name       text not null check (char_length(btrim(name)) between 1 and 60),
  capacity   integer not null check (capacity between 1 and 30),
  active     boolean not null default true,
  created_by uuid not null,
  unique (tenant_id, id),
  unique (tenant_id, campus_id, name),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);

create table hostel_allotment (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  room_id           uuid not null,
  student_person_id uuid not null,
  from_date         date not null,
  to_date           date,
  created_by        uuid not null,
  unique (tenant_id, id),
  foreign key (tenant_id, room_id) references hostel_room(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check (to_date is null or to_date >= from_date)
);
create unique index hostel_one_room_at_a_time on hostel_allotment (tenant_id, student_person_id) where to_date is null;
create index hostel_allotment_room on hostel_allotment (tenant_id, room_id) where to_date is null;

create function hostel_allotment_guard() returns trigger language plpgsql as $$
declare r hostel_room%rowtype;
begin
  if tg_op = 'DELETE' then raise exception 'allotments are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.id, new.tenant_id, new.room_id, new.student_person_id, new.from_date) is distinct from (old.id, old.tenant_id, old.room_id, old.student_person_id, old.from_date)
       or old.to_date is not null then
      raise exception 'only an open allotment can be ended' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  select * into r from hostel_room where tenant_id = new.tenant_id and id = new.room_id;
  if not r.active then raise exception 'room closed' using errcode = 'check_violation'; end if;
  if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id
                   and e.campus_id = r.campus_id and e.status = 'ENROLLED') then
    raise exception 'not enrolled at this campus' using errcode = 'check_violation';
  end if;
  if new.to_date is not null then raise exception 'a new allotment is open' using errcode = 'check_violation'; end if;
  if (select count(*) from hostel_allotment a where a.tenant_id = new.tenant_id and a.room_id = new.room_id and a.to_date is null) >= r.capacity then
    raise exception 'room full' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger hostel_allotment_check before insert or update or delete on hostel_allotment for each row execute function hostel_allotment_guard();

create function hostel_room_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'rooms are kept' using errcode = 'check_violation'; end if;
  if (new.tenant_id, new.campus_id) is distinct from (old.tenant_id, old.campus_id) then raise exception 'a room stays at its campus' using errcode = 'check_violation'; end if;
  if new.capacity < (select count(*) from hostel_allotment a where a.tenant_id = new.tenant_id and a.room_id = new.id and a.to_date is null) then
    raise exception 'room full' using errcode = 'check_violation';
  end if;
  if not new.active and exists (select 1 from hostel_allotment a where a.tenant_id = new.tenant_id and a.room_id = new.id and a.to_date is null) then
    raise exception 'room occupied' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger hostel_room_check before update or delete on hostel_room for each row execute function hostel_room_guard();

create table hostel_outing (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  out_at            timestamptz not null default clock_timestamp(),
  expected_back     timestamptz not null,
  reason            text not null check (char_length(btrim(reason)) between 2 and 200),
  authorised_by     uuid not null,
  in_at             timestamptz,
  received_by       uuid,
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, authorised_by) references person(tenant_id, id),
  foreign key (tenant_id, received_by) references person(tenant_id, id),
  check (expected_back > out_at),
  check ((in_at is null) = (received_by is null))
);
create unique index hostel_one_open_outing on hostel_outing (tenant_id, student_person_id) where in_at is null;

create function hostel_outing_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'outings are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if old.in_at is not null or (new.id, new.tenant_id, new.student_person_id, new.out_at, new.expected_back, new.reason, new.authorised_by)
       is distinct from (old.id, old.tenant_id, old.student_person_id, old.out_at, old.expected_back, old.reason, old.authorised_by) then
      raise exception 'only the return can be recorded' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if not exists (select 1 from hostel_allotment a where a.tenant_id = new.tenant_id and a.student_person_id = new.student_person_id and a.to_date is null) then
    raise exception 'not a boarder' using errcode = 'check_violation';
  end if;
  if new.in_at is not null then raise exception 'a new outing is open' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger hostel_outing_check before insert or update or delete on hostel_outing for each row execute function hostel_outing_guard();

create table hostel_roll_call (
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  call_date         date not null,
  status            text not null check (status in ('PRESENT','OUT','ABSENT')),
  recorded_by       uuid not null,
  recorded_at       timestamptz not null default now(),
  primary key (tenant_id, student_person_id, call_date),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id)
);

create function hostel_roll_call_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'roll calls are kept' using errcode = 'check_violation'; end if;
  if not exists (select 1 from hostel_allotment a where a.tenant_id = new.tenant_id and a.student_person_id = new.student_person_id
                   and a.from_date <= new.call_date and (a.to_date is null or a.to_date >= new.call_date)) then
    raise exception 'not a boarder' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger hostel_roll_call_check before insert or update or delete on hostel_roll_call for each row execute function hostel_roll_call_guard();

alter table hostel_room enable row level security;
alter table hostel_room force row level security;
create policy tenant_isolation on hostel_room using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table hostel_allotment enable row level security;
alter table hostel_allotment force row level security;
create policy tenant_isolation on hostel_allotment using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table hostel_outing enable row level security;
alter table hostel_outing force row level security;
create policy tenant_isolation on hostel_outing using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table hostel_roll_call enable row level security;
alter table hostel_roll_call force row level security;
create policy tenant_isolation on hostel_roll_call using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (name, capacity, active) on hostel_room to schoomano_app;
grant select, insert, update (to_date) on hostel_allotment to schoomano_app;
grant select, insert, update (in_at, received_by) on hostel_outing to schoomano_app;
grant select, insert, update (status, recorded_by, recorded_at) on hostel_roll_call to schoomano_app;
