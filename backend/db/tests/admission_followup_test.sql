-- B133 admission follow-ups. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into admission_application (id, tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name, guardian_given_name, guardian_mobile_e164, source, created_by)
  select '4a000000-0000-4000-8000-0000000000f1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
         g.id, 'Followup Child', 'Guardian', '+919800011122', 'PHONE', '13000000-0000-4000-8000-000000000002'
    from grade_level g join programme p on p.id = g.programme_id where p.campus_id = '12000000-0000-4000-8000-000000000001' limit 1;
create function pg_temp.fu(due date, act text default 'Call the family') returns uuid language sql as $$
  insert into admission_followup (tenant_id, application_id, due_on, action, created_by)
  values ('10000000-0000-4000-8000-000000000001', '4a000000-0000-4000-8000-0000000000f1', due, act, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.fu(date, text) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AF1: a follow-up is for a live application, due from today to 180 days ahead.
do $$ declare today date := (now() at time zone 'Asia/Kolkata')::date; begin
  begin perform pg_temp.fu(today - 1); raise exception 'AF1 failed: due in the past'; exception when check_violation then null; end;
  begin perform pg_temp.fu(today + 181); raise exception 'AF1 failed: due too far ahead'; exception when check_violation then null; end;
  begin perform pg_temp.fu(today, 'x'); raise exception 'AF1 failed: no real action'; exception when check_violation then null; end;
  perform pg_temp.fu(today + 3);
  raise notice 'AF1 pass';
end $$;

-- AF2: closing needs who and, for done, the outcome; once closed it is final; it is never edited or deleted.
do $$ declare p uuid; begin
  select id into p from admission_followup where application_id = '4a000000-0000-4000-8000-0000000000f1';
  begin update admission_followup set status = 'DONE', closed_by = '13000000-0000-4000-8000-000000000002', closed_at = now() where id = p;
    raise exception 'AF2 failed: done without an outcome'; exception when check_violation then null; end;
  begin update admission_followup set action = 'Something else entirely' where id = p; raise exception 'AF2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  update admission_followup set status = 'DONE', outcome = 'Spoke to the mother; visit booked', closed_by = '13000000-0000-4000-8000-000000000002', closed_at = now() where id = p;
  begin update admission_followup set status = 'CANCELLED', closed_by = '13000000-0000-4000-8000-000000000002', closed_at = now() where id = p;
    raise exception 'AF2 failed: closed twice'; exception when check_violation then null; end;
  raise notice 'AF2 pass';
end $$;

-- AF3: a closed application takes no new follow-up; another school sees none.
do $$ begin
  reset role;
  update admission_application set status = 'WITHDRAWN' where id = '4a000000-0000-4000-8000-0000000000f1';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  begin perform pg_temp.fu((now() at time zone 'Asia/Kolkata')::date + 1); raise exception 'AF3 failed: follow-up on a withdrawn application';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from admission_followup) then raise exception 'AF3 failed: other school sees follow-ups'; end if;
  raise notice 'AF3 pass';
end $$;
rollback;
\echo admission_followup_test OK
