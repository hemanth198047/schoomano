-- B89 safeguarding case team. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.report() returns uuid language sql as $$
  insert into safeguarding_report (tenant_id, student_person_id, category, severity, description, reported_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'OTHER', 'LOW', 'A concern worth recording here', '13000000-0000-4000-8000-000000000002')
  returning id $$;
create function pg_temp.add(r uuid, p uuid) returns void language sql as $$
  insert into safeguarding_case_team (tenant_id, report_id, person_id, added_by)
  values ('10000000-0000-4000-8000-000000000001', r, p, '13000000-0000-4000-8000-000000000003') $$;

-- CT1: only staff can be named; the child cannot, and nobody is named twice at once.
do $$ declare r uuid := pg_temp.report(); begin
  perform pg_temp.add(r, '13000000-0000-4000-8000-000000000004');
  begin perform pg_temp.add(r, '13000000-0000-4000-8000-000000000020'); raise exception 'CT1 failed: pupil named';
  exception when check_violation then null; end;
  begin perform pg_temp.add(r, '13000000-0000-4000-8000-000000000004'); raise exception 'CT1 failed: named twice';
  exception when unique_violation then null; end;
  begin perform pg_temp.add(r, '13000000-0000-4000-8000-000000000010'); raise exception 'CT1 failed: person with no role named';
  exception when check_violation or foreign_key_violation then null; end;
  raise notice 'CT1 pass: only staff, once at a time';
end $$;

-- CT2: removal is recorded once, history is permanent, re-adding works, a closed report takes no one.
do $$ declare r uuid := pg_temp.report(); begin
  perform pg_temp.add(r, '13000000-0000-4000-8000-000000000004');
  update safeguarding_case_team set removed_at = now(), removed_by = '13000000-0000-4000-8000-000000000003' where report_id = r;
  begin update safeguarding_case_team set removed_at = now() where report_id = r; raise exception 'CT2 failed: removed twice';
  exception when check_violation then null; end;
  begin update safeguarding_case_team set person_id = '13000000-0000-4000-8000-000000000002' where report_id = r; raise exception 'CT2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from safeguarding_case_team where report_id = r; raise exception 'CT2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  perform pg_temp.add(r, '13000000-0000-4000-8000-000000000004');
  update safeguarding_report set status = 'TRIAGED' where id = r;
  update safeguarding_report set status = 'CLOSED' where id = r;
  begin perform pg_temp.add(r, '13000000-0000-4000-8000-000000000002'); raise exception 'CT2 failed: named on a closed report';
  exception when check_violation then null; end;
  raise notice 'CT2 pass: removal once, history kept, closed report takes no one';
end $$;

rollback;
