-- B147 / M12 health forms from guardians. A guardian sends health details for their own child (blood group, allergies, conditions,
-- medicines) as a form. The nurse accepts it, which updates the health record with the fields that were filled in, or declines it with a reason.
--  * Only an active guardian of an enrolled child can send one, with at least one detail, and one waiting form per child at a time.
--  * A form's content never changes; it moves from PENDING to ACCEPTED or DECLINED once, with the reviewer and time. A decline needs a reason.
--  * Accepting writes the record in the same transaction. Forms are never deleted.
create table health_form (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  submitted_by      uuid not null,
  submitted_at      timestamptz not null default now(),
  blood_group       text check (blood_group is null or blood_group in ('A+','A-','B+','B-','AB+','AB-','O+','O-')),
  allergies         text check (allergies is null or char_length(btrim(allergies)) between 1 and 2000),
  conditions        text check (conditions is null or char_length(btrim(conditions)) between 1 and 2000),
  medicines         text check (medicines is null or char_length(btrim(medicines)) between 1 and 2000),
  status            text not null default 'PENDING' check (status in ('PENDING','ACCEPTED','DECLINED')),
  reviewed_by       uuid,
  reviewed_at       timestamptz,
  review_note       text check (review_note is null or char_length(btrim(review_note)) between 5 and 300),
  unique (tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, submitted_by) references person(tenant_id, id),
  foreign key (tenant_id, reviewed_by) references person(tenant_id, id),
  check (blood_group is not null or allergies is not null or conditions is not null or medicines is not null),
  check ((status = 'PENDING') = (reviewed_by is null and reviewed_at is null)),
  check (status <> 'DECLINED' or review_note is not null)
);
create unique index health_form_one_waiting on health_form (tenant_id, student_person_id) where status = 'PENDING';
create index health_form_by_status on health_form (tenant_id, status, submitted_at);

create function health_form_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'health forms are kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.status <> 'PENDING' then
      raise exception 'a new form is waiting for the nurse' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id and e.status = 'ENROLLED') then
      raise exception 'health forms are for enrolled children' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from guardian_relationship r where r.tenant_id = new.tenant_id and r.student_person_id = new.student_person_id
                    and r.guardian_person_id = new.submitted_by and r.status = 'ACTIVE' and r.can_give_consent) then
      raise exception 'only a guardian of this child can send the form' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.status <> 'PENDING' then
    raise exception 'this form has already been reviewed' using errcode = 'check_violation';
  end if;
  if new.status = 'PENDING' or new.student_person_id is distinct from old.student_person_id or new.submitted_by is distinct from old.submitted_by
     or new.blood_group is distinct from old.blood_group or new.allergies is distinct from old.allergies
     or new.conditions is distinct from old.conditions or new.medicines is distinct from old.medicines
     or new.submitted_at is distinct from old.submitted_at then
    raise exception 'a form can only be accepted or declined' using errcode = 'check_violation';
  end if;
  new.reviewed_at := now();
  return new;
end $$;
create trigger health_form_guard before insert or update or delete on health_form
  for each row execute function health_form_guard();

-- Accepting a form updates the health record with the details that were sent; the rest of the record stays as the nurse left it.
create function health_form_apply() returns trigger language plpgsql as $$
begin
  if new.status = 'ACCEPTED' and old.status = 'PENDING' then
    insert into health_record (tenant_id, student_person_id, blood_group, allergies, conditions, medicines, updated_by)
    values (new.tenant_id, new.student_person_id, new.blood_group, new.allergies, new.conditions, new.medicines, new.reviewed_by)
    on conflict (tenant_id, student_person_id) do update
       set blood_group = coalesce(excluded.blood_group, health_record.blood_group),
           allergies   = coalesce(excluded.allergies, health_record.allergies),
           conditions  = coalesce(excluded.conditions, health_record.conditions),
           medicines   = coalesce(excluded.medicines, health_record.medicines),
           updated_by  = excluded.updated_by;
  end if;
  return new;
end $$;
create trigger health_form_apply after update on health_form for each row execute function health_form_apply();

alter table health_form enable row level security;
alter table health_form force row level security;
create policy tenant_isolation on health_form using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on health_form to schoomano_app;
grant update (status, reviewed_by, review_note) on health_form to schoomano_app;
