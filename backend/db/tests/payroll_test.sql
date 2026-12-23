-- B167 payroll records. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002';
begin
  insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values (t, ravi, c, 'E-PR-1', 'Teacher', 'FULL_TIME', '2025-06-10');
end $$;
create function pg_temp.pr(m date, basic bigint default 5000000, ded bigint default 0) returns uuid language sql as $$
  insert into payroll_entry (tenant_id, campus_id, person_id, month, basic_paise, deductions_paise, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', m, basic, ded, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.pr(date, bigint, bigint) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- PR1: a month starts on the 1st, the person must have been in service, the net cannot be negative, one record a month.
do $$ begin
  begin perform pg_temp.pr('2025-07-15'); raise exception 'PR1 failed: not a first of the month'; exception when check_violation then null; end;
  begin perform pg_temp.pr('2025-05-01'); raise exception 'PR1 failed: before joining'; exception when check_violation then null; end;
  begin perform pg_temp.pr('2025-07-01', 1000, 5000); raise exception 'PR1 failed: negative net'; exception when check_violation then null; end;
  perform pg_temp.pr('2025-06-01');
  perform pg_temp.pr('2025-07-01', 5000000, 250000);
  begin perform pg_temp.pr('2025-07-01'); raise exception 'PR1 failed: a second record for a month'; exception when unique_violation then null; end;
  if (select net_paise from payroll_entry where month = '2025-07-01') <> 4750000 then raise exception 'PR1 failed: net not worked out'; end if;
  raise notice 'PR1 pass';
end $$;

-- PR2: a draft can change and be removed; paid is final and cannot be paid for a future day; who and month never change.
do $$ declare d uuid; p uuid; me uuid := '13000000-0000-4000-8000-000000000002'; today date := (now() at time zone 'Asia/Kolkata')::date; begin
  select id into d from payroll_entry where month = '2025-06-01';
  select id into p from payroll_entry where month = '2025-07-01';
  update payroll_entry set basic_paise = 5100000 where id = d;
  begin update payroll_entry set status = 'PAID', paid_on = today + 1, paid_by = me where id = p; raise exception 'PR2 failed: paid for a future day';
  exception when check_violation then null; end;
  begin update payroll_entry set month = '2025-08-01' where id = p; raise exception 'PR2 failed: month changed'; exception when check_violation or insufficient_privilege then null; end;
  update payroll_entry set status = 'PAID', paid_on = today, paid_by = me where id = p;
  begin update payroll_entry set basic_paise = 1 where id = p; raise exception 'PR2 failed: edited after paid'; exception when check_violation then null; end;
  begin delete from payroll_entry where id = p; raise exception 'PR2 failed: paid record removed'; exception when check_violation then null; end;
  delete from payroll_entry where id = d;
  raise notice 'PR2 pass';
end $$;

-- PR3: a month after the person left is refused; another school sees none.
do $$ begin
  reset role;
  update staff_profile set status = 'LEFT', left_on = '2025-09-20' where person_id = '13000000-0000-4000-8000-000000000002';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  begin perform pg_temp.pr('2025-10-01'); raise exception 'PR3 failed: after leaving'; exception when check_violation then null; end;
  perform pg_temp.pr('2025-09-01');
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from payroll_entry) then raise exception 'PR3 failed: other school sees payroll'; end if;
  raise notice 'PR3 pass';
end $$;
rollback;
\echo payroll_test OK
