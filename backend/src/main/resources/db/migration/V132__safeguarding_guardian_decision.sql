-- B175: more kinds of concern, and a written decision about telling the child's guardians (told, or held back with a reason and a date to look again).
alter table safeguarding_report drop constraint safeguarding_report_category_check;
alter table safeguarding_report add constraint safeguarding_report_category_check
  check (category in ('PHYSICAL','EMOTIONAL','NEGLECT','ONLINE','BULLYING','OTHER','SEXUAL','SELF_HARM_RISK','SUBSTANCE','DISCRIMINATION','MISSING_CHILD','HOME_CONCERN'));

create table safeguarding_guardian_decision (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  report_id   uuid not null,
  decision    text not null check (decision in ('INFORMED','WITHHELD')),
  reason      text check (reason is null or char_length(btrim(reason)) between 5 and 1000),
  review_on   date,
  decided_by  uuid not null,
  decided_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, report_id) references safeguarding_report(tenant_id, id),
  foreign key (tenant_id, decided_by) references person(tenant_id, id),
  check (decision = 'INFORMED' or (reason is not null and char_length(btrim(reason)) >= 10 and review_on is not null)),
  check (decision = 'WITHHELD' or review_on is null)
);
create index safeguarding_guardian_decision_by_report on safeguarding_guardian_decision (tenant_id, report_id, decided_at);

create function safeguarding_guardian_decision_guard() returns trigger language plpgsql as $$
declare st text; raised timestamptz;
begin
  if tg_op <> 'INSERT' then raise exception 'a decision is never changed; record a new one' using errcode = 'check_violation'; end if;
  select status, reported_at into st, raised from safeguarding_report where tenant_id = new.tenant_id and id = new.report_id;
  if st = 'CLOSED' then raise exception 'a closed report takes no more decisions' using errcode = 'check_violation'; end if;
  if new.review_on is not null and (new.review_on <= current_date or new.review_on > current_date + 90) then
    raise exception 'the date to look again must be within the next 90 days' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger safeguarding_guardian_decision_check before insert or update or delete on safeguarding_guardian_decision
  for each row execute function safeguarding_guardian_decision_guard();

alter table safeguarding_guardian_decision enable row level security;
alter table safeguarding_guardian_decision force row level security;
create policy tenant_isolation on safeguarding_guardian_decision using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on safeguarding_guardian_decision to schoomano_app;
