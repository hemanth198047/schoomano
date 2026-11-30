-- B82 curriculum units can be edited, moved and removed (M07).
--  * Only the title, outcomes, term and position may change; the grade and subject of a unit never do.
--  * A new term must belong to the grade's programme, as on insert.
--  * A unit that any class has covered cannot be removed (the coverage record points at it).
--  * Moving swaps positions through a spare number, so the ordinal check now allows up to 1000;
--    new units are still limited to 200.

alter table curriculum_unit drop constraint if exists curriculum_unit_ordinal_check;
alter table curriculum_unit add constraint curriculum_unit_ordinal_check check (ordinal between 1 and 1000);

create or replace function curriculum_unit_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'INSERT' and new.ordinal > 200 then
    raise exception 'a subject can have at most 200 units' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' and (new.id, new.tenant_id, new.grade_level_id, new.subject_id, new.created_by, new.created_at)
        is distinct from (old.id, old.tenant_id, old.grade_level_id, old.subject_id, old.created_by, old.created_at) then
    raise exception 'only the title, outcomes, term and position of a unit can change' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from grade_level g join subject s on s.programme_id = g.programme_id
                  where g.id = new.grade_level_id and s.id = new.subject_id) then
    raise exception 'the subject is not taught in this grade''s programme' using errcode = 'check_violation';
  end if;
  if new.term_id is not null and not exists (select 1 from grade_level g join academic_term t on t.programme_id = g.programme_id
                                              where g.id = new.grade_level_id and t.id = new.term_id) then
    raise exception 'the term is not in this grade''s programme' using errcode = 'check_violation';
  end if;
  return new;
end $$;

drop trigger curriculum_unit_check on curriculum_unit;
create trigger curriculum_unit_check before insert or update on curriculum_unit
  for each row execute function curriculum_unit_guard();

grant update (term_id, ordinal, title, outcomes), delete on curriculum_unit to schoomano_app;
