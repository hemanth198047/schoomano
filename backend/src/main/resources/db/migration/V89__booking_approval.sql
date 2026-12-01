-- B122: rooms that need approval. A booking of such a room starts PENDING, does not hold the slot, and a manager approves
-- (the slot must still be free then) or rejects it. Decisions are recorded once and never change.
create table room_approval_rule (
  tenant_id  uuid not null references tenant(id),
  room_id    uuid not null,
  created_by uuid not null,
  created_at timestamptz not null default now(),
  primary key (tenant_id, room_id),
  foreign key (tenant_id, room_id) references room(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
alter table room_approval_rule enable row level security;
alter table room_approval_rule force row level security;
create policy tenant_isolation on room_approval_rule using (tenant_id = app_current_tenant())
  with check (tenant_id = app_current_tenant());
grant select, insert, delete on room_approval_rule to schoomano_app;

alter table room_booking drop constraint room_booking_status_check;
alter table room_booking add constraint room_booking_status_check check (status in ('BOOKED','PENDING','REJECTED','CANCELLED'));
alter table room_booking add column decided_by uuid, add column decided_at timestamptz, add column decision_note text check (char_length(decision_note) <= 300);
alter table room_booking add foreign key (tenant_id, decided_by) references person(tenant_id, id);
grant update (decided_by, decided_at, decision_note) on room_booking to schoomano_app;

create or replace function facility_guard() returns trigger language plpgsql as $$
declare r_status text; r_campus uuid;
begin
  if tg_table_name = 'room_booking' then
    if tg_op = 'DELETE' then raise exception 'bookings are kept' using errcode = 'check_violation'; end if;
    if tg_op = 'UPDATE' then
      if (new.room_id, new.booked_by, new.purpose, new.starts_at, new.ends_at, new.series_id) is distinct from (old.room_id, old.booked_by, old.purpose, old.starts_at, old.ends_at, old.series_id) then
        raise exception 'a booking cannot be edited, cancel it and book again' using errcode = 'check_violation'; end if;
      if new.status <> old.status and not ((old.status, new.status) in (('PENDING','BOOKED'), ('PENDING','REJECTED'), ('PENDING','CANCELLED'), ('BOOKED','CANCELLED'))) then
        raise exception 'a booking cannot move from % to %', old.status, new.status using errcode = 'check_violation'; end if;
      if (new.decided_by, new.decided_at, new.decision_note) is distinct from (old.decided_by, old.decided_at, old.decision_note)
         and not (old.status = 'PENDING' and new.status in ('BOOKED','REJECTED') and new.decided_by is not null and new.decided_at is not null) then
        raise exception 'a decision is recorded once' using errcode = 'check_violation'; end if;
      if old.status = 'PENDING' and new.status in ('BOOKED','REJECTED') and (new.decided_by is null or new.decided_at is null) then
        raise exception 'a decision needs who and when' using errcode = 'check_violation'; end if;
      if old.status = 'PENDING' and new.status = 'BOOKED' then
        if new.starts_at < now() - interval '5 minutes' then raise exception 'a booking cannot start in the past' using errcode = 'check_violation'; end if;
        perform pg_advisory_xact_lock(hashtext(new.room_id::text));
        if exists (select 1 from room_booking b where b.tenant_id = new.tenant_id and b.room_id = new.room_id and b.status = 'BOOKED' and b.id <> new.id
                      and b.starts_at < new.ends_at and b.ends_at > new.starts_at) then
          raise exception 'room already booked' using errcode = 'check_violation'; end if;
      end if;
      return new;
    end if;
    if new.status not in ('BOOKED','PENDING') then raise exception 'a booking starts booked or pending' using errcode = 'check_violation'; end if;
    if (new.decided_by, new.decided_at, new.decision_note) is distinct from (null::uuid, null::timestamptz, null::text) then
      raise exception 'a new booking has no decision' using errcode = 'check_violation'; end if;
    select status into r_status from room where tenant_id = new.tenant_id and id = new.room_id;
    if r_status <> 'ACTIVE' then raise exception 'the room is retired' using errcode = 'check_violation'; end if;
    if new.starts_at < now() - interval '5 minutes' then raise exception 'a booking cannot start in the past' using errcode = 'check_violation'; end if;
    if new.status = 'BOOKED' then
      perform pg_advisory_xact_lock(hashtext(new.room_id::text));
      if exists (select 1 from room_booking b where b.tenant_id = new.tenant_id and b.room_id = new.room_id and b.status = 'BOOKED'
                    and b.starts_at < new.ends_at and b.ends_at > new.starts_at) then
        raise exception 'room already booked' using errcode = 'check_violation';
      end if;
    end if;
    return new;
  end if;
  -- maintenance_request
  if tg_op = 'DELETE' then raise exception 'requests are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.room_id is not null then
      select campus_id into r_campus from room where tenant_id = new.tenant_id and id = new.room_id;
      if r_campus is distinct from new.campus_id then raise exception 'the room is on another campus' using errcode = 'check_violation'; end if;
    end if;
    if new.status <> 'OPEN' then raise exception 'a request starts open' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.campus_id, new.room_id, new.title, new.description, new.priority, new.reported_by, new.reported_at)
     is distinct from (old.campus_id, old.room_id, old.title, old.description, old.priority, old.reported_by, old.reported_at) then
    raise exception 'a request cannot be edited' using errcode = 'check_violation';
  end if;
  if new.status <> old.status and not ((old.status, new.status) in (('OPEN','IN_PROGRESS'), ('IN_PROGRESS','RESOLVED'))) then
    raise exception 'a request cannot move from % to %', old.status, new.status using errcode = 'check_violation';
  end if;
  if old.status = 'RESOLVED' and (new.resolution, new.resolved_at) is distinct from (old.resolution, old.resolved_at) then
    raise exception 'a resolved request stays as it is' using errcode = 'check_violation';
  end if;
  return new;
end $$;
