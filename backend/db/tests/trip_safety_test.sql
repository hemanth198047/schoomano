-- B125 trip safety. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into trip (id, tenant_id, campus_id, academic_year_id, name, destination, trip_date, consent_deadline, created_by) values
  ('1e000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
   'Safety walk', 'Lalbagh', (now() at time zone 'Asia/Kolkata')::date + 10, (now() at time zone 'Asia/Kolkata')::date + 5, '13000000-0000-4000-8000-000000000002'),
  ('1e000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
   'Old walk', 'Cubbon Park', (now() at time zone 'Asia/Kolkata')::date + 10, (now() at time zone 'Asia/Kolkata')::date + 5, '13000000-0000-4000-8000-000000000002');
insert into trip_participant (tenant_id, trip_id, student_person_id) values
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000020');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- TS1: the plan needs a real risk assessment, a ratio and an emergency line; it can be rewritten while the trip is open.
do $$ begin
  begin insert into trip_plan (tenant_id, trip_id, risk_assessment, max_students_per_staff, emergency_line, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', 'too short', 10, '+91 80 1234 5678', '13000000-0000-4000-8000-000000000002');
    raise exception 'TS1 failed: tiny assessment accepted';
  exception when check_violation then null; end;
  begin insert into trip_plan (tenant_id, trip_id, risk_assessment, max_students_per_staff, emergency_line, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', 'Crossing roads, heat, water, first aid kit carried.', 0, '+91 80 1234 5678', '13000000-0000-4000-8000-000000000002');
    raise exception 'TS1 failed: zero ratio accepted';
  exception when check_violation then null; end;
  insert into trip_plan (tenant_id, trip_id, risk_assessment, max_students_per_staff, emergency_line, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', 'Crossing roads, heat, water, first aid kit carried.', 10, '+91 80 1234 5678', '13000000-0000-4000-8000-000000000002');
  update trip_plan set max_students_per_staff = 8 where trip_id = '1e000000-0000-4000-8000-0000000000a1';
  if (select max_students_per_staff from trip_plan where trip_id = '1e000000-0000-4000-8000-0000000000a1') <> 8 then raise exception 'TS1 failed: not rewritten'; end if;
  raise notice 'TS1 pass';
end $$;

-- TS2: one lead only, and a person is named once; staff list and plan freeze when the trip is finished.
do $$ begin
  insert into trip_staff (tenant_id, trip_id, staff_person_id, role, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000002', 'LEAD', '13000000-0000-4000-8000-000000000002');
  begin insert into trip_staff (tenant_id, trip_id, staff_person_id, role, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000001', 'LEAD', '13000000-0000-4000-8000-000000000002');
    raise exception 'TS2 failed: two leads';
  exception when unique_violation then null; end;
  insert into trip_staff (tenant_id, trip_id, staff_person_id, role, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000001', 'ATTENDANT', '13000000-0000-4000-8000-000000000002');
  insert into trip_plan (tenant_id, trip_id, risk_assessment, max_students_per_staff, emergency_line, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a2', 'Crossing roads, heat, water, first aid kit carried.', 10, '+91 80 1234 5678', '13000000-0000-4000-8000-000000000002');
  update trip set status = 'CANCELLED' where id = '1e000000-0000-4000-8000-0000000000a2';
  begin update trip_plan set max_students_per_staff = 5 where trip_id = '1e000000-0000-4000-8000-0000000000a2';
    raise exception 'TS2 failed: plan changed on a cancelled trip';
  exception when check_violation then null; end;
  begin insert into trip_staff (tenant_id, trip_id, staff_person_id, role, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a2', '13000000-0000-4000-8000-000000000001', 'ATTENDANT', '13000000-0000-4000-8000-000000000002');
    raise exception 'TS2 failed: staff added to a cancelled trip';
  exception when check_violation then null; end;
  raise notice 'TS2 pass';
end $$;

-- TS3: a reminder reaches the guardians of a child who has not answered, once a day; not once the child answered or the trip closed.
do $$ declare n int; begin
  n := trip_remind_consent('1e000000-0000-4000-8000-0000000000a1');
  if n < 1 then raise exception 'TS3 failed: nobody reminded (%)', n; end if;
  if trip_remind_consent('1e000000-0000-4000-8000-0000000000a1') <> 0 then raise exception 'TS3 failed: reminded twice in a day'; end if;
  if (select count(*) from trip_reminder where trip_id = '1e000000-0000-4000-8000-0000000000a1') <> 1 then raise exception 'TS3 failed: reminder not recorded'; end if;
  begin perform trip_remind_consent('1e000000-0000-4000-8000-0000000000a2'); raise exception 'TS3 failed: reminded for a cancelled trip';
  exception when check_violation then null; end;
  raise notice 'TS3 pass';
end $$;

-- TS4: the day sheet lists guardians only of children whose latest answer is "given".
do $$ begin
  if exists (select 1 from trip_day_contacts('1e000000-0000-4000-8000-0000000000a1')) then raise exception 'TS4 failed: contacts before consent'; end if;
  insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'GIVEN');
  if (select count(*) from trip_day_contacts('1e000000-0000-4000-8000-0000000000a1')) < 1 then raise exception 'TS4 failed: no contacts after consent'; end if;
  insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'DECLINED');
  if exists (select 1 from trip_day_contacts('1e000000-0000-4000-8000-0000000000a1')) then raise exception 'TS4 failed: declined child still listed'; end if;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from trip_plan) or exists (select 1 from trip_staff) then raise exception 'TS4 failed: other school sees plans'; end if;
  raise notice 'TS4 pass';
end $$;
rollback;
\echo trip_safety_test OK
