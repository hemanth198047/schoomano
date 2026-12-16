-- B146 / M05 Saturday schedules. A period can be marked as not held on Saturday (a short Saturday), and then no lesson can be put in it
-- on a Saturday, nor can it be marked as not held while it has Saturday lessons.
alter table period add column on_saturday boolean not null default true;

create or replace function timetable_entry_guard() returns trigger language plpgsql as $$
declare
  y academic_year%rowtype;
  sec_year uuid; sec_programme uuid; sub_programme uuid; sub_status text;
  per_campus uuid; per_break boolean; per_saturday boolean; room_campus uuid; room_status text;
begin
  select * into y from academic_year where id = new.academic_year_id;
  if y.status = 'CLOSED' then
    raise exception 'the academic year is closed' using errcode = 'check_violation';
  end if;

  select s.academic_year_id, g.programme_id into sec_year, sec_programme
    from class_section s join grade_level g on g.id = s.grade_level_id where s.id = new.class_section_id;
  if sec_year is distinct from new.academic_year_id then
    raise exception 'section belongs to a different academic year' using errcode = 'check_violation';
  end if;

  select programme_id, status into sub_programme, sub_status from subject where id = new.subject_id;
  if sub_programme is distinct from sec_programme then
    raise exception 'subject belongs to a different programme than the section' using errcode = 'check_violation';
  end if;
  if sub_status <> 'ACTIVE' then
    raise exception 'subject is retired' using errcode = 'check_violation';
  end if;

  select campus_id, is_break, on_saturday into per_campus, per_break, per_saturday from period where id = new.period_id;
  if per_campus is distinct from y.campus_id then
    raise exception 'period belongs to a different campus' using errcode = 'check_violation';
  end if;
  if per_break then
    raise exception 'lessons cannot be placed in a break' using errcode = 'check_violation';
  end if;
  if new.day_of_week = 6 and not per_saturday then
    raise exception 'that period is not held on Saturdays' using errcode = 'check_violation';
  end if;

  if new.room_id is not null then
    select campus_id, status into room_campus, room_status from room where id = new.room_id;
    if room_campus is distinct from y.campus_id then
      raise exception 'room belongs to a different campus' using errcode = 'check_violation';
    end if;
    if room_status <> 'ACTIVE' then
      raise exception 'room is retired' using errcode = 'check_violation';
    end if;
  end if;

  if not exists (select 1 from role_grant r
                  where r.person_id = new.teacher_person_id and r.role_key = 'teacher'
                    and r.valid_from <= now() and (r.valid_to is null or r.valid_to > now())) then
    raise exception 'the teacher does not hold the teacher role' using errcode = 'check_violation';
  end if;

  -- After publication a change may not create a double booking.
  if exists (select 1 from timetable_publication p
              where p.academic_year_id = new.academic_year_id and p.status = 'PUBLISHED') then
    if exists (select 1 from timetable_entry e
                where e.academic_year_id = new.academic_year_id and e.id <> new.id
                  and e.day_of_week = new.day_of_week and e.period_id = new.period_id
                  and e.teacher_person_id = new.teacher_person_id) then
      raise exception 'teacher is already teaching at that time' using errcode = 'unique_violation';
    end if;
    if new.room_id is not null and exists (select 1 from timetable_entry e
                where e.academic_year_id = new.academic_year_id and e.id <> new.id
                  and e.day_of_week = new.day_of_week and e.period_id = new.period_id
                  and e.room_id = new.room_id) then
      raise exception 'room is already in use at that time' using errcode = 'unique_violation';
    end if;
  end if;
  new.updated_at = case when tg_op = 'UPDATE' then now() else null end;
  return new;
end $$;

create function period_saturday_guard() returns trigger language plpgsql as $$
begin
  if new.on_saturday = false and (tg_op = 'INSERT' or old.on_saturday = true) and new.is_break = false
     and exists (select 1 from timetable_entry e where e.period_id = new.id and e.day_of_week = 6) then
    raise exception 'this period still has Saturday lessons' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger period_saturday_guard before insert or update on period for each row execute function period_saturday_guard();
