-- B87 support concerns. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.concern(student uuid default '13000000-0000-4000-8000-000000000020') returns uuid language sql as $$
  insert into support_concern (tenant_id, student_person_id, category, description, raised_by)
  values ('10000000-0000-4000-8000-000000000001', student, 'WELLBEING', 'Has been very quiet for two weeks', '13000000-0000-4000-8000-000000000002')
  returning id $$;

-- SC1: a concern is about an enrolled child, starts open and cannot be edited or deleted.
do $$ declare c uuid; begin
  begin perform pg_temp.concern('13000000-0000-4000-8000-000000000001'); raise exception 'SC1 failed: a non-pupil accepted';
  exception when check_violation then null; end;
  c := pg_temp.concern();
  begin update support_concern set description = 'Something else entirely here' where id = c; raise exception 'SC1 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from support_concern where id = c; raise exception 'SC1 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'SC1 pass: concerns are about pupils and are kept as written';
end $$;

-- SC2: it is handled once: taken into a case, or declined with a note.
do $$ declare c uuid := pg_temp.concern(); d uuid := pg_temp.concern(); k uuid; begin
  begin update support_concern set status = 'DECLINED', handled_by = '13000000-0000-4000-8000-000000000001', handled_at = now(), handled_note = 'no' where id = d;
    raise exception 'SC2 failed: declined without a real note';
  exception when check_violation then null; end;
  update support_concern set status = 'DECLINED', handled_by = '13000000-0000-4000-8000-000000000001', handled_at = now(), handled_note = 'Already known to the class teacher' where id = d;
  begin update support_concern set status = 'OPEN', handled_by = null, handled_at = null, handled_note = null where id = d;
    raise exception 'SC2 failed: reopened';
  exception when check_violation then null; end;
  begin update support_concern set status = 'TAKEN', handled_by = '13000000-0000-4000-8000-000000000001', handled_at = now() where id = c;
    raise exception 'SC2 failed: taken without a case';
  exception when check_violation then null; end;
  insert into student_support_case (tenant_id, student_person_id, category, title, opened_by)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'WELLBEING', 'From concern', '13000000-0000-4000-8000-000000000001') returning id into k;
  update support_concern set status = 'TAKEN', case_id = k, handled_by = '13000000-0000-4000-8000-000000000001', handled_at = now() where id = c;
  begin update support_concern set status = 'DECLINED', case_id = null, handled_note = 'Changed my mind later' where id = c;
    raise exception 'SC2 failed: handled twice';
  exception when check_violation then null; end;
  raise notice 'SC2 pass: handled once';
end $$;

rollback;
