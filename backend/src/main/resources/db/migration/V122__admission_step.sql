-- B161 / M02 entrance tests and interviews. An application can have steps (an entrance test, an interview) that are scheduled,
-- then recorded once with a result, or cancelled. A step is never edited or deleted.
create table admission_step (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  application_id uuid not null,
  kind           text not null check (kind in ('ENTRANCE_TEST','INTERVIEW')),
  scheduled_on   date not null,
  status         text not null default 'SCHEDULED' check (status in ('SCHEDULED','DONE','CANCELLED')),
  result         text check (result is null or result in ('PASS','FAIL','HOLD')),
  score          int check (score is null or score between 0 and 100),
  note           text check (note is null or char_length(note) <= 500),
  created_by     uuid not null,
  created_at     timestamptz not null default now(),
  closed_by      uuid,
  closed_at      timestamptz,
  foreign key (tenant_id, application_id) references admission_application(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, closed_by) references person(tenant_id, id),
  check ((status = 'SCHEDULED') = (closed_by is null and closed_at is null)),
  check ((status = 'DONE') = (result is not null)),
  check (status = 'DONE' or score is null)
);
create index admission_step_app on admission_step (tenant_id, application_id, scheduled_on);
alter table admission_step enable row level security;
alter table admission_step force row level security;
create policy tenant_isolation on admission_step using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, result, score, note, closed_by, closed_at) on admission_step to schoomano_app;

create function admission_step_guard() returns trigger language plpgsql as $$
declare st text; today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  if tg_op = 'DELETE' then raise exception 'steps are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select status into st from admission_application where tenant_id = new.tenant_id and id = new.application_id;
    if st is null or st not in ('ENQUIRY','APPLIED','OFFERED','ACCEPTED') then raise exception 'the application is closed' using errcode = 'check_violation'; end if;
    if new.status <> 'SCHEDULED' then raise exception 'a step starts scheduled' using errcode = 'check_violation'; end if;
    if new.scheduled_on < today or new.scheduled_on > today + 180 then raise exception 'the date must be within the next 180 days' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status <> 'SCHEDULED' or new.status = 'SCHEDULED'
     or (new.tenant_id, new.application_id, new.kind, new.scheduled_on, new.created_by, new.created_at)
        is distinct from (old.tenant_id, old.application_id, old.kind, old.scheduled_on, old.created_by, old.created_at) then
    raise exception 'a step can only be closed, once' using errcode = 'check_violation'; end if;
  if new.status = 'DONE' and new.scheduled_on > today then raise exception 'a step cannot be recorded before its day' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger admission_step_guard before insert or update or delete on admission_step for each row execute function admission_step_guard();
