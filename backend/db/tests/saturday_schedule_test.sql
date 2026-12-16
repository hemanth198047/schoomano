-- B146 Saturday schedules. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- SS1: a period marked as not held on Saturday takes no Saturday lesson, but still takes weekday ones; a Saturday lesson blocks the mark.
do $$ declare p4 uuid := md5('period-north-4')::uuid; p5 uuid := md5('period-north-5')::uuid; sec uuid := md5('section-CBSE-K12-8-A')::uuid;
  yr uuid; subj uuid; tch uuid := '13000000-0000-4000-8000-000000000002'; e uuid;
begin
  select academic_year_id into yr from class_section where id = sec;
  select s.id into subj from subject s join grade_level g on g.programme_id = s.programme_id join class_section c on c.grade_level_id = g.id
   where c.id = sec and s.status = 'ACTIVE' limit 1;
  delete from timetable_entry where class_section_id = sec and period_id in (p4, p5);
  update period set on_saturday = false where id = p4;
  begin insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id, subject_id, teacher_person_id)
    values ('10000000-0000-4000-8000-000000000001', yr, sec, 6, p4, subj, tch); raise exception 'SS1 failed: Saturday lesson in a weekday-only period';
  exception when check_violation then null; end;
  insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id, subject_id, teacher_person_id)
    values ('10000000-0000-4000-8000-000000000001', yr, sec, 2, p4, subj, tch);
  insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id, subject_id, teacher_person_id)
    values ('10000000-0000-4000-8000-000000000001', yr, sec, 6, p5, subj, tch);
  begin update period set on_saturday = false where id = p5; raise exception 'SS1 failed: marked with Saturday lessons';
  exception when check_violation then null; end;
  raise notice 'SS1 pass';
end $$;
rollback;
\echo saturday_schedule_test OK
