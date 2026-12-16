-- B142 co-scholastic grades. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
set local role schoomano_app;

-- CS1: only letter grades A-E, only the four areas, only for a child who is in a class of that term.
do $$ declare t uuid; kid uuid; term uuid; me uuid := '13000000-0000-4000-8000-000000000002';
begin
  t := '10000000-0000-4000-8000-000000000001';
  select e.student_person_id, tm.id into kid, term
    from student_enrollment e join class_section s on s.id = e.class_section_id join grade_level g on g.id = s.grade_level_id
    join academic_term tm on tm.programme_id = g.programme_id and tm.academic_year_id = s.academic_year_id
   where e.status = 'ENROLLED' limit 1;
  if kid is null then raise exception 'CS1 failed: no seeded child and term'; end if;
  begin insert into report_card_area (tenant_id, student_person_id, term_id, area, grade, written_by) values (t, kid, term, 'ART', 'F', me);
    raise exception 'CS1 failed: grade F'; exception when check_violation then null; end;
  begin insert into report_card_area (tenant_id, student_person_id, term_id, area, grade, written_by) values (t, kid, term, 'MATHS', 'A', me);
    raise exception 'CS1 failed: area'; exception when check_violation then null; end;
  begin insert into report_card_area (tenant_id, student_person_id, term_id, area, grade, written_by) values (t, me, term, 'ART', 'A', me);
    raise exception 'CS1 failed: not a child in a class'; exception when check_violation then null; end;
  insert into report_card_area (tenant_id, student_person_id, term_id, area, grade, written_by) values (t, kid, term, 'ART', 'A', me);
  update report_card_area set grade = 'B' where student_person_id = kid and area = 'ART';
  begin update report_card_area set area = 'DISCIPLINE' where student_person_id = kid; raise exception 'CS1 failed: area moved';
  exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update report_card_area set area = 'DISCIPLINE' where student_person_id = kid; raise exception 'CS1 failed: area moved by owner';
  exception when check_violation then null; end;
  raise notice 'CS1 pass';
end $$;
rollback;
\echo co_scholastic_test OK
