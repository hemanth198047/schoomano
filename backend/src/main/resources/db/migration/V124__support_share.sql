-- B165 / M10 sharing with guardians. A case itself is never shown to a guardian. The school can write a short, separate message
-- about it for the child's guardians; it can be withdrawn once, and is never edited or deleted.
create table support_share (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  case_id           uuid not null,
  student_person_id uuid not null,
  summary           text not null check (char_length(btrim(summary)) between 5 and 1000),
  shared_by         uuid not null,
  shared_at         timestamptz not null default clock_timestamp(),
  withdrawn_by      uuid,
  withdrawn_at      timestamptz,
  foreign key (tenant_id, case_id) references student_support_case(tenant_id, id),
  foreign key (tenant_id, shared_by) references person(tenant_id, id),
  foreign key (tenant_id, withdrawn_by) references person(tenant_id, id),
  check ((withdrawn_by is null) = (withdrawn_at is null))
);
create index support_share_by_student on support_share (tenant_id, student_person_id, shared_at);
alter table support_share enable row level security;
alter table support_share force row level security;
create policy tenant_isolation on support_share using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (withdrawn_by, withdrawn_at) on support_share to schoomano_app;

create function support_share_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'shared messages are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.withdrawn_at is not null then raise exception 'a message starts shared' using errcode = 'check_violation'; end if;
    if (select student_person_id from student_support_case where tenant_id = new.tenant_id and id = new.case_id) is distinct from new.student_person_id then
      raise exception 'the child does not match the case' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.withdrawn_at is not null or new.withdrawn_at is null
     or (new.tenant_id, new.case_id, new.student_person_id, new.summary, new.shared_by, new.shared_at)
        is distinct from (old.tenant_id, old.case_id, old.student_person_id, old.summary, old.shared_by, old.shared_at) then
    raise exception 'a shared message can only be withdrawn, once' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger support_share_guard before insert or update or delete on support_share for each row execute function support_share_guard();
