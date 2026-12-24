-- B197 / M30: a short history of the operational checks, so the health page can say when something started needing attention
-- and when it recovered, not just how it stands now. Written by the alert job when a check changes state; never edited.

create table ops_check_event (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  check_key  text not null check (check_key ~ '^[a-z]{2,30}$'),
  level      text not null check (level in ('OK', 'ATTENTION')),
  at         timestamptz not null default clock_timestamp()
);
create index ops_check_event_recent on ops_check_event (tenant_id, at desc);

create function ops_check_event_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then raise exception 'the history of checks is kept' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger ops_check_event_check before insert or update or delete on ops_check_event for each row execute function ops_check_event_guard();
alter table ops_check_event enable row level security;
alter table ops_check_event force row level security;
create policy tenant_isolation on ops_check_event using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on ops_check_event to schoomano_app;
