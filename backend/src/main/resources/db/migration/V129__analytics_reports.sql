-- B171: saved report views (a name and a date range kept per person) and alert thresholds per campus.
create table analytics_saved_report (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  person_id   uuid not null,
  campus_id   uuid not null,
  name        text not null check (char_length(btrim(name)) between 2 and 60),
  range_days  integer not null check (range_days between 7 and 92),
  created_at  timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, person_id, campus_id, name),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id)
);
create table analytics_threshold (
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  metric      text not null check (metric in ('ATTENDANCE_PERCENT','FEES_COLLECTED_PERCENT','STAFF_ATTENDANCE_PERCENT')),
  min_percent integer not null check (min_percent between 1 and 100),
  updated_by  uuid not null,
  updated_at  timestamptz not null default now(),
  primary key (tenant_id, campus_id, metric),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, updated_by) references person(tenant_id, id)
);
alter table analytics_saved_report enable row level security;
alter table analytics_saved_report force row level security;
create policy tenant_isolation on analytics_saved_report using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table analytics_threshold enable row level security;
alter table analytics_threshold force row level security;
create policy tenant_isolation on analytics_threshold using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on analytics_saved_report to schoomano_app;
grant select, insert, update, delete on analytics_threshold to schoomano_app;
