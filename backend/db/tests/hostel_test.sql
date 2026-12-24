-- B210: hostel rooms hold their capacity, boarders only, one room at a time, outings and roll calls kept. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$
declare r uuid; a uuid; r2 uuid; o uuid;
begin
  insert into hostel_room (tenant_id, campus_id, name, capacity, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'DB room', 1, '13000000-0000-4000-8000-000000000010') returning id into r;
  insert into hostel_room (tenant_id, campus_id, name, capacity, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'DB room two', 2, '13000000-0000-4000-8000-000000000010') returning id into r2;
  insert into hostel_allotment (tenant_id, room_id, student_person_id, from_date, created_by)
  values ('10000000-0000-4000-8000-000000000001', r, '13000000-0000-4000-8000-000000000020', current_date, '13000000-0000-4000-8000-000000000010') returning id into a;
  begin insert into hostel_allotment (tenant_id, room_id, student_person_id, from_date, created_by)
    values ('10000000-0000-4000-8000-000000000001', r, '13000000-0000-4000-8000-000000000021', current_date, '13000000-0000-4000-8000-000000000010');
    raise exception 'H1 failed';
  exception when check_violation then if sqlerrm not like '%not enrolled%' and sqlerrm not like '%room full%' then raise; end if; end;
  begin insert into hostel_allotment (tenant_id, room_id, student_person_id, from_date, created_by)
    values ('10000000-0000-4000-8000-000000000001', r2, '13000000-0000-4000-8000-000000000020', current_date, '13000000-0000-4000-8000-000000000010');
    raise exception 'H1 failed: two rooms';
  exception when unique_violation then null; end;
  raise notice 'H1 pass: one room at a time, campus children only';
  begin insert into hostel_allotment (tenant_id, room_id, student_person_id, from_date, created_by)
    values ('10000000-0000-4000-8000-000000000001', r, '13000000-0000-4000-8000-000000000020', current_date, '13000000-0000-4000-8000-000000000010');
    raise exception 'H2 failed';
  exception when check_violation or unique_violation then null; end;
  begin update hostel_room set active = false where id = r; raise exception 'H2 failed: closed an occupied room';
  exception when check_violation then if sqlerrm not like '%occupied%' then raise; end if; end;
  raise notice 'H2 pass: capacity holds and an occupied room stays open';
  insert into hostel_outing (tenant_id, student_person_id, expected_back, reason, authorised_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', now() + interval '1 day', 'Weekend home', '13000000-0000-4000-8000-000000000010') returning id into o;
  begin insert into hostel_outing (tenant_id, student_person_id, expected_back, reason, authorised_by)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', now() + interval '2 day', 'Again', '13000000-0000-4000-8000-000000000010');
    raise exception 'H3 failed';
  exception when unique_violation then null; end;
  begin insert into hostel_outing (tenant_id, student_person_id, expected_back, reason, authorised_by)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', now() + interval '2 day', 'Not a boarder', '13000000-0000-4000-8000-000000000010');
    raise exception 'H3 failed: not a boarder';
  exception when check_violation then if sqlerrm not like '%not a boarder%' then raise; end if; end;
  update hostel_outing set in_at = now(), received_by = '13000000-0000-4000-8000-000000000010' where id = o;
  begin update hostel_outing set in_at = now() + interval '1 hour' where id = o; raise exception 'H3 failed: edited';
  exception when check_violation then null; end;
  raise notice 'H3 pass: one open outing, boarders only, return recorded once';
  insert into hostel_roll_call (tenant_id, student_person_id, call_date, status, recorded_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', current_date, 'PRESENT', '13000000-0000-4000-8000-000000000010');
  begin insert into hostel_roll_call (tenant_id, student_person_id, call_date, status, recorded_by)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', current_date, 'PRESENT', '13000000-0000-4000-8000-000000000010');
    raise exception 'H4 failed';
  exception when check_violation then if sqlerrm not like '%not a boarder%' then raise; end if; end;
  begin delete from hostel_roll_call; raise exception 'H4 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  update hostel_allotment set to_date = current_date where id = a;
  begin update hostel_allotment set to_date = current_date + 1 where id = a; raise exception 'H5 failed';
  exception when check_violation then null; end;
  raise notice 'H4 pass: roll call for boarders only and kept';
  raise notice 'H5 pass: an ended allotment is closed';
end $$;
rollback;
