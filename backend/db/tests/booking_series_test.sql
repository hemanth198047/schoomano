-- B113 repeating bookings: the series a booking belongs to is part of it and cannot be changed. Rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into room (id, tenant_id, campus_id, code, name, capacity) values
  ('1f300000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'ZZ-SER', 'Series lab', 30);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- BS1: a booking keeps its series, cancelling one leaves the others, and the same room cannot be double-booked within a series.
do $$ declare s uuid := gen_random_uuid(); b1 uuid; begin
  insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, series_id) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Weekly club',
     now() + interval '1 day', now() + interval '1 day 1 hour', s) returning id into b1;
  insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, series_id) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Weekly club',
     now() + interval '8 days', now() + interval '8 days 1 hour', s);
  begin update room_booking set series_id = gen_random_uuid() where id = b1;
    raise exception 'BS1 failed: series changed by the app';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update room_booking set series_id = gen_random_uuid() where id = b1;
    raise exception 'BS1 failed: series changed by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  begin insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, series_id) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Weekly club',
     now() + interval '1 day 30 minutes', now() + interval '1 day 2 hours', s);
    raise exception 'BS1 failed: overlap inside a series';
  exception when check_violation then null; end;
  update room_booking set status = 'CANCELLED' where id = b1;
  if (select count(*) from room_booking where series_id = s and status = 'BOOKED') <> 1 then raise exception 'BS1 failed: cancelling one cancelled others'; end if;
  raise notice 'BS1 pass: series membership is permanent';
end $$;
rollback;
