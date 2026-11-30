-- B80 / M18: achievements in school activities (a medal, a prize, a selection). Recorded for a child who was a member of the
-- activity on that date; never edited or deleted. A wrong entry is voided with a written reason (10+ characters), once, and
-- stays visible to the staff.

create table activity_achievement (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  activity_id       uuid not null,
  student_person_id uuid not null,
  title             text not null check (char_length(btrim(title)) between 3 and 120),
  level             text not null check (level in ('SCHOOL','DISTRICT','STATE','NATIONAL','INTERNATIONAL')),
  achieved_on       date not null,
  note              text check (note is null or char_length(note) <= 300),
  recorded_by       uuid not null,
  recorded_at       timestamptz not null default now(),
  voided_at         timestamptz,
  voided_by         uuid,
  void_reason       text,
  check ((voided_at is null) = (voided_by is null) and (voided_at is null) = (void_reason is null)),
  check (void_reason is null or char_length(btrim(void_reason)) >= 10),
  unique (tenant_id, id),
  foreign key (tenant_id, activity_id) references activity(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  foreign key (tenant_id, voided_by) references person(tenant_id, id)
);
create index activity_achievement_by_student on activity_achievement (tenant_id, student_person_id, achieved_on desc);
create index activity_achievement_by_activity on activity_achievement (tenant_id, activity_id, achieved_on desc);

create function activity_achievement_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'achievements are kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.voided_at is not null then
      raise exception 'a new record cannot start voided' using errcode = 'check_violation';
    end if;
    if new.achieved_on > (now() at time zone 'Asia/Kolkata')::date then
      raise exception 'an achievement cannot be in the future' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from activity_member m
                    where m.tenant_id = new.tenant_id and m.activity_id = new.activity_id and m.student_person_id = new.student_person_id
                      and m.joined_on <= new.achieved_on and (m.left_on is null or m.left_on >= new.achieved_on)) then
      raise exception 'the student was not a member of the activity on that date' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.voided_at is not null or new.voided_at is null
     or (new.id, new.tenant_id, new.activity_id, new.student_person_id, new.title, new.level, new.achieved_on, new.note, new.recorded_by, new.recorded_at)
        is distinct from (old.id, old.tenant_id, old.activity_id, old.student_person_id, old.title, old.level, old.achieved_on, old.note, old.recorded_by, old.recorded_at) then
    raise exception 'an achievement can only be voided, once' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger activity_achievement_guard before insert or update or delete on activity_achievement
  for each row execute function activity_achievement_guard();

alter table activity_achievement enable row level security;
alter table activity_achievement force row level security;
create policy tenant_isolation on activity_achievement using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on activity_achievement to schoomano_app;
