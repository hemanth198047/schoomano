-- B112 concessions. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into fee_head (id, tenant_id, campus_id, code, name) values
  ('1f200000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'CON-T', 'Concession tuition'),
  ('1f200000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'CON-O', 'Other campus head');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- FC1: values make sense, one running concession per child, year and head, and only for an enrolled child and a head of the year's campus.
do $$ declare stu uuid; yr uuid; begin
  select e.student_person_id, e.academic_year_id into stu, yr from student_enrollment e
    join academic_year y on y.id = e.academic_year_id where y.campus_id = '12000000-0000-4000-8000-000000000001' limit 1;
  insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, 'PERCENT', 25, 'Staff child', '13000000-0000-4000-8000-000000000001');
  begin insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, 'PERCENT', 10, 'Second for all heads', '13000000-0000-4000-8000-000000000001');
    raise exception 'FC1 failed: two running concessions for all heads';
  exception when unique_violation then null; end;
  insert into fee_concession (tenant_id, academic_year_id, student_person_id, fee_head_id, kind, amount_paise, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, '1f200000-0000-4000-8000-000000000001', 'FIXED', 500000, 'Scholarship', '13000000-0000-4000-8000-000000000001');
  begin insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, amount_paise, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, 'PERCENT', 101, null, 'Too much', '13000000-0000-4000-8000-000000000001');
    raise exception 'FC1 failed: over 100 percent';
  exception when check_violation then null; end;
  begin insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, amount_paise, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, 'FIXED', 10, 100, 'Both values set', '13000000-0000-4000-8000-000000000001');
    raise exception 'FC1 failed: a percentage on a fixed concession';
  exception when check_violation then null; end;
  begin insert into fee_concession (tenant_id, academic_year_id, student_person_id, fee_head_id, kind, percent, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, '1f200000-0000-4000-8000-000000000002', 'PERCENT', 5, 'Head of other campus', '13000000-0000-4000-8000-000000000001');
    raise exception 'FC1 failed: head of another campus';
  exception when check_violation then null; end;
  begin insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, '13000000-0000-4000-8000-000000000001', 'PERCENT', 5, 'Not a pupil', '13000000-0000-4000-8000-000000000001');
    raise exception 'FC1 failed: child not enrolled';
  exception when check_violation then null; end;
  raise notice 'FC1 pass: concessions are sensible, single and enrolled-only';
end $$;

-- FC2: a concession ends once and is otherwise permanent; ending it frees the slot for a new one.
do $$ declare c uuid; stu uuid; yr uuid; begin
  select id, student_person_id, academic_year_id into c, stu, yr from fee_concession where fee_head_id is null limit 1;
  begin update fee_concession set percent = 90 where id = c; raise exception 'FC2 failed: percentage edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from fee_concession where id = c; raise exception 'FC2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  update fee_concession set revoked_at = now(), revoked_by = '13000000-0000-4000-8000-000000000001' where id = c;
  begin update fee_concession set revoked_at = now(), revoked_by = '13000000-0000-4000-8000-000000000001' where id = c;
    raise exception 'FC2 failed: ended twice';
  exception when check_violation then null; end;
  insert into fee_concession (tenant_id, academic_year_id, student_person_id, kind, percent, reason, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, stu, 'PERCENT', 10, 'Replacement concession', '13000000-0000-4000-8000-000000000001');
  raise notice 'FC2 pass: ended once, then replaceable';
end $$;
rollback;
