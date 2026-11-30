-- B89 safeguarding case team (M11): the designated lead names the staff who may open one report.
--  * Only staff (someone holding a current role) can be named; the child cannot be.
--  * Nobody is named on a closed report. Removing a member keeps the row (who, when) so the history stays.
--  * A person can be named again after being removed, but never twice at once.

create table safeguarding_case_team (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  report_id   uuid not null,
  person_id   uuid not null,
  added_by    uuid not null,
  added_at    timestamptz not null default clock_timestamp(),
  removed_by  uuid,
  removed_at  timestamptz,
  check ((removed_by is null) = (removed_at is null)),
  foreign key (tenant_id, report_id) references safeguarding_report(tenant_id, id),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, added_by) references person(tenant_id, id),
  foreign key (tenant_id, removed_by) references person(tenant_id, id)
);
create unique index safeguarding_case_team_one_live on safeguarding_case_team (tenant_id, report_id, person_id) where removed_at is null;
create index safeguarding_case_team_by_person on safeguarding_case_team (tenant_id, person_id) where removed_at is null;

create function safeguarding_case_team_guard() returns trigger language plpgsql as $$
declare r record;
begin
  if tg_op = 'DELETE' then
    raise exception 'case team history is permanent' using errcode = 'check_violation';
  elsif tg_op = 'INSERT' then
    select status, student_person_id into r from safeguarding_report where tenant_id = new.tenant_id and id = new.report_id;
    if r.status = 'CLOSED' then
      raise exception 'a closed report takes no case team' using errcode = 'check_violation';
    end if;
    if new.person_id = r.student_person_id
       or exists (select 1 from student_enrollment e where e.student_person_id = new.person_id) then
      raise exception 'a pupil cannot be on a case team' using errcode = 'check_violation';
    end if;
    if not exists (select 1 from role_grant g where g.tenant_id = new.tenant_id and g.person_id = new.person_id
                    and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now())) then
      raise exception 'only staff can join a case team' using errcode = 'check_violation';
    end if;
    if new.removed_at is not null then
      raise exception 'a member is added before being removed' using errcode = 'check_violation';
    end if;
  else
    if (new.report_id, new.person_id, new.added_by, new.added_at) is distinct from (old.report_id, old.person_id, old.added_by, old.added_at)
       or old.removed_at is not null or new.removed_at is null then
      raise exception 'a member can only be removed, once' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger safeguarding_case_team_check before insert or update or delete on safeguarding_case_team
  for each row execute function safeguarding_case_team_guard();

alter table safeguarding_case_team enable row level security;
alter table safeguarding_case_team force row level security;
create policy tenant_isolation on safeguarding_case_team using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on safeguarding_case_team to schoomano_app;
grant update (removed_by, removed_at) on safeguarding_case_team to schoomano_app;
