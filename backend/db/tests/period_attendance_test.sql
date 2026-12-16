-- B141 attendance by lesson. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare yr uuid; sec uuid := md5('section-CBSE-K12-7-A')::uuid; p uuid := md5('period-north-1')::uuid; stu uuid := '13000000-0000-4000-8000-0000000008b1';
begin
  select academic_year_id into yr from class_section where id = sec;
  insert into person (id, tenant_id, school_ref, given_name, family_name) values (stu, '10000000-0000-4000-8000-000000000001', 'STU-PA-1', 'Pia', 'Period');
  insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id, class_section_id)
    select '10000000-0000-4000-8000-000000000001', stu, y.campus_id, y.id, (select programme_id from grade_level g where g.id = c.grade_level_id), c.id
      from class_section c join academic_year y on y.id = c.academic_year_id where c.id = sec;
  insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id, subject_id, teacher_person_id)
    select '10000000-0000-4000-8000-000000000001', yr, sec, extract(isodow from (now() at time zone 'Asia/Kolkata')::date - 1)::int, p,
           (select id from subject limit 1), '13000000-0000-4000-8000-000000000002'
     where not exists (select 1 from timetable_entry where class_section_id = sec and period_id = p
                         and day_of_week = extract(isodow from (now() at time zone 'Asia/Kolkata')::date - 1)::int);
  insert into ids values ('sec', sec), ('p', p), ('stu', stu);
end $$;
set local role schoomano_app;

-- PA1: a mark needs a real lesson, an enrolled student and a day that has begun.
do $$ declare sec uuid; p uuid; stu uuid; d date := (now() at time zone 'Asia/Kolkata')::date - 1; t uuid := '10000000-0000-4000-8000-000000000001'; teacher uuid := '13000000-0000-4000-8000-000000000002';
begin
  select v into sec from ids where k='sec'; select v into p from ids where k='p'; select v into stu from ids where k='stu';
  begin insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d + 3, p, stu, 'PRESENT', teacher);
    raise exception 'PA1 failed: future day'; exception when check_violation then null; end;
  begin insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d, md5('period-north-2')::uuid, stu, 'PRESENT', teacher);
    raise exception 'PA1 failed: no lesson then'; exception when check_violation then null; end;
  begin insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d, p, '13000000-0000-4000-8000-000000000020', 'PRESENT', teacher);
    raise exception 'PA1 failed: not enrolled'; exception when check_violation then null; end;
  begin insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d, p, stu, 'LEAVE', teacher);
    raise exception 'PA1 failed: bad status'; exception when check_violation then null; end;
  insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d, p, stu, 'PRESENT', teacher);
  begin insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by) values (t, sec, d, p, stu, 'ABSENT', teacher);
    raise exception 'PA1 failed: duplicate'; exception when unique_violation then null; end;
  raise notice 'PA1 pass';
end $$;

-- PA2: a mark may change status (leaving history) but not move; marks are never deleted; history is append-only.
do $$ declare sec uuid; p uuid; stu uuid; d date := (now() at time zone 'Asia/Kolkata')::date - 1; m uuid;
begin
  select v into sec from ids where k='sec'; select v into p from ids where k='p'; select v into stu from ids where k='stu';
  select id into m from period_attendance where student_person_id = stu;
  update period_attendance set status = 'ABSENT' where id = m;
  if (select count(*) from period_attendance_history where mark_id = m) <> 2 then raise exception 'PA2 failed: history'; end if;
  begin update period_attendance set on_date = d - 7 where id = m; raise exception 'PA2 failed: moved'; exception when check_violation or insufficient_privilege then null; end;
  begin delete from period_attendance where id = m; raise exception 'PA2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  begin update period_attendance_history set status = 'PRESENT' where mark_id = m; raise exception 'PA2 failed: history edited'; exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update period_attendance set on_date = d - 7 where id = m; raise exception 'PA2 failed: moved by owner'; exception when check_violation then null; end;
  begin delete from period_attendance where id = m; raise exception 'PA2 failed: deleted by owner'; exception when check_violation then null; end;
  begin update period_attendance_history set status = 'PRESENT' where mark_id = m; raise exception 'PA2 failed: history edited by owner'; exception when check_violation then null; end;
  raise notice 'PA2 pass';
end $$;
rollback;
\echo period_attendance_test OK
