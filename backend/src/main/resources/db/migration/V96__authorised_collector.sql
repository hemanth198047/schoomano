-- B130 / M21 authorised collectors. The adults the family has named as allowed to collect a child from school. The office keeps the
-- list; the gate-pass form offers it. An entry is retired, never deleted or edited; a child has at most 6 active entries.
create table authorised_collector (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  name              text not null check (char_length(btrim(name)) between 2 and 80),
  relation          text not null check (char_length(btrim(relation)) between 2 and 40),
  phone             text check (phone is null or phone ~ '^[0-9+ -]{6,20}$'),
  status            text not null default 'ACTIVE' check (status in ('ACTIVE','RETIRED')),
  added_by          uuid not null,
  added_at          timestamptz not null default now(),
  retired_by        uuid,
  retired_at        timestamptz,
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, added_by) references person(tenant_id, id),
  foreign key (tenant_id, retired_by) references person(tenant_id, id),
  check ((status = 'RETIRED') = (retired_by is not null and retired_at is not null))
);
create unique index authorised_collector_one_active on authorised_collector (tenant_id, student_person_id, lower(btrim(name))) where status = 'ACTIVE';
alter table authorised_collector enable row level security;
alter table authorised_collector force row level security;
create policy tenant_isolation on authorised_collector using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, retired_by, retired_at) on authorised_collector to schoomano_app;

create function authorised_collector_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'collectors are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'ACTIVE' then raise exception 'a new entry starts active' using errcode = 'check_violation'; end if;
    if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id and e.status = 'ENROLLED') then
      raise exception 'the child is not enrolled' using errcode = 'check_violation'; end if;
    if (select count(*) from authorised_collector c where c.tenant_id = new.tenant_id and c.student_person_id = new.student_person_id and c.status = 'ACTIVE') >= 6 then
      raise exception 'too many collectors' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status = 'RETIRED' or new.status <> 'RETIRED'
     or (new.tenant_id, new.student_person_id, new.name, new.relation, new.phone, new.added_by, new.added_at)
        is distinct from (old.tenant_id, old.student_person_id, old.name, old.relation, old.phone, old.added_by, old.added_at) then
    raise exception 'an entry can only be retired, once' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger authorised_collector_guard before insert or update or delete on authorised_collector for each row execute function authorised_collector_guard();
