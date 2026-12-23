-- B161 admission steps. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into admission_application (id, tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name, guardian_given_name, guardian_mobile_e164, source, created_by)
  select '4a000000-0000-4000-8000-0000000000f2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
         g.id, 'Step Child', 'Guardian', '+919800011133', 'PHONE', '13000000-0000-4000-8000-000000000002'
    from grade_level g join programme p on p.id = g.programme_id where p.campus_id = '12000000-0000-4000-8000-000000000001' limit 1;
create function pg_temp.st(due date, k text default 'INTERVIEW') returns uuid language sql as $$
  insert into admission_step (tenant_id, application_id, kind, scheduled_on, created_by)
  values ('10000000-0000-4000-8000-000000000001', '4a000000-0000-4000-8000-0000000000f2', k, due, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.st(date, text) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AS1: a step is dated from today to 180 days ahead.
do $$ declare today date := (now() at time zone 'Asia/Kolkata')::date; begin
  begin perform pg_temp.st(today - 1); raise exception 'AS1 failed: in the past'; exception when check_violation then null; end;
  begin perform pg_temp.st(today + 181); raise exception 'AS1 failed: too far ahead'; exception when check_violation then null; end;
  perform pg_temp.st(today + 2, 'ENTRANCE_TEST');
  perform pg_temp.st(today);
  raise notice 'AS1 pass';
end $$;

-- AS2: a step is recorded once with a result, not before its day; it is never edited or deleted.
do $$ declare future uuid; todays uuid; today date := (now() at time zone 'Asia/Kolkata')::date; me uuid := '13000000-0000-4000-8000-000000000002'; begin
  select id into future from admission_step where scheduled_on = today + 2;
  select id into todays from admission_step where scheduled_on = today;
  begin update admission_step set status = 'DONE', result = 'PASS', closed_by = me, closed_at = now() where id = future;
    raise exception 'AS2 failed: recorded before its day'; exception when check_violation then null; end;
  begin update admission_step set status = 'DONE', closed_by = me, closed_at = now() where id = todays;
    raise exception 'AS2 failed: done without a result'; exception when check_violation then null; end;
  begin update admission_step set scheduled_on = today + 5 where id = todays; raise exception 'AS2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  update admission_step set status = 'DONE', result = 'PASS', score = 78, closed_by = me, closed_at = now() where id = todays;
  begin update admission_step set status = 'CANCELLED', result = null, score = null, closed_by = me, closed_at = now() where id = todays;
    raise exception 'AS2 failed: closed twice'; exception when check_violation then null; end;
  begin delete from admission_step where id = todays; raise exception 'AS2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  raise notice 'AS2 pass';
end $$;

-- AS3: a closed application takes no new step; another school sees none.
do $$ begin
  reset role;
  update admission_application set status = 'WITHDRAWN' where id = '4a000000-0000-4000-8000-0000000000f2';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  begin perform pg_temp.st((now() at time zone 'Asia/Kolkata')::date + 1); raise exception 'AS3 failed: step on a withdrawn application';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from admission_step) then raise exception 'AS3 failed: other school sees steps'; end if;
  raise notice 'AS3 pass';
end $$;
rollback;
\echo admission_step_test OK
