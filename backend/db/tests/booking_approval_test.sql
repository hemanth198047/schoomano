-- B122 booking approval. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
create temp table t_ids (name text primary key, id uuid);
grant all on t_ids to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

do $$ declare room uuid; a uuid; b uuid; c uuid; begin
  insert into room (tenant_id, campus_id, code, name) values ('10000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000001','AP1','Approval hall') returning id into room;
  insert into t_ids values ('room', room);
  -- BA1: a pending booking does not hold the slot; a booked one does.
  insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, status) values
    ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001', 'First', now() + interval '2 days', now() + interval '2 days 1 hour', 'PENDING') returning id into a;
  insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, status) values
    ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001', 'Second', now() + interval '2 days', now() + interval '2 days 1 hour', 'PENDING') returning id into b;
  insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at) values
    ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001', 'Direct', now() + interval '5 days', now() + interval '5 days 1 hour') returning id into c;
  begin insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, status) values
    ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001', 'Clash', now() + interval '5 days', now() + interval '5 days 30 minutes', 'BOOKED');
    raise exception 'BA1 failed: clash with a booked slot accepted';
  exception when check_violation then null; end;
  begin insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, status) values
    ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001', 'Born rejected', now() + interval '6 days', now() + interval '6 days 1 hour', 'REJECTED');
    raise exception 'BA1 failed: booking born rejected';
  exception when check_violation then null; end;
  insert into t_ids values ('a', a), ('b', b), ('c', c);
end $$;

-- BA2: approving needs who and when, takes the slot, and the second approval of the same slot clashes.
do $$ declare a uuid; b uuid; begin
  select id into a from t_ids where name = 'a'; select id into b from t_ids where name = 'b';
  begin update room_booking set status = 'BOOKED' where id = a;
    raise exception 'BA2 failed: approved without a decision';
  exception when check_violation then null; end;
  update room_booking set status = 'BOOKED', decided_by = '13000000-0000-4000-8000-000000000002', decided_at = now() where id = a;
  begin update room_booking set status = 'BOOKED', decided_by = '13000000-0000-4000-8000-000000000002', decided_at = now() where id = b;
    raise exception 'BA2 failed: second approval of the same slot accepted';
  exception when check_violation then null; end;
  update room_booking set status = 'REJECTED', decided_by = '13000000-0000-4000-8000-000000000002', decided_at = now(), decision_note = 'Taken' where id = b;
  if not exists (select 1 from room_booking where id = b and status = 'REJECTED' and decision_note = 'Taken') then raise exception 'BA2 failed: rejection not stored'; end if;
end $$;

-- BA3: decisions are final and the lifecycle only moves forward.
do $$ declare a uuid; b uuid; begin
  select id into a from t_ids where name = 'a'; select id into b from t_ids where name = 'b';
  begin update room_booking set status = 'BOOKED' where id = b;
    raise exception 'BA3 failed: rejected booking revived';
  exception when check_violation then null; end;
  begin update room_booking set status = 'PENDING' where id = a;
    raise exception 'BA3 failed: booked moved back to pending';
  exception when check_violation then null; end;
  begin update room_booking set decision_note = 'Changed' where id = a;
    raise exception 'BA3 failed: decision rewritten';
  exception when check_violation then null; end;
  update room_booking set status = 'CANCELLED' where id = a;
  begin update room_booking set status = 'BOOKED' where id = a;
    raise exception 'BA3 failed: cancelled booking revived';
  exception when check_violation then null; end;
end $$;

-- BA4: an approval rule is per room and tenant-bound.
do $$ declare room uuid; begin
  select id into room from t_ids where name = 'room';
  insert into room_approval_rule (tenant_id, room_id, created_by) values ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001');
  begin insert into room_approval_rule (tenant_id, room_id, created_by) values ('10000000-0000-4000-8000-000000000001', room, '13000000-0000-4000-8000-000000000001');
    raise exception 'BA4 failed: duplicate rule accepted';
  exception when unique_violation then null; end;
  delete from room_approval_rule where room_id = room;
  if exists (select 1 from room_approval_rule where room_id = room) then raise exception 'BA4 failed: rule not removed'; end if;
end $$;
rollback;
\echo booking_approval_test OK
