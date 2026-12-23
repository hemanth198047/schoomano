-- B159 staff contracts and the exit workflow. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002';
begin
  insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values (t, ravi, c, 'E-EX-1', 'Teacher', 'FULL_TIME', '2020-04-01');
end $$;
set local role schoomano_app;

-- SC1: one running contract at a time; fixed-term needs an end date; a contract is closed once and never deleted.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002'; cid uuid;
begin
  begin insert into staff_contract (tenant_id, person_id, kind, starts_on, recorded_by) values (t, ravi, 'FIXED_TERM', '2024-04-01', me);
    raise exception 'SC1 failed: fixed term without end'; exception when check_violation then null; end;
  insert into staff_contract (tenant_id, person_id, kind, starts_on, ends_on, recorded_by) values (t, ravi, 'PROBATION', '2024-04-01', '2024-09-30', me) returning id into cid;
  begin insert into staff_contract (tenant_id, person_id, kind, starts_on, recorded_by) values (t, ravi, 'PERMANENT', '2024-10-01', me);
    raise exception 'SC1 failed: two running contracts'; exception when unique_violation then null; end;
  begin update staff_contract set status = 'ENDED', closed_on = '2024-03-01' where id = cid; raise exception 'SC1 failed: closed before start'; exception when check_violation then null; end;
  update staff_contract set status = 'ENDED', closed_on = '2024-09-30' where id = cid;
  begin update staff_contract set status = 'ENDED', closed_on = '2024-10-30' where id = cid; raise exception 'SC1 failed: closed twice'; exception when check_violation then null; end;
  insert into staff_contract (tenant_id, person_id, kind, starts_on, recorded_by) values (t, ravi, 'PERMANENT', '2024-10-01', me);
  begin delete from staff_contract where id = cid; raise exception 'SC1 failed: deleted'; exception when insufficient_privilege or check_violation then null; end;
  raise notice 'SC1 pass';
end $$;

-- SX1: an exit completes only after all four clearances; a closed exit is final; one open exit per person.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001'; ravi uuid := '13000000-0000-4000-8000-000000000002'; x uuid; i text;
begin
  insert into staff_exit (tenant_id, person_id, last_day, reason, started_by) values (t, ravi, current_date + 30, 'Moving to another city', me) returning id into x;
  begin insert into staff_exit (tenant_id, person_id, last_day, reason, started_by) values (t, ravi, current_date + 40, 'Second try', me); raise exception 'SX1 failed: two open exits'; exception when unique_violation then null; end;
  begin update staff_exit set status = 'COMPLETED', closed_by = me, closed_at = now() where id = x; raise exception 'SX1 failed: completed with no clearances'; exception when check_violation then null; end;
  foreach i in array array['HAND_OVER','ASSETS_RETURNED','FINANCE_CLEARED'] loop
    insert into staff_exit_item (tenant_id, exit_id, item, done_by) values (t, x, i, me);
  end loop;
  begin update staff_exit set status = 'COMPLETED', closed_by = me, closed_at = now() where id = x; raise exception 'SX1 failed: completed with three clearances'; exception when check_violation then null; end;
  begin insert into staff_exit_item (tenant_id, exit_id, item, done_by) values (t, x, 'HAND_OVER', me); raise exception 'SX1 failed: duplicate item'; exception when unique_violation then null; end;
  insert into staff_exit_item (tenant_id, exit_id, item, done_by) values (t, x, 'ACCESS_REMOVED', me);
  update staff_exit set status = 'COMPLETED', closed_by = me, closed_at = now() where id = x;
  begin update staff_exit set status = 'WITHDRAWN', closed_by = me, closed_at = now() where id = x; raise exception 'SX1 failed: closed exit reopened'; exception when check_violation then null; end;
  begin insert into staff_exit_item (tenant_id, exit_id, item, done_by) values (t, x, 'HAND_OVER', me); raise exception 'SX1 failed: item on closed exit'; exception when check_violation or unique_violation then null; end;
  raise notice 'SX1 pass';
end $$;
rollback;
\echo staff_exit_test OK
