-- B151 staff attendance. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002'; asha uuid := '13000000-0000-4000-8000-000000000001';
begin
  insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values
    (t, ravi, c, 'E-SA-1', 'Teacher', 'FULL_TIME', '2020-04-01');
  insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, status, decided_by, decided_at)
    values (t, ravi, c, '15000000-0000-4000-8000-000000000001', 'CASUAL', current_date - 6, current_date - 5, 2, 'APPROVED', asha, now());
end $$;
set local role schoomano_app;

-- SA1: a mark needs staff of this campus, a day that is not in the future and inside their employment.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002'; asha uuid := '13000000-0000-4000-8000-000000000001';
  id1 uuid;
begin
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, '13000000-0000-4000-8000-000000000010', current_date - 1, 'PRESENT', asha);
    raise exception 'SA1 failed: a non-staff person'; exception when foreign_key_violation then null; end;
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, '12000000-0000-4000-8000-000000000002', ravi, current_date - 1, 'PRESENT', asha);
    raise exception 'SA1 failed: another campus'; exception when check_violation then null; end;
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date + 2, 'PRESENT', asha);
    raise exception 'SA1 failed: future day'; exception when check_violation then null; end;
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, '2019-01-07', 'PRESENT', asha);
    raise exception 'SA1 failed: before joining'; exception when check_violation then null; end;
  insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date - 1, 'LATE', asha) returning id into id1;
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date - 1, 'PRESENT', asha);
    raise exception 'SA1 failed: two marks for a day'; exception when unique_violation then null; end;
  update staff_attendance set status = 'HALF_DAY', note = 'Left at noon', marked_by = asha where id = id1;
  raise notice 'SA1 pass';
end $$;

-- SA2: approved leave and the register agree.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002'; asha uuid := '13000000-0000-4000-8000-000000000001';
begin
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date - 3, 'ON_LEAVE', asha);
    raise exception 'SA2 failed: on leave without approved leave'; exception when check_violation then null; end;
  begin insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date - 6, 'ABSENT', asha);
    raise exception 'SA2 failed: absent on approved leave'; exception when check_violation then null; end;
  insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, marked_by) values (t, c, ravi, current_date - 6, 'ON_LEAVE', asha);
  raise notice 'SA2 pass';
end $$;

-- SA3: even the owner cannot delete a mark or move it to another day.
reset role;
do $$ begin
  begin update staff_attendance set on_date = current_date - 2 where on_date = current_date - 1; raise exception 'SA3 failed: moved a mark'; exception when check_violation then null; end;
  begin delete from staff_attendance; raise exception 'SA3 failed: delete'; exception when check_violation then null; end;
  if (select count(*) from staff_attendance) < 2 then raise exception 'SA3 failed: delete went through'; end if;
  raise notice 'SA3 pass';
end $$;
rollback;
\echo staff_attendance_test OK
