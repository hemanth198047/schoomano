-- B142 / M09 co-scholastic grades: the graded-by-letter areas of a report card (art, physical education, work education, discipline).
-- A class teacher grades each child for a term; publishing freezes the grades onto the card (report_card.co_scholastic), so a later
-- change never alters a published card. Cards published before this have none (null).
create table report_card_area (
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  term_id           uuid not null,
  area              text not null check (area in ('ART', 'PHYSICAL_EDUCATION', 'WORK_EDUCATION', 'DISCIPLINE')),
  grade             text not null check (grade in ('A', 'B', 'C', 'D', 'E')),
  written_by        uuid not null,
  written_at        timestamptz not null default now(),
  primary key (tenant_id, student_person_id, term_id, area),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, term_id) references academic_term(tenant_id, id),
  foreign key (tenant_id, written_by) references person(tenant_id, id)
);
alter table report_card_area enable row level security;
alter table report_card_area force row level security;
create policy tenant_isolation on report_card_area using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (grade, written_by, written_at), delete on report_card_area to schoomano_app;

alter table report_card add column co_scholastic jsonb check (co_scholastic is null or jsonb_typeof(co_scholastic) = 'object');

-- Grades can be written only for a child enrolled in a class of the term's programme and year.
create function report_card_area_guard() returns trigger language plpgsql as $$
begin
  if not exists (
       select 1 from student_enrollment e
         join class_section s on s.id = e.class_section_id
         join grade_level g on g.id = s.grade_level_id
         join academic_term t on t.id = new.term_id and t.programme_id = g.programme_id and t.academic_year_id = s.academic_year_id
        where e.student_person_id = new.student_person_id and e.status = 'ENROLLED') then
    raise exception 'that child is not in a class of this term' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' and (new.student_person_id, new.term_id, new.area) is distinct from (old.student_person_id, old.term_id, old.area) then
    raise exception 'a grade stays with its child, term and area' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger report_card_area_guard before insert or update on report_card_area
  for each row execute function report_card_area_guard();
