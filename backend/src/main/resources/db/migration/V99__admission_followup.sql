-- B133 / M02 admission follow-up tasks. The admissions office schedules a call or visit for an open application, sees what is due,
-- and records what came of it. A task is never edited; it is done (with the outcome) or cancelled, once.
create table admission_followup (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  application_id uuid not null,
  due_on         date not null,
  action         text not null check (char_length(btrim(action)) between 3 and 200),
  status         text not null default 'OPEN' check (status in ('OPEN','DONE','CANCELLED')),
  outcome        text check (outcome is null or char_length(btrim(outcome)) between 3 and 500),
  created_by     uuid not null,
  created_at     timestamptz not null default now(),
  closed_by      uuid,
  closed_at      timestamptz,
  foreign key (tenant_id, application_id) references admission_application(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, closed_by) references person(tenant_id, id),
  check ((status = 'OPEN') = (closed_by is null and closed_at is null)),
  check (status <> 'DONE' or outcome is not null)
);
create index admission_followup_due on admission_followup (tenant_id, status, due_on);
alter table admission_followup enable row level security;
alter table admission_followup force row level security;
create policy tenant_isolation on admission_followup using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, outcome, closed_by, closed_at) on admission_followup to schoomano_app;

create function admission_followup_guard() returns trigger language plpgsql as $$
declare st text; today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  if tg_op = 'DELETE' then raise exception 'follow-ups are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select status into st from admission_application where tenant_id = new.tenant_id and id = new.application_id;
    if st is null or st not in ('ENQUIRY','APPLIED','OFFERED','ACCEPTED') then raise exception 'the application is closed' using errcode = 'check_violation'; end if;
    if new.status <> 'OPEN' then raise exception 'a follow-up starts open' using errcode = 'check_violation'; end if;
    if new.due_on < today or new.due_on > today + 180 then raise exception 'the due date must be within the next 180 days' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status <> 'OPEN' or new.status = 'OPEN'
     or (new.tenant_id, new.application_id, new.due_on, new.action, new.created_by, new.created_at)
        is distinct from (old.tenant_id, old.application_id, old.due_on, old.action, old.created_by, old.created_at) then
    raise exception 'a follow-up can only be closed, once' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger admission_followup_guard before insert or update or delete on admission_followup for each row execute function admission_followup_guard();
