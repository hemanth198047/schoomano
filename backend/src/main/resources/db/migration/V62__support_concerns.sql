-- B87 teachers raise a concern for the principal to pick up (M10).
--  * A concern is about an enrolled child, in the same categories as a support case, with a description of 10 to 2000 characters.
--  * It starts OPEN and is handled once: TAKEN (a support case was opened from it) or DECLINED (with a note of at least 5 characters).
--  * Nothing else about it can change, and it is never deleted.

create table support_concern (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  category          text not null check (category in ('LEARNING','BEHAVIOUR','WELLBEING','ATTENDANCE','FAMILY','OTHER')),
  description       text not null check (char_length(btrim(description)) between 10 and 2000),
  raised_by         uuid not null,
  raised_at         timestamptz not null default clock_timestamp(),
  status            text not null default 'OPEN' check (status in ('OPEN','TAKEN','DECLINED')),
  case_id           uuid,
  handled_by        uuid,
  handled_at        timestamptz,
  handled_note      text check (handled_note is null or char_length(handled_note) <= 500),
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, raised_by) references person(tenant_id, id),
  foreign key (tenant_id, case_id) references student_support_case(tenant_id, id),
  foreign key (tenant_id, handled_by) references person(tenant_id, id),
  check ((status = 'OPEN') = (handled_by is null and handled_at is null)),
  check ((status = 'TAKEN') = (case_id is not null)),
  check (status <> 'DECLINED' or char_length(coalesce(btrim(handled_note), '')) >= 5)
);
create index support_concern_by_status on support_concern (tenant_id, status, raised_at);

create function support_concern_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'concerns are kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if not exists (select 1 from student_enrollment where student_person_id = new.student_person_id) then
      raise exception 'a concern needs an enrolled student' using errcode = 'check_violation';
    end if;
    if new.status <> 'OPEN' then
      raise exception 'a concern starts open' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.student_person_id, new.category, new.description, new.raised_by, new.raised_at)
     is distinct from (old.student_person_id, old.category, old.description, old.raised_by, old.raised_at) then
    raise exception 'a concern cannot be edited' using errcode = 'check_violation';
  end if;
  if old.status <> 'OPEN' then
    raise exception 'a handled concern stays as it is' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger support_concern_check before insert or update or delete on support_concern
  for each row execute function support_concern_guard();

alter table support_concern enable row level security;
alter table support_concern force row level security;
create policy tenant_isolation on support_concern using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, case_id, handled_by, handled_at, handled_note) on support_concern to schoomano_app;
