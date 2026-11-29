-- B72 vaccination records (M12). Kept by the nurse in the restricted health partition, like the rest of the health record.
--  * A record says which vaccine, which dose, and the day it was given (never in the future).
--  * Records are never edited or deleted. A wrong entry is voided with a written reason (10+ characters), once, and stays visible.
--  * Only enrolled children have them, as with the health record.
create table health_vaccination (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  vaccine           text not null check (char_length(btrim(vaccine)) between 2 and 80),
  dose              text check (dose is null or char_length(btrim(dose)) between 1 and 40),
  given_on          date not null,
  batch_number      text check (batch_number is null or char_length(batch_number) between 1 and 40),
  note              text check (note is null or char_length(note) <= 500),
  recorded_by       uuid not null,
  recorded_at       timestamptz not null default now(),
  voided_at         timestamptz,
  voided_by         uuid,
  void_reason       text,
  check ((voided_at is null) = (voided_by is null) and (voided_at is null) = (void_reason is null)),
  check (void_reason is null or char_length(btrim(void_reason)) >= 10),
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  foreign key (tenant_id, voided_by) references person(tenant_id, id)
);
create index health_vaccination_by_student on health_vaccination (tenant_id, student_person_id, given_on desc);

create function health_vaccination_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'vaccination records are kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.voided_at is not null then
      raise exception 'a new record cannot start voided' using errcode = 'check_violation';
    end if;
    if new.given_on > (now() at time zone 'Asia/Kolkata')::date then
      raise exception 'a vaccination cannot be in the future' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from student_enrollment where student_person_id = new.student_person_id) then
      raise exception 'health information is kept for enrolled students' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.voided_at is not null or new.voided_at is null
     or (new.id, new.tenant_id, new.student_person_id, new.vaccine, new.dose, new.given_on, new.batch_number, new.note, new.recorded_by, new.recorded_at)
        is distinct from (old.id, old.tenant_id, old.student_person_id, old.vaccine, old.dose, old.given_on, old.batch_number, old.note, old.recorded_by, old.recorded_at) then
    raise exception 'a vaccination record can only be voided, once' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger health_vaccination_guard before insert or update or delete on health_vaccination
  for each row execute function health_vaccination_guard();

alter table health_vaccination enable row level security;
alter table health_vaccination force row level security;
create policy tenant_isolation on health_vaccination using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on health_vaccination to schoomano_app;
