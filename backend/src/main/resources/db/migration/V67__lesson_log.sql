-- B92 lesson log (M08): what was actually taught in a class, by subject, date and timetable period.
--  * One entry per class, subject, date and period; saving again the same day corrects the summary or the plan used.
--  * The date is not in the future and not more than 30 days back. The period must be one of the class's own campus.
--  * A lesson plan, if named, must be for a unit of the class's own grade and the same subject.
--  * Entries are never deleted; the class, subject, date, period and who first recorded it never change.

alter table lesson_plan add constraint lesson_plan_tenant_id_key unique (tenant_id, id);

create table lesson_log (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  class_section_id uuid not null,
  subject_id       uuid not null,
  taught_on        date not null,
  period_id        uuid,
  lesson_plan_id   uuid,
  summary          text not null check (char_length(btrim(summary)) between 3 and 500),
  recorded_by      uuid not null,
  recorded_at      timestamptz not null default clock_timestamp(),
  updated_at       timestamptz not null default clock_timestamp(),
  foreign key (tenant_id, class_section_id) references class_section(tenant_id, id),
  foreign key (tenant_id, subject_id) references subject(tenant_id, id),
  foreign key (tenant_id, period_id) references period(tenant_id, id),
  foreign key (tenant_id, lesson_plan_id) references lesson_plan(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id)
);
create unique index lesson_log_one_per_slot on lesson_log
  (tenant_id, class_section_id, subject_id, taught_on, coalesce(period_id, '00000000-0000-0000-0000-000000000000'::uuid));
create index lesson_log_by_class on lesson_log (tenant_id, class_section_id, taught_on desc);

create function lesson_log_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'the lesson log is kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' and (new.class_section_id, new.subject_id, new.taught_on, new.period_id, new.recorded_by, new.recorded_at)
       is distinct from (old.class_section_id, old.subject_id, old.taught_on, old.period_id, old.recorded_by, old.recorded_at) then
    raise exception 'only the summary and the plan used can change' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' and (new.taught_on > current_date or new.taught_on < current_date - 30) then
    raise exception 'a lesson is logged for today or the last 30 days' using errcode = 'check_violation';
  end if;
  if new.period_id is not null and not exists (
       select 1 from period p
         join class_section s on s.tenant_id = new.tenant_id and s.id = new.class_section_id
         join grade_level g on g.id = s.grade_level_id
         join programme pr on pr.id = g.programme_id
        where p.tenant_id = new.tenant_id and p.id = new.period_id and p.campus_id = pr.campus_id and not p.is_break) then
    raise exception 'that period is not a lesson period of this class''s campus' using errcode = 'check_violation';
  end if;
  if new.lesson_plan_id is not null and not exists (
       select 1 from lesson_plan l
         join curriculum_unit u on u.id = l.unit_id
         join class_section s on s.tenant_id = new.tenant_id and s.id = new.class_section_id
        where l.tenant_id = new.tenant_id and l.id = new.lesson_plan_id
          and u.grade_level_id = s.grade_level_id and u.subject_id = new.subject_id) then
    raise exception 'that plan is not for this class''s grade and subject' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' then
    new.updated_at := clock_timestamp();
  end if;
  return new;
end $$;
create trigger lesson_log_check before insert or update or delete on lesson_log
  for each row execute function lesson_log_guard();

alter table lesson_log enable row level security;
alter table lesson_log force row level security;
create policy tenant_isolation on lesson_log using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on lesson_log to schoomano_app;
grant update (summary, lesson_plan_id, updated_at) on lesson_log to schoomano_app;
