-- B113: weekly repeating bookings. The bookings of one series share a series id so they can be cancelled together.
-- Each booking is still checked on its own (room free, not in the past), and a series is made in one go or not at all.
alter table room_booking add column series_id uuid;
create index room_booking_by_series on room_booking (tenant_id, series_id) where series_id is not null;

create or replace function facility_guard() returns trigger language plpgsql as $$
declare r_status text; r_campus uuid;
begin
  if tg_table_name = 'room_booking' then
    if tg_op = 'DELETE' then raise exception 'bookings are kept' using errcode = 'check_violation'; end if;
    if tg_op = 'UPDATE' then
      if (new.room_id, new.booked_by, new.purpose, new.starts_at, new.ends_at, new.series_id) is distinct from (old.room_id, old.booked_by, old.purpose, old.starts_at, old.ends_at, old.series_id) then
        raise exception 'a booking cannot be edited, cancel it and book again' using errcode = 'check_violation'; end if;
      if old.status = 'CANCELLED' and new.status <> 'CANCELLED' then raise exception 'a cancelled booking stays cancelled' using errcode = 'check_violation'; end if;
      return new;
    end if;
    select status into r_status from room where tenant_id = new.tenant_id and id = new.room_id;
    if r_status <> 'ACTIVE' then raise exception 'the room is retired' using errcode = 'check_violation'; end if;
    if new.starts_at < now() - interval '5 minutes' then raise exception 'a booking cannot start in the past' using errcode = 'check_violation'; end if;
    perform pg_advisory_xact_lock(hashtext(new.room_id::text));
    if exists (select 1 from room_booking b where b.tenant_id = new.tenant_id and b.room_id = new.room_id and b.status = 'BOOKED'
                  and b.starts_at < new.ends_at and b.ends_at > new.starts_at) then
      raise exception 'room already booked' using errcode = 'check_violation';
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
