-- B76 half-day leave. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001', 'E-HD1', 'Teacher', 'FULL_TIME', '2020-04-01');
insert into leave_allowance (tenant_id, campus_id, academic_year_id, leave_type, days) values
  ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'CASUAL', 0.5);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- HD1: a half day is one date and counts as exactly half a day.
do $$ begin
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'CASUAL', '2026-12-01', '2026-12-02', 0.5, 'FIRST');
    raise exception 'HD1 failed: half day over two dates';
  exception when check_violation then null; end;
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'CASUAL', '2026-12-01', '2026-12-01', 1, 'FIRST');
    raise exception 'HD1 failed: half day counted as a whole day';
  exception when check_violation then null; end;
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'CASUAL', '2026-12-01', '2026-12-01', 0.5, 'MIDDLE');
    raise exception 'HD1 failed: unknown half';
  exception when check_violation then null; end;
  insert into leave_request (id, tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('1c000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'CASUAL', '2026-12-01', '2026-12-01', 0.5, 'FIRST');
  raise notice 'HD1 pass: a half day is one date and half a day';
end $$;

-- HD2: the other half of the same date may be requested; the same half, or a whole day over it, may not.
do $$ begin
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'SICK', '2026-12-01', '2026-12-01', 0.5, 'FIRST');
    raise exception 'HD2 failed: the same half twice';
  exception when check_violation then null; end;
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'SICK', '2026-12-01', '2026-12-01', 1);
    raise exception 'HD2 failed: a whole day over a half day';
  exception when check_violation then null; end;
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'SICK', '2026-11-30', '2026-12-02', 3);
    raise exception 'HD2 failed: a longer leave over a half day';
  exception when check_violation then null; end;
  insert into leave_request (id, tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, half_day) values
    ('1c000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'CASUAL', '2026-12-01', '2026-12-01', 0.5, 'SECOND');
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'SICK', '2026-12-01', '2026-12-01', 1);
    raise exception 'HD2 failed: a whole day over two halves';
  exception when check_violation then null; end;
  raise notice 'HD2 pass: the two halves of a date can both be taken, nothing else overlaps them';
end $$;

-- HD3: half days use the balance by half: with half a day allowed, the second half cannot also be approved.
do $$ begin
  update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001' where id = '1c000000-0000-4000-8000-0000000000a1';
  begin update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001' where id = '1c000000-0000-4000-8000-0000000000a2';
    raise exception 'HD3 failed: approved beyond the balance';
  exception when check_violation then null; end;
  raise notice 'HD3 pass: halves count against the balance';
end $$;

-- HD4: the half cannot be changed after the request (checked as the owner, since the app role may not update it at all).
reset role;
do $$ begin
  begin update leave_request set half_day = 'SECOND' where id = '1c000000-0000-4000-8000-0000000000a1';
    raise exception 'HD4 failed: half changed';
  exception when check_violation then null; end;
  begin update leave_request set half_day = null, days = 0.5 where id = '1c000000-0000-4000-8000-0000000000a1';
    raise exception 'HD4 failed: half removed';
  exception when check_violation then null; end;
  raise notice 'HD4 pass: the half is fixed';
end $$;
rollback;
