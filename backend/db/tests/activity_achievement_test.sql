-- B80 activity achievements. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into activity (id, tenant_id, campus_id, academic_year_id, name, kind) values
  ('1e000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Chess AA', 'CLUB');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
insert into activity_member (tenant_id, activity_id, student_person_id, joined_on) values
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '2026-06-01');

-- AA1: only for a member on that date, never in the future, well-formed.
do $$ begin
  begin insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Winner', 'SCHOOL', '2026-05-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'AA1 failed: before the child joined';
  exception when check_violation then null; end;
  begin insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', 'Winner', 'SCHOOL', '2026-07-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'AA1 failed: not a member';
  exception when check_violation then null; end;
  begin insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Winner', 'SCHOOL', (now() at time zone 'Asia/Kolkata')::date + 3, '13000000-0000-4000-8000-000000000002');
    raise exception 'AA1 failed: future date';
  exception when check_violation then null; end;
  begin insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Winner', 'GALACTIC', '2026-07-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'AA1 failed: unknown level';
  exception when check_violation then null; end;
  insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Winner, inter-school quiz', 'DISTRICT', '2026-07-01', '13000000-0000-4000-8000-000000000002');
  raise notice 'AA1 pass: an achievement needs a member on that date';
end $$;

-- AA2: never edited or deleted; voiding needs who and a real reason, once, and changes nothing else.
do $$ begin
  begin update activity_achievement set title = 'Gold'; raise exception 'AA2 failed: edited';
  exception when check_violation then null; end;
  begin delete from activity_achievement; raise exception 'AA2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin update activity_achievement set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000002', void_reason = 'short';
    raise exception 'AA2 failed: thin reason';
  exception when check_violation then null; end;
  begin update activity_achievement set level = 'NATIONAL', voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000002', void_reason = 'Recorded for the wrong child';
    raise exception 'AA2 failed: changed while voiding';
  exception when check_violation then null; end;
  update activity_achievement set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000002', void_reason = 'Recorded for the wrong child';
  begin update activity_achievement set voided_at = null, voided_by = null, void_reason = null; raise exception 'AA2 failed: void undone';
  exception when check_violation then null; end;
  begin update activity_achievement set void_reason = 'A different long reason'; raise exception 'AA2 failed: voided twice';
  exception when check_violation then null; end;
  raise notice 'AA2 pass: achievements are only ever voided, once';
end $$;

-- AA3: another school sees nothing.
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
do $$ begin
  if (select count(*) from activity_achievement) <> 0 then raise exception 'AA3 failed: another tenant sees achievements'; end if;
  raise notice 'AA3 pass: tenant isolation';
end $$;
rollback;
