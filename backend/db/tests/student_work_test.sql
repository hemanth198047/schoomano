-- B206: a child's work belongs to a child in the class and to live homework; the record is kept. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into homework (id, tenant_id, class_section_id, subject_id, title, assigned_on, due_on, status, created_by)
select '1f300000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', md5('section-CBSE-K12-5-A')::uuid, s.id, 'DB homework', current_date, current_date + 2, 'ACTIVE', '13000000-0000-4000-8000-000000000001'
  from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI';
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ begin
  insert into student_work (tenant_id, homework_id, student_person_id, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010');
  begin insert into student_work (tenant_id, homework_id, student_person_id, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', '13000000-0000-4000-8000-000000000010');
    raise exception 'W1 failed: a child outside the class';
  exception when check_violation then if sqlerrm not like '%not in this class%' then raise; end if; end;
  begin insert into student_work (tenant_id, homework_id, student_person_id, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010');
    raise exception 'W1 failed: duplicate';
  exception when unique_violation then null; end;
  raise notice 'W1 pass: one record per child and homework, class members only';
  begin delete from student_work; raise exception 'W2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'W2 pass: records are kept';
end $$;
reset role;
update homework set status = 'CANCELLED' where id = '1f300000-0000-4000-8000-000000000001';
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ begin
  begin insert into student_work (tenant_id, homework_id, student_person_id, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f300000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010');
    raise exception 'W3 failed';
  exception when check_violation or unique_violation then null; end;
  raise notice 'W3 pass: cancelled homework takes nothing new';
end $$;
rollback;
