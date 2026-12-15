-- B129 health screenings (M12). Vision, hearing, dental and growth checks, kept by the nurse in the restricted health partition.
--  * A screening says what was checked, whether the child needs follow-up, and the day it was done (never in the future).
--  * Records are never edited or deleted. A wrong entry is voided with a written reason (10+ characters), once, and stays visible.
--  * Only enrolled children have them, as with the health record.
create table health_screening (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  kind              text not null check (kind in ('VISION','HEARING','DENTAL','GROWTH','OTHER')),
  result            text not null check (result in ('NORMAL','FOLLOW_UP')),
  findings          text check (findings is null or char_length(btrim(findings)) between 2 and 500),
  screened_on       date not null,
  recorded_by       uuid not null,
  recorded_at       timestamptz not null default now(),
  voided_at         timestamptz,
  voided_by         uuid,
  void_reason       text,
  check ((voided_at is null) = (voided_by is null) and (voided_at is null) = (void_reason is null)),
  check (void_reason is null or char_length(btrim(void_reason)) >= 10),
  check (result = 'NORMAL' or findings is not null),
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  foreign key (tenant_id, voided_by) references person(tenant_id, id)
);
create index health_screening_by_student on health_screening (tenant_id, student_person_id, screened_on desc);

create function health_screening_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'screening records are kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.voided_at is not null then
      raise exception 'a new record cannot start voided' using errcode = 'check_violation';
    end if;
    if new.screened_on > (now() at time zone 'Asia/Kolkata')::date then
      raise exception 'a screening cannot be in the future' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from student_enrollment where student_person_id = new.student_person_id) then
      raise exception 'health information is kept for enrolled students' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.voided_at is not null or new.voided_at is null
     or (new.id, new.tenant_id, new.student_person_id, new.kind, new.result, new.findings, new.screened_on, new.recorded_by, new.recorded_at)
        is distinct from (old.id, old.tenant_id, old.student_person_id, old.kind, old.result, old.findings, old.screened_on, old.recorded_by, old.recorded_at) then
    raise exception 'a screening record can only be voided, once' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger health_screening_guard before insert or update or delete on health_screening
  for each row execute function health_screening_guard();

alter table health_screening enable row level security;
alter table health_screening force row level security;
create policy tenant_isolation on health_screening using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on health_screening to schoomano_app;
