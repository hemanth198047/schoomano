-- B165 support case messages for guardians. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into student_support_case (id, tenant_id, student_person_id, category, title, opened_by)
  values ('4b000000-0000-4000-8000-0000000000f1', '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'LEARNING', 'Reading support', '13000000-0000-4000-8000-000000000002');
create function pg_temp.sh(child uuid, txt text default 'We have started extra reading help.') returns uuid language sql as $$
  insert into support_share (tenant_id, case_id, student_person_id, summary, shared_by)
  values ('10000000-0000-4000-8000-000000000001', '4b000000-0000-4000-8000-0000000000f1', child, txt, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.sh(uuid, text) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- SS1: a message is for the child of its case, with real text.
do $$ begin
  begin perform pg_temp.sh('13000000-0000-4000-8000-000000000021'); raise exception 'SS1 failed: another child'; exception when check_violation then null; end;
  begin perform pg_temp.sh('13000000-0000-4000-8000-000000000020', 'ok'); raise exception 'SS1 failed: too short'; exception when check_violation then null; end;
  perform pg_temp.sh('13000000-0000-4000-8000-000000000020');
  raise notice 'SS1 pass';
end $$;

-- SS2: it can be withdrawn once, never edited or deleted; another school sees none.
do $$ declare m uuid; me uuid := '13000000-0000-4000-8000-000000000002'; begin
  select id into m from support_share;
  begin update support_share set summary = 'Something else entirely' where id = m; raise exception 'SS2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from support_share where id = m; raise exception 'SS2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  update support_share set withdrawn_by = me, withdrawn_at = now() where id = m;
  begin update support_share set withdrawn_by = me, withdrawn_at = now() + interval '1 hour' where id = m; raise exception 'SS2 failed: withdrawn twice';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from support_share) then raise exception 'SS2 failed: other school sees messages'; end if;
  raise notice 'SS2 pass';
end $$;
rollback;
\echo support_share_test OK
