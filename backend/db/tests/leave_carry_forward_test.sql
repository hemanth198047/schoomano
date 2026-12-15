-- B132 leave carried forward. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001', 'E-CF1', 'Teacher', 'FULL_TIME', '2020-04-01');
insert into leave_allowance (tenant_id, campus_id, academic_year_id, leave_type, days) values
  ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'EARNED', 1);
insert into leave_request (id, tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days) values
  ('1c000000-0000-4000-8000-0000000000b1', '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'EARNED', '2026-12-07', '2026-12-08', 2);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- CF1: without carried days a 2-day request does not fit a 1-day allowance.
do $$ begin
  begin update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001' where id = '1c000000-0000-4000-8000-0000000000b1';
    raise exception 'CF1 failed: approved beyond the allowance';
  exception when check_violation then null; end;
  raise notice 'CF1 pass';
end $$;

-- CF2: carried days need a staff member, a real reason, a sensible size, someone else granting, and once per type and year.
do $$ begin
  begin insert into leave_carry_forward (tenant_id, person_id, academic_year_id, leave_type, days, reason, granted_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '15000000-0000-4000-8000-000000000001', 'EARNED', 1, 'Own grant', '13000000-0000-4000-8000-000000000002');
    raise exception 'CF2 failed: granted to oneself';
  exception when check_violation then null; end;
  begin insert into leave_carry_forward (tenant_id, person_id, academic_year_id, leave_type, days, reason, granted_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '15000000-0000-4000-8000-000000000001', 'EARNED', 0, 'Zero days', '13000000-0000-4000-8000-000000000001');
    raise exception 'CF2 failed: zero days';
  exception when check_violation then null; end;
  begin insert into leave_carry_forward (tenant_id, person_id, academic_year_id, leave_type, days, reason, granted_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '15000000-0000-4000-8000-000000000001', 'EARNED', 1, 'A child has no staff profile', '13000000-0000-4000-8000-000000000001');
    raise exception 'CF2 failed: not a staff member';
  exception when foreign_key_violation then null; end;
  insert into leave_carry_forward (tenant_id, person_id, academic_year_id, leave_type, days, reason, granted_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '15000000-0000-4000-8000-000000000001', 'EARNED', 1, 'Unused last year', '13000000-0000-4000-8000-000000000001');
  begin insert into leave_carry_forward (tenant_id, person_id, academic_year_id, leave_type, days, reason, granted_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '15000000-0000-4000-8000-000000000001', 'EARNED', 1, 'Unused last year again', '13000000-0000-4000-8000-000000000001');
    raise exception 'CF2 failed: carried twice';
  exception when unique_violation then null; end;
  raise notice 'CF2 pass';
end $$;

-- CF3: the carried day lets the 2-day request through; a third day would not fit; carried leave is never edited.
do $$ begin
  update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001' where id = '1c000000-0000-4000-8000-0000000000b1';
  begin insert into leave_request (tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001',
     '15000000-0000-4000-8000-000000000001', 'EARNED', '2026-12-10', '2026-12-10', 1);
    update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001'
     where person_id = '13000000-0000-4000-8000-000000000002' and from_date = '2026-12-10';
    raise exception 'CF3 failed: approved beyond allowance plus carried';
  exception when check_violation then null; end;
  begin update leave_carry_forward set days = 20; raise exception 'CF3 failed: carried leave edited';
  exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from leave_carry_forward) then raise exception 'CF3 failed: other school sees it'; end if;
  raise notice 'CF3 pass';
end $$;
rollback;
\echo leave_carry_forward_test OK
