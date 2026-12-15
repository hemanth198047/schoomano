-- B131 medication at school (M12). The nurse records a medicine a child takes at school (with the family's consent confirmed),
-- and each dose given, refused or missed. Kept in the restricted health partition like the rest of the health record.
--  * A medication is never edited; it is stopped, once, and then takes no more doses. It cannot start before it is confirmed with consent.
--  * Doses are append-only, only for an active medication, only within its dates, never in the future.
create table health_medication (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  medicine          text not null check (char_length(btrim(medicine)) between 2 and 80),
  dose              text not null check (char_length(btrim(dose)) between 1 and 60),
  schedule          text not null check (char_length(btrim(schedule)) between 2 and 200),
  start_on          date not null,
  end_on            date,
  consent_note      text not null check (char_length(btrim(consent_note)) between 5 and 300),
  status            text not null default 'ACTIVE' check (status in ('ACTIVE','STOPPED')),
  recorded_by       uuid not null,
  recorded_at       timestamptz not null default now(),
  stopped_by        uuid,
  stopped_at        timestamptz,
  stop_reason       text check (stop_reason is null or char_length(btrim(stop_reason)) >= 5),
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  foreign key (tenant_id, stopped_by) references person(tenant_id, id),
  check (end_on is null or end_on >= start_on),
  check ((status = 'STOPPED') = (stopped_by is not null and stopped_at is not null and stop_reason is not null))
);
create index health_medication_by_student on health_medication (tenant_id, student_person_id, status);
create table health_medication_dose (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  medication_id  uuid not null,
  given_at       timestamptz not null default now(),
  outcome        text not null check (outcome in ('GIVEN','REFUSED','MISSED')),
  note           text check (note is null or char_length(note) <= 300),
  recorded_by    uuid not null,
  foreign key (tenant_id, medication_id) references health_medication(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id)
);
create index health_medication_dose_by_med on health_medication_dose (tenant_id, medication_id, given_at desc);
alter table health_medication enable row level security;       alter table health_medication force row level security;
alter table health_medication_dose enable row level security;  alter table health_medication_dose force row level security;
create policy tenant_isolation on health_medication using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
create policy tenant_isolation on health_medication_dose using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on health_medication to schoomano_app;
grant select, insert on health_medication_dose to schoomano_app;

create function health_medication_guard() returns trigger language plpgsql as $$
declare m health_medication%rowtype; today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  if tg_table_name = 'health_medication' then
    if tg_op = 'DELETE' then raise exception 'medication records are kept' using errcode = 'check_violation'; end if;
    if tg_op = 'INSERT' then
      if new.status <> 'ACTIVE' then raise exception 'a medication starts active' using errcode = 'check_violation'; end if;
      if not exists (select 1 from student_enrollment where student_person_id = new.student_person_id) then
        raise exception 'health information is kept for enrolled students' using errcode = 'check_violation'; end if;
      return new;
    end if;
    if old.status = 'STOPPED' or new.status <> 'STOPPED'
       or (new.tenant_id, new.student_person_id, new.medicine, new.dose, new.schedule, new.start_on, new.end_on, new.consent_note, new.recorded_by, new.recorded_at)
          is distinct from (old.tenant_id, old.student_person_id, old.medicine, old.dose, old.schedule, old.start_on, old.end_on, old.consent_note, old.recorded_by, old.recorded_at) then
      raise exception 'a medication can only be stopped, once' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if tg_op <> 'INSERT' then raise exception 'doses are kept as recorded' using errcode = 'check_violation'; end if;
  select * into m from health_medication where tenant_id = new.tenant_id and id = new.medication_id;
  if m.status <> 'ACTIVE' then raise exception 'the medication is stopped' using errcode = 'check_violation'; end if;
  if today < m.start_on or (m.end_on is not null and today > m.end_on) then raise exception 'outside the medication dates' using errcode = 'check_violation'; end if;
  if new.given_at > now() + interval '5 minutes' then raise exception 'a dose cannot be in the future' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger health_medication_guard before insert or update or delete on health_medication for each row execute function health_medication_guard();
create trigger health_medication_dose_guard before insert or update or delete on health_medication_dose for each row execute function health_medication_guard();
