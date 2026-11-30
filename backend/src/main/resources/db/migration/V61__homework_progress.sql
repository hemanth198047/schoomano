-- B86 homework progress (M08): what each child did about a piece of homework, and that a parent has seen it.
--  * A submission row says SUBMITTED, LATE, EXCUSED or MISSING for one child, with an optional short comment from the teacher.
--  * Only a child enrolled in the homework's class, and only for homework that has not been cancelled.
--  * The teacher can change the status and comment; the child, the homework and the row itself never move. Nothing is deleted.
--  * An acknowledgement says a guardian saw the homework; it is kept once per child and never changed.

create table homework_submission (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  homework_id       uuid not null,
  student_person_id uuid not null,
  status            text not null check (status in ('SUBMITTED','LATE','EXCUSED','MISSING')),
  feedback          text check (feedback is null or char_length(feedback) <= 500),
  marked_by         uuid not null,
  marked_at         timestamptz not null default clock_timestamp(),
  unique (tenant_id, homework_id, student_person_id),
  foreign key (tenant_id, homework_id) references homework(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, marked_by) references person(tenant_id, id)
);

create table homework_acknowledgement (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  homework_id       uuid not null,
  student_person_id uuid not null,
  acknowledged_by   uuid not null,
  acknowledged_at   timestamptz not null default clock_timestamp(),
  unique (tenant_id, homework_id, student_person_id),
  foreign key (tenant_id, homework_id) references homework(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, acknowledged_by) references person(tenant_id, id)
);

create function homework_progress_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'homework progress is kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' then
    if tg_table_name = 'homework_acknowledgement' then
      raise exception 'an acknowledgement cannot be changed' using errcode = 'check_violation';
    end if;
    if (new.id, new.tenant_id, new.homework_id, new.student_person_id) is distinct from (old.id, old.tenant_id, old.homework_id, old.student_person_id) then
      raise exception 'only the status and comment can change' using errcode = 'check_violation';
    end if;
  end if;
  if not exists (select 1 from homework h where h.tenant_id = new.tenant_id and h.id = new.homework_id and h.status = 'ACTIVE') then
    raise exception 'the homework is cancelled' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from homework h join student_enrollment e on e.tenant_id = h.tenant_id and e.class_section_id = h.class_section_id
                  where h.tenant_id = new.tenant_id and h.id = new.homework_id and e.student_person_id = new.student_person_id and e.status = 'ENROLLED') then
    raise exception 'the child is not in this class' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger homework_submission_check before insert or update or delete on homework_submission
  for each row execute function homework_progress_guard();
create trigger homework_acknowledgement_check before insert or update or delete on homework_acknowledgement
  for each row execute function homework_progress_guard();

do $$
declare t text;
begin
  foreach t in array array['homework_submission','homework_acknowledgement']
  loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format(
      'create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())', t);
  end loop;
end $$;

grant select, insert, update (status, feedback, marked_by, marked_at) on homework_submission to schoomano_app;
grant select, insert on homework_acknowledgement to schoomano_app;
