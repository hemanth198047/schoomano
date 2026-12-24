-- B212 / M03: merging a student who was entered twice. The duplicate is marked MERGED and points to the record kept; its history
-- (attendance, marks, fees) stays on it; its guardian links are copied to the kept record and ended on the duplicate.
create table student_merge (
  id            uuid primary key default gen_random_uuid(),
  tenant_id     uuid not null references tenant(id),
  duplicate_id  uuid not null,
  kept_id       uuid not null,
  reason        text not null check (char_length(btrim(reason)) between 5 and 300),
  links_moved   integer not null check (links_moved >= 0),
  links_ended   integer not null check (links_ended >= 0),
  merged_by     uuid not null,
  merged_at     timestamptz not null default now(),
  unique (tenant_id, duplicate_id),
  foreign key (tenant_id, duplicate_id) references person(tenant_id, id),
  foreign key (tenant_id, kept_id) references person(tenant_id, id),
  foreign key (tenant_id, merged_by) references person(tenant_id, id),
  check (duplicate_id <> kept_id)
);

create function person_merge_guard() returns trigger language plpgsql as $$
begin
  if old.status = 'MERGED' and (new.status <> 'MERGED' or new.merged_into is distinct from old.merged_into) then
    raise exception 'a merge cannot be undone' using errcode = 'check_violation';
  end if;
  if new.status = 'MERGED' and old.status <> 'MERGED' then
    if new.merged_into is null or new.merged_into = new.id then
      raise exception 'a merge needs another record to keep' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from person k where k.tenant_id = new.tenant_id and k.id = new.merged_into and k.status = 'ACTIVE') then
      raise exception 'the record kept must be active' using errcode = 'check_violation';
    end if;
  elsif new.status <> 'MERGED' and new.merged_into is not null then
    raise exception 'only a merged record points to another' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger person_merge_check before update on person for each row execute function person_merge_guard();

create function merged_student_guard() returns trigger language plpgsql as $$
begin
  if exists (select 1 from person p where p.tenant_id = new.tenant_id and p.id = new.student_person_id and p.status = 'MERGED')
     and (tg_table_name = 'student_enrollment' or new.status <> 'ENDED') then
    raise exception 'this student record was merged into another' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger guardian_relationship_merged_check before insert on guardian_relationship for each row execute function merged_student_guard();
create trigger student_enrollment_merged_check before insert on student_enrollment for each row execute function merged_student_guard();

alter table student_merge enable row level security;
alter table student_merge force row level security;
create policy tenant_isolation on student_merge using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on student_merge to schoomano_app;
