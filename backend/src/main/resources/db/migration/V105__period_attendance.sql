-- B141 / M06 attendance by lesson. The class register is still taken once a day; this records who was in each lesson, so a child who
-- is marked present in the morning but missing from period 5 can be seen. A mark belongs to one lesson of the class on one day and is
-- kept (never deleted); every change leaves a history row.
create table period_attendance (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  class_section_id  uuid not null,
  on_date           date not null,
  period_id         uuid not null,
  student_person_id uuid not null,
  status            text not null check (status in ('PRESENT','ABSENT','LATE')),
  marked_by         uuid not null,
  marked_at         timestamptz not null default now(),
  unique (tenant_id, class_section_id, on_date, period_id, student_person_id),
  unique (tenant_id, id),
  foreign key (tenant_id, class_section_id) references class_section(tenant_id, id),
  foreign key (tenant_id, period_id) references period(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, marked_by) references person(tenant_id, id)
);
create index period_attendance_student_idx on period_attendance (tenant_id, student_person_id, on_date);

create table period_attendance_history (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  mark_id    uuid not null,
  status     text not null,
  changed_by uuid not null,
  changed_at timestamptz not null default now(),
  foreign key (tenant_id, mark_id) references period_attendance(tenant_id, id)
);

do $$
declare t text;
begin
  foreach t in array array['period_attendance','period_attendance_history'] loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())', t);
  end loop;
end $$;
grant select, insert, update (status, marked_by, marked_at) on period_attendance to schoomano_app;
grant select, insert on period_attendance_history to schoomano_app;

create function period_attendance_history_immutable() returns trigger language plpgsql as $$
begin raise exception 'attendance history is append-only' using errcode = 'check_violation'; end $$;
create trigger period_attendance_history_immutable before update or delete on period_attendance_history
  for each row execute function period_attendance_history_immutable();

-- A mark is for a student enrolled in the class, in a real lesson of that class on that weekday, on a day that has begun.
create function period_attendance_guard() returns trigger language plpgsql as $$
declare y academic_year%rowtype;
begin
  if tg_op = 'DELETE' then raise exception 'attendance is kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.tenant_id, new.class_section_id, new.on_date, new.period_id, new.student_person_id)
         is distinct from (old.tenant_id, old.class_section_id, old.on_date, old.period_id, old.student_person_id) then
      raise exception 'a mark cannot move to another lesson or student' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if new.on_date > (now() at time zone 'Asia/Kolkata')::date then
    raise exception 'attendance cannot be taken for a future day' using errcode = 'check_violation';
  end if;
  select y2.* into y from class_section c join academic_year y2 on y2.id = c.academic_year_id where c.id = new.class_section_id;
  if new.on_date < y.starts_on or new.on_date > y.ends_on or y.status = 'CLOSED' then
    raise exception 'that day is outside the open academic year' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from timetable_entry e where e.class_section_id = new.class_section_id and e.period_id = new.period_id
                    and e.day_of_week = extract(isodow from new.on_date)::int) then
    raise exception 'the class has no lesson then' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from student_enrollment e where e.student_person_id = new.student_person_id
                    and e.class_section_id = new.class_section_id and e.status = 'ENROLLED') then
    raise exception 'the student is not enrolled in this class' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger period_attendance_guard before insert or update or delete on period_attendance
  for each row execute function period_attendance_guard();

create function period_attendance_history_write() returns trigger language plpgsql as $$
begin
  insert into period_attendance_history (tenant_id, mark_id, status, changed_by) values (new.tenant_id, new.id, new.status, new.marked_by);
  return new;
end $$;
create trigger period_attendance_history_write after insert or update on period_attendance
  for each row execute function period_attendance_history_write();
